"""Read-only adapter for local Codex TUI processes and their open JSONL rollouts.

Discovery deliberately follows open file descriptors, not recent history: an old
saved conversation is not evidence that a terminal is currently running it.
"""
from __future__ import annotations

import glob
import json
import os
from datetime import datetime
from pathlib import Path

from .transcript import Transcript, clip, TOOL_INPUT_MAX, TOOL_RESULT_MAX


def timestamp_ms(value) -> int | None:
    try:
        return int(datetime.fromisoformat(str(value).replace("Z", "+00:00")).timestamp() * 1000)
    except (ValueError, TypeError, OverflowError):
        return None


def metadata(path: str) -> dict | None:
    try:
        with open(path, encoding="utf-8") as f:
            first = json.loads(f.readline())
        m = first.get("payload", {})
        if first.get("type") != "session_meta" or not isinstance(m, dict):
            return None
        # Subagent source is an object. Exec sessions are managed by their caller.
        if m.get("source") not in ("cli", "tui"):
            return None
        sid = m.get("id") or m.get("session_id")
        if not isinstance(sid, str) or not sid:
            return None
        return m
    except (OSError, ValueError, AttributeError):
        return None


def discover(homes: list[str], proc_root: str = "/proc") -> list[dict]:
    roots = [os.path.realpath(os.path.expandvars(os.path.expanduser(h))) for h in homes]
    out = []
    if not roots:
        return out
    for entry in glob.glob(proc_root + "/[0-9]*"):
        pid = int(os.path.basename(entry))
        try:
            exe = os.path.basename(os.readlink(entry + "/exe"))
            tty = os.readlink(entry + "/fd/0")
        except OSError:
            continue
        if exe != "codex" or not tty.startswith("/dev/pts/"):
            continue
        paths, locks = set(), set()
        for fd in glob.glob(entry + "/fd/*"):
            try:
                path = os.readlink(fd)
            except OSError:
                continue
            if path.endswith(".lock") and any(path.startswith(h + "/thread-writer-locks/") for h in roots):
                locks.add(path)
            if path.endswith(".jsonl") and any(path.startswith(h + "/sessions/") for h in roots):
                paths.add(path)
        candidates = [(p, m) for p in paths if (m := metadata(p))]
        if not candidates:
            # Codex allocates a UUID writer lock at an empty prompt, before the
            # first message creates its rollout. A single lock on a TUI with no
            # opened rollout is an unambiguous new root, not a recent history guess.
            try:
                argv = Path(entry + "/cmdline").read_bytes().split(b"\0")
            except OSError:
                argv = []
            headless = any(a in (b"exec", b"e", b"review", b"app-server", b"exec-server") for a in argv[1:])
            if not paths and len(locks) == 1 and not headless:
                lock = next(iter(locks))
                sid = os.path.basename(lock)[:-5]
                try:
                    cwd = os.readlink(entry + "/cwd")
                    started = int(os.stat(lock).st_mtime * 1000)
                except OSError:
                    continue
                home = next(h for h in roots if lock.startswith(h + "/thread-writer-locks/"))
                out.append({"pid": pid, "sid": sid, "cwd": cwd, "path": None, "cfgDir": home,
                            "startedAt": started, "ambiguous": False})
            continue
        # Never guess which terminal tab a shared process currently presents.
        # Keep all roots visible but disable typing if there is more than one.
        for path, m in candidates:
            home = next(h for h in roots if path.startswith(h + "/sessions/"))
            out.append({"pid": pid, "sid": m.get("id") or m["session_id"],
                        "cwd": m.get("cwd") or "", "path": path, "cfgDir": home,
                        "startedAt": timestamp_ms(m.get("timestamp")),
                        "ambiguous": len(candidates) != 1})
    return out


def _text(content) -> str:
    if isinstance(content, str):
        return content
    if not isinstance(content, list):
        return ""
    return "\n".join(str(b.get("text", "")) for b in content if isinstance(b, dict)
                     and b.get("type") in ("input_text", "output_text", "text"))


