"""Read-only access to the phone's SMS store, shared by the CLI and any other local view."""
from __future__ import annotations

from dataclasses import asdict, dataclass
from pathlib import Path
import time
from typing import Iterator

from .notifications import _DURATION, parse_since
from .phone import PhoneClient, PhoneError


OFF_MESSAGE = (
    'SMS sharing is off. In the app, open Settings and turn on "Share SMS with the computer".'
)
PERMISSION_MESSAGE = (
    'The phone app is not allowed to read SMS. In the app, open Settings → Text messages → '
    '"Share SMS with the computer" → "Allow reading SMS". On Xiaomi/Redmi/POCO also allow App info → '
    "Permissions → Notification SMS (通知类短信), or service messages stay hidden."
)
UPDATE_MESSAGE = "The phone app is too old to share SMS. Update the Tentacle app on the phone."
BOXES = ("inbox", "sent", "all")
MAX_LIMIT = 500


class SmsOff(PhoneError):
    def __init__(self):
        super().__init__("sms_disabled", OFF_MESSAGE, 403)


class SmsPermissionDenied(PhoneError):
    def __init__(self):
        super().__init__("sms_permission_denied", PERMISSION_MESSAGE, 403)


class UnsupportedPhone(PhoneError):
    def __init__(self):
        super().__init__("sms_unsupported", UPDATE_MESSAGE, 404)


def _int(value: object, *, nullable: bool = False) -> bool:
    if value is None:
        return nullable
    return type(value) is int and value >= 0


@dataclass(frozen=True)
class SmsMessage:
    id: int
    thread_id: int
    address: str
    body: str
    date_ms: int
    date_sent_ms: int | None
    box: str
    read: bool
    subscription_id: int | None

    def to_dict(self) -> dict:
        return asdict(self)

    @classmethod
    def parse(cls, value: object) -> SmsMessage:
        """Keep all wire-field access here; unknown additive fields are ignored."""
        if (not isinstance(value, dict)
                or not _int(value.get("id")) or not _int(value.get("thread_id"))
                or type(value.get("address")) is not str or type(value.get("body")) is not str
                or not _int(value.get("date_ms"))
                or not _int(value.get("date_sent_ms"), nullable=True)
                or type(value.get("box")) is not str
                or type(value.get("read")) is not bool
                or not (value.get("subscription_id") is None or type(value.get("subscription_id")) is int)):
            raise PhoneError("bad_response", "phone returned an invalid SMS object")
        return cls(**{name: value.get(name) for name in cls.__dataclass_fields__})


@dataclass(frozen=True)
class Batch:
    messages: tuple[SmsMessage, ...]
    now_ms: int
    enabled: bool
    permission: str

    def to_dict(self) -> dict:
        return {"messages": [item.to_dict() for item in self.messages], "now_ms": self.now_ms,
                "enabled": self.enabled, "permission": self.permission}


class SmsFeed:
    """Each consumer owns its client; nothing is persisted on the computer."""

    def __init__(self, phone_cfg, cache_dir: Path | None = None):
        self.client = PhoneClient(phone_cfg, cache_dir)

    def fetch(self, *, since_ms: int | None = None, since: str | None = None, wait: int = 0,
              box: str = "all", address: str | None = None, grep: str | None = None,
              limit: int = 200) -> Batch:
        """One request. Filters run on the phone, so ``limit`` counts matching messages."""
        if type(wait) is not int or not 0 <= wait <= 60:
            raise ValueError("wait must be between 0 and 60 seconds")
        if type(limit) is not int or not 1 <= limit <= MAX_LIMIT:
            raise ValueError(f"limit must be between 1 and {MAX_LIMIT}")
        if box not in BOXES:
            raise ValueError("box must be inbox, sent or all")
        if since_ms is not None and (type(since_ms) is not int or since_ms < 0):
            raise ValueError("since must be nonnegative phone epoch milliseconds")
        if since is not None:
            after = parse_since(since, 0)  # Reject invalid input before contacting the phone.
            if _DURATION.fullmatch(since.strip()):
                # Relative windows use the phone clock, learned without waiting.
                after = parse_since(since, self.fetch(limit=1, box=box).now_ms)
            since_ms = max(since_ms or 0, after)
        params: dict[str, object] = {"wait": wait, "box": box, "limit": limit}
        if since_ms:
            params["since"] = since_ms
        if address:
            params["address"] = address
        if grep:
            params["q"] = grep
        try:
            payload = self.client._json("sms", params, timeout=max(self.client.timeout, wait + 5))
        except PhoneError as exc:
            if exc.status == 404:
                raise UnsupportedPhone() from exc
            raise
        if (type(payload.get("enabled")) is not bool
                or type(payload.get("now_ms")) is not int or payload["now_ms"] < 0
                or payload.get("permission") not in {"granted", "denied"}
                or not isinstance(payload.get("messages"), list)):
            raise PhoneError("bad_response", "phone returned an invalid SMS response")
        if not payload["enabled"]:
            raise SmsOff()
        if payload["permission"] != "granted":
            raise SmsPermissionDenied()
        messages = tuple(SmsMessage.parse(item) for item in payload["messages"])
        messages = tuple(sorted(messages, key=lambda item: (item.date_ms, item.id), reverse=True))
        return Batch(messages, payload["now_ms"], True, payload["permission"])

    def follow(self, *, since: str | None = None, box: str = "all", address: str | None = None,
               grep: str | None = None, limit: int = 50, wait: int = 55) -> Iterator[SmsMessage]:
        """Yield a newest-first snapshot, then each new matching message in arrival order."""
        if since is not None:
            parse_since(since, 0)
        filters = dict(box=box, address=address, grep=grep)
        if since is not None and _DURATION.fullmatch(since.strip()):
            now = self.fetch(limit=1, box=box).now_ms
            after = parse_since(since, now)
        else:
            after = parse_since(since, 0) if since is not None else 0
        batch = self.fetch(since_ms=after, limit=limit, **filters)
        seen = {item.id for item in batch.messages}
        yield from batch.messages
        cursor = max([after, *(item.date_ms for item in batch.messages)])
        while True:
            started = time.monotonic()
            batch = self.fetch(since_ms=cursor, wait=wait, limit=MAX_LIMIT, **filters)
            fresh = [item for item in reversed(batch.messages) if item.id not in seen]
            if batch.messages:
                cursor = max(cursor, *(item.date_ms for item in batch.messages))
            for item in fresh[-limit:]:
                seen.add(item.id)
                yield item
            if time.monotonic() - started < 0.1:
                time.sleep(0.1)
