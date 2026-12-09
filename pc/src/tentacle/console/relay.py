"""`tentacle console relay`: serves the web console, handles its password login
and forwards messages between logged-in browsers and the console agents, one
per computer. The sessions of every connected computer are merged into one
list; each session key carries its computer's id (`<machine>:<agent key>`).

It stores no session content: the session list and in-flight messages live in
memory only. On disk it keeps <state_dir>/logins.json (sha256 of each login
cookie and its expiry). The password hash and the agent token's sha256 come
from the config.

Browser <-> relay: `<base>ws` (login cookie + same-origin check).
Agent  <-> relay: `<base>agent` (Authorization: Bearer <agent token>).
HTTP: `<base>api/login` (GET, password in the X-Console-Password header,
base64 of UTF-8), `<base>api/logout` (GET, X-Console-Logout: 1), `<base>api/me`
and the static files of the web page.
"""
from __future__ import annotations

import asyncio
import base64
import binascii
import hashlib
import hmac
import ipaddress
import json
import logging
import mimetypes
import re
import secrets
import signal
import time
from http import HTTPStatus
from pathlib import Path
from urllib.parse import quote, unquote, urlsplit

from websockets.asyncio.server import serve
from websockets.datastructures import Headers
from websockets.exceptions import ConnectionClosed
from websockets.http11 import Response

from ..config import MACHINE_ID_RE
from .auth import Logins, RateLimit, token_matches, verify_password

log = logging.getLogger("tentacle.console.relay")
OS_KINDS = ("wsl", "linux", "macos", "windows")   # optional `os` of an agent's hello

WEB_ROOT = Path(__file__).resolve().parent / "web"
COOKIE = "tcs"
COOKIE_RE = re.compile(r"(?:^|;\s*)" + COOKIE + r"=([A-Za-z0-9_-]{20,})")
OPS = ("history", "send", "recall", "flush", "retry", "dismiss", "force", "detail", "dirs", "spawn", "kill")
MAX_ATTACH = 10
MAX_WS_MESSAGE = 64 * 1024 * 1024
SEC_HEADERS = {
    "X-Robots-Tag": "noindex, nofollow",
    "X-Content-Type-Options": "nosniff",
    "Referrer-Policy": "same-origin",
    "X-Frame-Options": "DENY",
    "Content-Security-Policy": (
        "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: https:; "
        "font-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"),
}
CONTENT_TYPES = {
    ".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8",
    ".css": "text/css; charset=utf-8", ".json": "application/json", ".woff2": "font/woff2",
    ".woff": "font/woff", ".ttf": "font/ttf", ".svg": "image/svg+xml", ".png": "image/png",
    ".md": "text/plain; charset=utf-8", ".txt": "text/plain; charset=utf-8",
}
PAGE_CSP = ("sandbox allow-scripts allow-popups allow-popups-to-escape-sandbox allow-forms allow-modals "
            "allow-downloads")
PAGE_TTL_MS = 7 * 86400 * 1000
PAGE_TOKEN_RE = re.compile(r"^~([0-9a-z]{1,12})\.([A-Za-z0-9_-]{22})$")
OFFLINE = "The console agent on the computer is offline (computer off, asleep or disconnected)."
OFFLINE_NAMED = "{name} is offline (computer off, asleep or its console agent disconnected)."


def _response(status: int, body: bytes, content_type: str, extra: dict | None = None) -> Response:
    headers = Headers()
    for k, v in {**SEC_HEADERS, **(extra or {})}.items():
        headers[k] = v
    headers["Content-Type"] = content_type
    headers["Content-Length"] = str(len(body))
    headers["Connection"] = "close"
    return Response(status, HTTPStatus(status).phrase, headers, body)


def _json(status: int, obj, extra: dict | None = None) -> Response:
    return _response(status, json.dumps(obj, ensure_ascii=False).encode(), "application/json; charset=utf-8",
                     {"Cache-Control": "no-store", **(extra or {})})


