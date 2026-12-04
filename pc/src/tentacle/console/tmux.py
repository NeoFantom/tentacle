"""Typing into Claude Code sessions that run inside tmux, and background sessions.

Sending pastes the text into the session's tmux pane and presses Enter, exactly
like the owner typing in the terminal. The pane is found from the process's
TMUX / TMUX_PANE environment (checked against the process tty), otherwise by
the tty among the panes of the default tmux server and the background server.

Background sessions run in their own tmux server (`tmux -L <socket>`), so they
appear in no terminal window and not in the default server's `tmux ls`.
"""
from __future__ import annotations

import datetime
import os
import re
import secrets
import shutil
import subprocess

from . import procs

BG_ENV = "TENTACLE_CONSOLE_BG"
MAX_FIRST_MSG = 100_000          # passed as a command-line argument
# First-run prompts Claude Code may show in a new directory. Each defaults to "No";
# the directory was picked by the owner in the console, so the agent answers Yes.
# Unknown prompts are left alone; the start times out and the screen is reported.
PROMPTS = (
    "Yes, I trust this folder",
    "Yes, allow external imports",
    "Trust and continue",
)
_NAME_SAFE = re.compile(r"[^A-Za-z0-9_-]+")
# Claude Code's own on-screen hints while it works (checked before pressing anything).
SEND_NOW_HINT = "to send now"         # under queued input: "ctrl+x ctrl+s to send now"
INTERRUPT_HINT = "esc to interrupt"


class TmuxError(RuntimeError):
    pass


