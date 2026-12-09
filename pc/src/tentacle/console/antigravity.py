"""Antigravity CLI (`agy`) support for the console agent: live session discovery,
read-only SQLite metadata and sub-agents, incremental transcript parsing, and
model quota-group / context-window helpers.

Antigravity stores state under its app data directory (e.g. `~/.gemini/antigravity-cli`):
  - `presence/<conversation_id>.lock`   held open by the live `agy` process
  - `conversation_summaries.db`         SQLite metadata & parent/child sub-agent links
  - `brain/<conversation_id>/.system_generated/logs/transcript.jsonl`
"""
from __future__ import annotations

import json
import os
import re
import sqlite3
import time
from collections import deque
from datetime import datetime, timezone
from urllib.parse import quote, unquote, urlsplit

from . import procs
from .transcript import PASTE_TAG_RE, TOOL_INPUT_MAX, TOOL_RESULT_MAX, clip, is_turn_start, lite

SAFE_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,100}$")
THIRD_PARTY_MODEL_RE = re.compile(
    r"(?:claude|opus|sonnet|haiku|gpt|chatgpt|\bo[134](?:[-_\s.]|$)|\b3p\b)",
    re.IGNORECASE,
)
USER_REQ_RE = re.compile(r"<USER_REQUEST>\s*([\s\S]*?)\s*</USER_REQUEST>")
USER_META_RE = re.compile(
    r"<(?:ADDITIONAL_METADATA|USER_SETTINGS_CHANGE)>[\s\S]*?</(?:ADDITIONAL_METADATA|USER_SETTINGS_CHANGE)>"
)
FRAC_RE = re.compile(r"(\.\d{6})\d+")
EXIT_CODE_RE = re.compile(r"\bCommand exited with code (\d+)\b")
TASK_ID_RE = re.compile(r'Task id "([^"]+)" finished with result:')
MSG_SENDER_RE = re.compile(r"\bsender=([^\s]+)")
MSG_CONTENT_RE = re.compile(r"\bcontent=([\s\S]+)$")

TAIL_BYTES = (128 * 1024, 2 * 1024 * 1024)
MAX_SUBAGENTS = 30
_AG_TOOL_SUMMARY_KEYS = (
    "toolSummary", "CommandLine", "Path", "Prompt", "query", "Role", "Action",
    "Description", "description", "command", "file_path", "pattern", "url",
    "prompt", "skill", "to", "action",
)


def _is_num(val) -> bool:
    return isinstance(val, (int, float)) and not isinstance(val, bool)


def model_quota_group(model: str | None) -> str:
    """Map an Antigravity model id or display name to its quota group ('gemini' or '3p')."""
    if isinstance(model, str) and model.strip() and THIRD_PARTY_MODEL_RE.search(model):
        return "3p"
    return "gemini"


def default_context_window(model: str | None) -> int:
    """Fallback context window size (tokens) when a status-line snapshot is unavailable."""
    m = (model or "").lower().strip()
    if not m:
        return 0
    if any(k in m for k in ("gemini-4", "gemini 4", "gemini-3", "gemini 3", "gemini-2.5", "gemini 2.5", "orchestrator")):
        return 1_048_576
    if "claude" in m or "opus" in m or "sonnet" in m:
        if any(v in m for v in ("5.5", "5-5", "5 ", "5/", "4.8", "4-8", "4.7", "4-7", "4.6", "4-6")):
            return 1_000_000
        return 200_000
    if "gpt-5.4" in m or "gpt-5.5" in m or "gpt-5.6" in m:
        return 1_050_000
    if "gpt-5" in m:
        return 400_000
    return 0


def parse_ts_ms(raw) -> int | None:
    """Parse an ISO-8601 or SQLite datetime string (including nanoseconds) to epoch ms."""
    if not isinstance(raw, str) or not raw.strip():
        return None
    s = FRAC_RE.sub(r"\1", raw.strip()).replace("Z", "+00:00")
    try:
        dt = datetime.fromisoformat(s)
    except ValueError:
        return None
    if dt.year < 2000:
        return None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return int(dt.timestamp() * 1000)


