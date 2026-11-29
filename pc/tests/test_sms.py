from __future__ import annotations

import contextlib
import io
import json
from pathlib import Path
import tempfile
import threading
import time
import unittest

from tentacle import cli
from tentacle.config import PhoneConfig
from tentacle.phone import PhoneError
from tentacle.sms import SmsFeed, SmsMessage, SmsOff
from tests.fakephone import FakePhone


ICP = "【工信部】验证码123456 https://example.invalid"


class SmsTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.phone = FakePhone(self.root, token="test-sms-token", clock_offset_s=3600).start()
        self.addCleanup(self.phone.close)
        self.cfg = self.root / "config.toml"
        self.cfg.write_text(
            f'[phone]\nurl = {json.dumps(self.phone.url)}\ntoken = "test-sms-token"\ntimeout_s = 2\n'
            f'[storage]\ndata_dir = {json.dumps(str(self.root / "data"))}\n', encoding="utf-8")
        self.feed = SmsFeed(PhoneConfig(url=self.phone.url, token="test-sms-token", timeout_s=2))

    def run_cli(self, *args):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            status = cli.main(["--config", str(self.cfg), "sms", *args])
        return status, out.getvalue(), err.getvalue()

    def phone_now(self) -> int:
        return time.time_ns() // 1_000_000 + 3_600_000

    def test_from_grep_box_and_json_full_body(self):
        now = self.phone_now()
        icp = self.phone.add_sms(ICP, "1238100012", date_ms=now - 86_400_000)
        self.phone.add_sms("Lunch?", "+15550001", date_ms=now - 1000)
        sent = self.phone.add_sms("Sure", "+15550001", date_ms=now - 500, box="sent")
        status, out, err = self.run_cli("--from", "12381", "--json")
        self.assertEqual((status, err), (0, ""))
        self.assertEqual([json.loads(line) for line in out.splitlines()], [icp])
        self.assertEqual(self.phone.sms_queries[-1]["address"], "12381")
        status, out, _ = self.run_cli("--grep", "验证码", "--json")
        self.assertEqual([json.loads(line)["id"] for line in out.splitlines()], [icp["id"]])
        status, out, _ = self.run_cli("--box", "sent", "--json")
        self.assertEqual([json.loads(line) for line in out.splitlines()], [sent])
        status, out, _ = self.run_cli("--json", "--limit", "2")
        self.assertEqual([json.loads(line)["body"] for line in out.splitlines()], ["Sure", "Lunch?"])

    def test_since_uses_phone_clock_and_iso(self):
        now = self.phone_now()
        self.phone.add_sms("old", date_ms=now - 3 * 86_400_000)
        recent = self.phone.add_sms("recent", date_ms=now - 3600_000)
        status, out, _ = self.run_cli("--since", "2d", "--json")
        self.assertEqual((status, [json.loads(line) for line in out.splitlines()]), (0, [recent]))
        self.assertAlmostEqual(self.phone.sms_queries[-1]["since"], now - 2 * 86_400_000, delta=5000)
        status, out, _ = self.run_cli("--since", "2000-01-01", "--json")
        self.assertEqual(len(out.splitlines()), 2)
        self.assertEqual(self.run_cli("--since", "yesterday")[0], 2)

    def test_table_truncates_and_sanitizes(self):
        self.phone.add_sms("line one\nline two \x1b[31m" + "x" * 300, "12381")
        status, out, _ = self.run_cli()
        lines = out.splitlines()
        self.assertEqual(status, 0)
        self.assertEqual(len(lines), 2)
        self.assertIn("FROM/TO", lines[0])
        self.assertIn("inbox", lines[1])
        self.assertIn("line one line two", lines[1])
        self.assertNotIn("\x1b", lines[1])
        self.assertLessEqual(len(lines[1]), 200)

    def test_follow_prints_snapshot_then_new_messages(self):
        first = self.phone.add_sms("first", date_ms=self.phone_now() - 1000)
        stream = self.feed.follow(wait=5)
        self.assertEqual(next(stream).to_dict(), first)
        timer = threading.Timer(0.3, lambda: self.phone.add_sms(ICP, "12381000"))
        timer.start()
        self.addCleanup(timer.cancel)
        started = time.monotonic()
        arrived = next(stream)
        self.assertEqual((arrived.address, arrived.body), ("12381000", ICP))
        self.assertLess(time.monotonic() - started, 4)
        waiting = [query for query in self.phone.sms_queries if query["wait"]]
        self.assertEqual(waiting[0]["since"], first["date_ms"])

    def test_cli_follow_filters_and_exits_two_when_sharing_turns_off(self):
        self.phone.add_sms("unrelated", "10086")

        def later():
            time.sleep(0.3)
            self.phone.add_sms("not this", "10086")
            self.phone.add_sms(ICP, "12381000")
            time.sleep(0.3)
            self.phone.set_sms_enabled(False)

        worker = threading.Thread(target=later, daemon=True)
        worker.start()
        status, out, err = self.run_cli("--follow", "--from", "12381", "--json")
        worker.join(5)
        self.assertEqual(status, 2)
        self.assertEqual([json.loads(line)["body"] for line in out.splitlines()], [ICP])
        self.assertIn("Share SMS with the computer", err)

    def test_off_permission_and_old_app(self):
        self.phone.set_sms_enabled(False)
        status, out, err = self.run_cli("--json")
        self.assertEqual((status, out), (2, ""))
        self.assertIn("Share SMS with the computer", err)
        self.phone.set_sms_enabled(True)
        self.phone.sms_permission = "denied"
        status, _, err = self.run_cli()
        self.assertEqual(status, 2)
        self.assertIn("通知类短信", err)
        self.phone.sms_permission = "granted"
        self.phone.sms_supported = False
        status, out, err = self.run_cli("--json")
        self.assertEqual((status, out), (3, ""))
        self.assertIn("Update the Tentacle app", err)

    def test_unreachable_phone_exits_one(self):
        self.phone.close()
        self.assertEqual(self.run_cli()[0], 1)

    def test_validation_and_parsing(self):
        self.assertEqual(self.run_cli("--limit", "0")[0], 2)
        self.assertEqual(self.run_cli("--limit", "501")[0], 2)
        with self.assertRaises(SystemExit):
            self.run_cli("--box", "draft")
        with self.assertRaises(ValueError):
            self.feed.fetch(wait=61)
        valid = {"id": 1, "thread_id": 2, "address": "a", "body": "b", "date_ms": 3,
                 "date_sent_ms": None, "box": "other", "read": True, "subscription_id": None,
                 "future_field": "ignored"}
        self.assertEqual(SmsMessage.parse(valid).box, "other")
        for broken in ({**valid, "id": -1}, {**valid, "read": 1}, {**valid, "body": None},
                       {**valid, "date_sent_ms": "x"}):
            with self.assertRaises(PhoneError):
                SmsMessage.parse(broken)

    def test_ping_advertises_sms(self):
        self.assertEqual(self.feed.client.ping()["sms"], {"enabled": True})

    def test_disabled_long_poll_returns_immediately(self):
        self.phone.set_sms_enabled(False)
        started = time.monotonic()
        with self.assertRaises(SmsOff):
            self.feed.fetch(wait=30)
        self.assertLess(time.monotonic() - started, 3)


if __name__ == "__main__":
    unittest.main()
