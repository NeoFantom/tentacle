"""Foreground sessions: open a terminal window on the computer that runs a
launch command in a chosen directory.

The window is opened by the owner's `window_command` template (a list of
arguments; placeholders {cwd}, {script} and {command}). The agent writes a
small shell script that changes into the directory, exports a one-time marker
(TENTACLE_CONSOLE_LAUNCH=<id>) and runs the launch command, then finds the new
Claude Code process by that marker in its environment.

Examples:
  ["gnome-terminal", "--working-directory={cwd}", "--", "bash", "-i", "{script}"]
  ["wt.exe", "-w", "0", "new-tab", "-p", "Ubuntu", "--", "wsl.exe", "-d", "Ubuntu", "--", "bash", "-i", "{script}"]
    (a tab in the most recent Windows Terminal window; WSL without interop: see docs/CONSOLE.md)
`bash -i <script>` reads ~/.bashrc first, so shell functions work as launch commands.
"""
from __future__ import annotations

import os
import secrets
import shlex
import subprocess

from . import procs

LAUNCH_ENV = "TENTACLE_CONSOLE_LAUNCH"


def shell_command(command: str, cwd: str, first: str | None, launch_id: str) -> str:
    line = f"cd -- {shlex.quote(cwd)} && export {LAUNCH_ENV}={launch_id} && {command}"
    first = str(first or "").strip()
    if first:
        line += " -- " + shlex.quote(first)
    return line


def write_script(runtime_dir: str, command: str, cwd: str, first: str | None, launch_id: str) -> str:
    os.makedirs(runtime_dir, mode=0o700, exist_ok=True)
    path = os.path.join(runtime_dir, f"window-{launch_id}.sh")
    body = ("# Written by tentacle console agent; removes itself.\n"
            f"rm -f -- {shlex.quote(path)}\n"
            f"cd -- {shlex.quote(cwd)} || exit 1\n"
            f"export {LAUNCH_ENV}={launch_id}\n"
            f"{command}" + (" -- " + shlex.quote(first.strip()) if first and first.strip() else "") + "\n")
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write(body)
    return path


def window_argv(template: list[str], *, cwd: str, script: str, command: str) -> list[str]:
    values = {"cwd": cwd, "script": script, "command": command}
    out = []
    for part in template:
        for k, v in values.items():
            part = part.replace("{" + k + "}", v)
        out.append(part)
    return out


def open_window(template: list[str], *, runtime_dir: str, command: str, cwd: str, first: str | None,
                env=None) -> tuple[str, str]:
    """Run the window command; return (launch id, script path)."""
    first = str(first or "").strip()
    if len(first.encode()) > 100_000:
        raise ValueError("The first message is too long (about 100 KB at most); start the session, then send it.")
    launch_id = secrets.token_hex(8)
    script = write_script(runtime_dir, command, cwd, first, launch_id)
    argv = window_argv(template, cwd=cwd, script=script,
                       command=shell_command(command, cwd, first, launch_id))
    try:
        r = subprocess.run(argv, stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=20,
                           cwd=cwd, env=env, start_new_session=True)
    except (OSError, subprocess.TimeoutExpired) as e:
        _remove(script)
        raise RuntimeError(f"Could not open a window: {e}") from e
    if r.returncode != 0:
        _remove(script)
        raise RuntimeError("Could not open a window: " + (r.stderr or r.stdout or f"exit {r.returncode}").strip()[:300])
    return launch_id, script


def _remove(path: str) -> None:
    try:
        os.unlink(path)
    except OSError:
        pass


def marked_pids(launch_id: str, proc_root: str = "/proc") -> list[int]:
    """Processes of this user whose environment carries the launch marker."""
    want = f"{LAUNCH_ENV}={launch_id}".encode()
    out = []
    try:
        names = os.listdir(proc_root)
    except OSError:
        return out
    for n in names:
        if not n.isdigit():
            continue
        try:
            with open(os.path.join(proc_root, n, "environ"), "rb") as f:
                if want in f.read().split(b"\0"):
                    out.append(int(n))
        except OSError:
            continue
    return out


def tmux_target(pid: int):
    """(server args, pane) of a marked process that runs inside tmux, from its environment."""
    env = procs.environ(pid)
    sock, pane = env.get("TMUX", "").split(",")[0], env.get("TMUX_PANE", "")
    if sock and pane and os.path.exists(sock):
        return ("-S", sock), pane
    return None