def parse_workspace_cwd(workspace_uris) -> str | None:
    """Extract the first local filesystem path from Antigravity's JSON workspace_uris column."""
    items = workspace_uris
    if isinstance(items, str):
        try:
            items = json.loads(items)
        except ValueError:
            return None
    if not isinstance(items, list):
        return None
    for uri in items:
        if not isinstance(uri, str) or not uri.strip():
            continue
        u = urlsplit(uri.strip())
        if u.scheme == "file" and u.path:
            return unquote(u.path)
        if not u.scheme and os.path.isabs(uri.strip()):
            return uri.strip()
    return None


def _is_agy_process(pid: int, proc_root: str) -> bool:
    try:
        with open(f"{proc_root}/{pid}/comm", encoding="utf-8", errors="replace") as f:
            if f.read().strip() == "agy":
                return True
    except OSError:
        pass
    try:
        with open(f"{proc_root}/{pid}/cmdline", "rb") as f:
            raw = f.read()
        argv0 = raw.split(b"\0", 1)[0].decode(errors="replace")
        if argv0 and os.path.basename(argv0) == "agy":
            return True
    except OSError:
        pass
    return False


def discover_processes(ag_dirs: list[str], proc_root: str = "/proc") -> list[dict]:
    """Find live `agy` processes holding a presence lock under any configured `ag_dirs`."""
    if not ag_dirs:
        return []
    presence_to_dir: dict[str, str] = {}
    for d in ag_dirs:
        real_d = os.path.realpath(d)
        presence_to_dir[os.path.realpath(os.path.join(real_d, "presence"))] = d
        presence_to_dir[os.path.join(real_d, "presence")] = d
    try:
        names = os.listdir(proc_root)
    except OSError:
        return []
    found: list[dict] = []
    for name in names:
        if not name.isdigit():
            continue
        pid = int(name)
        if not _is_agy_process(pid, proc_root):
            continue
        fd_dir = f"{proc_root}/{pid}/fd"
        try:
            fd_names = os.listdir(fd_dir)
        except OSError:
            continue
        matches: list[tuple[float, str, str]] = []
        for fd_name in fd_names:
            try:
                target = os.readlink(f"{fd_dir}/{fd_name}")
            except OSError:
                continue
            if not target.endswith(".lock"):
                continue
            parent = os.path.dirname(target)
            ag_dir = presence_to_dir.get(parent) or presence_to_dir.get(os.path.realpath(parent))
            if not ag_dir:
                continue
            sid = os.path.basename(target)[:-5]
            if not SAFE_ID_RE.match(sid):
                continue
            try:
                mtime = os.stat(target).st_mtime
            except OSError:
                mtime = 0.0
            matches.append((mtime, sid, ag_dir))
        if not matches:
            continue
        start = procs.proc_start(pid, proc_root=proc_root)
        if not start:
            continue
        matches.sort(key=lambda x: x[0], reverse=True)
        _, sid, ag_dir = matches[0]
        found.append({
            "pid": pid,
            "procStart": start,
            "sid": sid,
            "agDir": ag_dir,
            "cwdFallback": procs.proc_cwd(pid, proc_root=proc_root),
        })
    return found


def _open_db_ro(ag_dir: str) -> sqlite3.Connection | None:
    db_path = os.path.join(ag_dir, "conversation_summaries.db")
    if not os.path.isfile(db_path):
        return None
    uri = "file:" + quote(os.path.realpath(db_path), safe="/") + "?mode=ro"
    try:
        return sqlite3.connect(uri, uri=True, timeout=0.5)
    except sqlite3.Error:
        return None


def _row_status(status: str | None, not_fully_idle) -> str:
    if status == "CASCADE_RUN_STATUS_RUNNING" or bool(not_fully_idle):
        return "busy"
    return "idle"


def read_summaries(ag_dir: str, sids: list[str]) -> dict[str, dict]:
    """Read conversation_summaries metadata for `sids` in read-only mode."""
    clean = [s for s in sids if isinstance(s, str) and SAFE_ID_RE.match(s)]
    if not clean:
        return {}
    conn = _open_db_ro(ag_dir)
    if conn is None:
        return {}
    out: dict[str, dict] = {}
    try:
        placeholders = ",".join("?" for _ in clean)
        sql = (
            "SELECT conversation_id, title, status, not_fully_idle, workspace_uris, "
            "last_modified_time, last_user_input_time, preview "
            f"FROM conversation_summaries WHERE conversation_id IN ({placeholders})"
        )
        for row in conn.execute(sql, clean):
            cid, title, status, nfi, ws_uris, mod_ts, user_ts, preview = row
            out[cid] = {
                "title": (title or "").strip() or None,
                "status": _row_status(status, nfi),
                "statusAt": parse_ts_ms(mod_ts),
                "lastUserAt": parse_ts_ms(user_ts),
                "cwd": parse_workspace_cwd(ws_uris),
                "preview": (preview or "").strip() or None,
            }
    except sqlite3.Error:
        return {}
    finally:
        conn.close()
    return out


