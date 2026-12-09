"""Account usage for the console footer, read from status-line snapshots.

Claude Code hands its status-line command the session's rate limits and context use.
A status-line script may save the numbers per session as `<usage_dir>/<session id>.json`:

    {"v": 1, "session_id": "…", "config_dir": "/home/me/.claude", "at": 1700000000,
     "rate_limits": {"five_hour": {"used_percentage": 31, "resets_at": 1700003600},
                     "seven_day": {"used_percentage": 11, "resets_at": 1700500000}},
     "scoped": {"label": "Fable", "used_percentage": 40, "resets_at": 1700500000, "stale": false},
     "context": {"used_percentage": 20}}

Rate limits belong to the account (config dir): the newest snapshot of any session of
that account wins. Context use belongs to the session itself.

For Antigravity sessions, snapshots may also carry `agent: "antigravity"`,
`quota_group: "gemini" | "3p"`, `quota_groups: {"gemini": {...}, "3p": {...}}`,
and `context` fields `remaining_percentage`, `remaining_tokens`, `context_window_size`.
When a session snapshot is not present yet, 5h/7d limits can fall back to the newest
same-dir snapshot or an optional 4-bucket quota cache file (`antigravity_quota_file`),
and context remaining can fall back to the live transcript's token count and model window.
"""
from __future__ import annotations

import glob
import json
import os
import re
import time

from .antigravity import default_context_window, model_quota_group

SAFE_ID = re.compile(r"^[A-Za-z0-9_-]{1,100}$")
LIMITS = (("five_hour", "5h"), ("seven_day", "7d"))


def _pct(v) -> float | None:
    if isinstance(v, (int, float)) and not isinstance(v, bool):
        return max(0.0, min(100.0, float(v)))
    return None


def _pos_int(v) -> int | None:
    if isinstance(v, (int, float)) and not isinstance(v, bool) and v >= 0:
        return int(round(v))
    return None


def _extract_context(ctx_obj, *, model: str | None = None, context_tokens: int | None = None) -> tuple[float | None, float | None, int | None, int | None]:
    """Return (used_pct, remaining_pct, remaining_tokens, window_size)."""
    used = left = None
    rem_tokens = size = None
    if isinstance(ctx_obj, dict):
        used = _pct(ctx_obj.get("used_percentage"))
        left = _pct(ctx_obj.get("remaining_percentage"))
        rem_tokens = _pos_int(ctx_obj.get("remaining_tokens"))
        size = _pos_int(ctx_obj.get("context_window_size"))
        if size == 0:
            size = None
        if used is None and left is not None:
            used = round(max(0.0, min(100.0, 100.0 - left)), 1)
        if left is None and used is not None:
            left = round(max(0.0, min(100.0, 100.0 - used)), 1)
        if rem_tokens is None and size and left is not None:
            rem_tokens = max(0, int(round(size * left / 100.0)))
    if used is None and context_tokens is not None and context_tokens >= 0:
        win = size or default_context_window(model)
        if win > 0:
            size = win
            used = round(min(100.0, max(0.0, context_tokens / win * 100.0)), 1)
            left = round(max(0.0, 100.0 - used), 1)
            rem_tokens = max(0, win - context_tokens)
    return used, left, rem_tokens, size


def _format_limits(rl: dict | None, now: float) -> list[dict]:
    if not isinstance(rl, dict):
        return []

    def left(reset) -> int | None:
        return max(0, int(reset - now)) if isinstance(reset, (int, float)) and not isinstance(reset, bool) and reset > now else None

    limits = []
    for name, label in LIMITS:
        e = rl.get(name)
        if isinstance(e, dict) and _pct(e.get("used_percentage")) is not None:
            limits.append({"label": label, "pct": _pct(e["used_percentage"]), "left": left(e.get("resets_at"))})
    return limits


