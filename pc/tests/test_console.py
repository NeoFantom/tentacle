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
from tentacle.console import auth, hook, outbox, procs, subagents, tmux, transcript, uploads, windows

PNG = b"\x89PNG\r\n\x1a\n" + b"\0" * 16


class ConsoleConfigTests(unittest.TestCase):
    def test_defaults_and_example(self):
        cfg = config.from_dict({})
        self.assertEqual(cfg.console.relay.base_path, "/")
        self.assertEqual([x.name for x in cfg.console.agent.launch], ["claude"])
        example = config.from_dict(tomllib.loads(config.example_text())).console
        self.assertEqual(example.agent.launch[0].command, "codex")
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
            {"agent": {"machine_id": "Office PC"}},
            {"agent": {"machine_id": "-pc"}},
            {"relay": {"legacy_machine_id": ""}},
            {"other": {}},
        ]
        for console in bad:
            with self.subTest(console=console), self.assertRaises(config.ConfigError):
                config.from_dict({"console": console})

    def test_machine_ids(self):
        self.assertEqual(config.from_dict({}).console.relay.legacy_machine_id, "computer")
        cfg = config.from_dict({"console": {"agent": {"machine_id": "office-pc"}}})
        self.assertEqual(cfg.console.agent.machine_id, "office-pc")
        for name, mid in [("Laptop", "laptop"), ("Office-desk PC", "office-desk-pc"), ("…", "computer")]:
            self.assertEqual(config.machine_id_from(name), mid)
            self.assertRegex(mid, config.MACHINE_ID_RE)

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
    elif "capture-pane" in args:
        print(os.environ.get("FAKE_TMUX_SCREEN", ""))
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

    def test_send_now_uses_claude_codes_own_chord_then_escape_and_never_presses_on_idle(self):
        def keys():
            return [c["args"][c["args"].index("-t") + 2:] for c in self.calls() if "send-keys" in c["args"]]
        with mock.patch.object(procs, "session_tty", return_value="/dev/pts/7"), \
                mock.patch.object(procs, "environ", return_value={}):
            with mock.patch.dict(os.environ, {"FAKE_TMUX_SCREEN": "❯ hi\n  ⎿  Queued · ctrl+x ctrl+s to send now\n· esc to interrupt"}):
                self.assertEqual(self.t.send_now(42), "send-now")
            self.assertEqual(keys(), [["C-x"], ["C-s"]])
            with mock.patch.dict(os.environ, {"FAKE_TMUX_SCREEN": "✽ Working… · esc to interrupt"}):
                self.assertEqual(self.t.send_now(42), "interrupt")
            self.assertEqual(keys()[-1], ["Escape"])
            n = len(keys())
            with mock.patch.dict(os.environ, {"FAKE_TMUX_SCREEN": "❯ \n────\n  status"}):
                self.assertEqual(self.t.send_now(42), "idle")
            self.assertEqual(len(keys()), n)

    def test_submit_if_typed_presses_enter_only_for_text_in_the_input_box(self):
        with mock.patch.object(procs, "session_tty", return_value="/dev/pts/7"), \
                mock.patch.object(procs, "environ", return_value={}):
            box = "❯ Reply with MANGO\n● MANGO\n────\n❯ Reply with the single word KIWI.\n────\n  bar"
            with mock.patch.dict(os.environ, {"FAKE_TMUX_SCREEN": box}):
                self.assertTrue(self.t.submit_if_typed(42, "Reply with the single word KIWI."))
            self.assertEqual(self.calls()[-1]["args"][-1], "Enter")
            n = len(self.calls())
            done = "❯ Reply with the single word KIWI.\n● KIWI\n────\n❯ \n────\n  bar"
            with mock.patch.dict(os.environ, {"FAKE_TMUX_SCREEN": done}):
                self.assertFalse(self.t.submit_if_typed(42, "Reply with the single word KIWI."))
            self.assertFalse(any("send-keys" in c["args"] for c in self.calls()[n:]))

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


def _agent_file(d: Path, agent_id: str, records: list, meta: dict | None = None, mtime: float | None = None) -> Path:
    sub = d / "subagents"
    sub.mkdir(parents=True, exist_ok=True)
    p = sub / f"agent-{agent_id}.jsonl"
    p.write_text("".join(json.dumps(r) + "\n" for r in records))
    if meta is not None:
        (sub / f"agent-{agent_id}.meta.json").write_text(json.dumps(meta))
    if mtime is not None:
        os.utime(p, (mtime, mtime))
    return p


def _use(ts, tid, name, inp):
    return {"type": "assistant", "timestamp": ts, "message": {"content": [{"type": "tool_use", "id": tid, "name": name, "input": inp}]}}


