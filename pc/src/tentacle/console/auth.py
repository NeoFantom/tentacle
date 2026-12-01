"""Relay authentication helpers (standard library only): password hashing,
agent-token hashing, persisted login cookies and login rate limiting."""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import secrets
import time
from pathlib import Path

SCRYPT_N, SCRYPT_R, SCRYPT_P = 2 ** 14, 8, 1


def _b64(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).decode().rstrip("=")


def _unb64(s: str) -> bytes:
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def hash_password(password: str, *, salt: bytes | None = None) -> str:
    salt = salt or secrets.token_bytes(16)
    dk = hashlib.scrypt(password.encode(), salt=salt, n=SCRYPT_N, r=SCRYPT_R, p=SCRYPT_P, dklen=32)
    return f"scrypt${SCRYPT_N}${SCRYPT_R}${SCRYPT_P}${_b64(salt)}${_b64(dk)}"


def verify_password(password: str, stored: str) -> bool:
    try:
        kind, n, r, p, salt, want = stored.split("$")
        if kind != "scrypt":
            return False
        n, r, p = int(n), int(r), int(p)
        if n > 2 ** 20 or r > 32 or p > 16:
            return False
        dk = hashlib.scrypt(password.encode(), salt=_unb64(salt), n=n, r=r, p=p,
                            dklen=len(_unb64(want)), maxmem=256 * 1024 * 1024)
    except (ValueError, TypeError):
        return False
    return hmac.compare_digest(dk, _unb64(want))


def sha256_hex(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


def new_token() -> str:
    return secrets.token_urlsafe(32)


def token_matches(token: str, stored_sha256: str) -> bool:
    if not token or not stored_sha256:
        return False
    return hmac.compare_digest(sha256_hex(token), stored_sha256.strip().lower())


class Logins:
    """Login cookies: only sha256(cookie) → expiry (ms) is stored, in <state_dir>/logins.json."""

    def __init__(self, state_dir: Path, days: int, clock=time.time):
        self.path = Path(state_dir) / "logins.json"
        self.days = days
        self.clock = clock
        try:
            data = json.loads(self.path.read_text(encoding="utf-8"))
            self.items = {str(k): float(v) for k, v in data.items()} if isinstance(data, dict) else {}
        except (OSError, ValueError):
            self.items = {}

    def _save(self) -> None:
        now = self.clock() * 1000
        self.items = {k: v for k, v in self.items.items() if v > now}
        self.path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        tmp = self.path.with_suffix(".tmp")
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(self.items, f)
        os.replace(tmp, self.path)

    def create(self) -> str:
        cookie = secrets.token_urlsafe(32)
        self.items[sha256_hex(cookie)] = (self.clock() + self.days * 86400) * 1000
        self._save()
        return cookie

    def valid(self, cookie: str | None) -> bool:
        if not cookie:
            return False
        exp = self.items.get(sha256_hex(cookie))
        return exp is not None and exp > self.clock() * 1000

    def revoke(self, cookie: str | None) -> None:
        if cookie and self.items.pop(sha256_hex(cookie), None) is not None:
            self._save()


class RateLimit:
    """At most 5 failed logins per address in 10 minutes and 30 overall per hour."""

    def __init__(self, per_ip: int = 5, per_ip_window: float = 600, total: int = 30,
                 total_window: float = 3600, clock=time.time):
        self.per_ip, self.per_ip_window = per_ip, per_ip_window
        self.total, self.total_window = total, total_window
        self.clock = clock
        self.fails: dict[str, list[float]] = {}
        self.all: list[float] = []

    def limited(self, ip: str) -> bool:
        now = self.clock()
        self.all = [t for t in self.all if now - t < self.total_window]
        mine = [t for t in self.fails.get(ip, []) if now - t < self.per_ip_window]
        if mine:
            self.fails[ip] = mine
        else:
            self.fails.pop(ip, None)
        return len(mine) >= self.per_ip or len(self.all) >= self.total

    def fail(self, ip: str) -> None:
        now = self.clock()
        self.fails.setdefault(ip, []).append(now)
        self.all.append(now)