def recent_workspaces(ag_dir: str, limit: int = 20) -> list[str]:
    """Recent workspace paths from Antigravity's conversation_summaries.db."""
    conn = _open_db_ro(ag_dir)
    if conn is None:
        return []
    out: list[str] = []
    try:
        rows = conn.execute(
            "SELECT workspace_uris FROM conversation_summaries "
            "WHERE parent_conversation_id = '' ORDER BY last_modified_time DESC LIMIT ?",
            (limit,),
        )
        for (ws_uris,) in rows:
            p = parse_workspace_cwd(ws_uris)
            if p and p not in out:
                out.append(p)
    except sqlite3.Error:
        return []
    finally:
        conn.close()
    return out


def transcript_path_for(ag_dir: str, sid: str | None) -> str | None:
    if not sid or not SAFE_ID_RE.match(str(sid)):
        return None
    p = os.path.join(ag_dir, "brain", str(sid), ".system_generated", "logs", "transcript.jsonl")
    return os.path.realpath(p) if os.path.exists(p) else os.path.join(
        os.path.realpath(ag_dir), "brain", str(sid), ".system_generated", "logs", "transcript.jsonl"
    )


def _ag_tool_summary(args) -> str:
    if not isinstance(args, dict):
        return ""
    for key in _AG_TOOL_SUMMARY_KEYS:
        v = args.get(key)
        if isinstance(v, str) and v.strip():
            return v.strip().splitlines()[0][:160]
    return ""


def _clean_user_input(content: str) -> str:
    reqs = [m.strip() for m in USER_REQ_RE.findall(content) if m.strip()]
    if reqs:
        text = "\n\n".join(reqs)
    else:
        text = USER_META_RE.sub("", content).strip()
    return PASTE_TAG_RE.sub("", text).strip("\n")


def _clean_generic_result(content: str) -> tuple[str, bool]:
    """Strip Antigravity's `Created At:` / `Completed At:` header lines and detect errors."""
    lines = content.splitlines()
    i = 0
    while i < len(lines) and (lines[i].startswith("Created At:") or lines[i].startswith("Completed At:")):
        i += 1
    body = "\n".join(lines[i:]).lstrip("\n")
    err = False
    m = EXIT_CODE_RE.search(body[:300])
    if m and int(m.group(1)) != 0:
        err = True
    return body, err


def _system_message_event(content: str, ts) -> dict | None:
    if not content:
        return None
    tm = TASK_ID_RE.search(content)
    if tm:
        first = tm.group(0)
        exit_m = EXIT_CODE_RE.search(content)
        suffix = f" (exit {exit_m.group(1)})" if exit_m else ""
        return {"k": "task", "text": clip(f"{first}{suffix}", 300), "ts": ts}
    if "[Message]" in content:
        sm = MSG_SENDER_RE.search(content)
        cm = MSG_CONTENT_RE.search(content)
        body = cm.group(1).strip().splitlines()[0] if cm and cm.group(1).strip() else ""
        sender = sm.group(1)[:16] if sm else "subagent"
        label = f"Message from {sender}: {body}" if body else f"Message from {sender}"
        return {"k": "task", "text": clip(label, 300), "ts": ts}
    return None


