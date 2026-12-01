"""Relay + agent over real loopback WebSockets with a fake Claude Code session
and a fake tmux (needs the optional `websockets` package and Linux)."""
from __future__ import annotations

import asyncio
import base64
import json
import logging
import subprocess
import sys
import tempfile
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


class StubTmux:
    def __init__(self):
        self.sent: list[tuple[int, str]] = []
        self.bg_server = ("-L", "stub")

    def pane(self, pid):
        return ((), "%1", "main")

    def send(self, pid, text):
        self.sent.append((pid, text))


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
        self.relay_cfg = config.ConsoleRelayConfig(
            listen="127.0.0.1:0", base_path="/console/", password_hash=auth.hash_password(PASSWORD),
            agent_token_sha256=auth.sha256_hex(TOKEN))
        self.relay = Relay(self.relay_cfg, self.root / "state")
        await self.relay.start("127.0.0.1", 0)
        self.addAsyncCleanup(self.relay.close)
        self.port = self.relay.bound_port()
        self.base = f"http://127.0.0.1:{self.port}/console/"
        agent_cfg = config.ConsoleAgentConfig(relay_url=self.base, claude_dirs=[str(self.root / "claude-*")],
                                              hold_s=0.3)
        self.tmux = StubTmux()
        self.agent = Agent(agent_cfg, TOKEN, str(self.root / "uploads"), tmux=self.tmux)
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
        self.assertIn(b"app.js", body)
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
        key = str(self.child.pid)
        m = await self.next_msg(ws, lambda m: m.get("t") == "sessions" and m["list"])
        s = m["list"][0]
        self.assertEqual((s["key"], s["cwd"], s["account"], s["via"]), (key, self.cwd, "claude-test", "tmux"))
        self.assertEqual(s["lastPrompt"], "hello from the terminal")
        self.assertIn("no terminal", s["exitWhy"])
        await ws.send(json.dumps({"t": "sub", "keys": [key]}))
        await ws.send(json.dumps({"t": "req", "op": "history", "rid": 1, "key": key, "before": None, "turns": 8}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 1)
        self.assertTrue(r["ok"], r)
        self.assertEqual(r["data"]["events"][0]["text"], "hello from the terminal")
        self.assertEqual(r["data"]["pending"], [])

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
        await ws.send(json.dumps({"t": "req", "op": "send", "rid": 5, "key": "999999", "cid": "c-3", "text": "x"}))
        r = await self.next_msg(ws, lambda m: m.get("t") == "reply" and m["rid"] == 5)
        self.assertFalse(r["ok"])
        self.assertIn("no longer running", r["error"])
        # The session process ends: it leaves the list.
        self.child.kill()
        await self.next_msg(ws, lambda m: m.get("t") == "sessions" and not m["list"])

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
