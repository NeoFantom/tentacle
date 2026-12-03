"""Offline regression tests for friendly computer names."""
import subprocess
import unittest
from unittest import mock

from tentacle.console import device_name


class ComputerNameTests(unittest.TestCase):
    def setUp(self):
        self.run = self.enterContext(mock.patch.object(device_name.subprocess, "run"))
        self.hostname = self.enterContext(mock.patch.object(
            device_name.socket, "gethostname", return_value="test-host"))
        self.run.return_value = subprocess.CompletedProcess([], 0, "我的电脑\n")

    def test_configured_name_has_priority_without_system_queries(self):
        self.assertEqual(device_name.computer_name("  Work computer  "), "Work computer")
        self.run.assert_not_called()
        self.hostname.assert_not_called()

    def test_friendly_unicode_name_replaces_technical_hostname(self):
        self.assertEqual(device_name.computer_name(), "我的电脑")
        self.hostname.assert_not_called()
        self.run.assert_called_once_with(
            ["hostnamectl", "--pretty"], stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            encoding="utf-8", timeout=2, check=False,
        )

    def test_whitespace_override_uses_system_name(self):
        self.assertEqual(device_name.computer_name(" \t "), "我的电脑")

    def test_empty_or_failed_friendly_name_falls_back_to_hostname(self):
        for status, output in [(0, ""), (0, " \n"), (1, "unavailable")]:
            with self.subTest(status=status, output=output):
                self.run.return_value = subprocess.CompletedProcess([], status, output)
                self.assertEqual(device_name.computer_name(), "test-host")

    def test_unavailable_or_slow_system_service_falls_back_to_hostname(self):
        for error in [FileNotFoundError(), PermissionError(),
                      subprocess.TimeoutExpired("hostnamectl", 2), UnicodeError()]:
            with self.subTest(error=type(error).__name__):
                self.run.side_effect = error
                self.assertEqual(device_name.computer_name(), "test-host")

    def test_no_system_name_uses_generic_fallback(self):
        self.run.side_effect = FileNotFoundError()
        self.hostname.return_value = "  "
        self.assertEqual(device_name.computer_name(), "computer")
        self.hostname.side_effect = OSError()
        self.assertEqual(device_name.computer_name(), "computer")

    def test_names_keep_existing_length_limit(self):
        label = "电" * 100
        self.assertEqual(device_name.computer_name(label), label[:80])
        self.run.return_value = subprocess.CompletedProcess([], 0, label)
        self.assertEqual(device_name.computer_name(), label[:80])
        self.run.return_value = subprocess.CompletedProcess([], 0, "")
        self.hostname.return_value = label
        self.assertEqual(device_name.computer_name(), label[:80])


class OsKindTests(unittest.TestCase):
    def test_each_system(self):
        wsl_kernel = "Linux version 6.6.87.2-microsoft-standard-WSL2 (gcc) #1 SMP"
        self.assertEqual(device_name.os_kind("Linux", wsl_kernel, {}), "wsl")
        self.assertEqual(device_name.os_kind("Linux", "Linux version 6.8.0-generic", {"WSL_DISTRO_NAME": "Ubuntu"}), "wsl")
        self.assertEqual(device_name.os_kind("Linux", "Linux version 6.8.0-generic (buildd@ubuntu)", {}), "linux")
        self.assertEqual(device_name.os_kind("Darwin", None, {}), "macos")
        self.assertEqual(device_name.os_kind("Windows", None, {}), "windows")
        self.assertEqual(device_name.os_kind("FreeBSD", None, {}), "")

    def test_unreadable_proc_version_is_plain_linux(self):
        with mock.patch.object(device_name.Path, "read_text", side_effect=OSError):
            self.assertEqual(device_name.os_kind("Linux", None, {}), "linux")