class AgTranscript:
    """Incremental parser for an Antigravity `transcript.jsonl` file.

    Exposes the same interface as `transcript.Transcript` (`read_new`, `page`,
    `detail`, `last_prompt`, `events`, `title`, `enqueued`) plus `latest_model`
    and `latest_context_tokens` for context-window fallback calculation.
    """

    def __init__(self, path: str):
        self.path = path
        self.offset = 0
        self.buf = b""
        self.events: list[dict] = []
        self.title: str | None = None
        self.enqueued: list[str] = []
        self.latest_model: str | None = None
        self.latest_context_tokens: int | None = None
        self._pending_tool_ids: deque[str] = deque()

    def _parse_record(self, o: dict) -> list[dict]:
        if not isinstance(o, dict):
            return []
        t = o.get("type")
        ts = o.get("created_at")
        step = o.get("step_index")
        ev: list[dict] = []
        if t == "USER_INPUT":
            raw = o.get("content")
            if isinstance(raw, str) and raw.strip():
                text = _clean_user_input(raw)
                if text:
                    ev.append({"k": "prompt", "text": text})
        elif t == "PLANNER_RESPONSE":
            model = o.get("model")
            if isinstance(model, str) and model.strip():
                self.latest_model = model.strip()
            inp = o.get("input_tokens")
            cache = o.get("cache_read_tokens")
            if _is_num(inp) or _is_num(cache):
                total = (int(inp) if _is_num(inp) else 0) + (int(cache) if _is_num(cache) else 0)
                if total > 0:
                    self.latest_context_tokens = total
            content = o.get("content")
            if isinstance(content, str) and content.strip():
                ev.append({"k": "text", "text": content})
            tcs = o.get("tool_calls")
            if isinstance(tcs, list):
                for idx, tc in enumerate(tcs):
                    if not isinstance(tc, dict):
                        continue
                    tc_id = str(tc.get("id") or f"ag-{step}-{idx}")
                    name = str(tc.get("name") or "tool")
                    args = tc.get("args")
                    self._pending_tool_ids.append(tc_id)
                    ev.append({
                        "k": "tool",
                        "id": tc_id,
                        "name": name,
                        "summary": _ag_tool_summary(args),
                        "input": clip(json.dumps(args, ensure_ascii=False, indent=1), TOOL_INPUT_MAX),
                    })
        elif t == "GENERIC":
            raw = o.get("content")
            text, err = _clean_generic_result(raw if isinstance(raw, str) else "")
            status = str(o.get("status") or "").upper()
            if status in ("ERROR", "FAILED", "CANCELED") or o.get("error"):
                err = True
            tc_id = self._pending_tool_ids.popleft() if self._pending_tool_ids else f"ag-res-{step}"
            ev.append({
                "k": "result",
                "id": tc_id,
                "text": clip(text, TOOL_RESULT_MAX),
                "err": err,
            })
        elif t == "ERROR_MESSAGE":
            msg = o.get("error") or o.get("content")
            if isinstance(msg, str) and msg.strip():
                ev.append({"k": "notice", "text": clip(f"Error: {msg.strip()}", 600)})
        elif t == "SYSTEM_MESSAGE":
            raw = o.get("content")
            if isinstance(raw, str):
                item = _system_message_event(raw, ts)
                if item:
                    ev.append(item)
        for e in ev:
            e["ts"] = ts
        return ev

    def read_new(self) -> list[dict]:
        """Read appended lines; return new events. Truncated files restart from zero."""
        try:
            with open(self.path, "rb") as f:
                f.seek(0, 2)
                size = f.tell()
                if size < self.offset:
                    self.offset, self.buf, self.events = 0, b"", []
                    self._pending_tool_ids.clear()
                f.seek(self.offset)
                chunk = f.read()
        except (FileNotFoundError, NotADirectoryError, OSError):
            return []
        self.offset += len(chunk)
        lines = (self.buf + chunk).split(b"\n")
        self.buf = lines.pop()
        new: list[dict] = []
        for line in lines:
            if not line.strip():
                continue
            try:
                o = json.loads(line)
            except ValueError:
                continue
            for e in self._parse_record(o):
                e["seq"] = len(self.events)
                self.events.append(e)
                new.append(e)
        return new

    def page(self, before=None, turns: int = 20) -> tuple[list[dict], bool]:
        end = len(self.events) if before is None else max(0, min(int(before), len(self.events)))
        start, n = end, 0
        while start > 0:
            start -= 1
            if is_turn_start(self.events[start]):
                n += 1
                if n >= turns:
                    break
        return [lite(e) for e in self.events[start:end]], start > 0

    def detail(self, seqs) -> list[dict]:
        return [self.events[q] for q in seqs if isinstance(q, int) and 0 <= q < len(self.events)]

    def last_prompt(self) -> str | None:
        for e in reversed(self.events):
            if e["k"] == "prompt":
                return e["text"][:120]
        return None