def _text(status: int, text: str) -> Response:
    return _response(status, text.encode(), "text/plain; charset=utf-8", {"Cache-Control": "no-store"})


class Peer:
    """One WebSocket with an ordered outgoing queue (events must reach a page before the list that refers to them)."""

    def __init__(self, ws):
        self.ws = ws
        self.queue: asyncio.Queue[str] = asyncio.Queue()
        self.subs: set[str] = set()
        self.task = asyncio.ensure_future(self._writer())

    def send(self, obj) -> None:
        self.queue.put_nowait(obj if isinstance(obj, str) else json.dumps(obj, ensure_ascii=False))

    async def _writer(self) -> None:
        try:
            while True:
                await self.ws.send(await self.queue.get())
        except ConnectionClosed:
            pass

    def close(self) -> None:
        self.task.cancel()


class Machine:
    """One connected console agent, i.e. one computer. Its id is set by its first message: the `machine`
    of its `hello`, else the relay's `legacy_machine_id` (older agents send no id or no hello at all)."""

    def __init__(self, peer: Peer):
        self.peer = peer
        self.id: str | None = None
        self.name = ""
        self.os = ""                # "wsl" | "linux" | "macos" | "windows"; "" from older agents
        self.since = _now_ms()
        self.sessions: list = []


def key_out(mid: str, key) -> str:
    return f"{mid}:{key}"


def key_in(key: str) -> tuple[str, str]:
    """A page's session key `<machine id>:<agent key>` → (machine id, agent key); ("", key) without a prefix."""
    mid, sep, raw = key.partition(":")
    return (mid, raw) if sep else ("", key)


