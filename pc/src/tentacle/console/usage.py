"""Account usage for the console footer, read from status-line snapshots.

Claude Code hands its status-line command the session's rate limits and context use.
A status-line script may save the numbers per session as `<usage_dir>/<session id>.json`:

    {"v": 1, "session_id": "…", "config_dir": "/home/me/.claude", "at": 1700000000,
     "rate_limits": {"five_hour": {"used_percentage": 31, "resets_at": 1700003600},
                     "seven_day": {"used_percentage": 11, "resets_at": 1700500000}},
     "scoped": {"label": "Fable", "used_percentage": 40, "resets_at": 1700500000, "stale": false},
     "context": {"used_percentage": 20}}

Rate limits belong to the account (config dir): the newest snapshot of any session of
that account wins. Context use belongs to the session itself. Nothing else is read.
"""
from __future__ import annotations

import glob
import json
import os
import re
import time

SAFE_ID = re.compile(r"^[A-Za-z0-9_-]{1,100}$")
LIMITS = (("five_hour", "5h"), ("seven_day", "7d"))


def _pct(v) -> float | None:
    return float(v) if isinstance(v, (int, float)) and not isinstance(v, bool) else None


class Usage:
    def __init__(self, folder: str):
        self.folder = folder
        self.cache: dict[str, tuple[float, dict]] = {}   # path -> (mtime, snapshot)

    def _load_all(self) -> list[dict]:
        out, seen = [], set()
        for p in glob.glob(os.path.join(self.folder, "*.json")):
            seen.add(p)
            try:
                mtime = os.stat(p).st_mtime
            except OSError:
                continue
            hit = self.cache.get(p)
            if hit is None or hit[0] != mtime:
                try:
                    with open(p, encoding="utf-8") as f:
                        snap = json.load(f)
                except (OSError, ValueError):
                    continue
                if not isinstance(snap, dict):
                    continue
                hit = (mtime, snap)
                self.cache[p] = hit
            out.append(hit[1])
        for p in list(self.cache):
            if p not in seen:
                del self.cache[p]
        return out

    def for_session(self, sid: str | None, cfg_dir: str, now: float | None = None) -> dict | None:
        """{"limits": [{"label", "pct", "left" (s or None), "stale"}], "ctx": pct | None} or None."""
        if not self.folder or not os.path.isdir(self.folder):
            return None
        now = time.time() if now is None else now
        snaps = self._load_all()
        real = os.path.realpath(cfg_dir)
        account = [s for s in snaps if isinstance(s.get("config_dir"), str)
                   and os.path.realpath(s["config_dir"]) == real and isinstance(s.get("at"), (int, float))]
        own = next((s for s in snaps if sid and SAFE_ID.match(str(sid)) and s.get("session_id") == sid), None)
        if not account and own is None:
            return None
        newest = max(account, key=lambda s: s["at"]) if account else own
        limits = []
        rl = newest.get("rate_limits") if isinstance(newest.get("rate_limits"), dict) else {}

        def left(reset) -> int | None:
            return max(0, int(reset - now)) if isinstance(reset, (int, float)) and reset > now else None

        for name, label in LIMITS:
            e = rl.get(name)
            if isinstance(e, dict) and _pct(e.get("used_percentage")) is not None:
                limits.append({"label": label, "pct": _pct(e["used_percentage"]), "left": left(e.get("resets_at"))})
        sc = newest.get("scoped")
        if isinstance(sc, dict) and _pct(sc.get("used_percentage")) is not None:
            limits.append({"label": str(sc.get("label") or "")[:20], "pct": _pct(sc["used_percentage"]),
                           "left": left(sc.get("resets_at")), "stale": bool(sc.get("stale"))})
        ctx = own.get("context") if own else None
        ctx = _pct(ctx.get("used_percentage")) if isinstance(ctx, dict) else None
        if not limits and ctx is None:
            return None
        return {"limits": limits, "ctx": ctx, "age": max(0, int(now - newest["at"]))}
