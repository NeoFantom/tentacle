"""Turn a Claude Code transcript (<sessionId>.jsonl) into the compact event
stream the web console shows.

Each event is a dict {seq, ts, k, ...}. Kinds:
  prompt  the user's input (including input absorbed while queued)   text
  peer    a cross-session message from another session               text, frm
  text    Claude's reply (Markdown)                                  text
  tool    a tool call                                                id, name, summary, input
  result  a tool result (clipped)                                    id, text, err
  task    a background-task notification                             text
  notice  compaction boundary, slash-command output, ...             text
`seq` is the event index in the file; the file is append-only, so seq is
stable and used for paging. Thinking blocks and sub-agent internals are skipped.
"""
from __future__ import annotations

import json
import re

TOOL_RESULT_MAX = 1500
TOOL_INPUT_MAX = 3000
PEER_RE = re.compile(r"<cross-session-message\b([^>]*)>\n?([\s\S]*?)\n?</cross-session-message>")
ATTR_RE = re.compile(r'\b([a-z_-]+)="([^"]*)"')
CMD_RE = re.compile(r"<command-name>([^<]*)</command-name>")
ARGS_RE = re.compile(r"<command-args>([\s\S]*?)</command-args>")
STDOUT_RE = re.compile(r"<local-command-stdout>([\s\S]*?)</local-command-stdout>")
SUMMARY_RE = re.compile(r"<summary>([\s\S]*?)</summary>")
TEAMMATE_RE = re.compile(r"<teammate-message\b([^>]*)>\n?([\s\S]*?)\n?</teammate-message>")
PASTE_TAG_RE = re.compile(r"</?pasted_content\b[^>]*>")


def clip(s, n: int) -> str:
    if s is None:
        return ""
    s = str(s)
    return s if len(s) <= n else s[:n] + f"\n… ({len(s)} characters, clipped)"


def _blocks_text(content) -> str:
    """User content is a string or a list of blocks; keep text, mark images."""
    if isinstance(content, str):
        return content
    out = []
    for b in content or []:
        if not isinstance(b, dict):
            continue
        t = b.get("type")
        if t == "text":
            out.append(b.get("text", ""))
        elif t == "image":
            out.append("[image]")
    return "\n".join(out)


def _tool_summary(inp) -> str:
    if not isinstance(inp, dict):
        return ""
    for key in ("description", "command", "file_path", "pattern", "url", "query", "prompt", "skill", "to", "action"):
        v = inp.get(key)
        if isinstance(v, str) and v.strip():
            return v.strip().splitlines()[0][:160]
    return ""


def _peer_event(text: str, origin) -> dict:
    m = PEER_RE.search(text)
    if origin and origin.get("body") is not None:
        body = origin.get("body")
    elif m:
        body = m.group(2)
    else:
        body = text
    frm = (origin or {}).get("name") or ""
    if not frm and m:
        attrs = dict(ATTR_RE.findall(m.group(1)))
        frm = attrs.get("from-name") or attrs.get("from", "")
    tm = TEAMMATE_RE.search(body or "")
    if tm:
        attrs = dict(ATTR_RE.findall(tm.group(1)))
        frm = attrs.get("teammate_id") or frm
        inner = tm.group(2)
        if '"idle_notification"' in inner:
            return {"k": "notice", "text": f"{frm} is idle"}
        body = inner
    return {"k": "peer", "frm": frm or "another session", "text": body}


def _user_text_events(text: str, origin, is_meta) -> list[dict]:
    kind = (origin or {}).get("kind")
    if kind == "peer" or text.startswith("Another Claude session sent a message"):
        return [_peer_event(text, origin)]
    if kind == "task-notification" or text.startswith("<task-notification>"):
        m = SUMMARY_RE.search(text)
        return [{"k": "task", "text": (m.group(1).strip() if m else "A background task has a new result")[:300]}]
    if text.startswith("This session is being continued from a previous conversation"):
        return [{"k": "notice", "text": "The conversation was compacted (earlier context summarized)",
                 "detail": clip(text, 20000)}]
    m = CMD_RE.search(text)
    if m:
        a = ARGS_RE.search(text)
        args = a.group(1).strip() if a else ""
        return [{"k": "prompt", "text": (m.group(1) + (" " + args if args else "")).strip()}]
    m = STDOUT_RE.search(text)
    if m:
        out = m.group(1).strip()
        return [{"k": "notice", "text": clip(out, 600)}] if out else []
    if is_meta and kind != "human":
        return []
    if kind in (None, "human"):
        # Long pastes (including multi-line console messages typed in through tmux)
        # are wrapped in <pasted_content id=…>; drop the tags for display.
        return [{"k": "prompt", "text": PASTE_TAG_RE.sub("", text).strip("\n")}]
    return []