def _ag_first_ts(path: str) -> int | None:
    try:
        with open(path, "rb") as f:
            for _ in range(10):
                line = f.readline(4 * 1024 * 1024)
                if not line:
                    break
                try:
                    o = json.loads(line)
                except ValueError:
                    continue
                if isinstance(o, dict):
                    t = parse_ts_ms(o.get("created_at"))
                    if t:
                        return t
    except OSError:
        pass
    return None


def _ag_tail_activity(path: str, size: int) -> str:
    for n in TAIL_BYTES:
        try:
            with open(path, "rb") as f:
                f.seek(max(0, size - n))
                data = f.read(n)
        except OSError:
            return ""
        lines = data.split(b"\n")
        if size > n:
            lines = lines[1:]
        for line in reversed(lines):
            if not line.strip():
                continue
            try:
                o = json.loads(line)
            except ValueError:
                continue
            if not isinstance(o, dict) or o.get("type") != "PLANNER_RESPONSE":
                continue
            tcs = o.get("tool_calls")
            if isinstance(tcs, list) and tcs:
                tc = tcs[-1]
                if isinstance(tc, dict):
                    name = str(tc.get("name") or "tool")
                    summary = _ag_tool_summary(tc.get("args"))
                    return (f"{name}: {summary}" if summary else name)[:200]
            text = o.get("content")
            if isinstance(text, str) and text.strip():
                return text.strip().splitlines()[0][:200]
        if size <= n:
            return ""
    return ""


class AgSubagentScanner:
    """Sub-agents of an Antigravity conversation, queried from conversation_summaries.db
    with cached tail reads of each child's transcript for live activity."""

    def __init__(self, clock=time.time):
        self.clock = clock
        self.cache: dict[str, tuple[int, float, int | None, str]] = {}  # path -> (size, mtime, startedAt, activity)

    def _transcript_info(self, ag_dir: str, cid: str) -> tuple[int | None, str, int | None]:
        p = transcript_path_for(ag_dir, cid)
        if not p:
            return None, "", None
        try:
            st = os.stat(p)
        except OSError:
            return None, "", None
        hit = self.cache.get(p)
        if hit and hit[0] == st.st_size and hit[1] == st.st_mtime:
            return hit[2], hit[3], int(st.st_mtime * 1000)
        started = hit[2] if hit and hit[2] else _ag_first_ts(p)
        act = _ag_tail_activity(p, st.st_size)
        self.cache[p] = (st.st_size, st.st_mtime, started, act)
        return started, act, int(st.st_mtime * 1000)

    def scan(self, ag_dir: str, parent_sid: str | None) -> list[dict]:
        if not parent_sid or not SAFE_ID_RE.match(str(parent_sid)):
            return []
        conn = _open_db_ro(ag_dir)
        if conn is None:
            return []
        out: list[dict] = []
        try:
            rows = conn.execute(
                "SELECT conversation_id, title, preview, agent_name, status, not_fully_idle, "
                "killed, last_modified_time, last_user_input_time "
                "FROM conversation_summaries WHERE parent_conversation_id = ? "
                "ORDER BY last_modified_time DESC LIMIT ?",
                (parent_sid, MAX_SUBAGENTS),
            ).fetchall()
        except sqlite3.Error:
            return []
        finally:
            conn.close()
        for cid, title, preview, agent_name, status, nfi, killed, mod_ts, user_ts in rows:
            running = _row_status(status, nfi) == "busy" and not bool(killed)
            tr_start, tr_act, tr_mtime = self._transcript_info(ag_dir, cid)
            last_at = max(filter(None, (parse_ts_ms(mod_ts), tr_mtime)), default=None)
            started_at = tr_start or parse_ts_ms(user_ts) or last_at
            act = tr_act or ((preview or "").strip().splitlines()[0][:200] if preview else "")
            out.append({
                "id": cid,
                "name": str(agent_name or ""),
                "description": str(title or "").strip(),
                "type": str(agent_name or "subagent"),
                "startedAt": started_at,
                "lastAt": last_at,
                "activity": act,
                "running": running,
            })
        out.sort(key=lambda e: (not e["running"], -(e["lastAt"] or 0)))
        return out[:MAX_SUBAGENTS]
