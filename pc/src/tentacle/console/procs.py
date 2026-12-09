"""Linux process facts the console agent relies on (/proc)."""
from __future__ import annotations

import os
import re


def proc_start(pid: int, proc_root: str = "/proc") -> str | None:
    """Field 22 of /proc/<pid>/stat (start time in clock ticks); identifies a process across pid reuse."""
    try:
        with open(f"{proc_root}/{pid}/stat") as f:
            s = f.read()
        fields = s[s.rindex(")") + 2:].split()
        return None if fields[0] == "Z" else fields[19]
    except (OSError, ValueError, IndexError):
        return None


def proc_cwd(pid: int, proc_root: str = "/proc") -> str | None:
    try:
        return os.readlink(f"{proc_root}/{pid}/cwd")
    except OSError:
        return None


def session_tty(pid: int, proc_root: str = "/proc") -> str | None:
    try:
        t = os.readlink(f"{proc_root}/{pid}/fd/0")
    except OSError:
        return None
    return t if t.startswith("/dev/pts/") else None


def environ(pid: int, proc_root: str = "/proc") -> dict[str, str]:
    try:
        with open(f"{proc_root}/{pid}/environ", "rb") as f:
            raw = f.read()
    except OSError:
        return {}
    out = {}
    for kv in raw.decode(errors="replace").split("\0"):
        if "=" in kv:
            k, v = kv.split("=", 1)
            out[k] = v
    return out


def encode_cwd(cwd: str) -> str:
    """Claude Code's project directory name for a working directory."""
    return re.sub(r"[^A-Za-z0-9]", "-", cwd)