def parse_record(o: dict) -> list[dict]:
    """One jsonl record → 0..n events (without seq)."""
    if not isinstance(o, dict) or o.get("isSidechain"):
        return []
    t = o.get("type")
    ts = o.get("timestamp")
    ev: list[dict] = []
    if t == "user":
        msg = o.get("message") or {}
        content = msg.get("content")
        origin = o.get("origin") if isinstance(o.get("origin"), dict) else None
        if isinstance(content, list) and any(isinstance(b, dict) and b.get("type") == "tool_result" for b in content):
            for b in content:
                if not isinstance(b, dict) or b.get("type") != "tool_result":
                    continue
                ev.append({"k": "result", "id": b.get("tool_use_id"),
                           "text": clip(_blocks_text(b.get("content")), TOOL_RESULT_MAX),
                           "err": bool(b.get("is_error"))})
        else:
            text = _blocks_text(content)
            if text.strip():
                ev.extend(_user_text_events(text, origin, o.get("isMeta")))
    elif t == "assistant":
        for b in (o.get("message") or {}).get("content") or []:
            if not isinstance(b, dict):
                continue
            bt = b.get("type")
            if bt == "text" and str(b.get("text", "")).strip():
                ev.append({"k": "text", "text": b["text"]})
            elif bt == "tool_use":
                inp = b.get("input")
                ev.append({"k": "tool", "id": b.get("id"), "name": b.get("name"),
                           "summary": _tool_summary(inp),
                           "input": clip(json.dumps(inp, ensure_ascii=False, indent=1), TOOL_INPUT_MAX)})
    elif t == "attachment":
        a = o.get("attachment") or {}
        if a.get("type") == "queued_command" and isinstance(a.get("prompt"), str):
            ev.extend(_user_text_events(a["prompt"], a.get("origin") if isinstance(a.get("origin"), dict) else None, False))
            ts = a.get("timestamp") or ts
    elif t == "system" and o.get("subtype") == "compact_boundary":
        ev.append({"k": "notice", "text": "— compaction boundary —"})
    for e in ev:
        e["ts"] = ts
    return ev


def lite(e: dict) -> dict:
    """The light version sent with history: tool inputs and results are fetched on demand (op detail)."""
    if e["k"] == "tool" and "input" in e:
        return {k: v for k, v in e.items() if k != "input"}
    if e["k"] == "result" and "text" in e:
        return {k: v for k, v in e.items() if k != "text"}
    return e


def is_turn_start(e: dict) -> bool:
    return e["k"] in ("prompt", "peer")


class Transcript:
    """Incremental parser for one jsonl file: remembers the byte offset and parses only new lines."""

    def __init__(self, path: str):
        self.path = path
        self.offset = 0
        self.buf = b""
        self.events: list[dict] = []
        self.title: str | None = None
        self.enqueued: list[str] = []   # inputs that entered Claude Code's pending queue (taken by the agent)

    def read_new(self) -> list[dict]:
        """Read what was appended; return the new events. A truncated file restarts from zero."""
        try:
            with open(self.path, "rb") as f:
                f.seek(0, 2)
                size = f.tell()
                if size < self.offset:
                    self.offset, self.buf, self.events = 0, b"", []
                f.seek(self.offset)
                chunk = f.read()
        except (FileNotFoundError, NotADirectoryError):
            return []
        self.offset += len(chunk)
        lines = (self.buf + chunk).split(b"\n")
        self.buf = lines.pop()
        new = []
        for line in lines:
            if not line.strip():
                continue
            try:
                o = json.loads(line)
            except ValueError:
                continue
            if not isinstance(o, dict):
                continue
            if o.get("type") == "ai-title" and o.get("aiTitle"):
                self.title = o["aiTitle"]
            elif (o.get("type") == "queue-operation" and o.get("operation") == "enqueue"
                    and isinstance(o.get("content"), str)):
                m = PEER_RE.search(o["content"])
                self.enqueued.append(m.group(2) if m else o["content"])
            for e in parse_record(o):
                e["seq"] = len(self.events)
                self.events.append(e)
                new.append(e)
        return new

    def page(self, before=None, turns: int = 20) -> tuple[list[dict], bool]:
        """The last `turns` turns before seq `before` (cut at a turn start) and whether more exist."""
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