class Usage:
    def __init__(self, folder: str, ag_quota_file: str = ""):
        self.folder = folder
        self.ag_quota_file = ag_quota_file
        self.cache: dict[str, tuple[float, dict]] = {}   # path -> (mtime, snapshot)
        self._ag_quota_cache: tuple[float, dict] | None = None

    def _load_all(self) -> list[dict]:
        if not self.folder or not os.path.isdir(self.folder):
            return []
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

    def _load_ag_quota(self) -> dict | None:
        if not self.ag_quota_file or not os.path.isfile(self.ag_quota_file):
            return None
        try:
            mtime = os.stat(self.ag_quota_file).st_mtime
        except OSError:
            return None
        if self._ag_quota_cache and self._ag_quota_cache[0] == mtime:
            return self._ag_quota_cache[1]
        try:
            with open(self.ag_quota_file, encoding="utf-8") as f:
                data = json.load(f)
        except (OSError, ValueError):
            return None
        if not isinstance(data, dict):
            return None
        self._ag_quota_cache = (mtime, data)
        return data

    def _for_antigravity(self, sid: str | None, cfg_dir: str, now: float, *,
                         model: str | None, context_tokens: int | None) -> dict | None:
        snaps = self._load_all()
        real = os.path.realpath(cfg_dir) if cfg_dir else ""
        account = [s for s in snaps if isinstance(s.get("config_dir"), str)
                   and real and os.path.realpath(s["config_dir"]) == real
                   and isinstance(s.get("at"), (int, float)) and not isinstance(s.get("at"), bool)]
        own = next((s for s in snaps if sid and SAFE_ID.match(str(sid)) and s.get("session_id") == sid), None)
        eff_model = model or (own.get("model") if isinstance(own, dict) and isinstance(own.get("model"), str) else None)
        if model:
            group = model_quota_group(model)
        elif isinstance(own, dict) and own.get("quota_group") in ("gemini", "3p"):
            group = own["quota_group"]
        elif eff_model:
            group = model_quota_group(eff_model)
        else:
            group = "gemini"

        # Gather (timestamp, rate_limits_dict) candidates strictly for `group` so gemini and 3p never mix.
        candidates: list[tuple[float, dict]] = []
        pool = list(account)
        if own is not None and own not in pool:
            pool.append(own)
        for s in pool:
            at = s.get("at")
            if not isinstance(at, (int, float)) or isinstance(at, bool):
                continue
            qgs = s.get("quota_groups")
            if isinstance(qgs, dict) and isinstance(qgs.get(group), dict):
                candidates.append((float(at), qgs[group]))
                continue
            s_group = s.get("quota_group")
            if s_group not in ("gemini", "3p") and isinstance(s.get("model"), str):
                s_group = model_quota_group(s["model"])
            if s_group == group and isinstance(s.get("rate_limits"), dict):
                candidates.append((float(at), s["rate_limits"]))

        qfile = self._load_ag_quota()
        if isinstance(qfile, dict):
            buckets = qfile.get("buckets")
            fetched_at = qfile.get("fetched_at")
            if isinstance(buckets, dict) and isinstance(fetched_at, (int, float)) and not isinstance(fetched_at, bool):
                rl = {}
                b5 = buckets.get(f"{group}-5h")
                b7 = buckets.get(f"{group}-weekly")
                if isinstance(b5, dict):
                    rl["five_hour"] = b5
                if isinstance(b7, dict):
                    rl["seven_day"] = b7
                if rl:
                    candidates.append((float(fetched_at), rl))

        limits: list[dict] = []
        newest_at: float | None = None
        for at, rl in sorted(candidates, key=lambda x: x[0], reverse=True):
            fmt = _format_limits(rl, now)
            if fmt:
                limits = fmt
                newest_at = at
                break

        ctx_used, ctx_left, ctx_rem_tokens, ctx_size = _extract_context(
            own.get("context") if isinstance(own, dict) else None,
            model=eff_model,
            context_tokens=context_tokens,
        )
        if not limits and ctx_used is None:
            return None
        if newest_at is None:
            own_at = own.get("at") if isinstance(own, dict) else None
            newest_at = float(own_at) if isinstance(own_at, (int, float)) and not isinstance(own_at, bool) else now
        out: dict = {
            "limits": limits,
            "ctx": ctx_used,
            "age": max(0, int(now - newest_at)),
            "quotaGroup": group,
        }
        if ctx_left is not None:
            out["ctxLeft"] = ctx_left
        if ctx_rem_tokens is not None:
            out["ctxRemTokens"] = ctx_rem_tokens
        if ctx_size:
            out["ctxSize"] = ctx_size
        return out

    def for_session(self, sid: str | None, cfg_dir: str, now: float | None = None, *,
                    agent_kind: str = "claude", model: str | None = None,
                    context_tokens: int | None = None) -> dict | None:
        """{"limits": [{"label", "pct", "left" (s or None), "stale"}], "ctx": pct | None, ...} or None."""
        now = time.time() if now is None else now
        if agent_kind == "antigravity":
            return self._for_antigravity(sid, cfg_dir, now, model=model, context_tokens=context_tokens)
        if not self.folder or not os.path.isdir(self.folder):
            return None
        snaps = self._load_all()
        real = os.path.realpath(cfg_dir)
        account = [s for s in snaps if isinstance(s.get("config_dir"), str)
                   and os.path.realpath(s["config_dir"]) == real and isinstance(s.get("at"), (int, float))]
        own = next((s for s in snaps if sid and SAFE_ID.match(str(sid)) and s.get("session_id") == sid), None)
        if not account and own is None:
            return None
        newest = max(account, key=lambda s: s["at"]) if account else own
        limits = _format_limits(newest.get("rate_limits"), now)

        def left(reset) -> int | None:
            return max(0, int(reset - now)) if isinstance(reset, (int, float)) and reset > now else None

        sc = newest.get("scoped")
        if isinstance(sc, dict) and _pct(sc.get("used_percentage")) is not None:
            limits.append({"label": str(sc.get("label") or "")[:20], "pct": _pct(sc["used_percentage"]),
                           "left": left(sc.get("resets_at")), "stale": bool(sc.get("stale"))})
        ctx_used, ctx_left, ctx_rem_tokens, ctx_size = _extract_context(own.get("context") if own else None)
        if not limits and ctx_used is None:
            return None
        out: dict = {"limits": limits, "ctx": ctx_used, "age": max(0, int(now - newest["at"]))}
        if ctx_left is not None:
            out["ctxLeft"] = ctx_left
        if ctx_rem_tokens is not None:
            out["ctxRemTokens"] = ctx_rem_tokens
        if ctx_size:
            out["ctxSize"] = ctx_size
        return out
