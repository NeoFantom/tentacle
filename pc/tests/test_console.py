"""Console module tests that need only the standard library."""
from __future__ import annotations

import base64
import json
import os
import stat
import sys
import tempfile
import textwrap
import tomllib
import unittest
from pathlib import Path
from unittest import mock

from tentacle import config
from tentacle.console import auth, outbox, procs, tmux, transcript, uploads

PNG = b"\x89PNG\r\n\x1a\n" + b"\0" * 16


class ConsoleConfigTests(unittest.TestCase):
    def test_defaults_and_example(self):
        cfg = config.from_dict({})
        self.assertEqual(cfg.console.relay.base_path, "/")
        self.assertEqual([x.name for x in cfg.console.agent.launch], ["claude"])
        example = config.from_dict(tomllib.loads(config.example_text())).console
        self.assertEqual(example.agent.launch[0].command, "claude")
        self.assertEqual(example.relay.port, 8770)
        self.assertEqual(example.agent.claude_dirs, ["~/.claude"])

    def test_launch_commands_and_validation(self):
        cfg = config.from_dict({"console": {
            "relay": {"listen": "0.0.0.0:9876", "base_path": "/console"},
            "agent": {"relay_url": "https://example.com/console/", "claude_dirs": ["~/.claude*"],
                      "launch": [{"name": "claude", "command": "claude"},
                                 {"name": "haiku", "command": "claude --model haiku"}]},
        }})
        self.assertEqual(cfg.console.relay.base_path, "/console/")
        self.assertEqual((cfg.console.relay.host, cfg.console.relay.port), ("0.0.0.0", 9876))
        self.assertEqual(cfg.console.agent.launch[1].command, "claude --model haiku")
        bad = [
            {"relay": {"listen": "9876"}},
            {"relay": {"base_path": "console"}},
            {"relay": {"login_days": 0}},
            {"agent": {"launch": [{"name": "a", "command": ""}]}},
            {"agent": {"launch": [{"name": "a", "command": "x"}, {"name": "a", "command": "y"}]}},
            {"agent": {"launch": [{"name": "a", "command": "x", "extra": 1}]}},
            {"agent": {"launch_shell": []}},
            {"agent": {"background_tmux_socket": "a/b"}},
            {"agent": {"hold_s": -1}},
            {"agent": {"claude_dirs": "~/.claude"}},
            {"other": {}},
        ]
        for console in bad:
            with self.subTest(console=console), self.assertRaises(config.ConfigError):
                config.from_dict({"console": console})

    def test_agent_token_sources_and_masking(self):
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "tok"
            f.write_text("from-file\n")
            self.assertEqual(config.ConsoleAgentConfig(token_file=str(f)).resolved_token(), "from-file")
        cfg = config.from_dict({"console": {"agent": {"token": "secret-agent-token"}}})
        self.assertEqual(config.masked(cfg)["console"]["agent"]["token"], "secr…")


class AuthTests(unittest.TestCase):
    def test_password_hash(self):
        h = auth.hash_password("correct horse")
        self.assertTrue(h.startswith("scrypt$"))
        self.assertTrue(auth.verify_password("correct horse", h))
        self.assertFalse(auth.verify_password("wrong", h))
        self.assertFalse(auth.verify_password("x", "garbage"))
        self.assertFalse(auth.verify_password("x", "scrypt$99999999$8$1$AA$AA"))

    def test_agent_token(self):
        tok = auth.new_token()
        self.assertTrue(auth.token_matches(tok, auth.sha256_hex(tok)))
        self.assertTrue(auth.token_matches(tok, auth.sha256_hex(tok).upper()))
        self.assertFalse(auth.token_matches(tok, ""))
        self.assertFalse(auth.token_matches("", auth.sha256_hex("")))

    def test_logins_persist_and_expire(self):
        now = [1000.0]
        with tempfile.TemporaryDirectory() as d:
            logins = auth.Logins(Path(d), days=1, clock=lambda: now[0])
            c = logins.create()
            self.assertTrue(logins.valid(c))
            self.assertNotIn(c, (Path(d) / "logins.json").read_text())   # only hashes on disk
            self.assertEqual(stat.S_IMODE(os.stat(Path(d) / "logins.json").st_mode), 0o600)
            again = auth.Logins(Path(d), days=1, clock=lambda: now[0])
            self.assertTrue(again.valid(c))
            now[0] += 86400 + 1
            self.assertFalse(again.valid(c))
            now[0] = 1000.0
            again.revoke(c)
            self.assertFalse(auth.Logins(Path(d), days=1, clock=lambda: now[0]).valid(c))
            self.assertFalse(again.valid(None))

    def test_rate_limit(self):
        now = [0.0]
        rl = auth.RateLimit(clock=lambda: now[0])
        for _ in range(5):
            self.assertFalse(rl.limited("a"))
            rl.fail("a")
        self.assertTrue(rl.limited("a"))
        self.assertFalse(rl.limited("b"))
        now[0] += 601
        self.assertFalse(rl.limited("a"))