class Tmux:
    def __init__(self, bg_socket: str, binary: str = "tmux"):
        self.binary = binary
        self.bg_server = ("-L", bg_socket)
        self.servers = ((), self.bg_server)

    def cmd(self, server, *args) -> list[str]:
        return [self.binary, *server, *args]

    def _run(self, args, **kw):
        return subprocess.run(args, capture_output=True, text=True, timeout=10, **kw)

    # ---------- finding the pane ----------
    def _pane_for_tty(self, tty: str, servers=None):
        for server in servers or self.servers:
            try:
                out = self._run(self.cmd(server, "list-panes", "-a", "-F",
                                         "#{pane_tty} #{pane_id} #{session_name}")).stdout
            except (OSError, subprocess.SubprocessError):
                continue
            for line in out.splitlines():
                parts = line.split(" ", 2)
                if len(parts) == 3 and parts[0] == tty:
                    return server, parts[1], parts[2]
        return None

    def _pane_from_environ(self, pid: int, tty: str):
        env = procs.environ(pid)
        sock, pane = env.get("TMUX", "").split(",")[0], env.get("TMUX_PANE", "")
        if not sock or not pane or not os.path.exists(sock):
            return None
        server = ("-S", sock)
        try:
            out = self._run(self.cmd(server, "display-message", "-p", "-t", pane,
                                     "#{pane_tty} #{pane_id} #{session_name}")).stdout.strip()
        except (OSError, subprocess.SubprocessError):
            return None
        parts = out.split(" ", 2)
        return (server, parts[1], parts[2]) if len(parts) == 3 and parts[0] == tty else None

    def pane(self, pid: int):
        """(server args, pane id, session name) of the pane running `pid`, or None."""
        tty = procs.session_tty(pid)
        if not tty:
            return None
        return self._pane_from_environ(pid, tty) or self._pane_for_tty(tty)

    def bg_session_for(self, pid: int) -> str | None:
        """The background tmux session running `pid`, if it runs in the background server."""
        tty = procs.session_tty(pid)
        hit = self._pane_for_tty(tty, (self.bg_server,)) if tty else None
        return hit[2] if hit else None

    # ---------- sending ----------
    def send(self, pid: int, text: str) -> None:
        target = self.pane(pid)
        if not target:
            raise TmuxError("This session is not running inside tmux, so the console cannot type into it.")
        server, pane = target[0], target[1]
        buf = "tentacle-console-" + secrets.token_hex(4)
        try:
            subprocess.run(self.cmd(server, "load-buffer", "-b", buf, "-"), input=text.encode(),
                           check=True, timeout=5, capture_output=True)
            subprocess.run(self.cmd(server, "paste-buffer", "-p", "-d", "-b", buf, "-t", pane),
                           check=True, timeout=5, capture_output=True)
            subprocess.run(self.cmd(server, "send-keys", "-t", pane, "Enter"),
                           check=True, timeout=5, capture_output=True)
        except subprocess.CalledProcessError as e:
            raise TmuxError("tmux failed: " + (e.stderr or b"").decode(errors="replace").strip()[:300]) from e
        except (OSError, subprocess.TimeoutExpired) as e:
            raise TmuxError(f"tmux failed: {e}") from e

    def send_now(self, pid: int) -> str:
        """Make a busy session read its queued input now, as the owner would at the keyboard.

        Claude Code shows "ctrl+x ctrl+s to send now" under queued input: that chord stops the
        current step (a running command moves to the background) and submits the queue. Older
        versions only offer Escape, which interrupts the step and also submits the queue.
        Returns "send-now", "interrupt", or "idle" when the session is not working at all
        (then nothing is pressed: Escape on an idle prompt would open other menus)."""
        target = self.pane(pid)
        if not target:
            raise TmuxError("This session is not running inside tmux, so the console cannot type into it.")
        server, pane = target[0], target[1]
        screen = self.capture(server, pane)
        if SEND_NOW_HINT in screen:
            keys, how = ("C-x", "C-s"), "send-now"
        elif INTERRUPT_HINT in screen:
            keys, how = ("Escape",), "interrupt"
        else:
            return "idle"
        try:
            for key in keys:
                subprocess.run(self.cmd(server, "send-keys", "-t", pane, key), check=True, timeout=5, capture_output=True)
        except subprocess.CalledProcessError as e:
            raise TmuxError("tmux failed: " + (e.stderr or b"").decode(errors="replace").strip()[:300]) from e
        except (OSError, subprocess.TimeoutExpired) as e:
            raise TmuxError(f"tmux failed: {e}") from e
        return how

    def submit_if_typed(self, pid: int, text: str) -> bool:
        """If an interrupted queue came back into the input box (instead of being submitted),
        press Enter once. Matches the start of `text` on the prompt line only."""
        target = self.pane(pid)
        head = " ".join(text.split())[:24]
        if not target or not head:
            return False
        screen = self.capture(target[0], target[1])
        lines = [x.strip() for x in screen.splitlines()]
        # Only the live input line counts: the last ❯ line, followed by the box's lower rule.
        at = max((i for i, x in enumerate(lines) if x.startswith("❯")), default=None)
        if at is None or head not in " ".join(lines[at][1:].split()):
            return False
        if not any(x.startswith("─") for x in lines[at + 1:at + 4]):
            return False
        self._run(self.cmd(target[0], "send-keys", "-t", target[1], "Enter"))
        return True

    # ---------- background sessions ----------
    def bg_sessions(self) -> list[str]:
        try:
            r = self._run(self.cmd(self.bg_server, "list-sessions", "-F", "#{session_name}"))
        except (OSError, subprocess.SubprocessError):
            return []
        return [x for x in r.stdout.split("\n") if x] if r.returncode == 0 else []

    def launch(self, *, name: str, command: str, shell: list[str], cwd: str, first: str | None,
               max_bg: int) -> str:
        """Start `command` in a new detached session of the background server; return the tmux session name."""
        first = str(first or "").strip()
        if len(first.encode()) > MAX_FIRST_MSG:
            raise ValueError("The first message is too long (about 100 KB at most); start the session, then send it.")
        if len(self.bg_sessions()) >= max_bg:
            raise ValueError(f"There are already {max_bg} background sessions; end some first.")
        slug = _NAME_SAFE.sub("-", name).strip("-")[:20] or "session"
        session = f"tc-{slug}-{datetime.datetime.now().strftime('%m%d-%H%M%S')}-{secrets.token_hex(2)}"
        # The command line is the owner's configuration; the directory and first message are
        # passed only as separate argv elements, never spliced into a shell string.
        argv = [*shell, command + ' "$@"', "tentacle-console"]
        if first:
            argv += ["--", first]
        tmux = self.cmd(self.bg_server, "-f", os.devnull, "new-session", "-d", "-s", session,
                        "-x", "200", "-y", "50", "-c", cwd, "-e", f"{BG_ENV}=1", *argv)
        # Under a systemd service, start tmux in its own scope so restarting the agent
        # does not kill the background sessions with the service's cgroup.
        wrapped = (["systemd-run", "--user", "--scope", "--quiet", "--collect", "--", *tmux]
                   if os.environ.get("INVOCATION_ID") and shutil.which("systemd-run") else None)
        env = launch_env(os.environ)
        r = self._run(wrapped, cwd=cwd, env=env) if wrapped else None
        if r is None or r.returncode != 0:
            r = self._run(tmux, cwd=cwd, env=env)
        if r.returncode != 0:
            raise TmuxError("tmux could not start the session: " + (r.stderr or r.stdout).strip()[:300])
        return session

    def pane_info(self, session: str):
        """(pane tty, screen text) of a background session; (None, None) once it is gone."""
        r = self._run(self.cmd(self.bg_server, "display-message", "-p", "-t", f"={session}:", "#{pane_tty}"))
        if r.returncode != 0:
            return None, None
        s = self._run(self.cmd(self.bg_server, "capture-pane", "-p", "-t", f"={session}:"))
        return r.stdout.strip(), s.stdout

    def answer_prompts(self, session: str, screen: str, *, server=None, target: str | None = None) -> bool:
        """Answer a known first-run prompt on `screen`; the pane is a background session
        or, with `server`/`target`, any tmux pane."""
        for yes in PROMPTS:
            if yes in screen:
                key = "Enter" if f"❯ {yes}" in screen or f"› 1. {yes}" in screen else "Down"
                self._run(self.cmd(server or self.bg_server, "send-keys", "-t", target or f"={session}:", key))
                return True
        return False

    def capture(self, server, target: str) -> str:
        try:
            return self._run(self.cmd(server, "capture-pane", "-p", "-t", target)).stdout
        except (OSError, subprocess.SubprocessError):
            return ""

    def kill(self, session: str) -> None:
        if not session.startswith("tc-"):
            raise ValueError("Only background sessions started from the console can be closed this way.")
        r = self._run(self.cmd(self.bg_server, "kill-session", "-t", f"={session}"))
        if r.returncode != 0:
            raise TmuxError("Could not close it: " + r.stderr.strip()[:200])


def launch_env(env) -> dict[str, str]:
    """The agent's environment without markers of a Claude Code session it may itself run under
    (they would turn the new session into a child session that does not register or save transcripts)."""
    return {k: v for k, v in env.items()
            if not (k == "CLAUDECODE" or k.startswith("CLAUDE_CODE_") or k in ("CLAUDE_PID", "CLAUDE_EFFORT"))}


def is_bg_pid(pid: int) -> bool:
    return procs.environ(pid).get(BG_ENV) == "1"


def check_dir(raw) -> str:
    raw = str(raw or "").strip()
    if not raw:
        raise ValueError("No working directory given.")
    if "\0" in raw or len(raw) > 1000:
        raise ValueError("Invalid directory.")
    if raw.startswith("~"):
        raw = os.path.expanduser(raw)
    if not os.path.isabs(raw):
        raise ValueError("Use an absolute path (/… or ~/…).")
    p = os.path.realpath(raw)
    if not os.path.isdir(p):
        raise ValueError(f"Directory not found: {p}")
    return p
