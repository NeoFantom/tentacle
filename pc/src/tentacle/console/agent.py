"""`tentacle console agent`: finds live Claude Code sessions on this computer,
parses their transcripts, streams changes to the relay and types messages from
the console into sessions that run inside tmux.

It only connects out to the relay; nothing connects in. Event driven:
inotify watches each Claude config dir's `sessions/` (sessions starting,
stopping, busy/idle) and the transcript directories (new messages); a pidfd per
session reports process exit, with a slow liveness sweep as a fallback.
Linux only (inotify, /proc).
"""
from __future__ import annotations

import asyncio
import glob
import json
import logging
import os
import re
import secrets
import signal
import socket
import subprocess
import time
from dataclasses import replace
from urllib.parse import urlsplit, urlunsplit

import websockets
from websockets.asyncio.client import connect

from .. import __version__
from ..config import machine_id_from
from . import antigravity, codex, device_name, procs, uploads, windows
from .antigravity import AgSubagentScanner, AgTranscript
from .inotify import IN_CLOSE_WRITE, IN_CREATE, IN_DELETE, IN_MODIFY, IN_MOVED_FROM, IN_MOVED_TO, Inotify
from .outbox import Outbox, norm
from .subagents import SubagentScanner
from .titles import Titles
from .tmux import Tmux, TmuxError, check_dir, is_bg_pid
from .usage import Usage
from .tmux import launch_env as tmux_launch_env
from .transcript import Transcript, lite

log = logging.getLogger("tentacle.console.agent")

EXIT_WAIT_SEC = 15
SPAWN_WAIT_SEC = 45
SWEEP_SEC = 5
AGENTS_SEC = 2
FORCE_CHECK_SEC = 3
RESCAN_SEC = 30
NOTIFY_SETTLE_SEC = 1.5
AG_SYNC_DEBOUNCE_SEC = 0.3
SESSION_MASK = IN_CLOSE_WRITE | IN_MOVED_TO | IN_MOVED_FROM | IN_DELETE | IN_CREATE
TRANSCRIPT_MASK = IN_MODIFY | IN_CREATE | IN_CLOSE_WRITE | IN_MOVED_TO
PUBLIC_KEYS = ("key", "pid", "sid", "cwd", "name", "status", "statusAt", "startedAt", "account", "kind",
               "title", "lastPrompt", "lastTs", "via", "bg", "exitWhy", "agent", "displayTitle", "titleSource")


def agent_ws_url(url: str) -> str:
    """The relay's web address (https://example.com/console/) → its agent endpoint (wss://…/console/agent)."""
    u = urlsplit(url.strip())
    scheme = {"http": "ws", "https": "wss", "ws": "ws", "wss": "wss"}.get(u.scheme.lower())
    if not scheme or not u.netloc:
        raise ValueError(f"relay_url must be an http(s) or ws(s) URL: {url!r}")
    path = u.path or "/"
    if not (u.scheme.lower() in ("ws", "wss") and path.rstrip("/").endswith("/agent")):
        path = (path if path.endswith("/") else path + "/") + "agent"
    return urlunsplit((scheme, u.netloc, path.rstrip("/") if path != "/" else path, "", ""))