def _line(o) -> str:
    return json.dumps(o) + "\n"


class TranscriptTests(unittest.TestCase):
    def test_incremental_parse_page_and_detail(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "s.jsonl"
            p.write_text(
                _line({"type": "ai-title", "aiTitle": "Fix the build"})
                + _line({"type": "user", "timestamp": "t1", "message": {"content": "first <pasted_content id=1>x</pasted_content>"}})
                + _line({"type": "assistant", "timestamp": "t2", "message": {"content": [
                    {"type": "thinking", "thinking": "hidden"},
                    {"type": "text", "text": "Looking."},
                    {"type": "tool_use", "id": "u1", "name": "Bash", "input": {"command": "ls -la\nmore"}}]}})
                + _line({"type": "user", "timestamp": "t3", "message": {"content": [
                    {"type": "tool_result", "tool_use_id": "u1", "content": "x" * 2000, "is_error": True}]}})
                + _line({"type": "user", "isSidechain": True, "message": {"content": "sub-agent"}})
                + '{"type": "user", "message": {"content": "partial')
            tr = transcript.Transcript(str(p))
            ev = tr.read_new()
            self.assertEqual([e["k"] for e in ev], ["prompt", "text", "tool", "result"])
            self.assertEqual(ev[0]["text"], "first x")
            self.assertEqual(ev[2]["summary"], "ls -la")
            self.assertTrue(ev[3]["err"])
            self.assertIn("clipped", ev[3]["text"])
            self.assertEqual(tr.title, "Fix the build")
            with p.open("a") as f:
                f.write('"}}\n' + _line({"type": "queue-operation", "operation": "enqueue", "content": "queued one"})
                        + _line({"type": "user", "message": {"content": "<command-name>/clear</command-name>"}}))
            ev2 = tr.read_new()
            self.assertEqual([e["k"] for e in ev2], ["prompt", "prompt"])
            self.assertEqual(ev2[0]["text"], "partial")
            self.assertEqual(ev2[1]["text"], "/clear")
            self.assertEqual(tr.enqueued, ["queued one"])
            self.assertEqual([e["seq"] for e in tr.events], list(range(6)))
            page, more = tr.page(None, 2)
            self.assertEqual([e["seq"] for e in page], [4, 5])
            self.assertTrue(more)
            page, more = tr.page(4, 5)
            self.assertEqual([e["seq"] for e in page], [0, 1, 2, 3])
            self.assertFalse(more)
            self.assertNotIn("input", page[2])
            self.assertNotIn("text", page[3])
            self.assertIn("input", tr.detail([2, 99, "x"])[0])
            self.assertEqual(tr.last_prompt(), "/clear")

    def test_peer_task_and_notices(self):
        rec = {"type": "user", "message": {"content":
               '<cross-session-message from="uds:/x" from-name="helper">\nhello\n</cross-session-message>'},
               "origin": {"kind": "peer"}}
        self.assertEqual(transcript.parse_record(rec)[0], {"k": "peer", "frm": "helper", "text": "hello", "ts": None})
        task = transcript.parse_record({"type": "user", "message": {"content": "<task-notification><summary>done</summary>"}})
        self.assertEqual(task[0]["k"], "task")
        self.assertEqual(transcript.parse_record({"type": "system", "subtype": "compact_boundary"})[0]["k"], "notice")
        self.assertEqual(transcript.parse_record({"type": "user", "isMeta": True, "message": {"content": "meta"}}), [])
        self.assertEqual(transcript.parse_record("not a dict"), [])


class OutboxTests(unittest.TestCase):
    def setUp(self):
        self.now = [100.0]
        self.box = outbox.Outbox(5, clock=lambda: self.now[0])

    def test_hold_send_queue_deliver(self):
        it = self.box.add("c1", "k", "hello   world", [])
        pub = self.box.pub(it)
        self.assertEqual((pub["state"], pub["left"]), ("hold", 5000))
        it["state"], it["match"] = "sent", outbox.norm("hello world")
        self.assertIs(self.box.match_queued("k", "hello\nworld"), it)
        self.assertEqual(it["state"], "queued")
        self.assertIsNone(self.box.match_delivered("other", "hello world"))
        self.assertIs(self.box.match_delivered("k", "<pasted_content id=1>hello world</pasted_content>"), it)
        self.assertTrue(self.box.public("k")[0]["final"])
        self.now[0] += outbox.KEEP_FINAL_SEC + 1
        self.assertEqual(self.box.public("k"), [])

    def test_drop_key_and_tombstone(self):
        a = self.box.add("a", "k", "x", [])
        b = self.box.add("b", "k", "y", [])
        b["state"] = "sent"
        self.box.drop_key("k")
        self.assertEqual((a["state"], b["state"]), ("failed", "delivered"))
        self.box.tombstone("c", "k", "recalled")
        self.assertEqual(self.box.get("c")["state"], "recalled")


class UploadsTests(unittest.TestCase):
    def test_decode_and_write(self):
        b64 = base64.b64encode(PNG).decode()
        blobs = uploads.decode_images([{"name": "a.png", "data": b64}])
        self.assertEqual(blobs[0][1], "png")
        with self.assertRaisesRegex(ValueError, "not a PNG"):
            uploads.decode_images([{"data": base64.b64encode(b"text").decode()}])
        with self.assertRaisesRegex(ValueError, "damaged"):
            uploads.decode_images([{"data": "!!!"}])
        files = uploads.decode_files([{"name": "../../etc/pass:wd", "data": base64.b64encode(b"hi").decode()},
                                      {"name": "", "data": ""}])
        self.assertEqual([n for _, n in files], ["pass_wd", "file2"])
        self.assertEqual(uploads.safe_name("." * 3 + "x" * 200 + ".txt", 1)[-4:], ".txt")
        with tempfile.TemporaryDirectory() as d:
            imgs, docs = uploads.write(d, blobs, files)
            self.assertTrue(Path(imgs[0]).read_bytes().startswith(b"\x89PNG"))
            self.assertTrue(docs[0].endswith("-f1-pass_wd"))
            self.assertEqual(stat.S_IMODE(os.stat(docs[0]).st_mode), 0o600)
            msg = uploads.message_with_paths("look", imgs, docs)
            self.assertIn(imgs[0], msg)
            self.assertIn("view them with Read", msg)
        self.assertEqual(uploads.write("/nonexistent", [], []), ([], []))


FAKE_TMUX = textwrap.dedent("""\
    #!{python}
    import json, os, sys
    args = sys.argv[1:]
    data = sys.stdin.read() if "load-buffer" in args else None
    with open(os.environ["FAKE_TMUX_LOG"], "a") as f:
        f.write(json.dumps({{"args": args, "stdin": data}}) + "\\n")
    if "list-panes" in args:
        sock = args[1] if args[:1] == ["-L"] else "default"
        print(os.environ.get("FAKE_TMUX_PANES_" + sock.replace("-", "_"), ""))
    elif "list-sessions" in args:
        n = int(os.environ.get("FAKE_TMUX_BG", "0"))
        print("\\n".join(f"tc-x-{{i}}" for i in range(n)))
    elif "new-session" in args and os.environ.get("FAKE_TMUX_FAIL"):
        print("no server", file=sys.stderr); sys.exit(1)
""")


class TmuxTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = Path(tmp.name)
        self.bin = self.dir / "tmux"
        self.bin.write_text(FAKE_TMUX.format(python=sys.executable))
        self.bin.chmod(0o755)
        self.log = self.dir / "log"
        env = {"FAKE_TMUX_LOG": str(self.log), "FAKE_TMUX_PANES_default": "/dev/pts/9 %3 main",
               "FAKE_TMUX_PANES_tc_bg": "/dev/pts/7 %1 tc-claude-1"}
        patcher = mock.patch.dict(os.environ, env)
        patcher.start()
        self.addCleanup(patcher.stop)
        os.environ.pop("INVOCATION_ID", None)
        self.t = tmux.Tmux("tc-bg", binary=str(self.bin))

    def calls(self):
        return [json.loads(x) for x in self.log.read_text().splitlines()] if self.log.exists() else []

    def test_send_pastes_into_the_pane_of_the_tty(self):
        with mock.patch.object(procs, "session_tty", return_value="/dev/pts/7"), \
                mock.patch.object(procs, "environ", return_value={}):
            self.assertEqual(self.t.pane(42)[1:], ("%1", "tc-claude-1"))
            self.t.send(42, "line one\nline two")
        calls = self.calls()
        load = next(c for c in calls if "load-buffer" in c["args"])
        self.assertEqual(load["stdin"], "line one\nline two")
        self.assertEqual(load["args"][:2], ["-L", "tc-bg"])
        paste = next(c for c in calls if "paste-buffer" in c["args"])
        self.assertIn("-p", paste["args"])
        self.assertEqual(paste["args"][-1], "%1")
        self.assertEqual(calls[-1]["args"][-3:], ["-t", "%1", "Enter"])

    def test_not_in_tmux(self):
        with mock.patch.object(procs, "session_tty", return_value="/dev/pts/5"), \
                mock.patch.object(procs, "environ", return_value={}):
            self.assertIsNone(self.t.pane(42))
            with self.assertRaisesRegex(tmux.TmuxError, "not running inside tmux"):
                self.t.send(42, "x")
        with mock.patch.object(procs, "session_tty", return_value=None):
            self.assertIsNone(self.t.pane(42))

    def test_launch_passes_directory_and_message_as_arguments(self):
        name = self.t.launch(name="My cmd!", command="claude --model haiku", shell=["bash", "-ic"],
                             cwd=str(self.dir), first="hi; rm -rf /", max_bg=2)
        self.assertTrue(name.startswith("tc-My-cmd-"))
        args = next(c for c in self.calls() if "new-session" in c["args"])["args"]
        self.assertEqual(args[:2], ["-L", "tc-bg"])
        i = args.index("-c")
        self.assertEqual(args[i + 1], str(self.dir))
        self.assertIn(f"{tmux.BG_ENV}=1", args)
        self.assertEqual(args[-6:], ["bash", "-ic", 'claude --model haiku "$@"', "tentacle-console", "--",
                                     "hi; rm -rf /"])
        with mock.patch.dict(os.environ, {"FAKE_TMUX_BG": "2"}), self.assertRaisesRegex(ValueError, "already 2"):
            self.t.launch(name="x", command="claude", shell=["sh", "-c"], cwd=str(self.dir), first="", max_bg=2)
        with mock.patch.dict(os.environ, {"FAKE_TMUX_FAIL": "1"}), self.assertRaisesRegex(tmux.TmuxError, "no server"):
            self.t.launch(name="x", command="claude", shell=["sh", "-c"], cwd=str(self.dir), first="", max_bg=2)
        with self.assertRaisesRegex(ValueError, "too long"):
            self.t.launch(name="x", command="c", shell=["sh", "-c"], cwd=str(self.dir), first="x" * 100_001, max_bg=9)

    def test_launch_env_drops_claude_session_markers(self):
        env = tmux.launch_env({"PATH": "/bin", "CLAUDECODE": "1", "CLAUDE_CODE_CHILD_SESSION": "1",
                               "CLAUDE_PID": "1", "CLAUDE_CONFIG_DIR": "/c"})
        self.assertEqual(env, {"PATH": "/bin", "CLAUDE_CONFIG_DIR": "/c"})

    def test_kill_and_prompts(self):
        with self.assertRaises(ValueError):
            self.t.kill("main")
        self.t.kill("tc-x-1")
        self.assertTrue(self.t.answer_prompts("tc-x-1", "  ❯ No\n    Yes, I trust this folder"))
        self.assertEqual(self.calls()[-1]["args"][-1], "Down")
        self.assertTrue(self.t.answer_prompts("tc-x-1", "❯ Yes, I trust this folder"))
        self.assertEqual(self.calls()[-1]["args"][-1], "Enter")
        self.assertFalse(self.t.answer_prompts("tc-x-1", "Something else?"))

    def test_check_dir(self):
        self.assertEqual(tmux.check_dir(str(self.dir)), os.path.realpath(self.dir))
        for bad in ("", "relative/path", str(self.dir / "missing"), "a\0b"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                tmux.check_dir(bad)


class ProcsTests(unittest.TestCase):
    @unittest.skipUnless(sys.platform == "linux", "Linux /proc")
    def test_own_process(self):
        self.assertTrue(procs.proc_start(os.getpid()))
        self.assertIsNone(procs.proc_start(2 ** 22 + 12345))
        self.assertIn("PATH", procs.environ(os.getpid()))
        self.assertEqual(procs.encode_cwd("/a/b.c d"), "-a-b-c-d")


if __name__ == "__main__":
    unittest.main()