def parse_record(o: dict) -> list[dict]:
    if not isinstance(o, dict):
        return []
    p = o.get("payload")
    if not isinstance(p, dict):
        return []
    ts, events = o.get("timestamp"), []
    t = p.get("type")
    if o.get("type") == "response_item":
        if t == "message" and p.get("role") in ("user", "assistant"):
            text = _text(p.get("content"))
            if not text and any(isinstance(b, dict) and b.get("type") in ("input_image", "image")
                                for b in (p.get("content") or []) if isinstance(p.get("content"), list)):
                text = "[Image attached]"
            # Runtime instruction/context messages are persisted with role=user too.
            md = p.get("internal_chat_message_metadata_passthrough") or {}
            kinds = md.get("content_item_kinds") or []
            injected = any(k not in ("user.text", "user.image", "unknown") for k in kinds)
            injected |= text.startswith(("# AGENTS.md instructions", "<environment_context>",
                                         "<permissions instructions>", "<INSTRUCTIONS>"))
            if text.strip() and not (p.get("role") == "user" and injected):
                events.append({"k": "prompt" if p["role"] == "user" else "text", "text": text})
        elif t in ("function_call", "custom_tool_call"):
            raw = p.get("arguments") if t == "function_call" else p.get("input")
            raw = raw if isinstance(raw, str) else json.dumps(raw, ensure_ascii=False)
            events.append({"k": "tool", "id": p.get("call_id"), "name": p.get("name"),
                           "summary": clip(raw.replace("\n", " "), 180), "input": clip(raw, TOOL_INPUT_MAX)})
        elif t in ("function_call_output", "custom_tool_call_output"):
            raw = p.get("output", "")
            events.append({"k": "result", "id": p.get("call_id"),
                           "text": clip(raw if isinstance(raw, str) else json.dumps(raw, ensure_ascii=False),
                                        TOOL_RESULT_MAX), "err": False})
    elif o.get("type") == "compacted":
        events.append({"k": "notice", "text": "The conversation was compacted"})
    for e in events:
        e["ts"] = ts
    return events


class CodexTranscript(Transcript):
    def __init__(self, path: str):
        super().__init__(path)
        self.status = "idle"
        self.status_at = None
        self.rate_limits = None
        self.context_pct = None

    def read_new(self) -> list[dict]:
        try:
            with open(self.path, "rb") as f:
                size = os.fstat(f.fileno()).st_size
                if size < self.offset:
                    self.offset, self.buf, self.events = 0, b"", []
                f.seek(self.offset)
                chunk = f.read()
        except OSError:
            return []
        self.offset += len(chunk)
        lines = (self.buf + chunk).split(b"\n")
        self.buf = lines.pop()
        new = []
        for line in lines:
            try:
                o = json.loads(line)
            except ValueError:
                continue
            if not isinstance(o, dict):
                continue
            p = o.get("payload") or {}
            if o.get("type") == "event_msg" and isinstance(p, dict):
                if p.get("type") in ("task_started", "task_complete", "turn_aborted"):
                    self.status = "busy" if p["type"] == "task_started" else "idle"
                    self.status_at = timestamp_ms(o.get("timestamp"))
                elif p.get("type") == "token_count":
                    self.rate_limits = p.get("rate_limits")
                    info = p.get("info") or {}
                    window = info.get("model_context_window")
                    total = info.get("last_token_usage") or {}
                    used = total.get("total_tokens")
                    if isinstance(window, (int, float)) and window > 0 and isinstance(used, (int, float)):
                        self.context_pct = min(100, used * 100 / window)
            for e in parse_record(o):
                e["seq"] = len(self.events)
                self.events.append(e)
                new.append(e)
        return new

    def usage(self) -> dict | None:
        limits = []
        rl = self.rate_limits or {}
        if isinstance(rl, dict):
            import time
            for name in ("primary", "secondary"):
                row = rl.get(name)
                if not isinstance(row, dict) or not isinstance(row.get("used_percent"), (int, float)):
                    continue
                mins = row.get("window_minutes")
                label = f"{mins // 60}h" if isinstance(mins, int) and mins % 60 == 0 else str(name)
                reset = row.get("resets_at")
                limits.append({"label": label, "pct": row["used_percent"],
                               "left": max(0, int(reset - time.time())) if isinstance(reset, (int, float)) else None})
        return {"limits": limits, "ctx": self.context_pct} if limits or self.context_pct is not None else None


class CodexSubagents:
    """Incremental child transcript readers scoped to a live parent's open files."""
    def __init__(self):
        self.cache = {}

    def scan(self, pid: int, parent: str) -> list[dict]:
        out = []
        for fd in glob.glob(f"/proc/{pid}/fd/*"):
            try:
                path = os.readlink(fd)
                if not path.endswith(".jsonl"):
                    continue
                with open(path, encoding="utf-8") as f:
                    record = json.loads(f.readline())
                m = record.get("payload", {})
                source = m.get("source")
                if record.get("type") != "session_meta" or not isinstance(source, dict):
                    continue
                child = (source.get("subagent") or {}).get("thread_spawn") or {}
                if child.get("parent_thread_id") != parent:
                    continue
                tr = self.cache.setdefault(path, CodexTranscript(path))
                tr.read_new()
                activity = next((e.get("summary") or e.get("text", "") for e in reversed(tr.events)
                                 if e["k"] in ("text", "tool")), "")
                out.append({"id": m.get("id") or m.get("session_id"),
                            "name": child.get("agent_path") or child.get("agent_nickname") or "",
                            "description": tr.last_prompt() or "", "type": "Codex",
                            "startedAt": timestamp_ms(m.get("timestamp")),
                            "lastAt": int(os.stat(path).st_mtime * 1000),
                            "running": tr.status == "busy", "activity": activity[:200]})
            except (OSError, ValueError, TypeError, AttributeError):
                continue
        return sorted(out, key=lambda a: (not a["running"], -a["lastAt"]))[:30]
