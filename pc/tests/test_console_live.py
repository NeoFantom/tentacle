"""Relay + agent over real loopback WebSockets with a fake Claude Code session
and a fake tmux (needs the optional `websockets` package and Linux)."""
from __future__ import annotations

import asyncio
import base64
import json
import logging
import os
import re
import subprocess
import sys
import tempfile
import textwrap
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path

try:
    import websockets
    from websockets.asyncio.client import connect
except ImportError:  # optional extra not installed
    websockets = None

from tentacle import config
from tentacle.console import auth, procs

PASSWORD = "test-console-password"
TOKEN = "test-agent-token-0123456789"
PASSWORD_HASH = auth.hash_password(PASSWORD)


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class StubTmux:
    def __init__(self):
        self.sent: list[tuple[int, str]] = []
        self.bg_server = ("-L", "stub")

    def pane(self, pid):
        return ((), "%1", "main")

    def send(self, pid, text):
        self.sent.append((pid, text))

    def capture(self, server, target):
        return ""

    def answer_prompts(self, *args, **kwargs):
        return False


def _http(url: str, headers: dict | None = None):
    req = urllib.request.Request(url, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=5) as r:
            return r.status, dict(r.headers), r.read()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read()


@unittest.skipUnless(websockets is not None and sys.platform == "linux", "needs websockets and Linux")
class ConsoleLiveTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        logging.getLogger("tentacle.console").setLevel(logging.ERROR)
        self.addCleanup(logging.getLogger("tentacle.console").setLevel, logging.NOTSET)
        from tentacle.console.agent import Agent
        from tentacle.console.relay import Relay
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        # A process standing in for a running Claude Code session.
        self.child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"],
                                      stdin=subprocess.DEVNULL)
        self.addCleanup(self.child.wait)
        self.addCleanup(self.child.kill)
        claude = self.root / "claude-test"
        (claude / "sessions").mkdir(parents=True)
        self.cwd = str(self.root / "work")
        Path(self.cwd).mkdir()
        self.sid = "11111111-2222-3333-4444-555555555555"
        tdir = claude / "projects" / procs.encode_cwd(self.cwd)
        tdir.mkdir(parents=True)
        self.transcript = tdir / f"{self.sid}.jsonl"
        self.transcript.write_text(json.dumps({"type": "user", "timestamp": "2026-01-01T00:00:00Z",
                                               "message": {"content": "hello from the terminal"}}) + "\n")
        for _ in range(50):
            start = procs.proc_start(self.child.pid)
            if start:
                break
            time.sleep(0.02)
        (claude / "sessions" / f"{self.child.pid}.json").write_text(json.dumps({
            "pid": self.child.pid, "sessionId": self.sid, "cwd": self.cwd, "procStart": start,
            "status": "idle", "statusUpdatedAt": 1, "kind": "interactive", "entrypoint": "cli"}))
        pages = self.root / "pages" / "report"
        pages.mkdir(parents=True)
        (pages / "index.html").write_text("<img src=pic.png>")
        (pages / "pic.png").write_bytes(b"\x89PNG\r\n\x1a\n")
        self.relay_cfg = config.ConsoleRelayConfig(
            listen="127.0.0.1:0", base_path="/console/", password_hash=PASSWORD_HASH,
            agent_token_sha256=auth.sha256_hex(TOKEN), pages_dir=str(self.root / "pages"),
            legacy_machine_id="legacy")
        self.relay = Relay(self.relay_cfg, self.root / "state")
        await self.relay.start("127.0.0.1", 0)
        self.addAsyncCleanup(self.relay.close)
        self.port = self.relay.bound_port()
        self.base = f"http://127.0.0.1:{self.port}/console/"
        agent_cfg = config.ConsoleAgentConfig(relay_url=self.base, codex_dirs=[], claude_dirs=[str(self.root / "claude-*")],
                                              hold_s=0.3, display_name="  Test   box ",
                                              machine_id="test-box")
        self.tmux = StubTmux()
        self.claude_dir = claude
        self.agent = Agent(agent_cfg, TOKEN, str(self.root / "uploads"), tmux=self.tmux,
                           runtime_dir=str(self.root / "runtime"))
        self.agent_task = asyncio.ensure_future(self.agent.main(f"ws://127.0.0.1:{self.port}/console/agent"))

        async def stop_agent():
            self.agent_task.cancel()
            try:
                await self.agent_task
            except (asyncio.CancelledError, Exception):
                pass
            self.agent.ino.close()
        self.addAsyncCleanup(stop_agent)

    async def login(self) -> str:
        pw = base64.b64encode(PASSWORD.encode()).decode()
        status, headers, body = await asyncio.to_thread(_http, self.base + "api/login", {"X-Console-Password": pw})
        self.assertEqual(status, 200, body)
        cookie = headers["Set-Cookie"]
        self.assertIn("HttpOnly", cookie)
        self.assertIn("Path=/console/", cookie)
        self.assertNotIn("Secure", cookie)
        return cookie.split(";")[0]

    async def browser(self, cookie: str):
        ws = await connect(f"ws://127.0.0.1:{self.port}/console/ws",
                           additional_headers={"Cookie": cookie, "Origin": f"http://127.0.0.1:{self.port}"})
        self.addAsyncCleanup(ws.close)
        return ws

    async def next_msg(self, ws, pred, timeout=5.0):
        deadline = time.monotonic() + timeout
        while True:
            left = deadline - time.monotonic()
            if left <= 0:
                self.fail("timed out waiting for a message")
            m = json.loads(await asyncio.wait_for(ws.recv(), left))
            if pred(m):
                return m

    async def test_http_login_and_static(self):
        status, headers, body = await asyncio.to_thread(_http, self.base)
        self.assertEqual(status, 200)
        self.assertRegex(body, rb'src="app\.js\?v=[0-9a-f]{12}"')     # cache-busting asset URLs
        web = re.search(rb'<meta name="tentacle-web" content="([0-9a-f]{12})">', body)  # the page's version stamp
        self.assertIsNotNone(web)
        self.assertEqual(self.relay._web_version(), web.group(1).decode())
        self.assertIn("script-src 'self'", headers["Content-Security-Policy"])
        status, headers, _ = await asyncio.to_thread(_http, self.base + "app.js", {"If-None-Match": "x"})
        self.assertEqual(status, 200)
        status, _, _ = await asyncio.to_thread(_http, self.base + "app.js", {"If-None-Match": headers["ETag"]})
        self.assertEqual(status, 304)
        for bad in ("../relay.py", "vendor/../../relay.py", ".hidden", "missing.js"):
            status, _, _ = await asyncio.to_thread(_http, self.base + bad)
            self.assertEqual(status, 404, bad)
        status, _, body = await asyncio.to_thread(_http, f"http://127.0.0.1:{self.port}/console")
        self.assertEqual(status, 200)     # redirected to /console/
        self.assertIn(b"app.js", body)
        status, _, body = await asyncio.to_thread(_http, self.base + "api/me")
        self.assertEqual(json.loads(body), {"authed": False})
        wrong = base64.b64encode(b"nope").decode()
        status, _, body = await asyncio.to_thread(_http, self.base + "api/login", {"X-Console-Password": wrong})
        self.assertEqual((status, json.loads(body)["ok"]), (401, False))
        cookie = await self.login()
        status, _, body = await asyncio.to_thread(_http, self.base + "api/me", {"Cookie": cookie})
        self.assertEqual(json.loads(body), {"authed": True})
        status, _, _ = await asyncio.to_thread(_http, self.base + "api/logout", {"Cookie": cookie})
        self.assertEqual(status, 400)     # needs the explicit header
        status, _, _ = await asyncio.to_thread(_http, self.base + "api/logout",
                                               {"Cookie": cookie, "X-Console-Logout": "1"})
        self.assertEqual(status, 200)
        status, _, body = await asyncio.to_thread(_http, self.base + "api/me", {"Cookie": cookie})
        self.assertEqual(json.loads(body), {"authed": False})

    async def test_display_pages(self):
        noredirect = urllib.request.build_opener(_NoRedirect, urllib.request.ProxyHandler({}))

        def get(url, headers=None):
            try:
                with noredirect.open(urllib.request.Request(url, headers=headers or {}), timeout=5) as r:
                    return r.status, dict(r.headers), r.read()
            except urllib.error.HTTPError as e:
                return e.code, dict(e.headers), e.read()
        status, headers, _ = await asyncio.to_thread(get, self.base + "pages/report/")
        self.assertEqual((status, headers["Location"]), (302, "/console/?next=/console/pages/report/"))
        cookie = await self.login()
        status, headers, _ = await asyncio.to_thread(get, self.base + "pages/report/", {"Cookie": cookie})
        self.assertEqual(status, 302)
        loc = headers["Location"]
        self.assertRegex(loc, r"^/console/pages/~[0-9a-z]+\.[A-Za-z0-9_-]{22}/report/$")
        origin = f"http://127.0.0.1:{self.port}"
        status, headers, body = await asyncio.to_thread(get, origin + loc)       # no cookie needed now
        self.assertEqual((status, body), (200, b"<img src=pic.png>"))
        self.assertTrue(headers["Content-Security-Policy"].startswith("sandbox"))
        status, headers, _ = await asyncio.to_thread(get, origin + loc + "pic.png")
        self.assertEqual((status, headers["Content-Type"]), (200, "image/png"))
        tok = loc.split("/")[3]
        status, _, _ = await asyncio.to_thread(get, f"{origin}/console/pages/{tok}/other/")
        self.assertEqual(status, 302)                     # token is bound to one page name
        status, _, _ = await asyncio.to_thread(get, f"{origin}/console/pages/{tok}/report/../../x")
        self.assertIn(status, (302, 404))

    async def test_window_session_registers_by_marker(self):
        # The "terminal window" is a detached bash running the script; the launch command is a fake
        # Claude Code that registers itself in the test config dir and waits.
        fake = self.root / "fake_claude.py"
        fake.write_text(textwrap.dedent(f"""\
            import json, os, sys, time
            d = {str(self.claude_dir / "sessions")!r}
            stat = open(f"/proc/{{os.getpid()}}/stat").read()
            start = stat[stat.rindex(")") + 2:].split()[19]
            json.dump({{"pid": os.getpid(), "sessionId": "99999999-0000-0000-0000-000000000000", "cwd": os.getcwd(),
                       "procStart": start, "status": "idle", "kind": "interactive", "entrypoint": "cli"}},
                      open(os.path.join(d, f"{{os.getpid()}}.json"), "w"))
            time.sleep(30)
        """))
        self.agent.cfg.window_command = ["bash", "-c", "setsid bash $0 </dev/null >/dev/null 2>&1 &", "{script}"]
        self.agent.cfg.launch = [config.ConsoleLaunch("fake", f"exec {sys.executable} {fake}")]
        ws = await self.browser(await self.login())
        await ws.send(json.dumps({"t": "req", "op": "dirs", "rid": 1}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 1)
        self.assertTrue(r["data"]["window"])
        await ws.send(json.dumps({"t": "req", "op": "spawn", "rid": 2, "account": "fake", "cwd": self.cwd,
                                  "text": "", "mode": "window"}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 2, timeout=20)
        self.assertTrue(r["ok"], r)
        key = r["data"]["key"]
        self.assertTrue(key.startswith("test-box:"), key)      # the relay prefixes the computer's id
        meta = self.agent.sessions[key.split(":", 1)[1]]
        self.assertEqual(meta["cwd"], os.path.realpath(self.cwd))
        os.kill(meta["pid"], 9)
        self.assertEqual(os.listdir(self.root / "runtime"), [])

    async def test_codex_mutations_reject_changed_thread(self):
        from unittest.mock import patch
        await asyncio.sleep(0)
        meta = dict(self.agent.sessions[str(self.child.pid)])
        meta["agent"] = "codex"
        meta["exitWhy"] = None
        item = self.agent.outbox.add("stale-thread", meta["key"], "message", [], [])
        item["state"] = "sent"
        with patch("tentacle.console.codex.discover", return_value=[]):
            with self.assertRaisesRegex(RuntimeError, "active Codex terminal changed"):
                await self.agent.force(meta, item["cid"])
            with self.assertRaisesRegex(RuntimeError, "active Codex terminal changed"):
                await self.agent.exit_session(meta)
        self.assertIsNone(self.child.poll())

    async def test_resume_is_forwarded_to_agent(self):
        seen = []
        async def spawn(msg):
            seen.append(msg)
            return {"key": str(self.child.pid)}
        self.agent.spawn = spawn
        ws = await self.browser(await self.login())
        await ws.send(json.dumps({"t": "req", "op": "spawn", "rid": 88, "account": "Codex",
                                  "cwd": self.cwd, "resume": "thread-to-resume"}))
        reply = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m.get("rid") == 88)
        self.assertTrue(reply["ok"], reply)
        self.assertEqual(seen[0]["resume"], "thread-to-resume")

    async def test_websocket_auth(self):
        with self.assertRaises(websockets.InvalidStatus):
            await connect(f"ws://127.0.0.1:{self.port}/console/ws",
                          additional_headers={"Origin": f"http://127.0.0.1:{self.port}"})
        cookie = await self.login()
        with self.assertRaises(websockets.InvalidStatus):      # cross-site page
            await connect(f"ws://127.0.0.1:{self.port}/console/ws",
                          additional_headers={"Cookie": cookie, "Origin": "https://evil.example.com"})
        with self.assertRaises(websockets.InvalidStatus):
            await connect(f"ws://127.0.0.1:{self.port}/console/agent",
                          additional_headers={"Authorization": "Bearer wrong"})

    async def test_sessions_history_send_and_recall(self):
        ws = await self.browser(await self.login())
        key = f"test-box:{self.child.pid}"
        m = await self.next_msg(ws, lambda m: m.get("t") == "agent" and m.get("name"))
        self.assertEqual((m["online"], m["name"]), (True, "Test box"))
        self.assertEqual([(x["id"], x["name"]) for x in m["machines"]], [("test-box", "Test box")])
        self.assertRegex(m["web"], r"^[0-9a-f]{12}$")        # a page left open notices a relay upgrade
        m = await self.next_msg(ws, lambda m: m.get("t") == "sessions" and m["list"])
        s = m["list"][0]
        self.assertEqual((s["key"], s["cwd"], s["account"], s["via"]), (key, self.cwd, "claude-test", "tmux"))
        self.assertEqual((s["machine"], s["host"]), ("test-box", "Test box"))
        self.assertEqual(s["lastPrompt"], "hello from the terminal")
        self.assertIn("no terminal", s["exitWhy"])
        await ws.send(json.dumps({"t": "sub", "keys": [key]}))
        await ws.send(json.dumps({"t": "req", "op": "history", "rid": 1, "key": key, "before": None, "turns": 8}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 1)
        self.assertTrue(r["ok"], r)
        self.assertEqual(r["data"]["events"][0]["text"], "hello from the terminal")
        self.assertEqual(r["data"]["pending"], [])
        self.assertEqual(r["data"]["agents"], [])
        # A sub-agent starts: pushed to the page that views the session.
        sub = self.transcript.parent / self.sid / "subagents"
        sub.mkdir(parents=True)
        (sub / "agent-x1.meta.json").write_text(json.dumps({"description": "Check docs", "agentType": "Explore"}))
        (sub / "agent-x1.jsonl").write_text(json.dumps({"type": "assistant", "timestamp": "2026-01-01T00:00:01Z",
            "message": {"content": [{"type": "tool_use", "id": "t9", "name": "Read", "input": {"file_path": "/a"}}]}}) + "\n")
        m = await self.next_msg(ws, lambda m: m.get("t") == "agents" and m["agents"], timeout=8)
        self.assertEqual((m["agents"][0]["description"], m["agents"][0]["activity"], m["agents"][0]["running"]),
                         ("Check docs", "Read: /a", True))
        self.assertIsInstance(m["now"], int)

        png = base64.b64encode(b"\x89PNG\r\n\x1a\n" + b"\0" * 8).decode()
        await ws.send(json.dumps({"t": "req", "op": "send", "rid": 2, "key": key, "cid": "c-1",
                                  "text": "please look", "images": [{"name": "a.png", "data": png}]}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 2)
        self.assertEqual(r["data"]["item"]["state"], "hold")
        await self.next_msg(ws, lambda m: m.get("t") == "pending" and any(i["state"] == "sent" for i in m["items"]))
        self.assertEqual(len(self.tmux.sent), 1)
        pid, text = self.tmux.sent[0]
        self.assertEqual(pid, self.child.pid)
        self.assertTrue(text.startswith("please look\n\n(Images attached"))
        image_path = text.splitlines()[-1]
        self.assertTrue(Path(image_path).is_file())
        # Claude Code records the input: the bubble becomes a normal message.
        with self.transcript.open("a") as f:
            f.write(json.dumps({"type": "user", "message": {"content": text}}) + "\n")
        await self.next_msg(ws, lambda m: m.get("t") == "events" and m["events"][0]["k"] == "prompt")
        await self.next_msg(ws, lambda m: m.get("t") == "pending" and m["items"][0].get("final"))

        # Recall within the hold: never typed in.
        await ws.send(json.dumps({"t": "req", "op": "send", "rid": 3, "key": key, "cid": "c-2", "text": "oops"}))
        await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 3)
        await ws.send(json.dumps({"t": "req", "op": "recall", "rid": 4, "key": key, "cid": "c-2"}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 4)
        self.assertTrue(r["ok"], r)
        await asyncio.sleep(0.6)
        self.assertEqual(len(self.tmux.sent), 1)
        # A send for an unknown session fails plainly.
        await ws.send(json.dumps({"t": "req", "op": "send", "rid": 5, "key": "test-box:999999", "cid": "c-3", "text": "x"}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 5)
        self.assertFalse(r["ok"])
        self.assertIn("no longer running", r["error"])
        # The session process ends: it leaves the list.
        self.child.kill()
        await self.next_msg(ws, lambda m: m.get("t") == "sessions" and not m["list"])

    async def fake_agent(self, hello: dict | None, sessions: list):
        """Another computer: a bare WebSocket speaking the agent protocol (no hello, like the oldest agents)."""
        ws = await connect(f"ws://127.0.0.1:{self.port}/console/agent",
                           additional_headers={"Authorization": f"Bearer {TOKEN}"})
        self.addAsyncCleanup(ws.close)
        if hello is not None:
            await ws.send(json.dumps({"t": "hello", **hello}))
        await ws.send(json.dumps({"t": "sessions", "list": sessions}))
        return ws

    async def test_several_computers(self):
        ws = await self.browser(await self.login())
        mine = f"test-box:{self.child.pid}"
        await self.next_msg(ws, lambda m: m.get("t") == "sessions" and any(s["key"] == mine for s in m["list"]))
        other = await self.fake_agent({"name": "Other PC", "machine": "other-pc", "os": "macos"},
                                      [{"key": "42", "pid": 42, "cwd": "/w", "via": "tmux"}])
        m = await self.next_msg(ws, lambda m: m.get("t") == "agent" and len(m.get("machines", [])) == 2)
        self.assertEqual(m["name"], "Other PC · Test box")
        self.assertEqual([x["id"] for x in m["machines"]], ["other-pc", "test-box"])
        # Each computer's operating system, as its agent reports it (the real agent detects its own).
        self.assertEqual(m["machines"][0]["os"], "macos")
        self.assertIn(m["machines"][1]["os"], ("linux", "wsl"))
        m = await self.next_msg(ws, lambda m: m.get("t") == "sessions" and len(m["list"]) == 2)
        self.assertEqual({s["key"]: s["host"] for s in m["list"]}, {mine: "Test box", "other-pc:42": "Other PC"})
        # Each computer is told only its own subscribed keys, without the prefix.
        sub = json.loads(await asyncio.wait_for(other.recv(), 5))
        self.assertEqual(sub, {"t": "subs", "keys": []})          # pushed when it connected
        await ws.send(json.dumps({"t": "sub", "keys": [mine, "other-pc:42"]}))
        sub = json.loads(await asyncio.wait_for(other.recv(), 5))
        self.assertEqual(sub, {"t": "subs", "keys": ["42"]})
        # Requests go to the computer named in the key; replies and pushes come back prefixed.
        await ws.send(json.dumps({"t": "req", "op": "history", "rid": 7, "key": "other-pc:42", "before": None}))
        req = json.loads(await asyncio.wait_for(other.recv(), 5))
        self.assertEqual((req["op"], req["key"]), ("history", "42"))
        await other.send(json.dumps({"t": "events", "key": "42", "events": [{"k": "text", "text": "hi"}]}))
        m = await self.next_msg(ws, lambda m: m.get("t") == "events")
        self.assertEqual(m["key"], "other-pc:42")
        await other.send(json.dumps({"t": "reply", "id": req["id"], "ok": True, "data": {"events": []}}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 7)
        self.assertTrue(r["ok"])
        # dirs/spawn name the computer; without it the relay cannot choose between two.
        await ws.send(json.dumps({"t": "req", "op": "dirs", "rid": 8}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 8)
        self.assertEqual((r["ok"], r.get("transient")), (False, None))
        await ws.send(json.dumps({"t": "req", "op": "spawn", "rid": 9, "machine": "other-pc", "account": "a",
                                  "cwd": "/w"}))
        req = json.loads(await asyncio.wait_for(other.recv(), 5))
        self.assertEqual(req["op"], "spawn")
        await other.send(json.dumps({"t": "reply", "id": req["id"], "ok": True, "data": {"key": "43"}}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 9)
        self.assertEqual(r["data"]["key"], "other-pc:43")
        # That computer goes offline: it and its sessions disappear; sending to it is a transient error.
        await other.close()
        m = await self.next_msg(ws, lambda m: m.get("t") == "agent" and len(m["machines"]) == 1)
        self.assertEqual(m["machines"][0]["id"], "test-box")
        await self.next_msg(ws, lambda m: m.get("t") == "sessions" and [s["key"] for s in m["list"]] == [mine])
        await ws.send(json.dumps({"t": "req", "op": "send", "rid": 10, "key": "other-pc:42", "cid": "c", "text": "x"}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 10)
        self.assertEqual((r["ok"], r["transient"]), (False, True))
        self.assertIn("Other PC is offline", r["error"])
        # Agents that send no machine id (an older hello, or no hello at all) get legacy_machine_id.
        old = await self.fake_agent({"name": "Old PC", "os": "beos"}, [{"key": "7", "pid": 7}])
        m = await self.next_msg(ws, lambda m: m.get("t") == "agent" and any(x["id"] == "legacy" for x in m["machines"]))
        self.assertEqual(next(x for x in m["machines"] if x["id"] == "legacy")["os"], "")   # unknown: a plain computer
        m = await self.next_msg(ws, lambda m: m.get("t") == "sessions" and any(s["key"] == "legacy:7" for s in m["list"]))
        self.assertEqual(next(s for s in m["list"] if s["key"] == "legacy:7")["host"], "Old PC")
        await old.close()
        await self.next_msg(ws, lambda m: m.get("t") == "agent" and len(m["machines"]) == 1)
        await self.fake_agent(None, [{"key": "8", "pid": 8}])
        m = await self.next_msg(ws, lambda m: m.get("t") == "sessions" and any(s["key"] == "legacy:8" for s in m["list"]))
        self.assertEqual(next(s for s in m["list"] if s["key"] == "legacy:8")["host"], "legacy")

    async def test_agent_offline_reply_is_transient(self):
        self.agent_task.cancel()
        ws = await self.browser(await self.login())
        await self.next_msg(ws, lambda m: m.get("t") == "agent" and not m["online"])
        await ws.send(json.dumps({"t": "req", "op": "dirs", "rid": 9}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply")
        self.assertEqual((r["ok"], r["transient"]), (False, True))


class AgentUrlTests(unittest.TestCase):
    @unittest.skipUnless(websockets is not None, "needs websockets")
    def test_agent_ws_url(self):
        from tentacle.console.agent import agent_ws_url
        self.assertEqual(agent_ws_url("https://example.com/console/"), "wss://example.com/console/agent")
        self.assertEqual(agent_ws_url("https://example.com/console"), "wss://example.com/console/agent")
        self.assertEqual(agent_ws_url("http://127.0.0.1:9876"), "ws://127.0.0.1:9876/agent")
        self.assertEqual(agent_ws_url("wss://example.com/x/agent"), "wss://example.com/x/agent")
        with self.assertRaises(ValueError):
            agent_ws_url("ftp://example.com/")


if __name__ == "__main__":
    unittest.main()
