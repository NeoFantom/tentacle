"""Minimal ctypes inotify wrapper (Linux only, no dependencies) for an asyncio loop."""
from __future__ import annotations

import ctypes
import ctypes.util
import os
import struct

IN_MODIFY = 0x002
IN_CLOSE_WRITE = 0x008
IN_MOVED_FROM = 0x040
IN_MOVED_TO = 0x080
IN_CREATE = 0x100
IN_DELETE = 0x200
IN_IGNORED = 0x8000
IN_NONBLOCK = 0o4000
IN_CLOEXEC = 0o2000000

_HDR = struct.Struct("iIII")


class Inotify:
    def __init__(self):
        name = ctypes.util.find_library("c")
        if not name:
            raise OSError("libc not found; the console agent needs Linux")
        self._libc = ctypes.CDLL(name, use_errno=True)
        if not hasattr(self._libc, "inotify_init1"):
            raise OSError("inotify is not available; the console agent needs Linux")
        self.fd = self._libc.inotify_init1(IN_NONBLOCK | IN_CLOEXEC)
        if self.fd < 0:
            raise OSError(ctypes.get_errno(), "inotify_init1")
        self.wd_path: dict[int, str] = {}
        self.path_wd: dict[str, int] = {}

    def watch(self, path: str, mask: int) -> int | None:
        if path in self.path_wd:
            return self.path_wd[path]
        wd = self._libc.inotify_add_watch(self.fd, os.fsencode(path), mask)
        if wd < 0:
            return None
        self.wd_path[wd] = path
        self.path_wd[path] = wd
        return wd

    def unwatch(self, path: str) -> None:
        wd = self.path_wd.pop(path, None)
        if wd is not None:
            self.wd_path.pop(wd, None)
            self._libc.inotify_rm_watch(self.fd, wd)

    def read(self) -> list[tuple[str, int, str]]:
        """All pending events as (watched path, mask, name)."""
        out: list[tuple[str, int, str]] = []
        try:
            data = os.read(self.fd, 65536)
        except BlockingIOError:
            return out
        i = 0
        while i + _HDR.size <= len(data):
            wd, mask, _cookie, ln = _HDR.unpack_from(data, i)
            name = data[i + _HDR.size:i + _HDR.size + ln].rstrip(b"\0").decode("utf-8", "replace")
            i += _HDR.size + ln
            path = self.wd_path.get(wd)
            if mask & IN_IGNORED:
                if path is not None:
                    self.wd_path.pop(wd, None)
                    self.path_wd.pop(path, None)
                continue
            if path is not None:
                out.append((path, mask, name))
        return out

    def close(self) -> None:
        try:
            os.close(self.fd)
        except OSError:
            pass