def _res(ts, tid):
    return {"type": "user", "timestamp": ts, "message": {"content": [{"type": "tool_result", "tool_use_id": tid, "content": "ok"}]}}


class SubagentTests(unittest.TestCase):
    def test_running_finished_and_activity(self):
        now = 1_800_000_000.0
        start = "2027-01-15T07:00:00Z"            # now - 3600 s
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            first = {"type": "user", "timestamp": start, "isSidechain": True, "message": {"content": "do it"}}
            # Writing right now: running, latest tool call is the activity.
            _agent_file(d, "a1", [first, _use("2027-01-15T07:59:00Z", "t1", "Bash", {"command": "pytest -q\nmore"}),
                                  {"type": "api-request", "timestamp": "2027-01-15T07:59:01Z"}],
                        {"description": "Run the tests", "name": "tester", "agentType": "general-purpose"}, mtime=now - 5)
            # Quiet for 10 minutes but a tool call has no result yet: still running.
            _agent_file(d, "a2", [first, _use("2027-01-15T07:50:00Z", "t2", "Agent", {"description": "nested"})],
                        {"description": "Long one", "agentType": "Explore"}, mtime=now - 600)
            # Ended with a text reply long ago: finished.
            _agent_file(d, "a3", [first, _use("2027-01-15T07:10:00Z", "t3", "Read", {"file_path": "/x"}),
                                  _res("2027-01-15T07:10:01Z", "t3"),
                                  {"type": "assistant", "timestamp": "2027-01-15T07:11:00Z", "message": {"content": [{"type": "text", "text": "All done.\nDetails"}]}}],
                        None, mtime=now - 3000)
            # Just replied and ended its turn: finished even though the file is fresh.
            _agent_file(d, "a5", [first, {"type": "assistant", "timestamp": "2027-01-15T07:59:50Z",
                                          "message": {"stop_reason": "end_turn", "content": [{"type": "text", "text": "DONE"}]}}],
                        {}, mtime=now - 2)
            # Pending tool call, but older than the limit: finished (stopped).
            _agent_file(d, "a4", [first, _use("2027-01-15T06:00:00Z", "t4", "Bash", {"command": "sleep"})], {}, mtime=now - 3500)
            # Written before the session started: ignored.
            _agent_file(d, "old", [first], {}, mtime=now - 90000)
            sc = subagents.SubagentScanner(clock=lambda: now)
            got = {a["id"]: a for a in sc.scan(str(d), since_ms=int((now - 86400) * 1000))}
            self.assertEqual(set(got), {"a1", "a2", "a3", "a4", "a5"})
            self.assertFalse(got["a5"]["running"])
            self.assertTrue(got["a1"]["running"])
            self.assertEqual(got["a1"]["activity"], "Bash: pytest -q")
            self.assertEqual((got["a1"]["description"], got["a1"]["type"], got["a1"]["name"]),
                             ("Run the tests", "general-purpose", "tester"))
            self.assertEqual(got["a1"]["startedAt"], int((now - 3600) * 1000))
            self.assertTrue(got["a2"]["running"])
            self.assertFalse(got["a3"]["running"])
            self.assertEqual(got["a3"]["activity"], "All done.")
            self.assertFalse(got["a4"]["running"])
            ordered = [a["id"] for a in sc.scan(str(d), since_ms=int((now - 86400) * 1000))]
            self.assertEqual(ordered[:2], ["a1", "a2"])
            self.assertEqual(subagents.summary_line(list(got.values())), (2, 3))
            self.assertEqual(sc.scan(str(d / "missing")), [])

    def test_large_file_reads_only_the_tail(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            big = {"type": "user", "timestamp": "2027-01-15T08:00:00Z", "message": {"content": "x" * 300_000}}
            p = _agent_file(d, "big", [big, big, _use("2027-01-15T08:00:05Z", "t", "Grep", {"pattern": "needle"})], {})
            sc = subagents.SubagentScanner()
            a = sc.scan(str(d))[0]
            self.assertEqual(a["activity"], "Grep: needle")
            self.assertTrue(a["running"])
            with p.open("a") as f:
                f.write(json.dumps(_res("2027-01-15T08:00:06Z", "t")) + "\n")
            self.assertEqual(sc.scan(str(d))[0]["activity"], "Grep: needle")


class WindowTests(unittest.TestCase):
    def test_script_argv_and_marker(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            cwd = d / "my dir"
            cwd.mkdir()
            script = windows.write_script(str(d / "rt"), "claude --model haiku", str(cwd), "hi 'there'", "abc123")
            body = Path(script).read_text()
            self.assertIn(f"cd -- '{cwd}'", body)
            self.assertIn("export TENTACLE_CONSOLE_LAUNCH=abc123", body)
            self.assertTrue(body.rstrip().endswith("""claude --model haiku -- 'hi '"'"'there'"'"''"""))
            self.assertEqual(stat.S_IMODE(os.stat(script).st_mode), 0o600)
            argv = windows.window_argv(["wt.exe", "--cd", "{cwd}", "--", "bash", "-i", "{script}"],
                                       cwd=str(cwd), script=script, command="x")
            self.assertEqual(argv[2], str(cwd))
            self.assertEqual(argv[-1], script)
            cmd = windows.shell_command("cl", str(cwd), "", "abc123")
            self.assertEqual(cmd, f"cd -- '{cwd}' && export TENTACLE_CONSOLE_LAUNCH=abc123 && cl")
            # A fake proc tree: only the marked process matches.
            proc = d / "proc"
            for pid, env in ((11, b"A=1\0TENTACLE_CONSOLE_LAUNCH=abc123\0"), (12, b"TENTACLE_CONSOLE_LAUNCH=abc1234\0")):
                (proc / str(pid)).mkdir(parents=True)
                (proc / str(pid) / "environ").write_bytes(env)
            (proc / "self").mkdir()
            self.assertEqual(windows.marked_pids("abc123", str(proc)), [11])

    def test_open_window_runs_the_template(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            out = d / "ran"
            template = [sys.executable, "-c", "import sys,shutil; shutil.copy(sys.argv[1], sys.argv[2])", "{script}", str(out)]
            launch_id, script = windows.open_window(template, runtime_dir=str(d / "rt"), command="claude",
                                                    cwd=str(d), first=None)
            self.assertIn(f"TENTACLE_CONSOLE_LAUNCH={launch_id}", out.read_text())
            with self.assertRaisesRegex(RuntimeError, "Could not open a window"):
                windows.open_window([sys.executable, "-c", "import sys; sys.exit(3)", "{script}"],
                                    runtime_dir=str(d / "rt"), command="claude", cwd=str(d), first=None)
            self.assertEqual(sorted(os.listdir(d / "rt")), [Path(script).name])   # failed launch cleaned up

    def test_config_requires_a_placeholder(self):
        with self.assertRaises(config.ConfigError):
            config.from_dict({"console": {"agent": {"window_command": ["gnome-terminal"]}}})
        cfg = config.from_dict({"console": {"agent": {"window_command": ["xterm", "-e", "bash", "-i", "{script}"]}}})
        self.assertEqual(cfg.console.agent.window_command[-1], "{script}")

    def test_documented_window_commands_are_valid(self):
        """Every window_command example in docs/CONSOLE.md loads as configuration."""
        doc = (Path(__file__).resolve().parents[2] / "docs" / "CONSOLE.md").read_text(encoding="utf-8")
        examples = [line for line in doc.splitlines() if line.startswith("window_command = [")]
        self.assertGreaterEqual(len(examples), 3)
        for line in examples:
            cmd = tomllib.loads(line)["window_command"]
            cfg = config.from_dict({"console": {"agent": {"window_command": cmd}}})
            self.assertEqual(cfg.console.agent.window_command, cmd)


class WebPageTests(unittest.TestCase):
    WEB = Path(windows.__file__).resolve().parent / "web"

    def test_in_app_drawer_starts_below_the_bar(self):
        """In the Tentacle app the top bar stays above the session drawer; the drawer must start below it,
        or the bar covers the drawer's header with "+ New session"."""
        import re
        css = (self.WEB / "app.css").read_text(encoding="utf-8")
        bar = re.search(r"^\.app-bar \{[^}]*?\bheight: (\d+)px", css, re.M)
        drawer = re.search(r"^\.in-app \.side \{[^}]*?\btop: (\d+)px", css, re.M)
        self.assertIsNotNone(bar)
        self.assertIsNotNone(drawer, "the in-app drawer has no offset below the bar")
        self.assertEqual(drawer.group(1), bar.group(1))
        html = (self.WEB / "index.html").read_text(encoding="utf-8")
        head = html[html.index('<header class="side-head">'):]
        self.assertIn('id="new-sess"', head[:head.index("</header>")])

    def test_in_app_edge_swipe_opens_the_drawer(self):
        """In the app the swipe that opens the drawer may start at the left edge (a browser keeps its edges)."""
        js = (self.WEB / "app.js").read_text(encoding="utf-8")
        self.assertIn("const fromOk = phone ? tx < 0.9 * w : tx > 0.1 * w && tx < 0.9 * w;", js)
        self.assertIn("fromOk && !txScroll) drawer(true)", js)

    def test_pull_to_refresh_in_app_only(self):
        """Pull to refresh is set up only inside the app (a phone browser has its own), after `phone` exists."""
        js = (self.WEB / "app.js").read_text(encoding="utf-8")
        self.assertEqual(js.count("setupPull()"), 2)                    # defined once, called once
        call = js.index("    setupPull();")
        self.assertGreater(call, js.index("const phone ="))
        self.assertIn('document.documentElement.classList.add("in-app");\n    setupPull();', js)
        self.assertIn("location.reload()", js[js.index("function setupPull"):call])
        css = (self.WEB / "app.css").read_text(encoding="utf-8")
        self.assertRegex(css, r"(?m)^\.ptr \{")

    def test_several_computers_header_says_how_many(self):
        """With several computers the drawer header shows their count, not the joined names cut off by an ellipsis."""
        js = (self.WEB / "app.js").read_text(encoding="utf-8")
        body = js[js.index("function setComputer"):js.index("// ---------- Keep the page")]
        self.assertIn('return multiMachine() ? t("computers", { n: S.machines.length }) : S.computer;', body)
        self.assertIn('$("#computer-name").textContent = all;', body)
        self.assertNotIn("S.computer}", body)           # the joined names never reach a label or the tab title
        css = (self.WEB / "app.css").read_text(encoding="utf-8")
        self.assertIn(".sessions .host { position: sticky;", css)

    def test_app_bar_names_the_open_sessions_computer(self):
        """The app bar and tab title name the open session's computer (from its "<machine id>:" key); with no
        session open they fall back to the drawer header's label."""
        js = (self.WEB / "app.js").read_text(encoding="utf-8")
        body = js[js.index("function renderComputer"):js.index("// ---------- Keep the page")]
        self.assertIn('mid = S.cur ? machineOf(S.cur) : ""', body)
        self.assertIn("const here = (mid && machineName(mid)) || all;", body)
        self.assertIn('$("#ab-name").textContent = here;', body)
        self.assertIn("document.title = `${here} · ${t(\"pageTitle\")}`;", body)
        select = js[js.index("  function select(key"):js.index("  // On narrow screens")]
        self.assertIn("renderComputer();", select)
        self.assertEqual(js.count('$("#ab-name").textContent'), 1)

    def test_page_reloads_when_the_relay_serves_a_new_version(self):
        """A page left open across a relay upgrade reloads once, only when nothing typed or open would be lost."""
        html = (self.WEB / "index.html").read_text(encoding="utf-8")
        self.assertIn('<meta name="tentacle-web" content="">', html)
        js = (self.WEB / "app.js").read_text(encoding="utf-8")
        self.assertIn("checkWeb(m.web)", js)
        body = js[js.index("function reloadIfIdle"):js.index("// ---------- This phone")]
        self.assertIn('done === staleFor) return;', body)
        self.assertIn('sessionStorage.setItem("console.reloadedFor", staleFor)', body)
        for guard in ('$("#input").value.trim()', "S.atts.length", "Object.values(S.drafts).some(Boolean)",
                      'document.querySelector("dialog[open]")', '$("#app").classList.contains("drawer")'):
            self.assertIn(guard, body)
        self.assertLess(body.index("if (busy) return;"), body.index("location.reload()"))

    def test_computer_headings_fold_and_show_the_os(self):
        """With several computers each heading shows an OS icon, the name and "· n", and folds its sessions away;
        the folded computers are remembered."""
        js = (self.WEB / "app.js").read_text(encoding="utf-8")
        body = js[js.index("  function renderSessions"):js.index("  function sessItem")]
        self.assertIn('${osIcon(mc.os)}<span class="host-name">', body)
        self.assertIn('<span class="host-n">· ${mine.length}</span>', body)
        self.assertIn('(shut ? "" : mine.map(sessItem).join(""))', body)
        self.assertIn('aria-expanded="${!shut}"', body)
        fold = js[js.index("  function foldHost"):js.index("  const TUX")]
        self.assertIn('store.set("console.foldedHosts"', fold)
        self.assertIn('if (host) { foldHost(host.dataset.mid); return; }', js)
        for kind in ("linux", "macos", "windows", "wsl"):
            self.assertRegex(js, rf"\n    {kind}: `<")
            self.assertEqual(js.count(f'"os_{kind}"'), 2)                 # both languages
        self.assertIn("Simple Icons 13.21.0, CC0-1.0", js)
        self.assertIn('return `<svg class="os-ico" viewBox="0 0 24 24"', js)
        self.assertIn("OS_ICONS[kind] || COMPUTER", js)                      # unknown or missing: a plain computer
        css = (self.WEB / "app.css").read_text(encoding="utf-8")
        self.assertIn(".sessions .host { position: sticky;", css)
        self.assertIn(".os-ico { width: 25px; height: 25px;", css)
        self.assertEqual(css.count("--os-win:"), 3)                          # light, dark (system), dark (forced)

    def test_strings_have_both_languages(self):
        """The mode labels exist in English and Chinese."""
        js = (self.WEB / "app.js").read_text(encoding="utf-8")
        for key in ("modeBackground", "modeWindow", "newWindowNote", "newSessionTitle"):
            self.assertEqual(js.count(f'"{key}":'), 2, key)


@unittest.skipUnless(sys.platform == "linux", "Linux /proc")
class HookTests(unittest.TestCase):
    def test_lists_live_background_sessions_only(self):
        import subprocess
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            sessions = d / ".claude-work" / "sessions"
            sessions.mkdir(parents=True)
            env = dict(os.environ, TENTACLE_CONSOLE_BG="1")
            bg = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(30)"], env=env)
            fg = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(30)"])
            self.addCleanup(lambda: [p.kill() or p.wait() for p in (bg, fg)])
            for _ in range(100):
                if procs.proc_start(bg.pid) and procs.proc_start(fg.pid):
                    break
            for p in (bg, fg):
                (sessions / f"{p.pid}.json").write_text(json.dumps({"procStart": procs.proc_start(p.pid),
                                                                     "cwd": "/srv/x", "status": "idle"}))
            (sessions / "123456789.json").write_text(json.dumps({"procStart": "1", "cwd": "/gone"}))
            cfg = config.ConsoleAgentConfig(codex_dirs=[], claude_dirs=[str(d / ".claude*")],
                                            claude_dir_labels={str(d / ".claude-work"): "work"})
            rows = hook.background_sessions(cfg)
            self.assertEqual([(r["label"], r["cwd"]) for r in rows], [("work", "/srv/x")])
            self.assertIn("1 background Claude Code session", hook.message(cfg))
            self.assertEqual(cfg.label_for(str(d / ".claude-other")), "claude-other")


class ProcsTests(unittest.TestCase):
    @unittest.skipUnless(sys.platform == "linux", "Linux /proc")
    def test_own_process(self):
        self.assertTrue(procs.proc_start(os.getpid()))
        self.assertIsNone(procs.proc_start(2 ** 22 + 12345))
        self.assertIn("PATH", procs.environ(os.getpid()))
        self.assertEqual(procs.encode_cwd("/a/b.c d"), "-a-b-c-d")


if __name__ == "__main__":
    unittest.main()


class UsageTests(unittest.TestCase):
    def test_account_limits_from_newest_snapshot_context_from_own_session(self):
        from tentacle.console.usage import Usage
        with tempfile.TemporaryDirectory() as tmp:
            d, cfg = Path(tmp) / "snaps", Path(tmp) / "acct"
            d.mkdir(); cfg.mkdir()
            def snap(sid, at, pct, ctx, config=str(cfg), scoped=None):
                (d / f"{sid}.json").write_text(json.dumps({
                    "v": 1, "session_id": sid, "config_dir": config, "at": at,
                    "rate_limits": {"five_hour": {"used_percentage": pct, "resets_at": 1000 + 7200},
                                    "seven_day": {"used_percentage": 5}},
                    "scoped": scoped, "context": {"used_percentage": ctx}}))
            snap("old", 900, 10, 33)
            snap("new", 990, 40, 70, scoped={"label": "Fable", "used_percentage": 12, "resets_at": 999, "stale": True})
            snap("other", 999, 99, 99, config=str(Path(tmp) / "elsewhere"))
            u = Usage(str(d)).for_session("old", str(cfg), now=1000)
            self.assertEqual([x["label"] for x in u["limits"]], ["5h", "7d", "Fable"])
            self.assertEqual(u["limits"][0]["pct"], 40)        # account-wide: newest snapshot of that account
            self.assertEqual(u["limits"][0]["left"], 7200)
            self.assertIsNone(u["limits"][2]["left"])           # reset already passed
            self.assertTrue(u["limits"][2]["stale"])
            self.assertEqual(u["ctx"], 33)                     # context: this session's own snapshot
            self.assertIsNone(Usage(str(d)).for_session("x", str(Path(tmp) / "none"), now=1000))
            self.assertIsNone(Usage(str(Path(tmp) / "missing")).for_session("old", str(cfg)))
