"""Claude Code SessionStart hook: when a session starts or resumes in a terminal,
remind the owner of background sessions started from the console that are still
running. Prints {"systemMessage": …} (shown in the terminal, not given to
Claude) or nothing. Reads only small local files; starts no processes."""
from __future__ import annotations

import glob
import json
import os
import re
import sys
import time

from . import procs
from .tmux import BG_ENV


def _ago(ts_ms) -> str:
    if not isinstance(ts_ms, (int, float)):
        return ""
    s = max(0, time.time() - ts_ms / 1000)
    if s < 60:
        return "just now"
    if s < 3600:
        return f"{int(s // 60)} min ago"
    if s < 86400:
        return f"{int(s // 3600)} h ago"
    return f"{int(s // 86400)} d ago"


def background_sessions(cfg) -> list[dict]:
    rows = []
    for pat in cfg.claude_dir_patterns:
        for d in sorted(glob.glob(pat)) if glob.has_magic(pat) else [pat]:
            for p in glob.glob(os.path.join(d, "sessions", "*.json")):
                m = re.match(r"(\d+)\.json$", os.path.basename(p))
                if not m:
                    continue
                pid = int(m.group(1))
                try:
                    with open(p, encoding="utf-8") as f:
                        info = json.load(f)
                except (OSError, ValueError):
                    continue
                if not isinstance(info, dict) or str(info.get("procStart")) != procs.proc_start(pid):
                    continue
                if procs.environ(pid).get(BG_ENV) != "1":
                    continue
                rows.append({"label": cfg.label_for(d), "cwd": info.get("cwd") or "", "status": info.get("status") or "",
                             "at": info.get("statusUpdatedAt"), "name": info.get("name") or ""})
    return rows


def message(cfg) -> str | None:
    rows = background_sessions(cfg)
    if not rows:
        return None
    home = os.path.expanduser("~")
    lines = [f"{len(rows)} background Claude Code session(s) started from the console are still running "
             f"(attach: tmux -L {cfg.background_tmux_socket} ls):"]
    for r in rows:
        cwd = "~" + r["cwd"][len(home):] if r["cwd"].startswith(home) else r["cwd"]
        lines.append(f"  · {r['label']}  {cwd}  {r['name']}  {r['status']}  {_ago(r['at'])}".rstrip())
    return "\n".join(lines)


def run(cfg) -> int:
    if os.environ.get(BG_ENV) == "1":
        return 0            # a background session itself: no reminder
    if not sys.stdin.isatty():
        sys.stdin.buffer.read()
    msg = message(cfg)
    if msg:
        print(json.dumps({"systemMessage": msg}, ensure_ascii=False))
    return 0