class Relay:
    def __init__(self, cfg, state_dir: Path, web_root: Path = WEB_ROOT):
        self.cfg = cfg
        self.base = cfg.base_path
        self.web_root = web_root.resolve()
        self.logins = Logins(state_dir, cfg.login_days)
        self.limit = RateLimit()
        self.max_b64 = cfg.max_upload_mb * 1024 * 1024 * 4 // 3 + 4096
        self.browsers: set[Peer] = set()
        self.machines: dict[str, Machine] = {}   # connected agents by machine id
        self.names: dict[str, str] = {}          # machine id -> last display name, for offline messages
        self.pending: dict[str, tuple[Peer, object, asyncio.TimerHandle, str, str]] = {}  # fid -> (page, rid, timer, machine, op)
        self.static: dict[str, tuple[bytes, str, str]] = {}
        self.web_version: str | None = None
        self.server = None
        self.pages_dir = Path(cfg.pages_dir).expanduser().resolve() if cfg.pages_dir else None
        self.page_key = hashlib.sha256(("tentacle-console-pages:" + cfg.password_hash).encode()).digest()

    # ---------- HTTP ----------
    @staticmethod
    def _cookie(headers) -> str | None:
        m = COOKIE_RE.search(headers.get("Cookie", "") or "")
        return m.group(1) if m else None

    def _authed(self, headers) -> bool:
        return self.logins.valid(self._cookie(headers))

    @staticmethod
    def _same_origin(headers) -> bool:
        origin = headers.get("Origin")
        if origin is None:
            return True   # non-browser native client (browsers always send Origin on WebSocket upgrades)
        hosts = {h.strip().lower() for h in (headers.get("Host"), headers.get("X-Forwarded-Host")) if h}
        try:
            netloc = urlsplit(origin).netloc.lower()
        except ValueError:
            return False
        return bool(origin) and netloc in hosts

    @staticmethod
    def _client_ip(connection, headers) -> str:
        try:
            peer = connection.remote_address[0]
        except (TypeError, IndexError):
            peer = "?"
        try:
            loopback = ipaddress.ip_address(peer).is_loopback
        except ValueError:
            loopback = False
        if loopback:
            fwd = headers.get("X-Real-IP") or (headers.get("X-Forwarded-For") or "").split(",")[0].strip()
            if fwd:
                return fwd
        return peer

    def _cookie_header(self, value: str, max_age: int, headers) -> str:
        secure = (headers.get("X-Forwarded-Proto") or "").lower() == "https"
        return (f"{COOKIE}={value}; Path={self.base}; Max-Age={max_age}; HttpOnly; SameSite=Lax"
                + ("; Secure" if secure else ""))

    async def process_request(self, connection, request):
        headers = request.headers
        path = urlsplit(request.path).path
        base = self.base
        if path == base + "agent":
            auth = headers.get("Authorization") or ""
            tok = auth[7:] if auth.startswith("Bearer ") else ""
            if not token_matches(tok, self.cfg.agent_token_sha256):
                log.warning("agent rejected from %s", self._client_ip(connection, headers))
                return _text(403, "forbidden")
            return None
        if path == base + "ws":
            if not self._authed(headers) or not self._same_origin(headers):
                return _text(403, "forbidden")
            return None
        if path == base + "api/login":
            return await self._login(connection, headers)
        if path == base + "api/logout":
            if headers.get("X-Console-Logout") != "1":
                return _text(400, "bad request")
            self.logins.revoke(self._cookie(headers))
            return _json(200, {"ok": True}, {"Set-Cookie": self._cookie_header("", 0, headers)})
        if path == base + "api/me":
            return _json(200, {"authed": self._authed(headers)})
        if self.pages_dir and path.startswith(base + "pages/"):
            return self._page(path, request.path, headers)
        if base != "/" and path == base.rstrip("/"):
            return _response(301, b"", "text/plain", {"Location": base})
        if path.startswith(base):
            return self._static(path[len(base):] or "index.html", headers)
        return _text(404, "not found")

    async def _login(self, connection, headers) -> Response:
        raw = headers.get("X-Console-Password")
        if raw is None:
            return _json(400, {"ok": False, "error": "Bad request."})
        if not self.cfg.password_hash:
            return _json(503, {"ok": False, "error": "No password is set on the relay (console.relay.password_hash)."})
        ip = self._client_ip(connection, headers)
        if self.limit.limited(ip):
            return _json(429, {"ok": False, "error": "Too many attempts; try again later."})
        try:
            password = base64.b64decode(raw, validate=True).decode()
        except (binascii.Error, ValueError, UnicodeDecodeError):
            password = None
        ok = password is not None and len(password) < 200 and await asyncio.to_thread(
            verify_password, password, self.cfg.password_hash)
        if not ok:
            self.limit.fail(ip)
            log.info("login failed from %s", ip)
            return _json(401, {"ok": False, "error": "Wrong password."})
        cookie = self.logins.create()
        log.info("login from %s", ip)
        return _json(200, {"ok": True}, {"Set-Cookie": self._cookie_header(cookie, self.cfg.login_days * 86400, headers)})

    # ---------- display pages ----------
    # Pages run sandboxed (an opaque origin): their sub-resource requests do not carry the login
    # cookie. A logged-in visitor is therefore redirected to <base>pages/~<expiry>.<signature>/<name>/…,
    # and relative sub-resources carry that token. It is valid for one page name for 7 days.
    def _page_sig(self, name: str, exp: str) -> str:
        mac = hmac.new(self.page_key, f"{exp}/{name}".encode(), hashlib.sha256).digest()
        return base64.urlsafe_b64encode(mac).decode()[:22]

    def page_token(self, name: str, now_ms: int | None = None) -> str:
        exp = _b36((now_ms or _now_ms()) + PAGE_TTL_MS)
        return f"~{exp}.{self._page_sig(name, exp)}"

    def page_token_ok(self, tok: str, name: str) -> bool:
        m = PAGE_TOKEN_RE.match(tok)
        if not m or int(m.group(1), 36) < _now_ms():
            return False
        return hmac.compare_digest(m.group(2), self._page_sig(name, m.group(1)))

    def _page(self, path: str, raw_path: str, headers) -> Response:
        base = self.base
        rest = unquote(path[len(base + "pages/"):])
        tok, rel = "", rest
        if rest.startswith("~"):
            tok, _, rel = rest.partition("/")
        name = rel.split("/")[0]
        if not name or name.startswith(".") or "\0" in rel or "\\" in rel:
            return _text(404, "not found")
        query = urlsplit(raw_path).query
        if not tok or not self.page_token_ok(tok, name):
            if not self._authed(headers):
                nxt = quote(f"{base}pages/{rel}", safe="/")
                return _response(302, b"", "text/plain", {"Location": f"{base}?next={nxt}"})
            loc = f"{base}pages/{self.page_token(name)}/{quote(rel, safe='/')}" + (f"?{query}" if query else "")
            return _response(302, b"", "text/plain", {"Location": loc})
        if any(part in ("..", ".") or part.startswith(".") for part in rel.split("/") if part):
            return _text(404, "not found")
        p = (self.pages_dir / rel).resolve()
        if not p.is_relative_to(self.pages_dir):
            return _text(404, "not found")
        if p.is_dir():
            if not path.endswith("/"):
                return _response(301, b"", "text/plain", {"Location": path + "/"})
            p = p / "index.html"
        elif not p.exists() and "." not in rel.rsplit("/", 1)[-1]:
            p = p.with_name(p.name + ".html")
        if not p.is_file() or not p.resolve().is_relative_to(self.pages_dir):
            return _text(404, "not found")
        ctype = CONTENT_TYPES.get(p.suffix.lower()) or mimetypes.guess_type(p.name)[0] or "application/octet-stream"
        return _response(200, p.read_bytes(), ctype, {"Content-Security-Policy": PAGE_CSP,
                                                      "Cache-Control": "private, no-cache"})

    def _versioned(self, html: bytes) -> bytes:
        """Point index.html at app.js/app.css with a content hash in the query, so a CDN or browser
        that caches scripts for hours (ignoring no-cache) still picks up a new version at once, and
        stamp the page with the version of the whole page (see `_web_version`)."""
        for name in ("app.js", "app.css"):
            f = self.web_root / name
            if f.is_file():
                v = hashlib.sha256(f.read_bytes()).hexdigest()[:12]
                html = html.replace(f'"{name}"'.encode(), f'"{name}?v={v}"'.encode())
        return html.replace(b'name="tentacle-web" content=""',
                            f'name="tentacle-web" content="{self._web_version()}"'.encode())

    def _web_version(self) -> str:
        """A hash of index.html, app.js and app.css. A page left open across a relay upgrade keeps
        running its old script after the WebSocket reconnects; the `agent` status carries this so
        the page can notice and reload."""
        if self.web_version is None:
            h = hashlib.sha256()
            for name in ("index.html", "app.js", "app.css"):
                f = self.web_root / name
                h.update(name.encode() + b"\0" + (f.read_bytes() if f.is_file() else b"") + b"\0")
            self.web_version = h.hexdigest()[:12]
        return self.web_version

    def _static(self, rel: str, headers) -> Response:
        if "\\" in rel or "\0" in rel or any(part in ("", ".", "..") or part.startswith(".")
                                             for part in rel.split("/")):
            return _text(404, "not found")
        hit = self.static.get(rel)
        if hit is None:
            p = (self.web_root / rel).resolve()
            if p.is_dir():
                p = p / "index.html"
            if not p.is_relative_to(self.web_root) or not p.is_file():
                return _text(404, "not found")
            body = p.read_bytes()
            if rel == "index.html":
                body = self._versioned(body)
            etag = '"' + hashlib.sha256(body).hexdigest()[:20] + '"'
            hit = (body, etag, CONTENT_TYPES.get(p.suffix.lower(), "application/octet-stream"))
            self.static[rel] = hit
        body, etag, ctype = hit
        cache = "public, max-age=31536000, immutable" if rel.startswith("vendor/") else "no-cache"
        if headers.get("If-None-Match") == etag:
            return _response(304, b"", ctype, {"ETag": etag, "Cache-Control": cache})
        return _response(200, body, ctype, {"ETag": etag, "Cache-Control": cache})

    # ---------- WebSocket ----------
    async def handler(self, ws) -> None:
        path = urlsplit(ws.request.path).path
        if path == self.base + "agent":
            await self._run_agent(ws)
        else:
            await self._run_browser(ws)

    def _online(self) -> list[Machine]:
        return sorted(self.machines.values(), key=lambda m: (m.name.lower(), m.id))

    def _agent_status(self) -> dict:
        """`machines` lists the connected computers; `online`/`since`/`name` summarise them."""
        online = self._online()
        return {"t": "agent", "online": bool(online), "since": max((m.since for m in online), default=0),
                "name": " · ".join(m.name for m in online),
                "machines": [{"id": m.id, "name": m.name, "since": m.since, "os": m.os} for m in online],
                "web": self._web_version()}

    def _sessions(self) -> dict:
        out = []
        for m in self._online():
            out += m.sessions
        return {"t": "sessions", "list": out}

    def _broadcast(self, obj, only=None) -> None:
        s = json.dumps(obj, ensure_ascii=False)
        for b in list(self.browsers):
            if only is None or only(b):
                b.send(s)

    def _push_subs(self) -> None:
        subs = [key_in(k) for b in self.browsers for k in b.subs]
        for m in self.machines.values():
            m.peer.send({"t": "subs", "keys": sorted({raw for mid, raw in subs if mid == m.id})})

    def _register(self, m: Machine, mid: str, name: str) -> None:
        m.id, m.name = mid, name or mid
        old = self.machines.get(mid)
        self.machines[mid] = m
        self.names[mid] = m.name
        if old is not None:       # the same computer reconnected (or two agents share an id): newest wins
            log.warning("agent %s replaced an existing connection with the same machine id", mid)
            self._fail_pending(mid, "The console agent reconnected.")
            asyncio.ensure_future(old.peer.ws.close(4000, "replaced"))
        log.info("agent connected: %s (%s)", mid, m.name)
        self._broadcast(self._agent_status())
        self._broadcast(self._sessions())
        self._push_subs()

    async def _run_agent(self, ws) -> None:
        m = Machine(Peer(ws))
        try:
            async for raw in ws:
                if isinstance(raw, str):
                    self._on_agent(m, raw)
        except ConnectionClosed:
            pass
        finally:
            m.peer.close()
            if m.id is not None and self.machines.get(m.id) is m:
                del self.machines[m.id]
                self._fail_pending(m.id, f"The console agent on {m.name} disconnected.")
                self._broadcast(self._agent_status())
                self._broadcast(self._sessions())
                log.info("agent disconnected: %s", m.id)

    async def _run_browser(self, ws) -> None:
        b = Peer(ws)
        self.browsers.add(b)
        b.send(self._agent_status())
        b.send(self._sessions())
        try:
            async for raw in ws:
                if isinstance(raw, str):
                    self._on_browser(b, raw)
        except ConnectionClosed:
            pass
        finally:
            self.browsers.discard(b)
            b.close()
            self._push_subs()

    def _offline(self, mid: str | None) -> str:
        name = self.names.get(mid or "")
        return OFFLINE_NAMED.format(name=name) if name else OFFLINE

    def _on_browser(self, b: Peer, raw: str) -> None:
        try:
            m = json.loads(raw)
        except ValueError:
            return
        if not isinstance(m, dict):
            return
        t = m.get("t")
        if t == "sub":
            keys = m.get("keys") if isinstance(m.get("keys"), list) else []
            b.subs = {str(k) for k in keys[:20]}
            self._push_subs()
            return
        if t == "ping":
            b.send({"t": "reply", "rid": m.get("rid"), "ok": True, "data": {}})
            return
        op = m.get("op")
        if t != "req" or op not in OPS:
            return
        rid = m.get("rid")
        # Which computer: the prefix of the session key; dirs/spawn name it in `machine`, which may be
        # left out while exactly one computer is connected.
        raw_key = ""
        if op in ("dirs", "spawn"):
            mid = str(m.get("machine") or "")
            if not mid and len(self.machines) > 1:
                b.send({"t": "reply", "rid": rid, "ok": False, "error": "Choose a computer first."})
                return
            if not mid and self.machines:
                mid = next(iter(self.machines))
        else:
            mid, raw_key = key_in(str(m.get("key")))
        agent = self.machines.get(mid)
        if agent is None:
            b.send({"t": "reply", "rid": rid, "ok": False, "transient": True, "error": self._offline(mid)})
            return

        def pick(a):
            if not isinstance(a, list) or not a:
                return None
            return [{"name": str(x.get("name") or "")[:200], "data": x["data"]}
                    for x in a[:MAX_ATTACH] if isinstance(x, dict) and isinstance(x.get("data"), str)]

        images = pick(m.get("images")) if op == "send" else None
        files = pick(m.get("files")) if op == "send" else None
        b64 = sum(len(x["data"]) for x in (images or []) + (files or []))
        if b64 > self.max_b64:
            b.send({"t": "reply", "rid": rid, "ok": False,
                    "error": f"Images and files are too large together (at most about {self.cfg.max_upload_mb} MB)."})
            return
        fid = secrets.token_hex(8)
        timeout = 70 if op == "spawn" else 30 + b64 / 50_000   # spawn waits for Claude Code to start; ~50 KB/s for uploads
        loop = asyncio.get_running_loop()
        timer = loop.call_later(timeout, self._timeout, fid)
        self.pending[fid] = (b, rid, timer, agent.id, op)
        fwd = {"t": "req", "id": fid, "op": op, "key": raw_key if op not in ("dirs", "spawn") else str(m.get("key"))}
        if op == "history":
            before = m.get("before")
            fwd.update(before=before if isinstance(before, int) else None,
                       turns=min(_int(m.get("turns"), 20) or 20, 200))
        elif op == "detail":
            seqs = m.get("seqs") if isinstance(m.get("seqs"), list) else []
            fwd["seqs"] = [_int(x, -1) for x in seqs[:50]]
        elif op == "spawn":
            fwd.update(account=str(m.get("account") or "")[:100], cwd=str(m.get("cwd") or "")[:1000],
                       text=str(m.get("text") or "")[:100_000],
                       resume=str(m.get("resume") or "")[:100],
                       mode="window" if m.get("mode") == "window" else "background")
        elif op == "send":
            fwd.update(cid=str(m.get("cid") or "")[:64], text=str(m.get("text") or "")[:500_000])
            if images:
                fwd["images"] = images
            if files:
                fwd["files"] = files
        elif op in ("recall", "flush", "retry", "dismiss", "force"):
            fwd["cid"] = str(m.get("cid") or "")[:64]
        agent.peer.send(fwd)

    def _timeout(self, fid: str) -> None:
        p = self.pending.pop(fid, None)
        if p:
            p[0].send({"t": "reply", "rid": p[1], "ok": False, "transient": True,
                       "error": "The console agent did not answer."})

    def _on_agent(self, m: Machine, raw: str) -> None:
        try:
            msg = json.loads(raw)
        except ValueError:
            return
        if not isinstance(msg, dict):
            return
        t = msg.get("t")
        if m.id is None:
            name = msg.get("name") if t == "hello" else None
            name = " ".join(name.split())[:80] if isinstance(name, str) else ""
            mid = msg.get("machine") if t == "hello" else None
            mid = mid if isinstance(mid, str) and MACHINE_ID_RE.match(mid) else self.cfg.legacy_machine_id
            kind = msg.get("os") if t == "hello" else None
            m.os = kind if kind in OS_KINDS else ""
            self._register(m, mid, name)
        if t == "hello":
            return
        mid = m.id
        if self.machines.get(mid) is not m:
            return                  # replaced by a newer connection of the same computer
        if t == "sessions":
            raw_list = msg.get("list") if isinstance(msg.get("list"), list) else []
            m.sessions = [{**s, "key": key_out(mid, s.get("key")), "machine": mid, "host": m.name}
                          for s in raw_list if isinstance(s, dict)]
            self._broadcast(self._sessions())
        elif t in ("events", "pending", "agents", "usage"):
            key = key_out(mid, msg.get("key"))
            field = {"events": "events", "pending": "items", "agents": "agents", "usage": "usage"}[t]
            body = {"t": t, "key": key, field: msg.get(field)}
            if t == "agents":
                body["now"] = msg.get("now")
            self._broadcast(body, lambda b: key in b.subs)
        elif t == "notify":
            ts = msg.get("ts")
            body = {
                "t": "notify",
                "key": key_out(mid, msg.get("key")),
                "machine": mid,
                "machineName": m.name,
                "sid": msg.get("sid"),
                "title": str(msg.get("title") or "")[:200],
                "account": str(msg.get("account") or "")[:100],
                "cwd": str(msg.get("cwd") or "")[:1000],
                "preview": str(msg.get("preview") or "")[:200],
                "ts": ts if isinstance(ts, int) and not isinstance(ts, bool) else _now_ms(),
            }
            self._broadcast(body)
        elif t == "reply":
            p = self.pending.get(str(msg.get("id")))
            if p and p[3] == mid:
                del self.pending[str(msg.get("id"))]
                p[2].cancel()
                data = msg.get("data")
                if p[4] == "spawn" and isinstance(data, dict) and data.get("key") is not None:
                    data = {**data, "key": key_out(mid, data["key"]), "machine": mid}
                p[0].send({"t": "reply", "rid": p[1], "ok": bool(msg.get("ok")), "data": data,
                           "error": msg.get("error")})

    def _fail_pending(self, mid: str, error: str) -> None:
        for fid, (b, rid, timer, pmid, _op) in list(self.pending.items()):
            if pmid != mid:
                continue
            timer.cancel()
            b.send({"t": "reply", "rid": rid, "ok": False, "transient": True, "error": error})
            del self.pending[fid]

    # ---------- lifecycle ----------
    async def start(self, host: str, port: int):
        self.server = await serve(self.handler, host, port, process_request=self.process_request,
                                  max_size=MAX_WS_MESSAGE, ping_interval=20, ping_timeout=20,
                                  server_header=None)
        return self.server

    def bound_port(self) -> int:
        return next(iter(self.server.sockets)).getsockname()[1]

    async def close(self) -> None:
        if self.server:
            self.server.close()
            await self.server.wait_closed()


def _now_ms() -> int:
    return int(time.time() * 1000)


def _b36(n: int) -> str:
    digits = "0123456789abcdefghijklmnopqrstuvwxyz"
    out = ""
    while n:
        n, r = divmod(n, 36)
        out = digits[r] + out
    return out or "0"


def _int(v, default: int) -> int:
    if isinstance(v, bool):
        return default
    try:
        return int(v)
    except (TypeError, ValueError):
        return default


async def run(cfg, state_dir: Path) -> None:
    relay = Relay(cfg, state_dir)
    await relay.start(cfg.host, cfg.port)
    log.info("console relay listening on %s:%d%s", cfg.host, relay.bound_port(), cfg.base_path)
    if not cfg.password_hash:
        log.warning("no password_hash configured: nobody can log in (run `tentacle console password`)")
    if not cfg.agent_token_sha256:
        log.warning("no agent_token_sha256 configured: no agent can connect (run `tentacle console token`)")
    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, stop.set)
        except (NotImplementedError, RuntimeError):
            pass
    await stop.wait()
    await relay.close()
