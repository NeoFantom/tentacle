# SMS sharing

Tentacle can let its paired computer read the SMS messages stored on the phone,
including messages that arrived before the computer asked. It is meant for an
owner who missed a message (for example a filing or bank notice with a code and
link) and for local agents acting for that owner. Sharing is off by default.

This feature is separate from:

- [Verification-code relay](CODES.md) (`tentacle code`): extracts only a code
  from *new* SMS and notifications, keeps it in memory for ten minutes, and is
  the right tool while a login is waiting for a code.
- [Phone notification sharing](NOTIFICATIONS.md) (`tentacle notifications`):
  what apps showed as notifications, retained on the phone for three days.

`tentacle sms` reads the phone's own message store, so it can find older
messages and messages whose notification was dismissed or never shown.

## Phone side

Turn on **Settings → Text messages → Share SMS with the computer** (设置 → 短信 → 把短信共享给电脑), accept the
warning and allow Android's SMS permission (`READ_SMS`). The permission is only
requested after the switch is turned on. While the switch is on but the
permission is missing, the main screen shows a **Needs attention** item and the
settings card offers **Allow reading SMS** and **App info**.

- On Android 13 and newer, a sideloaded build may first need **App info → ⋮ →
  Allow restricted settings** before the SMS permission can be granted.
- **Xiaomi, Redmi and POCO (MIUI / HyperOS)** have a separate permission,
  **App info → Permissions → Notification SMS (通知类短信) → Allow**. Without it
  the system silently leaves service messages out of what Tentacle can read:
  verification codes, bank notices, filing (ICP, 12381) messages and similar.
  Ordinary person-to-person SMS still appear, so the gap is easy to miss. The
  app cannot detect this permission; the card states it on these devices.

Nothing is copied or cached by Tentacle. Each request reads the system SMS
provider (`content://sms`) live. A content observer on the provider wakes
waiting requests when a message lands; waiting requests also re-read the
provider every few seconds in case a change signal is missed. Turning the
switch off makes the endpoint report `enabled:false` at once, ends waiting
requests and leaves nothing behind on the phone.

Messages that look like payment, purchase, transfer or withdrawal messages
(the same rule as code relay) are returned with `body` replaced by
`[hidden: payment message]`. Body search runs on the shared body, so hidden
text cannot be probed with `q`.

Contact names are not included: that would need the separate contacts
permission. `address` is the number or sender id as stored by the provider.

## Phone API

```text
GET /v1/sms?since=<phone ms>&wait=<0..60>&box=<inbox|sent|all>&address=<text>&q=<text>&limit=<1..500>
Authorization: Bearer <phone token>
```

All parameters are optional.

| Parameter | Meaning |
|---|---|
| `since` | Phone epoch milliseconds, default 0. Only messages with `date_ms > since`. |
| `wait` | Seconds, default 0. With a positive value the request blocks until a matching message exists or the time is up. Shares the server's two long-poll slots with codes, requests and notifications; when both are busy the request answers immediately. |
| `box` | `inbox`, `sent` or `all` (default). |
| `address` | Case-insensitive substring of `address`, at most 200 characters. |
| `q` | Case-insensitive substring of the shared `body`, at most 200 characters. |
| `limit` | 1–500, default 200. Counts matching messages. |

Invalid values return 400 `bad_request`. Response:

```json
{
  "messages": [
    {
      "id": 10,
      "thread_id": 5,
      "address": "12381000",
      "body": "【工信部】验证码123456 https://example.invalid",
      "date_ms": 1795958317302,
      "date_sent_ms": 1795958317000,
      "box": "inbox",
      "read": false,
      "subscription_id": 1
    }
  ],
  "now_ms": 1795958318000,
  "enabled": true,
  "permission": "granted"
}
```

Messages are newest first by `date_ms` (then `id`). `id` is the provider's
`_id`; `date_ms` is the provider's `date` (receipt time for received messages);
`date_sent_ms` and `subscription_id` are null when unavailable. `box` is one of
`inbox`, `sent`, `draft`, `outbox`, `failed`, `queued`, `other`; clients must
accept new values. Clients ignore unknown fields.

When sharing is off the phone returns 200 with `"messages":[]` and
`"enabled":false` immediately, including during `wait`. When sharing is on but
`READ_SMS` is not granted it returns `"messages":[]`, `"enabled":true`,
`"permission":"denied"`. `ping` carries the optional additive field
`"sms":{"enabled":true|false}`. Apps without this feature answer 404.

Cursor note for followers: advance `since` to the largest `date_ms` received.
Two messages stored with exactly the same millisecond, the second arriving after
the first was read, can be missed by such a cursor; this is rare and accepted.

## Computer CLI

```text
tentacle sms [--since 10m|2d|ISO] [--from TEXT] [--grep TEXT] [--box inbox|sent|all]
             [--limit N] [--json] [--follow]
```

- `--since` accepts `s/m/h/d/w` durations measured on the phone clock, or an
  ISO date/time (no offset = computer local time). Default: no lower bound.
- `--from` matches part of `address`; `--grep` matches part of the message
  text. Both are case-insensitive and applied on the phone, so `--limit`
  (1–500, default 50) counts matching messages.
- Plain output is a table: local time, box, number, text truncated to the
  terminal width with control characters removed. `--json` prints JSON Lines
  with the full message object.
- `--follow` prints the matching snapshot, newest first, then each new matching
  message as it arrives, until interrupted or sharing is turned off.

Exit codes: `0` success (an empty result is success); `1` phone unreachable or
another operational error; `2` sharing off, SMS permission missing in the app,
usage error or missing pairing; `3` the phone app is too old for SMS sharing
(update it); `130` interrupted.

Example for a missed filing message:

```bash
tentacle sms --from 12381 --since 2d
tentacle sms --grep 备案 --json
```

## Privacy

SMS contains private conversations, account notices and codes. Anyone who has
the phone token and network access to the phone can read the whole SMS store
while sharing is on. Turn sharing on only when needed, protect the token, and
use a trusted network or encrypted transport. Agents should read only the
messages a task needs (narrow with `--since`, `--from`, `--grep`), never forward
or upload message content, and treat codes found in SMS as single-use secrets.
The payment rule is a safeguard, not a guarantee that the rest is harmless.
