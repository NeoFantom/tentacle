"""Session labels: verified terminal names first, short content titles second.

Adapters are explicit argv arrays, run off the event loop, and never receive a
shell-interpolated prompt. No model credentials or desktop transport live here.
"""
from __future__ import annotations

import json
import os
import re
import subprocess
from pathlib import Path


def compact(text: str) -> str:
    return re.sub(r"[\s*`#]+", "", text).casefold()


def short_title(value) -> str | None:
    if not isinstance(value, str):
        return None
    value = value.strip().strip('"\'“”`').strip()
    if not value or any(ord(c) < 32 for c in value) or len(value) > 80:
        return None
    if re.search(r"[\u3400-\u9fff]", value):
        return value if len(re.sub(r"\s", "", value)) <= 6 else None
    words = value.split()
    return value if len(words) <= 3 and all(len(w) <= 30 for w in words) else None


def manual_title(tab: dict) -> str | None:
    title = tab.get("title")
    if not isinstance(title, str) or not title.strip():
        return None
    title = title.strip()
    if re.fullmatch(r"(?:Ubuntu(?:[- ]?\d+(?:\.\d+)*)?|Windows PowerShell|PowerShell|Command Prompt|Terminal)", title, re.I):
        return None
    if re.search(r"^[✳✶✻✽·✢⠐-⣿]|^\S+@\S+[: ]|^[~/]|^[A-Za-z]:\\|^codex(?:\s|$)|^Claude Code(?:\s|$)", title, re.I):
        return None
    # A tab adapter may know explicitly whether the title was set by the owner.
    if tab.get("manual") is False:
        return None
    return title if not any(ord(c) < 32 for c in title) else None


def command_json(argv: list[str], payload: dict, timeout: int = 45):
    r = subprocess.run(argv, input=json.dumps(payload, ensure_ascii=False), stdout=subprocess.PIPE,
                       stderr=subprocess.DEVNULL, text=True, encoding="utf-8", timeout=timeout, check=True)
    return json.loads(r.stdout.lstrip("\ufeff"))


def fingerprints(events: list[dict]) -> set[str]:
    """Long literal text anchors; never bind by tab position or topic similarity."""
    anchors = set()
    terminal = next((e.get("text", "") for e in reversed(events) if e.get("k") == "terminal"), "")
    if terminal:
        lines = [line for line in terminal.splitlines() if line.strip()]
        text = compact("".join(lines[-6:]))
        return {text} if len(text) >= 30 else set()
    for e in [e for e in events if e.get("k") in ("prompt", "text")][-12:]:
        for line in str(e.get("text") or "").splitlines():
            text = compact(line)
            if len(text) >= (24 if re.search(r"[\u3400-\u9fff]", text) else 40):
                anchors.add(text[:80])
                if len(text) > 100:
                    anchors.add(text[-80:])
    return anchors


class Titles:
    def __init__(self, path: str):
        self.path = Path(path)
        try:
            data = json.loads(self.path.read_text())
        except (OSError, ValueError):
            data = {}
        self.summaries = data.get("summaries", {})
        self.bindings = data.get("bindings", {})
        self.tabs: list[dict] = data.get("tabs", [])
        self.retry_at: dict[str, float] = {}

    @staticmethod
    def identity(meta: dict) -> str:
        return str(meta.get("cfgDir", "")) + ":" + str(meta.get("sid") or meta["key"])

    @staticmethod
    def process(meta: dict) -> str:
        return f"{meta['pid']}:{meta.get('procStart', '')}"

    def read_tabs(self, argv: list[str], sessions=None) -> None:
        if not argv:
            return
        refresh = []
        if sessions is not None:
            live = {self.identity(m): self.process(m) for m, _ in sessions}
            refresh = [k for k, v in self.bindings.items() if live.get(v.get("sid")) != v.get("process")]
            self.bindings = {k: v for k, v in self.bindings.items() if k not in refresh}
        processes = sorted(self.process(m) for m, _ in sessions) if sessions is not None else []
        value = command_json(argv, {"known_tabs": list(self.bindings), "refresh_tabs": refresh,
                                    "processes": processes}, timeout=45)
        if isinstance(value, dict):
            value = value.get("tabs")
        if isinstance(value, list):
            self.tabs = [x for x in value if isinstance(x, dict) and isinstance(x.get("id"), str)]

    def bind(self, sessions: list[tuple[dict, list[dict]]]) -> None:
        live = {self.identity(m): self.process(m) for m, _ in sessions}
        tab_ids = {t["id"] for t in self.tabs}
        self.bindings = {k: v for k, v in self.bindings.items()
                         if k in tab_ids and isinstance(v, dict) and live.get(v.get("sid")) == v.get("process")}
        anchors = {self.identity(m): fingerprints(events) for m, events in sessions}
        for tab in self.tabs:
            if tab["id"] in self.bindings:
                continue
            text = compact(str(tab.get("text") or ""))
            hits = [sid for sid, pieces in anchors.items() if any(p in text for p in pieces)]
            # If two sessions contain the same quoted text, the match is ambiguous.
            if len(hits) == 1:
                sid = hits[0]
                self.bindings[tab["id"]] = {"sid": sid, "process": live[sid]}

    def terminal_title(self, meta: dict) -> str | None:
        sid = self.identity(meta)
        names = {name for tab in self.tabs
                 if self.bindings.get(tab["id"], {}).get("sid") == sid
                 and self.bindings[tab["id"]].get("process") == self.process(meta)
                 and (name := manual_title(tab))
                 and (tab.get("manual") is True or compact(name) != compact(str(meta.get("title") or "")))}
        return next(iter(names)) if len(names) == 1 else None

    def display(self, meta: dict, original: str | None) -> tuple[str, str]:
        if name := self.terminal_title(meta):
            return name, "terminal"
        name = short_title(self.summaries.get(self.identity(meta))) or short_title(original)
        return (name, "summary") if name else ("", "pending")

    def generate(self, argv: list[str], meta: dict, events: list[dict], original: str | None) -> None:
        sid = self.identity(meta)
        if not argv or short_title(self.summaries.get(sid)) or self.terminal_title(meta):
            return
        if short_title(original):
            return
        samples = [e for e in events if e.get("k") in ("prompt", "text")]
        if not samples:
            return
        # Bounded conversation excerpts, not tool outputs, instructions or reasoning.
        samples = samples[:2] + samples[-4:]
        value = command_json(argv, {"cwd": meta.get("cwd"), "existing_title": original,
                                   "messages": [{"role": e["k"], "text": e.get("text", "")[:1200]} for e in samples]})
        name = short_title(value.get("title") if isinstance(value, dict) else value)
        if not name:
            raise ValueError("Title adapter returned an overlong or invalid title")
        self.summaries[sid] = name

    def save(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        fd = os.open(tmp, os.O_CREAT | os.O_TRUNC | os.O_WRONLY, 0o600)
        with os.fdopen(fd, "w") as f:
            json.dump({"summaries": self.summaries, "bindings": self.bindings,
                       "tabs": [{k: t[k] for k in ("id", "title", "manual") if k in t} for t in self.tabs]},
                      f, ensure_ascii=False)
        os.replace(tmp, self.path)
