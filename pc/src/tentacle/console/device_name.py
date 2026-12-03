"""The owner's computer name and operating system for the console header (no network lookup)."""
from __future__ import annotations

import os
import platform
import socket
import subprocess
from pathlib import Path


def computer_name(configured_name: str = "") -> str:
    """Prefer an explicit label, then Linux's friendly name, then the hostname."""
    if configured_name.strip():
        return configured_name.strip()[:80]
    try:
        result = subprocess.run(["hostnamectl", "--pretty"], stdin=subprocess.DEVNULL,
                                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                encoding="utf-8", timeout=2, check=False)
        if result.returncode == 0 and result.stdout.strip():
            return result.stdout.strip()[:80]
    except (OSError, subprocess.SubprocessError, UnicodeError):
        pass
    try:
        return socket.gethostname().strip()[:80] or "computer"
    except OSError:
        return "computer"


def os_kind(system: str | None = None, proc_version: str | None = None, env=None) -> str:
    """"wsl", "linux", "macos", "windows", or "" when unknown; the console shows the matching icon.
    WSL is Linux whose kernel says "microsoft" in /proc/version (or that sets WSL_DISTRO_NAME)."""
    system = platform.system() if system is None else system
    env = os.environ if env is None else env
    if system == "Linux":
        if proc_version is None:
            try:
                proc_version = Path("/proc/version").read_text(encoding="utf-8", errors="replace")
            except OSError:
                proc_version = ""
        return "wsl" if env.get("WSL_DISTRO_NAME") or "microsoft" in proc_version.lower() else "linux"
    return {"Darwin": "macos", "Windows": "windows"}.get(system, "")
