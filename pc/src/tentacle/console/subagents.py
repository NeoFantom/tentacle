"""Sub-agents of a Claude Code session, for the console's sub-agent panel.

Claude Code writes each sub-agent's transcript next to the session transcript:
  <projects>/<encoded cwd>/<sessionId>/subagents/agent-<agentId>.jsonl
  <projects>/<encoded cwd>/<sessionId>/subagents/agent-<agentId>.meta.json   ({agentType, description, name, …})
These files can be very large, so only the first line (start time) and the
last part of each file (current activity) are read.

A sub-agent counts as finished once its last record is a reply that ended its
turn. Otherwise it counts as running while its transcript changed recently, or while
its latest tool call has no result yet and started not too long ago (a long
command or a nested agent writes nothing until it returns). Otherwise it is
listed as finished (done, stopped or idle and waiting for messages).
"""
from __future__ import annotations

import json
import os
import time
from datetime import datetime

from .transcript import _tool_summary

ACTIVE_SEC = 90          # written within this → running
PENDING_TOOL_SEC = 1800  # a tool call without a result keeps it running this long
TAIL_BYTES = (128 * 1024, 2 * 1024 * 1024)
MAX_LISTED = 30


def _ts_ms(ts) -> int | None:
    if not isinstance(ts, str) or not ts:
        return None
    try:
        return int(datetime.fromisoformat(ts.replace("Z", "+00:00")).timestamp() * 1000)
    except ValueError:
        return None


def _first_ts(path: str) -> int | None:
    try:
        with open(path, "rb") as f:
            for _ in range(20):
                line = f.readline(4 * 1024 * 1024)
                if not line:
                    break
                try:
                    o = json.loads(line)
                except ValueError:
                    continue
                t = _ts_ms(o.get("timestamp")) if isinstance(o, dict) else None
                if t:
                    return t
    except OSError:
        pass
    return None


def _tail_records(path: str, size: int) -> list[dict]:
    """Complete user/assistant records from the end of the file (oldest first)."""
    for n in TAIL_BYTES:
        try:
            with open(path, "rb") as f:
                f.seek(max(0, size - n))
                data = f.read(n)
        except OSError:
            return []
        lines = data.split(b"\n")
        if size > n:
            lines = lines[1:]          # first piece is a partial line
        out = []
        for line in lines:
            if not line.strip():
                continue
            try:
                o = json.loads(line)
            except ValueError:
                continue
            if isinstance(o, dict) and o.get("type") in ("user", "assistant"):
                out.append(o)
        if out or size <= n:
            return out
    return []


def activity(records: list[dict]) -> tuple[str, int | None, bool]:
    """(one-line description of what it is doing, start of the pending tool call in ms, tool pending?)"""
    results: set[str] = set()
    for o in reversed(records):
        content = (o.get("message") or {}).get("content")
        if not isinstance(content, list):
            continue
        if o.get("type") == "user":
            for b in content:
                if isinstance(b, dict) and b.get("type") == "tool_result":
                    results.add(str(b.get("tool_use_id")))
            continue
        for b in reversed(content):
            if not isinstance(b, dict):
                continue
            if b.get("type") == "tool_use":
                summary = _tool_summary(b.get("input"))
                line = f"{b.get('name')}: {summary}" if summary else str(b.get("name"))
                pending = str(b.get("id")) not in results
                return line[:200], _ts_ms(o.get("timestamp")), pending
            if b.get("type") == "text" and str(b.get("text", "")).strip():
                return str(b["text"]).strip().splitlines()[0][:200], None, False
    return "", None, False


def ended(records: list[dict]) -> bool:
    """The last record is a reply that ended its turn (done, or idle until it gets a message)."""
    if not records:
        return False
    last = records[-1]
    msg = last.get("message") or {}
    return last.get("type") == "assistant" and msg.get("stop_reason") in ("end_turn", "stop_sequence")


class SubagentScanner:
    """Per session-directory cache; `scan` re-reads only files whose size or mtime changed."""

    def __init__(self, clock=time.time):
        self.clock = clock
        self.cache: dict[str, tuple] = {}      # path → (size, mtime, entry without running)

    def scan(self, session_dir: str, since_ms: int | None = None) -> list[dict]:
        d = os.path.join(session_dir, "subagents")
        try:
            names = [n for n in os.listdir(d) if n.startswith("agent-") and n.endswith(".jsonl")]
        except OSError:
            return []
        now = self.clock()
        out = []
        for name in names:
            path = os.path.join(d, name)
            try:
                st = os.stat(path)
            except OSError:
                continue
            if since_ms and st.st_mtime * 1000 < since_ms:
                continue           # from an earlier run of a resumed session
            hit = self.cache.get(path)
            if hit and hit[0] == st.st_size and hit[1] == st.st_mtime:
                entry = hit[2]
            else:
                entry = self._read(path, name, st.st_size, hit[2] if hit else None)
                self.cache[path] = (st.st_size, st.st_mtime, entry)
            e = dict(entry)
            e["lastAt"] = int(st.st_mtime * 1000)
            pending_ok = e.pop("pending") and e.get("toolAt") and now * 1000 - e["toolAt"] < PENDING_TOOL_SEC * 1000
            e["running"] = not e.pop("ended") and bool(now - st.st_mtime < ACTIVE_SEC or pending_ok)
            e.pop("toolAt", None)
            out.append(e)
        out.sort(key=lambda e: (not e["running"], -(e["lastAt"] or 0)))
        return out[:MAX_LISTED]

    @staticmethod
    def _read(path: str, name: str, size: int, old: dict | None) -> dict:
        agent_id = name[len("agent-"):-len(".jsonl")]
        meta = {}
        try:
            with open(path[:-len(".jsonl")] + ".meta.json", encoding="utf-8") as f:
                meta = json.load(f)
        except (OSError, ValueError):
            pass
        if not isinstance(meta, dict):
            meta = {}
        started = old["startedAt"] if old and old.get("startedAt") else _first_ts(path)
        records = _tail_records(path, size)
        line, tool_at, pending = activity(records)
        return {"ended": ended(records), "id": agent_id, "name": str(meta.get("name") or ""),
                "description": str(meta.get("description") or ""),
                "type": str(meta.get("agentType") or ""), "startedAt": started,
                "activity": line, "pending": pending, "toolAt": tool_at}


def summary_line(agents: list[dict]) -> tuple[int, int]:
    running = sum(1 for a in agents if a["running"])
    return running, len(agents) - running
