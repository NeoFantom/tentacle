"""Codex records and input target discovery: no live model or credentials."""
import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from tentacle.config import ConsoleAgentConfig, ConfigError
from tentacle.console.codex import CodexTranscript, discover, parse_record


class CodexTests(unittest.TestCase):
    def test_message_tools_and_injected_context(self):
        def record(p):
            return {"type": "response_item", "timestamp": "2026-01-01T00:00:00Z", "payload": p}
        self.assertEqual([], parse_record(record({"type": "message", "role": "developer",
                                                 "content": [{"type": "input_text", "text": "hidden"}]})))
        self.assertEqual([], parse_record(record({"type": "message", "role": "user", "content": [
            {"type": "input_text", "text": "# AGENTS.md instructions for /project"}]})))
        prompt = parse_record(record({"type": "message", "role": "user", "content": [
            {"type": "input_text", "text": "你好\nsecond line"}]}))
        self.assertEqual(prompt[0]["text"], "你好\nsecond line")
        tool = parse_record(record({"type": "custom_tool_call", "call_id": "one", "name": "exec", "input": "code"}))
        self.assertEqual(tool[0]["id"], "one")
        self.assertEqual(tool[0]["input"], "code")
        self.assertEqual([], parse_record(record({"type": "reasoning", "summary": "private"})))
        image = parse_record(record({"type": "message", "role": "user", "content": [{"type": "input_image"}]}))
        self.assertEqual(image[0]["text"], "[Image attached]")

    def test_partial_append_pagination_and_status(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "rollout.jsonl"
            def msg(role, text):
                return json.dumps({"type": "response_item", "payload": {"type": "message", "role": role,
                    "content": [{"type": "input_text", "text": text}]}}) + "\n"
            p.write_text(msg("user", "hi") + '{"type":"event_msg",')
            t = CodexTranscript(str(p))
            self.assertEqual(len(t.read_new()), 1)
            with p.open("a") as f:
                f.write('"payload":{"type":"task_started"}}\n' + msg("assistant", "hello"))
            self.assertEqual(len(t.read_new()), 1)
            self.assertEqual(t.status, "busy")
            self.assertEqual(t.page()[0][0]["text"], "hi")
            self.assertEqual(t.read_new(), [])
            with p.open("a") as f:
                f.write('{"type":"event_msg","payload":{"type":"task_complete"}}\n')
            t.read_new()
            self.assertEqual(t.status, "idle")

    def test_only_real_tty_root_and_ambiguity(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d); home = root / "codex"; sessions = home / "sessions"; sessions.mkdir(parents=True)
            proc = root / "proc"; fd = proc / "123" / "fd"; fd.mkdir(parents=True)
            (proc / "123" / "exe").symlink_to("/tools/codex")
            (fd / "0").symlink_to("/dev/pts/9")
            def add(n, source):
                p = sessions / f"rollout-{n}.jsonl"
                p.write_text(json.dumps({"type": "session_meta", "payload": {"source": source,
                                         "id": str(n), "cwd": "/project"}}) + "\n")
                (fd / str(n)).symlink_to(p)
            add(3, "cli"); add(4, {"subagent": {"thread_spawn": {"parent_thread_id": "3"}}}); add(5, "exec")
            rows = discover([str(home)], str(proc))
            self.assertEqual([r["sid"] for r in rows], ["3"])
            self.assertFalse(rows[0]["ambiguous"])
            add(6, "cli")
            self.assertTrue(all(r["ambiguous"] for r in discover([str(home)], str(proc))))
            (fd / "0").unlink(); (fd / "0").symlink_to("/dev/null")
            self.assertEqual(discover([str(home)], str(proc)), [])

    def test_empty_tui_writer_lock_before_first_rollout(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d); home = root / "codex"; locks = home / "thread-writer-locks"; locks.mkdir(parents=True)
            proc = root / "proc"; fd = proc / "123" / "fd"; fd.mkdir(parents=True)
            (proc / "123" / "exe").symlink_to("/tools/codex")
            (proc / "123" / "cwd").symlink_to("/project")
            (fd / "0").symlink_to("/dev/pts/9")
            lock = locks / "new-thread.lock"; lock.touch(); (fd / "3").symlink_to(lock)
            row, = discover([str(home)], str(proc))
            self.assertEqual(row["sid"], "new-thread")
            self.assertIsNone(row["path"])
            self.assertFalse(row["ambiguous"])
            (proc / "123" / "cmdline").write_bytes(b"codex\0exec\0task\0")
            self.assertEqual(discover([str(home)], str(proc)), [])

    def test_config_is_additive(self):
        self.assertEqual(ConsoleAgentConfig().codex_dirs, ["~/.codex"])
        with self.assertRaises(ConfigError):
            ConsoleAgentConfig(codex_dirs="bad")
