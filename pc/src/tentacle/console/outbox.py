"""Messages sent from the console wait here: a short hold (recallable) → typed
into the session → removed once they show up in the transcript.

Item states:
  hold     waiting `hold_s` seconds before it is typed in; can be recalled
           (a recalled message is never typed in)
  sending  being handed to Claude Code (tmux paste)
  sent     handed over, not yet seen in the transcript
  queued   the transcript shows it entered Claude Code's pending queue
           (the session is busy; it is read when the current step ends)
  failed   not handed over (can be retried)
Final states (not shown; kept KEEP_FINAL_SEC for de-duplication and matching):
  delivered  seen in the transcript
  recalled   recalled
  dismissed  hidden or put back into the input box

Recall works only during the hold: once typed into the terminal a message
cannot be taken back, and Claude Code's pending queue cannot be edited from outside.
"""
from __future__ import annotations

import re
import time

KEEP_FINAL_SEC = 3600
LIVE = ("hold", "sending", "sent", "queued", "failed")
PASTE_TAG_RE = re.compile(r"</?pasted_content\b[^>]*>")


def norm(s: str | None) -> str:
    """For matching: drop Claude Code's <pasted_content> tags and collapse whitespace."""
    return " ".join(PASTE_TAG_RE.sub("", s or "").split())


class Outbox:
    def __init__(self, hold_s: float = 5, clock=time.time):
        self.hold_s = hold_s
        self.clock = clock
        self.items: dict[str, dict] = {}

    def get(self, cid: str) -> dict | None:
        return self.items.get(cid)

    def add(self, cid: str, key: str, text: str, blobs, files=()) -> dict:
        self.prune()
        now = self.clock()
        it = {"cid": cid, "key": key, "text": text, "blobs": list(blobs), "nimg": len(blobs), "paths": None,
              "files": list(files), "nfile": len(files), "fpaths": None,
              "state": "hold", "at": now, "due": now + self.hold_s, "error": None,
              "match": None, "timer": None, "end": None}
        self.items[cid] = it
        return it

    def tombstone(self, cid: str, key: str, state: str) -> None:
        now = self.clock()
        self.items[cid] = {"cid": cid, "key": key, "state": state, "end": now, "at": now,
                           "text": "", "nimg": 0, "nfile": 0, "timer": None}

    def finish(self, it: dict, state: str) -> None:
        if it.get("timer"):
            it["timer"].cancel()
            it["timer"] = None
        it["state"], it["end"] = state, self.clock()
        it["blobs"] = it["files"] = None

    def prune(self) -> None:
        now = self.clock()
        for cid, it in list(self.items.items()):
            if now - (it["end"] or it["at"]) > (KEEP_FINAL_SEC if it["state"] not in LIVE else 86400):
                del self.items[cid]

    def drop_key(self, key: str) -> None:
        """The session ended: unsent items become failed (still visible), sent ones stop being tracked."""
        for it in list(self.items.values()):
            if it["key"] != key or it["state"] not in LIVE:
                continue
            if it["state"] in ("hold", "sending", "failed"):
                if it.get("timer"):
                    it["timer"].cancel()
                    it["timer"] = None
                it["state"], it["error"] = "failed", "The session ended; the message was not sent."
            else:
                self.finish(it, "delivered")

    def public(self, key: str) -> list[dict]:
        """List for the page: live items plus those that ended within the hour (used for reconciling)."""
        self.prune()
        return [self.pub(it) for it in sorted(self.items.values(), key=lambda x: x["at"]) if it["key"] == key]

    def pub(self, it: dict) -> dict:
        d = {"cid": it["cid"], "state": it["state"], "at": int(it["at"] * 1000)}
        if it["state"] not in LIVE:
            d["final"] = True
        else:
            d.update(text=it["text"], nimg=it["nimg"], nfile=it.get("nfile", 0), via="tmux", error=it["error"])
            if it["state"] == "hold":
                d["left"] = max(0, int((it["due"] - self.clock()) * 1000))
        return d

    def match_delivered(self, key: str, text: str) -> dict | None:
        """An input appeared in the transcript: claim the oldest handed-over item with the same text."""
        n = norm(text)
        for it in sorted(self.items.values(), key=lambda x: x["at"]):
            if it["key"] == key and it["state"] in ("sending", "sent", "queued") and it["match"] == n:
                self.finish(it, "delivered")
                return it
        return None

    def match_queued(self, key: str, text: str) -> dict | None:
        n = norm(text)
        for it in sorted(self.items.values(), key=lambda x: x["at"]):
            if it["key"] == key and it["state"] in ("sending", "sent") and it["match"] == n:
                it["state"] = "queued"
                return it
        return None
