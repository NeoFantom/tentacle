"""A small, faithful in-process implementation of the phone HTTP API v1.

The fake server deliberately exposes a caller-provided temporary directory as
the primary storage root.  It is shared test infrastructure: client, sync, and
pipeline tests can exercise the real HTTP protocol without network access or
Android-specific paths.
"""
from __future__ import annotations

import email.utils
import hmac
import json
import mimetypes
import os
import re
import threading
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit


_ANDROID_PRIMARY = Path("/storage/emulated/0")
_RANGE_RE = re.compile(r"bytes=(\d*)-(\d*)\Z")


class _ApiError(Exception):
    def __init__(self, status: int, code: str, message: str):
        super().__init__(message)
        self.status = status
        self.code = code
        self.message = message


class _Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(
        self,
        address,
        root: Path,
        token: str,
        timezone: str,
        clock_offset_s: float,
        app: str,
        requests: list[dict[str, object]],
        request_logs: dict[str, bytes],
        request_updates: list[tuple[str, str, str]],
        request_condition: threading.Condition,
        claim_conflicts: set[str],
        request_features: dict[str, bool] | None,
        codes: list[dict[str, object]],
        codes_enabled: bool,
        code_condition: threading.Condition,
        code_queries: list[tuple[int | None, int]],
        notifications: dict[str, dict[str, object]],
        notify_requests: list[dict[str, object]],
        notify_condition: threading.Condition,
        notify_options: dict[str, object],
    ):
        self.root = root.resolve(strict=True)
        self.token = token
        self.timezone = timezone
        self.clock_offset_s = clock_offset_s
        self.app = app
        self.requests = requests
        self.request_logs = request_logs
        self.request_updates = request_updates
        self.request_condition = request_condition
        self.claim_conflicts = claim_conflicts
        self.request_features = request_features
        self.codes = codes
        self.codes_enabled = codes_enabled
        self.code_condition = code_condition
        self.code_queries = code_queries
        self.notifications = notifications
        self.notify_requests = notify_requests
        self.notify_condition = notify_condition
        self.notify_options = notify_options
        super().__init__(address, _Handler)