def usage_sig(u: dict | None) -> str:
    """Change detector: countdowns count only by the minute."""
    if not u:
        return ""
    return json.dumps([[x["label"], round(x["pct"]), (x["left"] or 0) // 60, x.get("stale")] for x in u["limits"]]
                      + [u.get("ctx") is not None and round(u["ctx"]),
                         u.get("ctxLeft") is not None and round(u["ctxLeft"]),
                         u.get("ctxRemTokens") is not None and u["ctxRemTokens"] // 1000,
                         u.get("quotaGroup")])


def exit_block(meta: dict) -> str | None:
    """Why a session cannot be ended from the console (None if it can)."""
    if meta.get("bg"):
        return None
    if meta.get("entrypoint") == "sdk-cli":
        return ("This session was started by a program through the Agent SDK; that program manages it. "
                "End it there.")
    if not procs.session_tty(meta["pid"]):
        return "This session has no terminal, so it is unclear who manages it; it is not ended from here."
    return None


class Agent:
    def __init__(self, cfg, token: str, upload_dir: str, *, tmux: Tmux | None = None,
                 runtime_dir: str | None = None, proc_root: str = "/proc"):
        self.cfg = cfg
        self.token = token
        self.upload_dir = upload_dir
        self.runtime_dir = runtime_dir or os.path.join(os.path.dirname(upload_dir.rstrip("/")) or ".",
                                                       "console-runtime")
        self.proc_root = proc_root
        self.tmux = tmux or Tmux(cfg.background_tmux_socket)
        self.ino = Inotify()
        self.sessions: dict[str, dict] = {}     # key (pid as string) → meta
        self.pidfds: dict[str, int] = {}
        self.transcripts: dict[str, Transcript | AgTranscript] = {}   # real jsonl path → parser
        self.transcript_dirs: set[str] = set()
        self.session_dirs: set[str] = set()
        self.ag_presence_dirs: set[str] = set()
        self.ag_db_dirs: set[str] = set()
        self.ag_sync_timer = None
        self.subs: set[str] = set()
        self.ws = None
        self.out: asyncio.Queue | None = None
        self.list_dirty = None
        self.loop: asyncio.AbstractEventLoop | None = None
        self.outbox = Outbox(cfg.hold_s)
        self.via_cache: dict[tuple[int, str], str | None] = {}
        self.subagents = SubagentScanner()
        self.codex_subagents = codex.CodexSubagents()
        self.ag_subagents = AgSubagentScanner()
        self.agents_sent: dict[str, str] = {}   # key → last sub-agent list pushed
        self.usage = Usage(cfg.usage_path, cfg.antigravity_quota_path)
        self.usage_sent: dict[str, str] = {}    # key → last usage pushed
        self.notify_state: dict[str, dict] = {}  # key → reply-complete notification tracking
        self.titles = Titles(os.path.join(self.runtime_dir, "titles.json"))

    # ---------- discovery ----------
    def claude_dirs(self) -> list[str]:
        out = []
        for pat in self.cfg.claude_dir_patterns:
            for d in sorted(glob.glob(pat)) if glob.has_magic(pat) else [pat]:
                if os.path.isdir(d) and d not in out:
                    out.append(d)
        return out

    def antigravity_dirs(self) -> list[str]:
        out = []
        for pat in self.cfg.antigravity_dir_patterns:
            for d in sorted(glob.glob(pat)) if glob.has_magic(pat) else [pat]:
                if os.path.isdir(d) and d not in out:
                    out.append(d)
        return out

    def scan_all(self) -> None:
        for d in self.claude_dirs():
            sd = os.path.join(d, "sessions")
            if not os.path.isdir(sd):
                continue
            if sd not in self.session_dirs and self.ino.watch(sd, SESSION_MASK) is not None:
                self.session_dirs.add(sd)
            for p in glob.glob(os.path.join(sd, "*.json")):
                self.load_session_file(p)
        self.scan_codex()
        self.scan_antigravity()

    def scan_codex(self) -> None:
        if not self.cfg.codex_dirs:
            return
        live: set[str] = set()
        for info in codex.discover(self.cfg.codex_dirs, proc_root=self.proc_root):
            pid, sid = info["pid"], info["sid"]
            key = f"{pid}-{sid}"
            start = procs.proc_start(pid, proc_root=self.proc_root)
            if start is None:
                continue
            live.add(key)
            old = self.sessions.get(key)
            old_status = old.get("status") if old else None
            meta = {**info, "key": key, "agent": "codex", "account": "Codex",
                    "name": "Codex", "status": old_status or "idle", "statusAt": info.get("startedAt"),
                    "kind": "interactive", "procStart": start, "entrypoint": "cli",
                    "via": "tmux" if not info["ambiguous"] and self.tmux.pane(pid) else None,
                    "bg": is_bg_pid(pid)}
            meta["exitWhy"] = ("Several root threads share this terminal. Open the desired thread in its own tmux terminal with codex resume <ID>."
                               if info["ambiguous"] else exit_block(meta))
            self.sessions[key] = meta
            tr = self.attach_transcript(meta)
            self.on_transcript_change(meta["path"])
            if tr is not None and old is not None and old.get("path") != meta.get("path"):
                if key in self.subs:
                    self.post({"t": "events", "key": key, "events": [lite(e) for e in tr.events]})
                for e in tr.events:
                    if e["k"] == "prompt":
                        self.outbox.match_delivered(key, e["text"])
                self.post_pending(key)
            self.refresh_meta(meta, tr)
            if old is None:
                self._init_notify_state(key, meta, tr)
            else:
                self._handle_status_change(meta, old_status, tr)
            if old is None or any(old.get(k) != meta.get(k) for k in PUBLIC_KEYS):
                self.mark_list_dirty()
        for key, meta in list(self.sessions.items()):
            if meta.get("agent") == "codex" and key not in live:
                self.drop_session(key)

    def schedule_ag_sync(self) -> None:
        if self.ag_sync_timer is None and self.loop is not None:
            self.ag_sync_timer = self.loop.call_later(AG_SYNC_DEBOUNCE_SEC, self._run_ag_sync)

    def _run_ag_sync(self) -> None:
        self.ag_sync_timer = None
        self.scan_antigravity()

    def scan_antigravity(self) -> None:
        ag_dirs = self.antigravity_dirs()
        if not ag_dirs:
            return
        for d in ag_dirs:
            if d not in self.ag_db_dirs and self.ino.watch(d, SESSION_MASK | IN_MODIFY) is not None:
                self.ag_db_dirs.add(d)
            pd = os.path.join(d, "presence")
            if os.path.isdir(pd) and pd not in self.ag_presence_dirs and self.ino.watch(pd, SESSION_MASK) is not None:
                self.ag_presence_dirs.add(pd)
        discovered = antigravity.discover_processes(ag_dirs, proc_root=self.proc_root)
        by_dir: dict[str, list[str]] = {}
        for proc in discovered:
            by_dir.setdefault(proc["agDir"], []).append(proc["sid"])
        summaries_by_dir = {d: antigravity.read_summaries(d, sids) for d, sids in by_dir.items()}
        live_keys: set[str] = set()
        for proc in discovered:
            pid = proc["pid"]
            start = proc["procStart"]
            sid = proc["sid"]
            ag_dir = proc["agDir"]
            key = str(pid)
            live_keys.add(key)
            old = self.sessions.get(key)
            old_pub = {k: old.get(k) for k in PUBLIC_KEYS} if old else None
            old_status = old.get("status") if old else None
            cache_key = (pid, start)
            if cache_key not in self.via_cache:
                self.via_cache[cache_key] = "tmux" if self.tmux.pane(pid) else None
            summary = summaries_by_dir.get(ag_dir, {}).get(sid) or {}
            cwd = summary.get("cwd") or proc.get("cwdFallback") or (old.get("cwd") if old else "") or ""
            status = summary.get("status") or "idle"
            status_at = summary.get("statusAt") or (old.get("statusAt") if old else int(time.time() * 1000))
            started_at = summary.get("lastUserAt") or (old.get("startedAt") if old else status_at)
            meta = {
                "key": key, "pid": pid, "sid": sid, "agent": "antigravity", "cwd": cwd,
                "name": None, "status": status,
                "statusAt": status_at, "startedAt": started_at,
                "account": self.cfg.ag_label_for(ag_dir), "cfgDir": ag_dir,
                "kind": "antigravity", "version": None,
                "procStart": start, "entrypoint": "cli",
                "via": self.via_cache[cache_key], "bg": is_bg_pid(pid),
                "dbTitle": summary.get("title"),
            }
            meta["exitWhy"] = exit_block(meta)
            self.sessions[key] = meta
            if key not in self.pidfds and self.proc_root == "/proc" and hasattr(os, "pidfd_open") and self.loop is not None:
                try:
                    fd = os.pidfd_open(pid)
                    self.pidfds[key] = fd
                    self.loop.add_reader(fd, self.drop_session, key)
                except OSError:
                    pass
            tr = self.attach_transcript(meta)
            if old is None or old.get("sid") != meta["sid"]:
                log.info("session %s %s %s (antigravity)", key, meta["account"], meta["cwd"])
                self._init_notify_state(key, meta, tr)
            else:
                self._handle_status_change(meta, old_status, tr)
            self.refresh_meta(meta, tr)
            new_pub = {k: meta.get(k) for k in PUBLIC_KEYS}
            if old_pub != new_pub:
                self.mark_list_dirty()
        for key, meta in list(self.sessions.items()):
            if meta.get("kind") == "antigravity" and key not in live_keys:
                self.drop_session(key)

    def load_session_file(self, path: str) -> None:
        m = re.match(r"(\d+)\.json$", os.path.basename(path))
        if not m:
            return
        pid = int(m.group(1))
        key = str(pid)
        try:
            with open(path, encoding="utf-8") as f:
                info = json.load(f)
        except (OSError, ValueError):
            if not os.path.exists(path):
                self.drop_session(key)
            return
        if not isinstance(info, dict):
            return
        start = procs.proc_start(pid)
        if start is None or str(info.get("procStart")) != start:
            self.drop_session(key)      # stale record: the process is gone or the pid was reused
            return
        cfg_dir = os.path.dirname(os.path.dirname(path))
        old = self.sessions.get(key)
        old_status = old.get("status") if old else None
        cache_key = (pid, start)
        if cache_key not in self.via_cache:
            self.via_cache[cache_key] = "tmux" if self.tmux.pane(pid) else None
        meta = {
            "key": key, "pid": pid, "sid": info.get("sessionId"), "agent": "claude", "cwd": info.get("cwd"),
            "name": info.get("name"), "status": info.get("status"),
            "statusAt": info.get("statusUpdatedAt"), "startedAt": info.get("startedAt"),
            "account": self.cfg.label_for(cfg_dir), "cfgDir": cfg_dir,
            "kind": info.get("kind"), "version": info.get("version"),
            "procStart": start, "entrypoint": info.get("entrypoint"),
            "via": self.via_cache[cache_key], "bg": is_bg_pid(pid),
        }
        meta["exitWhy"] = exit_block(meta)
        self.sessions[key] = meta
        if key not in self.pidfds and hasattr(os, "pidfd_open") and self.loop is not None:
            try:
                fd = os.pidfd_open(pid)
                self.pidfds[key] = fd
                self.loop.add_reader(fd, self.drop_session, key)
            except OSError:
                pass
        tr = self.attach_transcript(meta)
        if old is None or old.get("sid") != meta["sid"]:
            log.info("session %s %s %s", key, meta["account"], meta["cwd"])
            self._init_notify_state(key, meta, tr)
        else:
            self._handle_status_change(meta, old_status, tr)
        self.refresh_meta(meta, tr)
        self.mark_list_dirty()

    def drop_session(self, key: str) -> None:
        fd = self.pidfds.pop(key, None)
        if fd is not None:
            self.loop.remove_reader(fd)
            os.close(fd)
        nst = self.notify_state.pop(key, None)
        if nst and nst.get("timer"):
            nst["timer"].cancel()
        self.outbox.drop_key(key)
        meta = self.sessions.pop(key, None)
        if meta is not None:
            self.via_cache.pop((meta["pid"], meta["procStart"]), None)
            log.info("session %s gone", key)
            self.post_pending(key)
            self.mark_list_dirty()
            self.gc_transcripts()

    def sweep(self) -> None:
        for key, meta in list(self.sessions.items()):
            pr = self.proc_root if meta.get("agent") in ("antigravity", "codex") else "/proc"
            if procs.proc_start(meta["pid"], proc_root=pr) != meta["procStart"]:
                self.drop_session(key)

    # ---------- transcripts ----------
    def transcript_path(self, meta: dict) -> str | None:
        if meta.get("agent") == "codex":
            return meta.get("path")
        if meta.get("kind") == "antigravity":
            return antigravity.transcript_path_for(meta["cfgDir"], meta.get("sid"))
        sid, cwd = meta.get("sid"), meta.get("cwd") or ""
        if not sid or not re.fullmatch(r"[A-Za-z0-9_-]+", str(sid)):
            return None
        own = os.path.join(meta["cfgDir"], "projects", procs.encode_cwd(cwd), f"{sid}.jsonl")
        if os.path.exists(own):
            return os.path.realpath(own)
        for d in self.claude_dirs():
            hits = glob.glob(os.path.join(d, "projects", "*", f"{sid}.jsonl"))
            if hits:
                return os.path.realpath(hits[0])
        # Not written yet (no first message): expect it at the usual place.
        projects = os.path.realpath(os.path.join(meta["cfgDir"], "projects"))
        return os.path.join(projects, procs.encode_cwd(cwd), f"{sid}.jsonl")

    def attach_transcript(self, meta: dict) -> Transcript | AgTranscript | None:
        p = self.transcript_path(meta)
        meta["path"] = p
        if not p:
            return None
        is_ag = meta.get("kind") == "antigravity"
        is_codex = meta.get("agent") == "codex"
        d = os.path.dirname(p)
        if not is_ag and not is_codex:
            try:
                os.makedirs(d, exist_ok=True)      # Claude Code creates the same directory on its first message
            except OSError:
                pass
        just_watched = False
        if os.path.isdir(d) and d not in self.transcript_dirs and self.ino.watch(d, TRANSCRIPT_MASK) is not None:
            self.transcript_dirs.add(d)
            just_watched = True
        tr = self.transcripts.get(p)
        if tr is None:
            tr = self.transcripts[p] = (
                AgTranscript(p) if is_ag else codex.CodexTranscript(p) if is_codex else Transcript(p)
            )
            tr.read_new()
            tr.enqueued.clear()
        elif just_watched:
            self.on_transcript_change(p)
        return tr

    def gc_transcripts(self) -> None:
        live = {m.get("path") for m in self.sessions.values() if m.get("path")}
        for p in list(self.transcripts):
            if p not in live:
                del self.transcripts[p]
        live_dirs = {os.path.dirname(p) for p in live}
        keep = self.session_dirs | self.ag_presence_dirs | self.ag_db_dirs
        for d in list(self.transcript_dirs):
            if d not in live_dirs and d not in keep:
                self.ino.unwatch(d)
                self.transcript_dirs.discard(d)

    def refresh_meta(self, meta: dict, tr: Transcript | AgTranscript | None) -> None:
        if self.cfg.title_command or self.cfg.tab_titles_command:
            meta["displayTitle"], meta["titleSource"] = self.titles.display(
                meta, meta.get("dbTitle") or (tr.title if tr else None)
            )
        if tr is None:
            meta["title"] = meta.get("dbTitle") or meta.get("title")
            return
        if isinstance(tr, codex.CodexTranscript):
            meta["status"] = tr.status
            meta["statusAt"] = tr.status_at or meta.get("startedAt")
        meta["title"] = meta.get("dbTitle") or tr.title
        meta["lastPrompt"] = tr.last_prompt()
        if tr.events:
            meta["lastTs"] = tr.events[-1]["ts"]
        elif meta.get("kind") != "antigravity":
            meta["lastTs"] = None

    def on_transcript_change(self, path: str) -> None:
        tr = self.transcripts.get(path)
        if tr is None:
            return
        new = tr.read_new()
        enq, tr.enqueued = tr.enqueued, []
        if not new and not enq:
            if isinstance(tr, codex.CodexTranscript):
                for meta in list(self.sessions.values()):
                    if meta.get("path") == path and meta.get("status") != tr.status:
                        old_status = meta.get("status")
                        self.refresh_meta(meta, tr)
                        self._handle_status_change(meta, old_status, tr)
                        self.mark_list_dirty()
            return
        for meta in list(self.sessions.values()):
            if meta.get("path") != path:
                continue
            key = meta["key"]
            if new:
                old_status = meta.get("status")
                before = (meta.get("title"), meta.get("lastPrompt"), old_status, meta.get("displayTitle"))
                self.refresh_meta(meta, tr)
                if before != (meta.get("title"), meta.get("lastPrompt"), meta.get("status"), meta.get("displayTitle")):
                    self.mark_list_dirty()
                if key in self.subs:
                    self.post({"t": "events", "key": key, "events": [lite(e) for e in new]})
                if isinstance(tr, codex.CodexTranscript) and old_status != meta.get("status"):
                    self._handle_status_change(meta, old_status, tr)
                self._on_live_events(meta, tr, new)
            # Reconcile console messages: entered the pending queue → queued; in the transcript → delivered.
            # Events go out before the pending list so the page swaps the bubble without a gap.
            hit = [self.outbox.match_queued(key, t) for t in enq]
            hit += [self.outbox.match_delivered(key, e["text"]) for e in new if e["k"] in ("prompt", "peer")]
            if any(hit):
                self.post_pending(key)

    def on_inotify(self) -> None:
        ag_changed = False
        for path, _mask, name in self.ino.read():
            if path in self.session_dirs:
                if name.endswith(".json"):
                    self.load_session_file(os.path.join(path, name))
            elif path in self.ag_presence_dirs:
                if name.endswith(".lock"):
                    ag_changed = True
            elif path in self.ag_db_dirs and name.startswith("conversation_summaries.db"):
                ag_changed = True
            elif name.endswith(".jsonl"):
                self.on_transcript_change(os.path.join(path, name))
        if ag_changed:
            self.schedule_ag_sync()

    # ---------- reply-complete notifications ----------
    @staticmethod
    def _last_text_event(tr: Transcript | AgTranscript | None) -> dict | None:
        if tr is None:
            return None
        for e in reversed(tr.events):
            if e.get("k") == "text" and str(e.get("text") or "").strip():
                return e
        return None

    def _init_notify_state(self, key: str, meta: dict, tr: Transcript | AgTranscript | None) -> None:
        old = self.notify_state.get(key)
        if old and old.get("timer"):
            old["timer"].cancel()
        last = self._last_text_event(tr)
        self.notify_state[key] = {
            "status": meta.get("status"),
            "last_seq": last["seq"] if last else -1,
            "timer": None,
        }

    def _emit_notify(self, key: str, meta: dict, ev: dict) -> None:
        st = self.notify_state.get(key)
        if st is None or ev["seq"] <= st["last_seq"]:
            return
        if st.get("timer"):
            st["timer"].cancel()
            st["timer"] = None
        st["last_seq"] = ev["seq"]
        preview = " ".join(str(ev.get("text") or "").split())[:200]
        title = (meta.get("displayTitle") or meta.get("title") or meta.get("name")
                 or os.path.basename((meta.get("cwd") or "").rstrip("/")) or "Session")
        self.post({
            "t": "notify",
            "key": key,
            "sid": meta.get("sid"),
            "title": str(title)[:200],
            "account": str(meta.get("account") or "")[:100],
            "cwd": str(meta.get("cwd") or ""),
            "preview": preview,
            "ts": int(time.time() * 1000),
        })

    def _schedule_notify_settle(self, key: str) -> None:
        st = self.notify_state.get(key)
        if st is None or self.loop is None:
            return
        if st.get("timer"):
            st["timer"].cancel()
        st["timer"] = self.loop.call_later(NOTIFY_SETTLE_SEC, self._fire_settled_notify, key)

    def _fire_settled_notify(self, key: str) -> None:
        st = self.notify_state.get(key)
        if st is None:
            return
        st["timer"] = None
        meta = self.sessions.get(key)
        if meta is None or meta.get("status") == "busy":
            return
        tr = self.transcripts.get(meta.get("path"))
        if tr is None or not tr.events or tr.events[-1].get("k") == "tool":
            return
        last = self._last_text_event(tr)
        if last and last["seq"] > st["last_seq"]:
            self._emit_notify(key, meta, last)

    def _handle_status_change(self, meta: dict, old_status: str | None, tr: Transcript | AgTranscript | None) -> None:
        key = meta["key"]
        st = self.notify_state.get(key)
        if st is None:
            self._init_notify_state(key, meta, tr)
            return
        new_status = meta.get("status")
        st["status"] = new_status
        if new_status == "busy":
            if st.get("timer"):
                st["timer"].cancel()
                st["timer"] = None
            return
        if old_status == "busy" and new_status == "idle":
            if tr is not None and meta.get("path"):
                self.on_transcript_change(meta["path"])
            last = self._last_text_event(tr)
            if last and last["seq"] > st["last_seq"]:
                self._emit_notify(key, meta, last)

    def _on_live_events(self, meta: dict, tr: Transcript | AgTranscript, new_events: list[dict]) -> None:
        key = meta["key"]
        st = self.notify_state.get(key)
        if st is None:
            self._init_notify_state(key, meta, tr)
            return
        if any(e.get("k") == "tool" for e in new_events):
            if st.get("timer"):
                st["timer"].cancel()
                st["timer"] = None
        if meta.get("status") != "busy" and any(e.get("k") == "text" for e in new_events):
            last = self._last_text_event(tr)
            if last and last["seq"] > st["last_seq"]:
                self._schedule_notify_settle(key)

    # ---------- sub-agents ----------
    def subagent_list(self, meta: dict) -> list[dict]:
        if meta.get("agent") == "codex":
            return self.codex_subagents.scan(meta["pid"], meta["sid"])
        if meta.get("kind") == "antigravity":
            return self.ag_subagents.scan(meta["cfgDir"], meta.get("sid"))
        p = meta.get("path")
        if not p or not meta.get("sid"):
            return []
        started = meta.get("startedAt") if isinstance(meta.get("startedAt"), int) else None
        return self.subagents.scan(os.path.join(os.path.dirname(p), meta["sid"]), started)

    def push_subagents(self, lists: dict[str, list[dict]]) -> None:
        """Push each viewed session's sub-agent list when it changed (runs on the event loop)."""
        for key, agents in lists.items():
            if key not in self.subs:
                continue
            sig = json.dumps(agents, sort_keys=True, ensure_ascii=False)
            if self.agents_sent.get(key) != sig:
                self.agents_sent[key] = sig
                self.post({"t": "agents", "key": key, "agents": agents, "now": int(time.time() * 1000)})

    async def agents_loop(self) -> None:
        while True:
            await asyncio.sleep(AGENTS_SEC)
            if self.out is None or not self.subs:
                continue
            metas = {k: dict(self.sessions[k]) for k in self.subs if k in self.sessions}
            try:
                lists = await asyncio.to_thread(lambda: {k: self.subagent_list(m) for k, m in metas.items()})
            except Exception as e:  # noqa: BLE001 — never stop the loop over one bad file
                log.warning("sub-agent scan failed: %s", e)
                continue
            self.push_subagents(lists)
            try:
                usage = await asyncio.to_thread(lambda: {k: self.usage_of(m) for k, m in metas.items()})
            except Exception as e:  # noqa: BLE001
                log.warning("usage read failed: %s", e)
                continue
            for key, u in usage.items():
                sig = usage_sig(u)
                if key in self.subs and self.usage_sent.get(key) != sig:
                    self.usage_sent[key] = sig
                    self.post({"t": "usage", "key": key, "usage": u})

    def usage_of(self, meta: dict) -> dict | None:
        """Usage bars for the session's account (see usage.py); None when not configured."""
        if meta.get("agent") == "codex":
            tr = self.transcripts.get(meta.get("path"))
            return tr.usage() if isinstance(tr, codex.CodexTranscript) else None
        if meta.get("kind") == "antigravity":
            tr = self.transcripts.get(meta.get("path"))
            model = getattr(tr, "latest_model", None) if tr else None
            ctx_tokens = getattr(tr, "latest_context_tokens", None) if tr else None
            if not (self.cfg.usage_dir or self.cfg.antigravity_quota_file or ctx_tokens is not None):
                return None
            return self.usage.for_session(meta.get("sid"), meta["cfgDir"], agent_kind="antigravity",
                                          model=model, context_tokens=ctx_tokens)
        return self.usage.for_session(meta.get("sid"), meta["cfgDir"]) if self.cfg.usage_dir else None

    # ---------- relay ----------
    def public_list(self) -> list[dict]:
        return [{k: m.get(k) for k in PUBLIC_KEYS} for m in self.sessions.values()]

    def mark_list_dirty(self) -> None:
        if self.list_dirty is None and self.loop is not None:
            self.list_dirty = self.loop.call_later(0.3, self.flush_list)

    def flush_list(self) -> None:
        if self.list_dirty is not None:
            self.list_dirty.cancel()
        self.list_dirty = None
        self.post({"t": "sessions", "list": self.public_list()})

    def post_pending(self, key: str) -> None:
        self.post({"t": "pending", "key": key, "items": self.outbox.public(key)})

    def post(self, obj) -> None:
        if self.out is not None:
            self.out.put_nowait(json.dumps(obj, ensure_ascii=False))

    async def handle(self, msg: dict) -> None:
        t = msg.get("t")
        if t == "subs":
            keys = msg.get("keys")
            self.subs = {str(k) for k in keys} if isinstance(keys, list) else set()
            self.agents_sent = {k: v for k, v in self.agents_sent.items() if k in self.subs}
            self.usage_sent = {k: v for k, v in self.usage_sent.items() if k in self.subs}
            return
        if t != "req":
            return
        rid, op = msg.get("id"), msg.get("op")
        meta = self.sessions.get(str(msg.get("key")))
        try:
            if op == "dirs":
                data = {"dirs": await asyncio.to_thread(self.recent_dirs),
                        "accounts": [x.name for x in self.cfg.launch], "home": os.path.expanduser("~"),
                        "window": bool(self.cfg.window_command)}
            elif op == "spawn":
                data = await self.spawn(msg)
            elif meta is None:
                raise RuntimeError("The session is no longer running.")
            elif op == "kill":
                data = await self.exit_session(meta)
            elif op == "history":
                tr = self.transcripts.get(meta.get("path"))
                turns = msg.get("turns") if isinstance(msg.get("turns"), int) else 20
                events, more = tr.page(msg.get("before"), max(1, min(turns, 200))) if tr else ([], False)
                data = {"events": events, "more": more}
                if msg.get("before") is None:
                    data["pending"] = self.outbox.public(meta["key"])
                    data["agents"] = self.subagent_list(meta)
                    data["usage"] = self.usage_of(meta)
                    self.usage_sent[meta["key"]] = usage_sig(data["usage"])
                    data["now"] = int(time.time() * 1000)
            elif op == "detail":
                tr = self.transcripts.get(meta.get("path"))
                seqs = msg.get("seqs") if isinstance(msg.get("seqs"), list) else []
                data = {"events": tr.detail(seqs[:50]) if tr else []}
            elif op == "send":
                data = await self.accept(meta, msg)
            elif op in ("recall", "flush", "retry", "dismiss"):
                data = self.control(meta, op, str(msg.get("cid") or ""))
            elif op == "force":
                data = await self.force(meta, str(msg.get("cid") or ""))
            else:
                raise ValueError(f"Unknown operation {op!r}.")
            self.post({"t": "reply", "id": rid, "ok": True, "data": data})
        except Exception as e:  # noqa: BLE001 — the error text goes back to the page
            log.warning("request %s %s failed: %s", op, msg.get("key"), e)
            self.post({"t": "reply", "id": rid, "ok": False, "error": str(e)})

    # ---------- console messages: hold → type in → reconcile ----------
    async def accept(self, meta: dict, msg: dict) -> dict:
        if meta.get("via") != "tmux":
            raise ValueError("This session is not running inside tmux, so the console cannot type into it.")
        cid = str(msg.get("cid") or "")[:64] or secrets.token_hex(8)
        it = self.outbox.get(cid)
        if it is None:
            text = str(msg.get("text") or "").strip()
            blobs = await asyncio.to_thread(uploads.decode_images, msg.get("images") or [])
            files = await asyncio.to_thread(uploads.decode_files, msg.get("files") or [])
            if not text and not blobs and not files:
                raise ValueError("Empty message.")
            it = self.outbox.get(cid)   # a recall (tombstone) or a resend may have arrived meanwhile
            if it is None:
                it = self.outbox.add(cid, meta["key"], text, blobs, files)
                it["timer"] = self.loop.call_later(max(0.0, it["due"] - time.time()), self.deliver_soon, cid)
                log.info("send %s held for %s", cid, meta["key"])
                self.post_pending(meta["key"])
        return {"item": self.outbox.pub(it)}

    def control(self, meta: dict, op: str, cid: str) -> dict:
        it = self.outbox.get(cid)
        if op == "recall":
            if it is None:
                self.outbox.tombstone(cid, meta["key"], "recalled")   # recall arrived first: the send is void
                return {}
            if it["state"] == "recalled":
                return {}
            if it["state"] != "hold":
                raise ValueError("Already typed in; it can no longer be recalled.")
            self.outbox.finish(it, "recalled")
            log.info("send %s recalled", cid)
        elif it is None or it["key"] != meta["key"]:
            raise ValueError("The agent does not know this message (it may have restarted).")
        elif op == "flush":
            if it["state"] == "hold":
                self.deliver_soon(cid)
                return {}
        elif op == "retry":
            if it["state"] != "failed":
                raise ValueError("This message has not failed.")
            asyncio.ensure_future(self.deliver(cid, retry=True))
            return {}
        elif op == "dismiss":
            if it["state"] in ("hold", "sending"):
                raise ValueError("Not sent yet; recall it instead.")
            if it["state"] in ("sent", "queued", "failed"):
                self.outbox.finish(it, "dismissed")
        self.post_pending(meta["key"])
        return {}

    async def check_target(self, meta: dict) -> None:
        """Revalidate a terminal target immediately before mutating it."""
        pr = self.proc_root if meta.get("agent") in ("antigravity", "codex") else "/proc"
        if procs.proc_start(meta["pid"], proc_root=pr) != meta.get("procStart"):
            raise RuntimeError("The session is no longer running.")
        if meta.get("agent") == "codex":
            current = await asyncio.to_thread(codex.discover, self.cfg.codex_dirs, proc_root=self.proc_root)
            if not any(m["pid"] == meta["pid"] and m["sid"] == meta["sid"] and not m["ambiguous"]
                       for m in current):
                raise RuntimeError("The active Codex terminal changed; refresh the session before continuing.")

    async def force(self, meta: dict, cid: str) -> dict:
        """The owner asked to interrupt the session so a waiting message is read now."""
        it = self.outbox.get(cid)
        if it is None or it["key"] != meta["key"]:
            raise ValueError("The agent does not know this message (it may have restarted).")
        if it["state"] not in ("sent", "queued"):
            raise ValueError("Only a message already waiting in the session can be sent now.")
        await self.check_target(meta)
        how = await asyncio.to_thread(self.tmux.send_now, meta["pid"])
        if how == "idle" and meta.get("agent") == "codex" and meta.get("status") == "busy":
            raise RuntimeError("Codex is not offering a recognized interrupt shortcut; check its terminal.")
        log.info("send %s forced into %s (%s)", cid, meta["key"], how)
        if how != "idle" and meta.get("agent") != "codex":
            asyncio.ensure_future(self.after_force(meta["pid"], cid))
        return {"how": how}

    async def after_force(self, pid: int, cid: str) -> None:
        """Older Claude Code versions put an interrupted queue back into the input box instead of
        submitting it; then press Enter once. Never re-types the text, so nothing is duplicated."""
        await asyncio.sleep(FORCE_CHECK_SEC)
        it = self.outbox.get(cid)
        if it is None or it["state"] not in ("sent", "queued"):
            return
        if await asyncio.to_thread(self.tmux.submit_if_typed, pid, it["match"] or it["text"]):
            log.info("send %s was back in the input box; submitted", cid)

    def deliver_soon(self, cid: str) -> None:
        asyncio.ensure_future(self.deliver(cid))

    async def deliver(self, cid: str, retry: bool = False) -> None:
        it = self.outbox.get(cid)
        if it is None or it["state"] != ("failed" if retry else "hold"):
            return      # recalled, already sending or sent: a recalled message never gets past here
        if it.get("timer"):
            it["timer"].cancel()
            it["timer"] = None
        key = it["key"]
        it["state"], it["error"] = "sending", None
        self.post_pending(key)
        try:
            meta = self.sessions.get(key)
            if meta is None:
                raise RuntimeError("The session is no longer running.")
            if it["paths"] is None:
                it["paths"], it["fpaths"] = await asyncio.to_thread(
                    uploads.write, self.upload_dir, it["blobs"] or [], it["files"] or [])
                it["blobs"] = it["files"] = None
            text = uploads.message_with_paths(it["text"], it["paths"], it["fpaths"])
            it["match"] = norm(text)
            await self.check_target(meta)
            await asyncio.to_thread(self.tmux.send, meta["pid"], text)
            if it["state"] == "sending":     # the transcript may already show it (delivered)
                it["state"] = "sent"
            log.info("send %s typed into %s", cid, key)
        except Exception as e:  # noqa: BLE001
            log.warning("send %s to %s failed: %s", cid, key, e)
            if it["state"] == "sending":
                it["state"], it["error"] = "failed", str(e)
        self.post_pending(key)

    # ---------- ending and starting sessions ----------
    async def exit_session(self, meta: dict) -> dict:
        """End a Claude Code session like quitting it in the terminal: SIGTERM (Claude Code shuts down
        normally and keeps its transcript); background sessions close their tmux session.
        Replies only after the process is gone."""
        why = meta.get("exitWhy")
        if why:
            raise ValueError(why)
        await self.check_target(meta)
        pid, start = meta["pid"], meta.get("procStart")
        if procs.proc_start(pid) != start:
            raise RuntimeError("The session is no longer running.")
        how = "SIGTERM"
        session = await asyncio.to_thread(self.tmux.bg_session_for, pid) if meta.get("bg") else None
        if session and session.startswith("tc-"):
            await asyncio.to_thread(self.tmux.kill, session)
            how = f"tmux kill-session {session}"
        else:
            os.kill(pid, signal.SIGTERM)
        log.info("exit %s (%s %s) via %s", meta["key"], meta.get("account"), meta.get("cwd"), how)
        deadline = self.loop.time() + EXIT_WAIT_SEC
        while procs.proc_start(pid) == start:
            if self.loop.time() > deadline:
                raise RuntimeError(f"Asked it to exit, but the process is still there after {EXIT_WAIT_SEC} s "
                                   f"(pid {pid}). It may be stuck; check the terminal.")
            await asyncio.sleep(0.25)
        return {}

    async def spawn(self, msg: dict) -> dict:
        """Start a background session and reply once it registers (so the page can open it right away).
        Meanwhile answer Claude Code's first-run prompts for the chosen directory."""
        name = str(msg.get("account") or "")
        launch = next((x for x in self.cfg.launch if x.name == name), None)
        if launch is None:
            raise ValueError("Unknown launch command.")
        resume = str(msg.get("resume") or "").strip()
        if resume:
            if not re.fullmatch(r"[A-Za-z0-9_-]{1,100}", resume):
                raise ValueError("Invalid resume session ID.")
            if "codex" not in (launch.name + " " + launch.command).lower() and launch.command.strip() != "cx":
                raise ValueError("Resume from this form currently supports Codex launch commands.")
            launch = replace(launch, command=launch.command + " resume " + resume)
        cwd = await asyncio.to_thread(check_dir, msg.get("cwd"))
        if msg.get("mode") == "window":
            return await self.spawn_window(launch, cwd, msg.get("text"))
        session = await asyncio.to_thread(
            self.tmux.launch, name=launch.name, command=launch.command, shell=self.cfg.launch_shell,
            cwd=cwd, first=msg.get("text"), max_bg=self.cfg.max_background)
        log.info("started background session %s in %s", session, cwd)
        deadline = self.loop.time() + SPAWN_WAIT_SEC
        screen = ""
        while True:
            tty, scr = await asyncio.to_thread(self.tmux.pane_info, session)
            if tty is None:
                tail = screen.strip()[-600:]
                raise RuntimeError("The session exited right away." + (f" Last screen:\n{tail}" if tail else ""))
            screen = scr or screen
            self.scan_all()     # pick up a config dir whose sessions/ directory was just created
            for m in list(self.sessions.values()):
                if m.get("bg") and procs.session_tty(m["pid"]) == tty:
                    self.flush_list()      # the page gets the new list before the reply
                    return {"key": m["key"], "name": session}
            if self.loop.time() > deadline:
                await asyncio.to_thread(self.tmux.kill, session)
                raise RuntimeError(f"It did not start within {SPAWN_WAIT_SEC} s and was closed. "
                                   f"Last screen:\n{screen.strip()[-600:]}")
            await asyncio.to_thread(self.tmux.answer_prompts, session, screen)
            await asyncio.sleep(0.7)

    async def spawn_window(self, launch, cwd: str, first) -> dict:
        """Open a terminal window on the computer running the launch command, then wait until
        the new session registers. If it runs inside tmux, answer its first-run prompts too."""
        if not self.cfg.window_command:
            raise ValueError("Opening a window is not configured on the computer (console.agent.window_command).")
        launch_id, script = await asyncio.to_thread(
            windows.open_window, self.cfg.window_command, runtime_dir=self.runtime_dir,
            command=launch.command, cwd=cwd, first=first, env=tmux_launch_env(os.environ))
        log.info("opened a window for %s in %s (launch %s)", launch.name, cwd, launch_id)
        deadline = self.loop.time() + SPAWN_WAIT_SEC
        screen = ""
        try:
            while True:
                pids = set(await asyncio.to_thread(windows.marked_pids, launch_id))
                self.scan_all()
                for m in list(self.sessions.values()):
                    if m["pid"] in pids:
                        self.flush_list()
                        return {"key": m["key"], "name": launch.name}
                for pid in pids:
                    target = windows.tmux_target(pid)
                    if target:
                        screen = await asyncio.to_thread(self.tmux.capture, *target) or screen
                        await asyncio.to_thread(self.tmux.answer_prompts, "", screen,
                                                server=target[0], target=target[1])
                        break
                if self.loop.time() > deadline:
                    tail = screen.strip()[-600:]
                    raise RuntimeError(f"No session registered within {SPAWN_WAIT_SEC} s; look at the new window"
                                       " on the computer." + (f" Last screen:\n{tail}" if tail else ""))
                await asyncio.sleep(0.7)
        finally:
            try:
                os.unlink(script)
            except OSError:
                pass

    def recent_dirs(self, limit: int = 40) -> list[str]:
        """Directory suggestions: live sessions, recent Claude Code history, subdirectories of dir_roots."""
        seen: set[str] = set()
        out: list[str] = []

        def add(p) -> None:
            if isinstance(p, str) and p and p not in seen and os.path.isabs(p) and os.path.isdir(p):
                seen.add(p)
                out.append(p)

        for m in sorted(self.sessions.values(), key=lambda m: -(m.get("statusAt") or 0)):
            add(m.get("cwd"))
        for d in self.claude_dirs():
            try:
                with open(os.path.join(d, "history.jsonl"), "rb") as f:
                    f.seek(0, 2)
                    f.seek(max(0, f.tell() - 2_000_000))
                    lines = f.read().split(b"\n")[1:]
            except OSError:
                continue
            for line in reversed(lines):
                if len(out) >= limit // 2:
                    break
                try:
                    rec = json.loads(line)
                except ValueError:
                    continue
                if isinstance(rec, dict):
                    add(rec.get("project"))
        for d in self.antigravity_dirs():
            for p in antigravity.recent_workspaces(d, limit=20):
                add(p)
        for root in self.cfg.dir_root_paths:
            try:
                entries = sorted(os.scandir(root), key=lambda e: e.name)
            except OSError:
                continue
            for e in entries:
                if e.is_dir() and not e.name.startswith("."):
                    add(e.path)
        return out[:80]

    def display_name(self) -> str:
        return device_name.computer_name(self.cfg.display_name)

    def machine_id(self) -> str:
        return self.cfg.machine_id or machine_id_from(socket.gethostname() or "")

    # ---------- main loop ----------
    async def _writer(self, ws, q: asyncio.Queue) -> None:
        try:
            while True:
                await ws.send(await q.get())
        except websockets.ConnectionClosed:
            pass

    async def run_ws(self, url: str) -> None:
        backoff = 1
        kwargs = dict(additional_headers={"Authorization": f"Bearer {self.token}"},
                      user_agent_header=f"tentacle-console-agent/{__version__}", max_size=None,
                      ping_interval=20, ping_timeout=20, open_timeout=20)
        if not self.cfg.use_system_proxy:
            kwargs["proxy"] = None
        while True:
            writer = None
            try:
                async with connect(url, **kwargs) as ws:
                    log.info("connected to %s", url)
                    backoff = 1
                    self.out = asyncio.Queue()
                    writer = asyncio.ensure_future(self._writer(ws, self.out))
                    self.post({"t": "hello", "name": self.display_name(), "machine": self.machine_id(),
                               "os": device_name.os_kind(), "version": __version__})
                    self.flush_list()
                    async for raw in ws:
                        try:
                            msg = json.loads(raw)
                        except ValueError:
                            continue
                        if isinstance(msg, dict):
                            asyncio.ensure_future(self.handle(msg))
            except websockets.InvalidStatus as e:
                code = e.response.status_code
                log.warning("relay refused the connection (HTTP %s)%s", code,
                            ": check the agent token" if code in (401, 403) else "")
            except (OSError, websockets.WebSocketException, asyncio.TimeoutError) as e:
                log.warning("relay connection: %s", e)
            finally:
                self.out = None
                if writer:
                    writer.cancel()
            await asyncio.sleep(backoff)
            backoff = min(backoff * 2, 60)

    async def periodic(self) -> None:
        n = 0
        while True:
            await asyncio.sleep(SWEEP_SEC)
            n += 1
            self.sweep()
            self.scan_codex()
            if self.cfg.antigravity_dirs:
                self.scan_antigravity()
            if n % (RESCAN_SEC // SWEEP_SEC) == 0:
                self.scan_all()

    def refresh_titles(self) -> None:
        for meta in self.sessions.values():
            tr = self.transcripts.get(meta.get("path"))
            self.refresh_meta(meta, tr)
        self.mark_list_dirty()

    def title_screens(self, snapshots):
        for meta, events in snapshots:
            target = self.tmux.pane(meta["pid"])
            if target:
                screen = self.tmux.capture(target[0], target[1])
                if screen:
                    events.append({"k": "terminal", "text": screen})
        return snapshots

    async def titles_loop(self) -> None:
        if not self.cfg.title_command and not self.cfg.tab_titles_command:
            return
        while True:
            snapshots = [(dict(m), list(self.transcripts[m["path"]].events)
                          if m.get("path") in self.transcripts else []) for m in self.sessions.values()]
            if self.cfg.tab_titles_command:
                try:
                    await asyncio.to_thread(self.titles.read_tabs, self.cfg.tab_titles_command, snapshots)
                    snapshots = await asyncio.to_thread(self.title_screens, snapshots)
                    self.titles.bind(snapshots)
                except (OSError, ValueError, subprocess.SubprocessError):
                    log.warning("Could not refresh terminal tab labels")
            self.refresh_titles()
            for meta, events in snapshots:
                sid = self.titles.identity(meta)
                if time.monotonic() < self.titles.retry_at.get(sid, 0):
                    continue
                try:
                    await asyncio.to_thread(self.titles.generate, self.cfg.title_command, meta, events, meta.get("title"))
                except (OSError, ValueError, subprocess.SubprocessError):
                    self.titles.retry_at[sid] = time.monotonic() + 300
                    log.warning("Could not generate a short session title")
                self.refresh_titles()
            try:
                await asyncio.to_thread(self.titles.save)
            except OSError:
                log.warning("Could not save session title cache")
            await asyncio.sleep(20)

    def start(self) -> None:
        self.loop = asyncio.get_running_loop()
        self.loop.add_reader(self.ino.fd, self.on_inotify)
        self.scan_all()
        dirs = self.claude_dirs() + self.antigravity_dirs()
        log.info("%d live sessions in %s", len(self.sessions), ", ".join(dirs) or "(no config dirs)")

    async def main(self, url: str) -> None:
        self.start()
        await asyncio.gather(self.run_ws(url), self.periodic(), self.agents_loop(), self.titles_loop())
