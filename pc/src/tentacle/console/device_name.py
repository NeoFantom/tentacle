"""The owner's computer name for the console header (no network lookup)."""
from __future__ import annotations

import socket
import subprocess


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