class _Handler(BaseHTTPRequestHandler):
    server: _Server
    protocol_version = "HTTP/1.1"

    def log_message(self, _format: str, *args) -> None:
        pass

    def do_GET(self) -> None:
        self._at_request_boundary(self._dispatch, head=False)

    def do_HEAD(self) -> None:
        self._at_request_boundary(self._dispatch, head=True)

    def do_POST(self) -> None:
        self._at_request_boundary(self._dispatch_post)

    def do_PUT(self) -> None:
        self._at_request_boundary(self._dispatch_put)

    do_PATCH = do_PUT
    do_DELETE = do_PUT
    do_OPTIONS = do_PUT
    do_TRACE = do_PUT
    do_CONNECT = do_PUT

    def _at_request_boundary(self, action, **kwargs) -> None:
        try:
            action(**kwargs)
        except (BrokenPipeError, ConnectionResetError):
            # Bounded reads intentionally close the response before the fake
            # server has finished writing a potentially large file.  That is
            # a normal client action, not an API failure to report or log.
            self.close_connection = True

    def _method_not_allowed(self) -> None:
        if not self._authorized():
            self._send_error(HTTPStatus.UNAUTHORIZED, "unauthorized", "Invalid bearer token")
            return
        self._send_error(
            HTTPStatus.METHOD_NOT_ALLOWED,
            "method_not_allowed",
            "Method not allowed",
            headers={"Allow": "GET, HEAD, POST"},
        )

    def _dispatch(self, *, head: bool) -> None:
        try:
            if not self._authorized():
                raise _ApiError(401, "unauthorized", "Invalid bearer token")
            parsed = urlsplit(self.path)
            query = parse_qs(parsed.query, keep_blank_values=True)
            if head and parsed.path != "/v1/file":
                raise _ApiError(405, "method_not_allowed", "HEAD is only supported for /v1/file")
            if parsed.path == "/v1/ping":
                self._require_no_unknown(query, set())
                self._ping()
            elif parsed.path == "/v1/ls":
                self._ls(query)
            elif parsed.path == "/v1/stat":
                self._stat(query)
            elif parsed.path == "/v1/find":
                self._find(query)
            elif parsed.path == "/v1/file":
                self._file(query, head=head)
            elif parsed.path == "/v1/requests":
                self._requests(query)
            elif parsed.path == "/v1/codes":
                self._codes(query)
            elif parsed.path == "/v1/notifications":
                self._phone_notifications(query)
            elif parsed.path == "/v1/sms":
                self._sms(query)
            elif parsed.path == "/v1/notify/questions":
                self._notify_questions()
            elif re.fullmatch(r"/v1/notify/[A-Za-z0-9_-]{1,64}", parsed.path):
                self._notification(parsed.path.split("/")[-1], query)
            elif re.fullmatch(r"/v1/requests/[A-Za-z0-9_-]{1,64}/log", parsed.path):
                self._request_log(parsed.path.split("/")[-2], query)
            else:
                raise _ApiError(404, "not_found", "Endpoint not found")
        except _ApiError as exc:
            self._send_error(exc.status, exc.code, exc.message)
        except (BrokenPipeError, ConnectionResetError):
            raise
        except (OSError, ValueError) as exc:
            self._send_error(500, "internal", str(exc) or "Internal server error")

    def _dispatch_put(self) -> None:
        try:
            if not self._authorized():
                raise _ApiError(401, "unauthorized", "Invalid bearer token")
            parsed = urlsplit(self.path)
            if parsed.path != "/v1/notify/questions":
                raise _ApiError(405, "method_not_allowed", "Method not allowed")
            self._put_notify_questions()
        except _ApiError as exc:
            self._send_error(exc.status, exc.code, exc.message)

    def _dispatch_post(self) -> None:
        try:
            if not self._authorized():
                raise _ApiError(401, "unauthorized", "Invalid bearer token")
            parsed = urlsplit(self.path)
            query = parse_qs(parsed.query, keep_blank_values=True)
            self._require_no_unknown(query, set())
            if parsed.path == "/v1/notify":
                self._notify()
            else:
                match = re.fullmatch(r"/v1/requests/([A-Za-z0-9_-]{1,64})", parsed.path)
                if match is None:
                    raise _ApiError(404, "not_found", "Endpoint not found")
                self._update_request(match.group(1))
        except _ApiError as exc:
            self._send_error(exc.status, exc.code, exc.message)
        except (BrokenPipeError, ConnectionResetError):
            raise
        except (OSError, ValueError) as exc:
            self._send_error(500, "internal", str(exc) or "Internal server error")

    def _authorized(self) -> bool:
        supplied = self.headers.get("Authorization", "")
        expected = f"Bearer {self.server.token}"
        return hmac.compare_digest(supplied.encode(), expected.encode())

    @staticmethod
    def _one(query: dict[str, list[str]], name: str, default: str | None = None) -> str | None:
        values = query.get(name)
        if not values:
            return default
        if len(values) != 1:
            raise _ApiError(400, "bad_request", f"Query parameter {name} must appear once")
        return values[0]

    @staticmethod
    def _require_no_unknown(query: dict[str, list[str]], allowed: set[str]) -> None:
        unknown = set(query) - allowed
        if unknown:
            raise _ApiError(400, "bad_request", f"Unknown query parameter: {sorted(unknown)[0]}")

    @classmethod
    def _bool(cls, query: dict[str, list[str]], name: str, default: bool = False) -> bool:
        value = cls._one(query, name, "1" if default else "0")
        if value not in {"0", "1"}:
            raise _ApiError(400, "bad_request", f"{name} must be 0 or 1")
        return value == "1"

    @classmethod
    def _int(
        cls,
        query: dict[str, list[str]],
        name: str,
        default: int | None,
        *,
        minimum: int | None = None,
        maximum: int | None = None,
    ) -> int | None:
        raw = cls._one(query, name, None)
        if raw is None or raw == "":
            return default
        try:
            value = int(raw)
        except ValueError:
            raise _ApiError(400, "bad_request", f"{name} must be an integer") from None
        if minimum is not None and value < minimum:
            raise _ApiError(400, "bad_request", f"{name} must be at least {minimum}")
        if maximum is not None and value > maximum:
            raise _ApiError(400, "bad_request", f"{name} must be at most {maximum}")
        return value

    def _resolve(self, text: str | None) -> Path:
        value = text or ""
        if value in {"", "/", "."}:
            lexical = self.server.root
        else:
            supplied = Path(value)
            if supplied == _ANDROID_PRIMARY:
                lexical = self.server.root
            elif supplied.is_relative_to(_ANDROID_PRIMARY):
                lexical = self.server.root.joinpath(*supplied.relative_to(_ANDROID_PRIMARY).parts)
            elif supplied.is_absolute():
                lexical = supplied
            else:
                lexical = self.server.root / supplied

        # Deny these paths before resolution too, so a symlink located below a
        # protected Android directory cannot escape the policy check.
        self._deny_android_path(lexical)
        try:
            resolved = lexical.resolve(strict=False)
        except (OSError, RuntimeError):
            raise _ApiError(403, "forbidden", "Path cannot be resolved") from None
        if not resolved.is_relative_to(self.server.root):
            raise _ApiError(403, "forbidden", "Path is outside the storage root")
        self._deny_android_path(resolved)
        return resolved

    def _deny_android_path(self, path: Path) -> None:
        try:
            relative = path.relative_to(self.server.root)
        except ValueError:
            return
        parts = [part.casefold() for part in relative.parts]
        if len(parts) >= 2 and parts[0] == "android" and parts[1] in {"data", "obb"}:
            raise _ApiError(403, "forbidden", "Android app-private storage is not readable")

    @staticmethod
    def _kind(path: Path) -> str:
        if path.is_file():
            return "file"
        if path.is_dir():
            return "dir"
        return "other"

    def _entry(self, path: Path) -> dict[str, object]:
        resolved = path.resolve(strict=True)
        if not resolved.is_relative_to(self.server.root):
            raise _ApiError(403, "forbidden", "Path is outside the storage root")
        self._deny_android_path(resolved)
        stat = resolved.stat()
        kind = self._kind(resolved)
        return {
            "name": resolved.name or self.server.root.name,
            "path": str(resolved),
            "type": kind,
            "size": stat.st_size if kind == "file" else 0,
            "mtime_ms": stat.st_mtime_ns // 1_000_000,
        }

    def _existing(self, text: str | None, *, directory: bool = False, file: bool = False) -> Path:
        path = self._resolve(text)
        if not path.exists():
            raise _ApiError(404, "not_found", "Path not found")
        if directory and not path.is_dir():
            raise _ApiError(400, "bad_request", "Path is not a directory")
        if file and not path.is_file():
            raise _ApiError(400, "bad_request", "Path is not a file")
        return path

    def _ping(self) -> None:
        reply = {
                "app": self.server.app,
                "api": 1,
                "version": "0.2.0",
                "device": "Fake Phone",
                "android_sdk": 35,
                "roots": [{"id": "primary", "path": str(self.server.root), "label": "Internal"}],
                "all_files_access": True,
                "time_ms": time.time_ns() // 1_000_000 + int(self.server.clock_offset_s * 1000),
                "timezone": self.server.timezone,
            }
        if self.server.request_features is not None:
            reply["requests"] = dict(self.server.request_features)
        if self.server.phone_feed.notifications_supported:
            reply["phone_notifications"] = {"enabled": self.server.phone_feed.notifications_enabled,
                                            **(self.server.phone_feed.notification_health or {})}
        if self.server.phone_feed.sms_supported:
            reply["sms"] = {"enabled": self.server.phone_feed.sms_enabled}
        self._send_json(200, reply)

    def _ls(self, query: dict[str, list[str]]) -> None:
        self._require_no_unknown(query, {"path", "hidden"})
        directory = self._existing(self._one(query, "path", ""), directory=True)
        hidden = self._bool(query, "hidden")
        entries = []
        for child in directory.iterdir():
            if not hidden and child.name.startswith("."):
                continue
            try:
                entries.append(self._entry(child))
            except (FileNotFoundError, _ApiError):
                # Android/data, dangling links, and links outside roots are
                # absent from directory listings rather than breaking them.
                continue
        entries.sort(key=lambda item: (item["type"] != "dir", str(item["name"]).casefold(), str(item["name"])))
        self._send_json(200, {"path": str(directory), "entries": entries})

    def _stat(self, query: dict[str, list[str]]) -> None:
        self._require_no_unknown(query, {"path"})
        value = self._one(query, "path", None)
        if value is None:
            raise _ApiError(400, "bad_request", "path is required")
        self._send_json(200, self._entry(self._existing(value)))

    def _find(self, query: dict[str, list[str]]) -> None:
        allowed = {"root", "ext", "name", "since_ms", "until_ms", "type", "max_depth", "limit", "sort", "hidden"}
        self._require_no_unknown(query, allowed)
        root = self._existing(self._one(query, "root", ""), directory=True)
        hidden = self._bool(query, "hidden")
        extensions = self._extensions(self._one(query, "ext", ""))
        name = (self._one(query, "name", "") or "").casefold()
        since = self._int(query, "since_ms", None)
        until = self._int(query, "until_ms", None)
        if since is not None and until is not None and since > until:
            raise _ApiError(400, "bad_request", "since_ms must not exceed until_ms")
        wanted_type = self._one(query, "type", "file")
        if wanted_type not in {"file", "dir", "any"}:
            raise _ApiError(400, "bad_request", "type must be file, dir, or any")
        max_depth = self._int(query, "max_depth", 12, minimum=0)
        limit = self._int(query, "limit", 500, minimum=1, maximum=5000)
        sort = self._one(query, "sort", "mtime_desc")
        if sort not in {"mtime_desc", "mtime_asc", "name"}:
            raise _ApiError(400, "bad_request", "sort must be mtime_desc, mtime_asc, or name")

        entries: list[dict[str, object]] = []
        for current, directory_names, file_names in os.walk(root, followlinks=False):
            current_path = Path(current)
            depth = len(current_path.relative_to(root).parts)
            kept_directories = []
            for directory_name in directory_names:
                candidate = current_path / directory_name
                if not hidden and directory_name.startswith("."):
                    continue
                try:
                    resolved = self._resolve(str(candidate))
                    if not resolved.is_dir() or candidate.is_symlink():
                        continue
                    kept_directories.append(directory_name)
                except _ApiError:
                    continue
            directory_names[:] = kept_directories if depth < max_depth else []

            names: list[str] = []
            if depth < max_depth:
                names.extend(kept_directories)
                names.extend(file_names)
            for child_name in names:
                if not hidden and child_name.startswith("."):
                    continue
                candidate = current_path / child_name
                try:
                    entry = self._entry(candidate)
                except (FileNotFoundError, OSError, _ApiError):
                    continue
                if wanted_type != "any" and entry["type"] != wanted_type:
                    continue
                if extensions and entry["type"] == "file":
                    suffix = Path(str(entry["name"])).suffix.removeprefix(".").casefold()
                    if suffix not in extensions:
                        continue
                elif extensions:
                    continue
                if name and name not in str(entry["name"]).casefold():
                    continue
                mtime_ms = int(entry["mtime_ms"])
                if since is not None and mtime_ms < since:
                    continue
                if until is not None and mtime_ms > until:
                    continue
                entries.append(entry)

        if sort == "mtime_desc":
            entries.sort(key=lambda item: (-int(item["mtime_ms"]), str(item["path"]).casefold()))
        elif sort == "mtime_asc":
            entries.sort(key=lambda item: (int(item["mtime_ms"]), str(item["path"]).casefold()))
        else:
            entries.sort(key=lambda item: (str(item["name"]).casefold(), str(item["path"]).casefold()))
        truncated = len(entries) > limit
        self._send_json(200, {"root": str(root), "entries": entries[:limit], "truncated": truncated})

    @staticmethod
    def _extensions(raw: str | None) -> set[str]:
        if not raw:
            return set()
        extensions = set()
        for value in raw.split(","):
            if not value or value.startswith(".") or "/" in value or "\\" in value:
                raise _ApiError(400, "bad_request", "ext must be comma-separated extensions without dots")
            extensions.add(value.casefold())
        return extensions

    def _requests(self, query: dict[str, list[str]]) -> None:
        self._require_no_unknown(query, {"wait"})
        wait_s = self._int(query, "wait", 0, minimum=0, maximum=60)
        assert wait_s is not None
        deadline = time.monotonic() + wait_s
        with self.server.request_condition:
            while wait_s and not any(item["status"] == "new" for item in self.server.requests):
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                self.server.request_condition.wait(remaining)
            requests = [dict(item) for item in reversed(self.server.requests)]
        self._send_json(
            200,
            {"requests": requests, "now_ms": time.time_ns() // 1_000_000},
        )

    def _codes(self, query: dict[str, list[str]]) -> None:
        self._require_no_unknown(query, {"since", "wait"})
        since = self._int(query, "since", 0, minimum=0)
        wait_s = self._int(query, "wait", 0, minimum=0, maximum=60)
        assert since is not None and wait_s is not None
        self.server.code_queries.append(
            (None if "since" not in query else since, wait_s),
        )
        deadline = time.monotonic() + wait_s
        with self.server.code_condition:
            while (self.server.codes_enabled and wait_s and not any(
                    int(item["received_ms"]) > since for item in self.server.codes)):
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                self.server.code_condition.wait(remaining)
            enabled = self.server.codes_enabled
            codes = ([dict(item) for item in self.server.codes
                      if int(item["received_ms"]) > since] if enabled else [])
        codes.sort(key=lambda item: int(item["received_ms"]))
        now_ms = time.time_ns() // 1_000_000 + int(self.server.clock_offset_s * 1000)
        self._send_json(200, {"codes": codes, "now_ms": now_ms, "enabled": enabled})

    def _phone_notifications(self, query: dict[str, list[str]]) -> None:
        feed = self.server.phone_feed
        if not feed.notifications_supported:
            raise _ApiError(404, "not_found", "Endpoint not found")
        self._require_no_unknown(query, {"since", "wait", "app", "limit"})
        since = self._int(query, "since", 0, minimum=0)
        wait = self._int(query, "wait", 0, minimum=0, maximum=60)
        limit = self._int(query, "limit", 500, minimum=1, maximum=500)
        app = self._one(query, "app", "")
        feed.notification_queries.append(dict(since=since, wait=wait, app=app, limit=limit))
        deadline = time.monotonic() + wait
        with feed._phone_notification_condition:
            def selected():
                return sorted((dict(item) for item in feed._phone_notifications
                               if item["updated_ms"] > since
                               and (not app or item["package"] == app)),
                              key=lambda item: item["updated_ms"], reverse=True)[:limit]

            while feed.notifications_enabled and wait and not selected():
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                feed._phone_notification_condition.wait(remaining)
            enabled = feed.notifications_enabled
            if not enabled and feed.notifications_off_403:
                raise _ApiError(403, "disabled", "Sharing is off")
            entries = selected() if enabled else []
        self._send_json(200, {"notifications": entries, "enabled": enabled,
                             "now_ms": time.time_ns() // 1_000_000
                             + int(feed.clock_offset_s * 1000),
                             **(feed.notification_health or {})})

    def _notification(self, notification_id: str, query: dict[str, list[str]]) -> None:
        self._require_no_unknown(query, {"wait"})
        wait_s = self._int(query, "wait", 0, minimum=0, maximum=60)
        assert wait_s is not None
        deadline = time.monotonic() + wait_s
        with self.server.notify_condition:
            item = self.server.notifications.get(notification_id)
            if item is None:
                raise _ApiError(404, "not_found", "Notification not found")
            while wait_s and item["state"] == "shown":
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                self.server.notify_condition.wait(remaining)
            reply = {
                "id": item["id"], "level": item["level"], "state": item["state"],
            }
            if "acknowledged_ms" in item:
                reply["acknowledged_ms"] = item["acknowledged_ms"]
        self._send_json(200, reply)

    def _notify(self) -> None:
        raw_length = self.headers.get("Content-Length", "")
        if not raw_length.isdigit():
            raise _ApiError(400, "bad_request", "Content-Length is required")
        length = int(raw_length)
        if length > 16 * 1024:
            raise _ApiError(400, "bad_request", "Request body is too large")
        try:
            body = json.loads(self.rfile.read(length).decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            raise _ApiError(400, "bad_request", "Body must be valid JSON") from None
        if not isinstance(body, dict):
            raise _ApiError(400, "bad_request", "Body must be an object")
        notification_id = body.get("id")
        text = body.get("text")
        title = body.get("title")
        level = body.get("level", "normal")
        if (set(body) - {"id", "text", "title", "level"}
                or not isinstance(notification_id, str)
                or re.fullmatch(r"[A-Za-z0-9_-]{1,64}", notification_id) is None
                or not isinstance(text, str) or not 1 <= len(text) <= 1000
                or (title is not None and (not isinstance(title, str) or len(title) > 100))
                or level not in {"normal", "urgent", "forced"}):
            raise _ApiError(400, "bad_request", "Invalid notification")
        if level == "forced" and not self.server.notify_options["forced_supported"]:
            raise _ApiError(400, "bad_request", "Invalid notification level")
        with self.server.notify_condition:
            existing = self.server.notifications.get(notification_id)
            canonical = {"id": notification_id, "text": text, "title": title, "level": level}
            if existing is not None:
                if existing["request"] != canonical:
                    raise _ApiError(409, "conflict", "Notification ID has different content")
                reply = dict(existing["delivery"])
            else:
                if self.server.notify_options["rate_limited"]:
                    raise _ApiError(429, "rate_limited", "Notification rate limit exceeded")
                actual_level = level
                downgraded = False
                reason = None
                shown = bool(self.server.notify_options["shown"])
                if level == "urgent" and not self.server.notify_options["urgent_allowed"]:
                    actual_level = "normal"
                    downgraded = True
                    reason = "urgent_not_allowed"
                elif level == "urgent" and not self.server.notify_options["full_screen_allowed"]:
                    reason = "full_screen_not_allowed"
                elif level == "forced" and not self.server.notify_options["forced_allowed"]:
                    actual_level = "urgent" if self.server.notify_options["urgent_allowed"] else "normal"
                    downgraded = True
                    reason = "forced_not_allowed"
                elif level == "forced" and not self.server.notify_options["full_screen_allowed"]:
                    reason = "full_screen_not_allowed"
                if not shown:
                    reason = str(self.server.notify_options["not_shown_reason"])
                reply = {
                    "id": notification_id, "level": actual_level,
                    "downgraded": downgraded, "shown": shown,
                }
                if reason is not None:
                    reply["reason"] = reason
                self.server.notifications[notification_id] = {
                    "id": notification_id, "level": actual_level, "state": "shown",
                    "request": canonical, "delivery": dict(reply),
                }
                self.server.notify_requests.append(dict(body))
        self._send_json(200, reply)

    def _notify_questions(self) -> None:
        if not self.server.notify_options["questions_supported"]:
            raise _ApiError(404, "not_found", "Endpoint not found")
        questions = self.server.notify_options["questions"]
        counts = {lang: sum(item["lang"] == lang for item in questions) for lang in ("en", "zh")}
        source = "computer" if questions else "bundled"
        if source == "bundled":
            counts = {"en": 45, "zh": 45}
        reply = {"source": source, "count": sum(counts.values()), "counts": counts}
        if source == "computer":
            reply["updated_ms"] = self.server.notify_options["questions_updated_ms"]
        self._send_json(200, reply)

    def _put_notify_questions(self) -> None:
        if not self.server.notify_options["questions_supported"]:
            raise _ApiError(405, "method_not_allowed", "Method not allowed")
        raw_length = self.headers.get("Content-Length", "")
        if not raw_length.isdigit() or int(raw_length) > 64 * 1024:
            raise _ApiError(400, "bad_request", "Invalid question body")
        try:
            body = json.loads(self.rfile.read(int(raw_length)).decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            raise _ApiError(400, "bad_request", "Invalid question body") from None
        if not isinstance(body, dict) or set(body) != {"questions"} or not isinstance(body["questions"], list):
            raise _ApiError(400, "bad_request", "Invalid question body")
        self.server.notify_options["questions"] = body["questions"]
        self.server.notify_options["questions_updated_ms"] = time.time_ns() // 1_000_000
        self._notify_questions()

    def _update_request(self, request_id: str) -> None:
        raw_length = self.headers.get("Content-Length", "")
        if not raw_length.isdigit():
            raise _ApiError(400, "bad_request", "Content-Length is required")
        length = int(raw_length)
        if length > 16 * 1024:
            raise _ApiError(400, "bad_request", "Request body is too large")
        try:
            body = json.loads(self.rfile.read(length).decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            raise _ApiError(400, "bad_request", "Body must be valid JSON") from None
        if not isinstance(body, dict) or set(body) != {"status", "message"}:
            raise _ApiError(400, "bad_request", "Body must contain status and message")
        status = body["status"]
        message = body["message"]
        if status not in {"working", "done", "failed", "new"}:
            raise _ApiError(400, "bad_request", "Invalid request status")
        if not isinstance(message, str) or len(message) > 1000:
            raise _ApiError(400, "bad_request", "Invalid request message")

        modern = self.server.request_features is not None
        allowed = {
            "new": {"working", "failed"},
            "working": {"done", "failed", "new"},
            "done": {"done", "failed"} if modern else set(),
            "failed": {"done", "failed", "new"} if modern else set(),
        }
        with self.server.request_condition:
            request = next(
                (item for item in self.server.requests if item["id"] == request_id), None,
            )
            if request is None:
                raise _ApiError(404, "not_found", "Request not found")
            if status == "working" and request_id in self.server.claim_conflicts:
                raise _ApiError(409, "conflict", "Request was claimed elsewhere")
            if status not in allowed[str(request["status"])]:
                raise _ApiError(409, "conflict", "Request transition is not allowed")
            request["status"] = status
            request["message"] = message
            request["updated_ms"] = time.time_ns() // 1_000_000
            self.server.request_updates.append((request_id, status, message))
            reply = dict(request)
            self.server.request_condition.notify_all()
        self._send_json(200, reply)

    def _request_log(self, request_id: str, query: dict[str, list[str]]) -> None:
        self._require_no_unknown(query, set())
        with self.server.request_condition:
            request = next(
                (item for item in self.server.requests if item["id"] == request_id), None,
            )
            body = self.server.request_logs.get(request_id)
        if request is None or body is None:
            raise _ApiError(404, "not_found", "Request log not found")
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _file(self, query: dict[str, list[str]], *, head: bool) -> None:
        self._require_no_unknown(query, {"path"})
        value = self._one(query, "path", None)
        if value is None:
            raise _ApiError(400, "bad_request", "path is required")
        path = self._existing(value, file=True)
        stat = path.stat()
        size = stat.st_size
        mtime_ms = stat.st_mtime_ns // 1_000_000
        etag = f'"{size}-{mtime_ms}"'
        start, end, status = 0, size - 1, HTTPStatus.OK
        range_header = self.headers.get("Range")
        if_range = self.headers.get("If-Range")
        if range_header is not None and (if_range is None or if_range.strip() == etag):
            start, end = self._parse_range(range_header, size)
            status = HTTPStatus.PARTIAL_CONTENT

        length = 0 if size == 0 else end - start + 1
        content_type = mimetypes.guess_type(path.name)[0] or "application/octet-stream"
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(length))
        self.send_header("Last-Modified", email.utils.formatdate(stat.st_mtime, usegmt=True))
        self.send_header("ETag", etag)
        self.send_header("Accept-Ranges", "bytes")
        if status == HTTPStatus.PARTIAL_CONTENT:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        if head or length == 0:
            return
        with path.open("rb") as stream:
            stream.seek(start)
            remaining = length
            while remaining:
                chunk = stream.read(min(64 * 1024, remaining))
                if not chunk:
                    break
                self.wfile.write(chunk)
                remaining -= len(chunk)

    @staticmethod
    def _parse_range(header: str, size: int) -> tuple[int, int]:
        match = _RANGE_RE.fullmatch(header.strip())
        if match is None or size == 0:
            raise _ApiError(416, "range_not_satisfiable", "Requested range is not satisfiable")
        first, last = match.groups()
        if not first and not last:
            raise _ApiError(416, "range_not_satisfiable", "Requested range is not satisfiable")
        if first:
            start = int(first)
            end = int(last) if last else size - 1
            if start >= size or end < start:
                raise _ApiError(416, "range_not_satisfiable", "Requested range is not satisfiable")
            end = min(end, size - 1)
        else:
            suffix = int(last)
            if suffix <= 0:
                raise _ApiError(416, "range_not_satisfiable", "Requested range is not satisfiable")
            start = max(0, size - suffix)
            end = size - 1
        return start, end

    def _send_json(self, status: int, payload: object, *, headers: dict[str, str] | None = None) -> None:
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def _send_error(
        self,
        status: int,
        code: str,
        message: str,
        *,
        headers: dict[str, str] | None = None,
    ) -> None:
        self._send_json(status, {"error": code, "message": message}, headers=headers)
    def _sms(self, query: dict[str, list[str]]) -> None:
        phone = self.server.phone_feed
        if not phone.sms_supported:
            raise _ApiError(404, "not_found", "Endpoint not found")
        self._require_no_unknown(query, {"since", "wait", "box", "address", "q", "limit"})
        since = self._int(query, "since", 0, minimum=0)
        wait = self._int(query, "wait", 0, minimum=0, maximum=60)
        limit = self._int(query, "limit", 200, minimum=1, maximum=500)
        box = self._one(query, "box", "all")
        if box not in {"inbox", "sent", "all"}:
            raise _ApiError(400, "bad_request", "Invalid box")
        address = self._one(query, "address", "").casefold()
        text = self._one(query, "q", "").casefold()
        phone.sms_queries.append(dict(since=since, wait=wait, box=box, address=address, q=text, limit=limit))
        deadline = time.monotonic() + wait
        with phone._sms_condition:
            def readable():
                return phone.sms_enabled and phone.sms_permission == "granted"

            def selected():
                return sorted((dict(item) for item in phone._sms
                               if item["date_ms"] > since
                               and (box == "all" or item["box"] == box)
                               and address in str(item["address"]).casefold()
                               and text in str(item["body"]).casefold()),
                              key=lambda item: (item["date_ms"], item["id"]), reverse=True)[:limit]

            while readable() and wait and not selected():
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                phone._sms_condition.wait(remaining)
            messages = selected() if readable() else []
            reply = {"messages": messages, "now_ms": time.time_ns() // 1_000_000
                     + int(phone.clock_offset_s * 1000),
                     "enabled": phone.sms_enabled, "permission": phone.sms_permission}
        self._send_json(200, reply)


class FakePhone:
    """Run the fake phone API in a background thread.

    Use as ``with FakePhone(root) as phone:``.  ``phone.url`` is available
    after entering the context, and is also populated immediately for callers
    that explicitly invoke ``start()``.
    """

    def __init__(
        self,
        root_dir: str | os.PathLike[str],
        token: str = "t",
        timezone: str = "Asia/Shanghai",
        clock_offset_s: float = 0,
        app: str = "tentacle",
        codes_enabled: bool = True,
        notify_urgent_allowed: bool = False,
        notify_full_screen_allowed: bool = True,
        notify_forced_allowed: bool = False,
        notify_forced_supported: bool = True,
        notify_questions_supported: bool = True,
        notify_shown: bool = True,
        notify_not_shown_reason: str = "notifications_disabled",
        request_features: dict[str, bool] | None = None,
        advertise_request_features: bool = True,
        notifications_enabled: bool = True,
        notifications_supported: bool = True,
        notifications_off_403: bool = False,
        sms_enabled: bool = True,
        sms_supported: bool = True,
        sms_permission: str = "granted",
    ):
        self.root_dir = Path(root_dir)
        self.token = token
        self.timezone = timezone
        self.clock_offset_s = clock_offset_s
        self.app = app
        self.codes_enabled = codes_enabled
        self.notifications_enabled = notifications_enabled
        self.notifications_supported = notifications_supported
        self.notifications_off_403 = notifications_off_403
        self._phone_notifications: list[dict[str, object]] = []
        self._next_phone_notification = 0
        self._phone_notification_cursor = 0
        self._phone_notification_condition = threading.Condition()
        self.notification_queries: list[dict[str, object]] = []
        # Optional listener health fields, e.g. {"listener_connected": False, "last_capture_ms": None}.
        self.notification_health: dict[str, object] | None = None
        self.sms_enabled = sms_enabled
        self.sms_supported = sms_supported
        self.sms_permission = sms_permission
        self._sms: list[dict[str, object]] = []
        self._next_sms = 1
        self._sms_condition = threading.Condition()
        self.sms_queries: list[dict[str, object]] = []
        self.url = ""
        self._requests: list[dict[str, object]] = []
        self._request_logs: dict[str, bytes] = {}
        self.request_updates: list[tuple[str, str, str]] = []
        self.claim_conflicts: set[str] = set()
        self.request_features = (
            ({"followup": True, "retry": True} if request_features is None else request_features)
            if advertise_request_features else None
        )
        self._request_condition = threading.Condition()
        self._next_request = 1
        self._codes: list[dict[str, object]] = []
        self._code_condition = threading.Condition()
        self._next_code = 1
        self.code_queries: list[tuple[int | None, int]] = []
        self._notifications: dict[str, dict[str, object]] = {}
        self.notify_requests: list[dict[str, object]] = []
        self._notify_condition = threading.Condition()
        self.notify_options: dict[str, object] = {
            "urgent_allowed": notify_urgent_allowed,
            "full_screen_allowed": notify_full_screen_allowed,
            "forced_allowed": notify_forced_allowed,
            "forced_supported": notify_forced_supported,
            "questions_supported": notify_questions_supported,
            "questions": [],
            "questions_updated_ms": 0,
            "shown": notify_shown,
            "not_shown_reason": notify_not_shown_reason,
            "rate_limited": False,
        }
        self._server: _Server | None = None
        self._thread: threading.Thread | None = None

    @property
    def requests(self) -> list[dict[str, object]]:
        with self._request_condition:
            return [dict(item) for item in self._requests]

    def add_request(
        self,
        text: str = "Change the app",
        kind: str = "feature",
        *,
        log: str | bytes | None = None,
        **overrides: object,
    ) -> dict[str, object]:
        """Inject a phone-created request and wake any long poll."""
        now_ms = time.time_ns() // 1_000_000
        with self._request_condition:
            request_id = f"r-{now_ms}-{self._next_request}"
            self._next_request += 1
            request: dict[str, object] = {
                "id": request_id,
                "kind": kind,
                "scope": "tentacle-requests/1",
                "text": text,
                "created_ms": now_ms,
                "updated_ms": now_ms,
                "status": "new",
                "message": "",
                "has_log": log is not None,
            }
            request.update(overrides)
            self._requests.append(request)
            if log is not None:
                self._request_logs[str(request["id"])] = (
                    log.encode("utf-8") if isinstance(log, str) else log
                )
            self._request_condition.notify_all()
            return dict(request)

    def add_code(
        self,
        code: str = "123456",
        sender: str = "Example",
        *,
        source: str = "notification",
        snippet: str | None = None,
        received_ms: int | None = None,
        **overrides: object,
    ) -> dict[str, object]:
        """Inject a relayed verification code and wake any long poll."""
        phone_now = time.time_ns() // 1_000_000 + int(self.clock_offset_s * 1000)
        with self._code_condition:
            item: dict[str, object] = {
                "id": f"c-{phone_now}-{self._next_code}",
                "code": code,
                "sender": sender,
                "source": source,
                "snippet": snippet if snippet is not None else f"Your code is {code}",
                "received_ms": phone_now if received_ms is None else received_ms,
            }
            self._next_code += 1
            item.update(overrides)
            self._codes.append(item)
            self._code_condition.notify_all()
            return dict(item)

    def set_codes_enabled(self, enabled: bool) -> None:
        with self._code_condition:
            self.codes_enabled = enabled
            if self._server is not None:
                self._server.codes_enabled = enabled
            self._code_condition.notify_all()

    def add_phone_notification(self, **overrides: object) -> dict[str, object]:
        """Post or replace a key and wake readers using the change cursor."""
        now = time.time_ns() // 1_000_000 + int(self.clock_offset_s * 1000)
        with self._phone_notification_condition:
            item: dict[str, object] = {
                "key": f"n-{self._next_phone_notification}", "package": "com.example.chat",
                "app": "Example Chat", "title": "New message", "text": "Hello",
                "sub_text": "", "category": "msg", "posted_ms": now,
                "ongoing": False, "removed_ms": None,
            }
            self._next_phone_notification += 1
            item.update(overrides)
            if "updated_ms" not in item:
                item["updated_ms"] = max(item["posted_ms"], item["removed_ms"] or 0,
                                         self._phone_notification_cursor + 1)
            self._phone_notification_cursor = max(self._phone_notification_cursor, item["updated_ms"])
            self._phone_notifications[:] = sorted(
                [entry for entry in self._phone_notifications if entry["key"] != item["key"]] + [item],
                key=lambda entry: entry["updated_ms"], reverse=True,
            )[:500]
            self._phone_notification_condition.notify_all()
            return dict(item)

    def remove_phone_notification(self, key: str, *, removed_ms: int | None = None,
                                  updated_ms: int | None = None) -> dict[str, object]:
        """Keep a removed entry in the feed and wake waiting readers."""
        now = time.time_ns() // 1_000_000 + int(self.clock_offset_s * 1000)
        with self._phone_notification_condition:
            item = next((dict(entry) for entry in self._phone_notifications if entry["key"] == key), None)
            if item is None:
                raise KeyError(key)
            item["removed_ms"] = now if removed_ms is None else removed_ms
            item["updated_ms"] = (max(item["removed_ms"], self._phone_notification_cursor + 1)
                                  if updated_ms is None else updated_ms)
            return self.add_phone_notification(**item)

    def set_notifications_enabled(self, enabled: bool) -> None:
        with self._phone_notification_condition:
            self.notifications_enabled = enabled
            if not enabled:
                self._phone_notifications.clear()
            self._phone_notification_condition.notify_all()

    def add_sms(self, body: str = "Hello", address: str = "10086", **overrides: object) -> dict[str, object]:
        """Insert a provider row (phone clock) and wake waiting readers."""
        now = time.time_ns() // 1_000_000 + int(self.clock_offset_s * 1000)
        with self._sms_condition:
            item: dict[str, object] = {
                "id": self._next_sms, "thread_id": 1, "address": address, "body": body,
                "date_ms": now, "date_sent_ms": None, "box": "inbox", "read": False,
                "subscription_id": None,
            }
            self._next_sms += 1
            item.update(overrides)
            self._sms.append(item)
            self._sms_condition.notify_all()
            return dict(item)

    def set_sms_enabled(self, enabled: bool) -> None:
        with self._sms_condition:
            self.sms_enabled = enabled
            self._sms_condition.notify_all()

    def set_request_features(self, features: dict[str, bool] | None) -> None:
        """Change advertised request capabilities; ``None`` simulates an old app."""
        self.request_features = features
        if self._server is not None:
            self._server.request_features = features

    def set_notify_rate_limited(self, limited: bool) -> None:
        self.notify_options["rate_limited"] = limited

    def set_notification_state(self, notification_id: str, state: str) -> None:
        if state not in {"shown", "acknowledged", "dismissed", "expired", "timeout"}:
            raise ValueError("invalid notification state")
        with self._notify_condition:
            item = self._notifications.get(notification_id)
            if item is None:
                raise KeyError(notification_id)
            item["state"] = state
            if state == "acknowledged":
                item["acknowledged_ms"] = time.time_ns() // 1_000_000
            self._notify_condition.notify_all()

    def start(self) -> "FakePhone":
        if self._server is not None:
            return self
        if not self.root_dir.is_dir():
            raise ValueError(f"fake phone root is not a directory: {self.root_dir}")
        self._server = _Server(
            ("127.0.0.1", 0), self.root_dir, self.token,
            self.timezone, self.clock_offset_s, self.app,
            self._requests, self._request_logs, self.request_updates,
            self._request_condition, self.claim_conflicts, self.request_features,
            self._codes, self.codes_enabled, self._code_condition,
            self.code_queries,
            self._notifications, self.notify_requests, self._notify_condition,
            self.notify_options,
        )
        host, port = self._server.server_address[:2]
        self._server.phone_feed = self
        self.url = f"http://{host}:{port}"
        self._thread = threading.Thread(target=self._server.serve_forever, name="fake-phone", daemon=True)
        self._thread.start()
        return self

    def close(self) -> None:
        server, thread = self._server, self._thread
        if server is None:
            return
        server.shutdown()
        server.server_close()
        if thread is not None:
            thread.join(timeout=2)
        self._server = None
        self._thread = None
        self.url = ""

    def __enter__(self) -> "FakePhone":
        return self.start()

    def __exit__(self, exc_type, exc, traceback) -> None:
        self.close()
