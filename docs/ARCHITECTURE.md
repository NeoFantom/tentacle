# Tentacle — Architecture & Contracts

This document is the single source of truth for module boundaries and contracts.
Change an affected contract here before changing an implementation.

## 1. Scope

Tentacle is a manual toolkit for a human or local agent to browse Android shared
storage, pull call recordings, transcribe audio locally on demand, receive
short-lived verification codes when the phone owner enables that feature, read
the phone's SMS store while the owner shares it, and send a notification from the paired computer to the phone owner. The phone
serves an HTTP API with read-only file access, request status updates, an
in-memory verification-code feed, an in-memory notification-status feed and a
live, opt-in view of the SMS provider.
File commands do their work and exit; there is no background file analysis,
project filing or file-processing task queue. The optional `requests watch`
process stays running to handle changes requested in the app, as specified
in [REQUESTS.md](REQUESTS.md).

The optional AI Console (Codex and Claude Code) (`tentacle console relay|agent`, the app's
Console screen) is a separate, opt-in feature with its own long-running
processes; it does not use or change the phone HTTP API. See
[CONSOLE.md](CONSOLE.md).

The automation implementation is preserved on `experimental/automation`.
Connectivity options, including the Android SSH reverse tunnel and the embedded
Tailscale node, are documented in [CONNECT.md](CONNECT.md).

## 2. Components and ownership

| Component | Responsibility |
|---|---|
| `android/:core`, `dev.tentacle.core` | Storage roots, confined file access, verification-code parsing and in-memory storage, SMS query validation/filtering/redaction and long-poll coordination (`SmsInbox`), outbound-notification validation/rate limiting/state, HTTP API and token authentication; pure Kotlin/JVM. |
| `android/:app`, `dev.tentacle` | Foreground service, notification delivery and acknowledgement, notification/SMS code capture, SMS provider reading (`dev.tentacle.sms`), permission guidance, settings, pairing and live service status. |
| `android/tsbridge` (Go, `tsbridge`) | Embedded userspace Tailscale node (`tailscale.com/tsnet`) bound with gomobile into an AAR for `:app` (`dev.tentacle.tailnet`). |
| `pc/src/tentacle/config.py` | All PC settings, loading and masked display. |
| `phone.py`, `phone_cli.py`, `codes_cmd.py`, `notify_cmd.py` | HTTP client, resumable transfers, file commands, verification-code waiting, phone-owner notification, discovery and diagnostics. |
| `notifications.py`, `notifications_cmd.py` | Shared phone-notification parsing, filtering and following; CLI rendering and command lifecycle. |
| `sms.py`, `sms_cmd.py` | Shared SMS parsing, fetching and following; CLI rendering and exit codes. |
| `gui.py`, `gui.html` | Authenticated loopback web server and packaged, dependency-free notification viewer. |
| `paths.py` | Choosing among the phone's candidate base URLs (probe, tailnet-direct check, short cache). |
| `calls.py` | Recording metadata, manual listing/pulling and content-addressed transcription cache. |
| `asr/` | Local ASR backends, transcript validation and rendering. |
| `timeutil.py` | Shared time parsing and conversion. |
| `console/`, `console_cmd.py` | Optional AI Console (Codex and Claude Code) ([CONSOLE.md](CONSOLE.md)): `relay.py` (login, static web page in `console/web/`, browser ⇄ agent forwarding), `agent.py` (session discovery, transcript streaming, tmux typing, background sessions) and their stdlib helpers (`auth`, `transcript`, `subagents`, `outbox`, `tmux`, `windows`, `uploads`, `usage`, `hook`, `procs`, `inotify`). Linux-only agent. |
| `skills/tentacle/SKILL.md` | Agent workflow for phone files, calls, verification codes, phone notifications, SMS and notifying the phone owner. |

The PC core uses Python ≥ 3.11 standard library only. Optional ASR libraries are
lazy imports declared as package extras; so is `websockets` for the console
(`console` extra), imported only by `console/relay.py` and `console/agent.py`. Android uses Kotlin;
`com.github.mwiede:jsch` and the in-repository Go bridge (`android/tsbridge`,
built from source with gomobile; it pulls in `tailscale.com`) are the only
runtime dependencies besides the framework, and both are confined to `:app`. The phone records nothing itself; existing recorders write
the files exposed by this toolkit. The PC can update app request status and messages;
file access remains read-only.

## 3. Phone HTTP API v1 (contract between `android/` and `pc/`)

- Direct local base: `http://<host>:<port>` (default port **8765**). An HTTPS
  reverse proxy may add a path prefix, such as `https://example.com/tentacle`.
  All API endpoints remain under `/v1/` relative to the configured base URL.
- Auth: header `Authorization: Bearer <token>` on every request, compared in
  constant time. Missing/wrong → `401 {"error":"unauthorized"}`.
- Token: 32 random bytes, base64url without padding, generated on first launch,
  regenerable in the app.
- Responses: JSON `application/json; charset=utf-8`, except `/v1/file` and
  attached request logs (`text/plain; charset=utf-8`).
- Errors: `{"error": "<code>", "message": "<human text>"}` with status
  400 `bad_request` / 401 `unauthorized` / 403 `forbidden` (outside roots or no
  permission) / 404 `not_found` / 409 `conflict` / 411 `bad_request` (missing
  Content-Length) / 413 `bad_request` (body too large) / 429 `rate_limited` /
  416 `range_not_satisfiable` / 500 `internal`.
- File access is read-only: `GET` (and `HEAD` for `/v1/file`). API writes are
  limited to updating an app request through `POST /v1/requests/<id>` and
  asking the phone to display a notification through `POST /v1/notify`, and
  replacing its private alert question bank with `PUT /v1/notify/questions`. Other
  methods → 405. See [REQUESTS.md](REQUESTS.md) and [NOTIFY.md](NOTIFY.md).

### Paths

- A *root* is a readable storage volume. v1 roots: primary shared storage
  (`/storage/emulated/0`, id `primary`) plus any mounted removable volumes.
- Requests may use an absolute path (`/storage/emulated/0/Download`) or a path
  relative to the primary root (`Download`, `MIUI/sound_recorder`). `""`, `/`
  relative form `.` mean the primary root.
- The server canonicalises (resolving `..` and symlinks) and refuses anything
  that ends outside a root → 403. `Android/data` and `Android/obb` are not
  readable on Android 11+ and are reported as 403, never crash.
- Every entry returned carries its absolute canonical `path`.

### Entry object

```json
{"name": "a.aac", "path": "/storage/emulated/0/x/a.aac", "type": "file",
 "size": 17229188, "mtime_ms": 1763371721000}
```
`type` ∈ `file` | `dir` | `other`. `size` is 0 for dirs.

### Endpoints

| Method & path | Query | Response |
|---|---|---|
| `GET /v1/ping` | — | `{"app":"tentacle","api":1,"version":"0.1.0","device":"<manufacturer model>","android_sdk":35,"roots":[{"id":"primary","path":"/storage/emulated/0","label":"Internal"}],"all_files_access":true,"time_ms":...,"timezone":"Asia/Shanghai"}` — `time_ms`/`timezone` are the phone's clock and IANA zone; the PC uses them for file-age checks and for interpreting timestamps in file names. Optional additive field `"tailnet":{"state":"running","ip":"100.64.0.1"}` while the embedded Tailscale node is enabled: `state` ∈ `starting` \| `needs_login` \| `running` \| `error` \| `stopped`, `ip` only while running. It never carries keys or login URLs. Optional additive field `"lan":["http://192.168.0.5:8765"]`: the phone's current Wi-Fi/Ethernet base URLs (no VPN, tailnet or cellular addresses), used by the PC to switch to a same-network path. Optional additive field `"requests":{"followup":true,"retry":true}` advertises final request-message updates and `failed → new` retry support; old apps omit it. Optional additive field `"phone_notifications":{"enabled":true}` advertises the inbound phone-notification feed and its current opt-in state; newer apps add optional `"listener_connected":bool` and `"last_capture_ms":number\|null` (listener health, see [NOTIFICATIONS.md](NOTIFICATIONS.md)). Optional additive field `"sms":{"enabled":true}` advertises SMS sharing and its current opt-in state. Clients must ignore unknown fields. |
| `GET /v1/ls` | `path`, `hidden=0\|1` (default 0) | `{"path":..., "entries":[Entry...]}` sorted dirs first then name |
| `GET /v1/stat` | `path` | `Entry` |
| `GET /v1/find` | `root` (path, default primary), `ext` (comma list, case-insensitive, no dot), `name` (case-insensitive substring), `since_ms`, `until_ms`, `type=file\|dir\|any` (default file), `max_depth` (default 12), `limit` (default 500, max 5000), `sort=mtime_desc\|mtime_asc\|name` (default mtime_desc) | `{"root":..., "entries":[Entry...], "truncated": bool}`. Walk skips `Android/data`, `Android/obb`, hidden dirs unless `hidden=1`; never follows symlinks out of roots. |
| `GET/HEAD /v1/file` | `path` | Raw bytes, `Content-Type` by extension (fallback `application/octet-stream`), `Content-Length`, `Last-Modified`, `ETag: "<size>-<mtime_ms>"`, `Accept-Ranges: bytes`. Supports single `Range: bytes=a-b` / `a-` / `-n` → 206 with `Content-Range`. |
| `GET /v1/codes` | `since` = phone epoch milliseconds; `wait=0..60` seconds | `{"codes":[{"id","code","sender","source":"notification"\|"sms","snippet","received_ms"}...],"now_ms":...,"enabled":true}`. Codes are oldest first and only entries with `received_ms > since` are returned. With `wait > 0`, the call blocks until such an entry exists or the timeout elapses. When relay is off, it returns `{"codes":[],"now_ms":...,"enabled":false}` immediately. See [CODES.md](CODES.md). |
| `GET /v1/notifications` | `since` = phone epoch milliseconds (default 0); `wait=0..60` seconds (default 0); `app` = exact package name; `limit=1..500` (default 500) | `{"notifications":[{"key","package","app","title","text","sub_text","category","posted_ms","ongoing","removed_ms","updated_ms"}...],"now_ms":...,"enabled":true}`. Entries are newest first and include only changes whose `updated_ms > since`; removals update `removed_ms` and `updated_ms`. `category` is an empty string when unavailable, and `removed_ms` is null until removal. `app` filters by package. With `wait > 0`, the call blocks until a matching newer entry exists or the timeout elapses. When sharing is off, it returns `{"notifications":[],"now_ms":...,"enabled":false}` immediately. Newer apps add optional `listener_connected` (bool) and `last_capture_ms` (phone ms or null) listener-health fields. See [NOTIFICATIONS.md](NOTIFICATIONS.md). |
| `GET /v1/sms` | `since` = phone epoch milliseconds (default 0); `wait=0..60` seconds (default 0); `box=inbox\|sent\|all` (default all); `address`, `q` = case-insensitive substrings (≤ 200 characters); `limit=1..500` (default 200) | `{"messages":[{"id","thread_id","address","body","date_ms","date_sent_ms","box","read","subscription_id"}...],"now_ms":...,"enabled":true,"permission":"granted"\|"denied"}`. Read live from the system SMS provider; newest first, only `date_ms > since`, filters applied before `limit`. `box` ∈ `inbox`\|`sent`\|`draft`\|`outbox`\|`failed`\|`queued`\|`other`; `date_sent_ms`/`subscription_id` may be null. Payment-like bodies become `[hidden: payment message]` and `q` searches the shared body. With `wait > 0` the call blocks until a matching message exists or the timeout elapses. Sharing off → `{"messages":[],...,"enabled":false}` immediately; permission missing → empty with `"permission":"denied"`. See [SMS.md](SMS.md). |
| `GET /v1/requests` | `wait=0..60` seconds | Newest-first requests and `now_ms`; optional long-poll for a `new` request, recording the last poll time. See [REQUESTS.md](REQUESTS.md). |
| `POST /v1/requests/<id>` | JSON status and message, ≤ 16 KiB | Updated Request; invalid input → 400, unknown id → 404, disallowed transition → 409. See [REQUESTS.md](REQUESTS.md). |
| `GET /v1/requests/<id>/log` | — | Attached snapshot as `text/plain; charset=utf-8`, or 404. See [REQUESTS.md](REQUESTS.md). |
| `POST /v1/notify` | JSON body, ≤ 16 KiB | Accepts `{"title"?: string, "text": string, "level"?: "normal"\|"urgent"\|"ring"\|"forced", "id"?: string}` and returns `{"id", "level", "downgraded", "reason"?, "shown"}`. `title` is at most 100 characters, `text` is 1–1000 characters, and `id` is 1–64 characters of `[A-Za-z0-9_-]`; the phone generates an id when absent. `level` defaults to `normal`; `ring` normalizes to `urgent` before idempotency and in responses. Control characters except newline are invalid. Reusing an id with identical content returns the original result; different content returns 409. See [NOTIFY.md](NOTIFY.md). |
| `GET /v1/notify/<id>` | `wait=0..60` seconds | Returns `{"id","level","state":"shown"\|"acknowledged"\|"dismissed"\|"expired"\|"timeout","acknowledged_ms"?}`. With `wait > 0`, blocks until the state leaves `shown` or the timeout elapses; unknown ids return 404. See [NOTIFY.md](NOTIFY.md). |
| `GET /v1/notify/questions` | — | `{"source":"computer"\|"bundled","count":N,"counts":{"en":a,"zh":b},"updated_ms"?:...}`. Token-protected; exact route precedes the notification-id route. |
| `PUT /v1/notify/questions` | JSON body, ≤ 64 KiB | Atomically replaces the app-private bank and returns the same summary. `{"questions":[{"lang":"en"\|"zh","q":"...","answers":["..."],"domain"?:"..."}]}`: 0–300 items, question 1–200 characters, 1–10 answers of 1–60 characters, optional domain ≤ 30; no controls or answers empty after normalization. Invalid input → 400 without storing; empty list restores bundled questions. See [NOTIFY.md](NOTIFY.md). |

Directory listings of very large dirs are not paginated in v1 (find has `limit`).

## 4. Android app

`:core` owns `FileApi` and `HttpServer`, with JVM tests using temporary roots.
A find walk resolves its root once, checks symbolic links per entry, and avoids
canonicalising ordinary children repeatedly. Returned paths stay confined to
readable roots; denied Android directories and escaping symlinks remain blocked.

`:core` also owns `ServerInfoParser`, which recognises own-server settings in
pasted free text, literal-IP / Cloudflare-range checks (`IpAddresses`), and the
pure-JVM verification-code parser and store. The store is memory-only, keeps at
most ten entries, expires each entry ten minutes after receipt, and deduplicates
the same code and sender within two minutes. Disabling relay clears it. Code,
request, notification-status, phone-notification and SMS long-polls share the
two HTTP-worker waiting slots so file requests retain capacity. See [CODES.md](CODES.md) and
[NOTIFY.md](NOTIFY.md).

The pure-JVM notification store validates content, normalizes the `ring` alias
into the compatibility value `urgent`, enforces idempotency and keeps the last
50 records in memory. Normal alerts have a sliding 10-per-minute limit;
Ring alerts (`urgent`) and Forced alerts (`forced`) share 3 per sliding ten
minutes, counted by delivered level. Allowed downgrades are forced to ring or
normal (`forced_not_allowed`) and ring to normal (`urgent_not_allowed`);
`downgraded` exactly reflects a change of normalized requested level. Failed
delivery starts `expired`; successful display starts `shown`. Terminal states
are `acknowledged`, `dismissed`, `expired` and forced-only `timeout`. Ring's
two-minute cap leaves `shown`; forced's configurable sound cap records
`timeout`. Only a correct answer acknowledges a forced alert and all other
forced alerts still `shown`; terminal states never change. Switching forced
off deliberately dismisses active forced alerts; swiping does not.

The core question bank has at least 45 English and 45 Chinese questions across
seven general-knowledge domains. Answer normalization is NFKC, trim, collapsed
whitespace, Locale.ROOT lowercase and trailing `.。!！` removal. The picker
avoids consecutive repeats and changes questions after two wrong answers.
`AlertQuestionStore` atomically persists validated computer questions in
`filesDir/notify-questions.json`; a missing language falls back to its bundled
bank, and an empty computer list restores bundled data. See [NOTIFY.md](NOTIFY.md).

`:app` owns `ServerService`, `MainActivity`, `BootReceiver`, pairing and settings.
The phone header reads the owner's device name from system settings (the
vendor `System.device_name` first, then `Global.device_name`), falling back to
the manufacturer/model. It refreshes when the activity resumes. This display
choice does not change the API v1 `device` manufacturer/model field.
The phone face is organised like an ordinary phone app: a bottom navigation
bar with four destinations (`PhoneNavigation`: Home, Connect, Improve,
Settings) under the shared top bar. **Home** answers "is it working": the update
banner (only when an update is ready), one status card (plain-language state, a
single Start/Stop action, the state of each way in), a "needs attention" card
only while something is missing, and what is shared with the computer (codes,
phone notifications, SMS). **Connect** holds pairing and the connection
methods, **Improve** the request form and history, **Settings** a grouped list
whose rows show their current value and open detail pages (alerts, codes, phone
notifications, SMS, console address, update source) with their own back arrow.
Home sharing shortcuts open details within Home, keeping its bottom tab selected;
the back arrow returns to the Home overview rather than Settings. Home and
Settings retain independent detail pages. Back closes a detail page, then
returns Home, then flips to the console. The
selected tab, open pages, scroll positions, disclosure state and the request
draft survive activity recreation. Connection status shortcuts switch to
Connect before scrolling to the relevant option.
The local-network row identifies the phone's Wi-Fi/Ethernet address only,
uses a neutral indicator, and explains that computer reachability is unverified.
An address on the phone does not establish that a paired computer shares its
network. The running-service title does not claim a computer connection.
The Improve tab creates feature requests and bug requests with a redacted log
snapshot, and lists the history below; rows show short previews with full text
and results available in a scrollable details dialog.
`:core` owns request length validation, atomic app-private request
storage (newest 20 with logs), and the request endpoints; no endpoint creates
requests. A process-wide store lets the UI queue requests while the server is
stopped and observes status updates while visible. At most two HTTP workers
wait in long-polls so normal file access retains capacity.

The app-private log (`filesDir/logs`, two files of 512 KiB) records service, HTTP,
tunnel, Tailscale, network, update and crash events. Redaction happens before
writing; HTTP access logs omit query strings and headers. Snapshots include app
and Android versions, device information, time zone and current time. Settings
can view, copy or clear the log. The application crash handler writes synchronously
before delegating to the previous handler. See [REQUESTS.md](REQUESTS.md).

Verification-code relay is off by default. While enabled, a `RECEIVE_SMS`
receiver is the primary source on every Android version and concatenates
multipart messages. A separately enabled notification listener is an optional
source, mainly for Android 14 and older or codes sent inside apps; Android 15
and newer redact one-time codes in other apps' notifications from ordinary
listeners. Empty and platform-redacted notifications are ignored. Disabling
relay makes both sources inert and clears captured entries. Tentacle ignores
its own, ongoing and group-summary notifications. Payment, purchase, transfer
and withdrawal messages are never relayed. The app log records only sender and
relayed/blocked status, while redaction masks any captured code accidentally
passed to it.

The notification listener tracks its own connection. On
`onListenerDisconnected` it calls `requestRebind`; the server start, boot/update
receiver, activity resume and a ten-minute check while serving also request a
rebind whenever a notification consumer is on, access is granted and the
listener is not connected. `PhoneNotificationStore` keeps `last_capture_ms`
(every posted notification while sharing is on, persisted at most once a minute
for skipped ones), reported with the connection state as listener health.

SMS sharing is off by default. Turning it on requests `READ_SMS`; the "needs
attention" card lists the permission only while sharing is on and it is missing.
`:app` `SmsProviderSource` reads `Telephony.Sms` rows for each request (no copy
on the phone); `:core` `SmsInbox` validates the query, maps the provider type to
a box name, hides payment bodies with the code-relay rule, filters and limits.
A provider `ContentObserver`, registered once sharing and the grant allow it,
wakes long-polls, which also re-read every five seconds. Xiaomi's separate
"Notification SMS" permission cannot be detected; the card and
[SMS.md](SMS.md) explain it. Debug builds accept `sms_enabled=true|false`.

The foreground notification keeps the server visible. The activity refreshes the
actual service state when resumed and observes starts/stops while visible.
Permission guidance reports actual grants, including all-files access,
notifications, battery optimisation and vendor autostart settings.

The phone face's alert button opens an app-private inbox (Alert history) of the
latest 200 successfully displayed computer alerts, including their full title,
text, level and receipt time. `:core` owns atomic `filesDir/notify-history.json`
storage and viewed/unviewed grouping, independently of the existing 50-entry,
process-memory HTTP status store. A normal/ring notification tap opens this
inbox, with all unviewed alerts and the tapped alert expanded as the current
batch; older viewed alerts are collapsed by default. The current batch survives
activity recreation; new arrivals join it while the inbox is visible. Viewing
the inbox marks entries viewed locally, without acknowledging other alerts or
stopping ring/forced alarms. Forced taps still require the existing question.
History survives process restart; earlier alerts from versions without history
cannot be recovered. No HTTP endpoint or acknowledgement semantics change.
Normal/ring alerts use a separate notification group with a silent inbox summary
that acknowledges nothing and is removed when no children remain; forced alerts
stay separate. The main-screen inbox button displays the unviewed count, refreshed
when the screen resumes.

Computer notifications provide **Normal alert / Ring alert / Forced alert**
(普通提醒 / 响铃提醒 / 强制提醒). Normal follows system channel sound/vibration;
a tap acknowledges and a swipe dismisses. Ring and forced have independent
off-by-default owner opt-ins and share the existing silent high-importance
channel id. Ring retains its Acknowledge action and two-minute cap, with
`ring_style` = `both` (default), `vibrate`, or `sound`; `urgent_allowed` stays
as its compatibility preference key. Forced uses `forced_allowed`,
`forced_volume_percent` (10–100, default 100), and `forced_cap_minutes`
(5/10/15/20/30, default 10). Missing full-screen permission still delivers ring
or forced with `full_screen_not_allowed`; notification/channel denial returns
`shown:false`.

Forced alarms use STREAM_ALARM/USAGE_ALARM, looping MediaPlayer with generated
AudioTrack beeps as fallback, repeated vibration and a partial wake lock. The
volume target is max(minIndex, ceil(maxIndex × percent / 100)); minIndex comes
from API 28+ or is 1 earlier. Before changing volume, synchronous commit saves
the alarm stream/index once for all concurrent forced alerts. Every two
seconds the target is reapplied if lowered. When the last forced alarm stops,
the exact saved index is restored before clearing persistence; Application
startup repairs a value left by a crash/kill. Activity recreation, Home and
screen-off never stop forced alarms. Forced notifications are ongoing, have
no acknowledgement action/snooze, and a swipe quietly reposts; taps open a
localized question activity that consumes Back/volume keys. Caps leave a
quiet notification; correct answers after timeout close it without changing
state. The Alerts settings expose style, volume, cap, question source/count,
three tests and existing permission fixes. Default alarm/DND behavior and
device-policy limits are documented in [NOTIFY.md](NOTIFY.md).

Pairing format is
`tentacle://pair?name=<urlencoded-device>&token=<token>&url=<urlencoded-base-url>`,
one line per candidate non-loopback IPv4 address. When configured, the public
HTTPS URL contributes another line, and a running embedded Tailscale node
contributes `http://<100.x>:<port>`. The "all addresses" link repeats `url=` in
preference order: embedded tailnet, Wi-Fi/Ethernet, other interfaces, public
URL. A link with one `url=` is the original format. Settings live in
`SharedPreferences`.

The optional embedded Tailscale node (`dev.tentacle.tailnet`, Go bridge
`android/tsbridge`) runs inside `ServerService`, independently of the SSH
tunnel. It is a userspace tsnet node (no VpnService), so it works while a
VPN/proxy app is active. It listens on the tailnet at the server port and
proxies each TCP connection to the local server on `127.0.0.1`; the phone token
still protects every request. Its state directory is app-private
(`no_backup/tailnet`), log upload to Tailscale is disabled, and an optional
pre-auth key is kept only until the first successful login. The app supplies
network interfaces and network changes to the node because Android 11+ hides
them from Go.

The app can maintain an ECDSA-authenticated SSH reverse tunnel while the local
server runs. Its private key remains in app-private storage; its host-key trust,
connection settings, public URL and status follow [CONNECT.md](CONNECT.md).
The app also checks a configured GitHub-compatible latest-release endpoint and
installs only APKs signed by the running application's certificate. Before an
in-app install is committed, the app records its start time and target version.
The application and the `MY_PACKAGE_REPLACED` receiver idempotently append the
running version to an app-private ordered history, retaining the newest 20.
Reviewed English and Chinese release notes ship in the APK; after an upgrade,
the app shows the notes newer than the previous recorded version, including all
skipped versions, once automatically and on demand from the main-screen footer.
An upgrade from a version without history shows only the current version's
notes; a fresh install records the version without opening the dialog.

The main screen's **Console** button flips to the console face, a system
`android.webkit.WebView` (no added dependency, `console/ConsoleFace`) showing the owner-configured
console address (`console_url`, app-private preferences, empty by default; set
on the screen itself or in Settings). `:core` `ConsoleUrl` validates the address
(http/https only, `https://` added when no scheme is given, no user info) and
compares origins. Links to the configured origin stay in the WebView; other
http(s) links open in the system browser and other schemes are ignored.
JavaScript and DOM storage are on; file and content access, multiple windows,
mixed content and third-party cookies are off; cookies are flushed on pause so
the page's login survives restarts. The file chooser serves the page's
attachment inputs; Back goes back in the page history (the page pushes an entry
for each open layer), then closes the screen — on Android 13+ through an
`OnBackInvokedCallback` registered only while the page can go back, so
predictive back works at the bottom;
rotation does not reload; main-frame load and TLS errors show a Retry / Change
address panel (TLS errors are never bypassed). Debug builds accept
`console_url=<url>` and `open_console=true`.

`MainActivity` hosts both faces in one `FaceDeck`: the native screen ("this
phone") and the console WebView ("the computer"). Both stay attached and
visible, the hidden one covered and blocked from touch, focus and
accessibility, so each is live when shown. Both faces share a 60 dp top bar
(`1fr | 92 dp | 1fr`: a status pill on the left that opens the face's overview,
the face's name right of the centre, its actions at the right) with an empty
centre slot over a hole cut through each face (`clipOutPath` on
the phone face, a black disc over the WebView); above both floats the flip ball
(`FlipBallView`). A tap drives four damped springs (`:core` `CardFlip`: card,
lift, ball, pop, ported from the approved prototype): the card lifts, tips back
and turns 180° about the Y axis (alternating directions), the ball rolls the
opposite way and follows the projected hole; at rest it shows the face you are
on (the phone hemisphere over the phone face, the computer's over the console); a tap mid-flight retargets with
velocity kept. Faces swap at the 90° crossing. Instant when system animations
are off. While the page is loading or unreachable the console face shows a
native placeholder with the same bar, cross-faded to the WebView once painted.
`AboutActivity` explains Amoeba (the system) and Tentacle (this app).
With a console address set, a launcher start shows the console face (the
console is home) and loads the page right away; intents for native things
(notification taps, update flows) show the phone face, and a pending
release-notes dialog shows on the phone face first, then flips to the console
when closed. Back on the console face goes through the page history, then
leaves; on the phone face it flips to the console.
The page gets a read-only JavaScript interface `TentaclePhone` (`status()` →
`:core` `PhoneStatus` JSON: device, app version, server running, ways in,
unviewed alerts, available update, ordered `attention`; `open("phone" |
"alerts" | "update")` → native screen). `:core` `ConsoleBridgePolicy` allows it
only while the main frame is the configured console origin outside its
`pages/` path; it exposes no files, tokens or settings. State changes are
signalled to the page with a `tentaclephonechange` DOM event; `open()` flips to
the phone face first (and then opens the alert inbox or reveals the update).
The main screen is titled "This phone" with the device model.

After `MY_PACKAGE_REPLACED`, an update started by Tentacle within the previous
30 minutes can reopen the main activity only when the owner has opted into the
system "Display over other apps" permission; Android 10 and newer otherwise
block this background activity launch. The receiver always posts an update
notification whose tap opens the same release notes, subject to the app's
notification permission. The release-notes dialog
offers the optional system permission until the owner opens its settings or
chooses not to see the offer again, including Xiaomi's separate background
pop-up setting when applicable. This update bookkeeping and user interface do
not change the phone HTTP API.

## 5. PC package and CLI

Distribution and package: `tentacle`, version `0.3.0`. Entry point:
`tentacle` → `tentacle.cli:main`; feature modules register via
`add_commands(subparsers)`. There are no legacy command aliases.

### 5.1 Configuration

Lookup: `--config PATH` > `$TENTACLE_CONFIG` >
`$XDG_CONFIG_HOME/tentacle/config.toml` (default
`~/.config/tentacle/config.toml`). `config init` writes the bundled commented
`config.example.toml`; `config show` masks secrets. Path settings expand `~` and
`$VARS`. Tokens can be inline, in `token_file`, or supplied by `token_env`.

| Section | Settings |
|---|---|
| `[phone]` | URL, ordered candidate `urls`, token settings, `timeout_s = 20`, `find_timeout_s = 120`, `use_system_proxy`. |
| `[phones.NAME]` | Further phones, same settings as `[phone]`. NAME is 1–40 letters, digits, `-` or `_` (not `default`, which means `[phone]`). The global `--phone NAME` (default `$TENTACLE_PHONE`, else `[phone]`) makes that phone the one every command uses; its downloads and caches go to `<data_dir>/phones/NAME/` instead of `<data_dir>/`. `tentacle --phone NAME pair '<link>'` pairs it; `tentacle phones` lists all of them. |
| `[storage]` | `data_dir`, default `~/.local/share/tentacle`. |
| `[[sources]]` | Unique name, phone path, extensions, optional filename regex and timestamp format, `min_age_s`. |
| `[calls]` | `timezone`, an optional IANA zone override for recording filenames. |
| `[asr]` | Backend, language, model, diarisation, device, compute type, initial prompt, hotwords and command template. |
| `[requests]` | Implementer command, repository, base and push/PR routing; optional personal fork/release and maintainer review command; tests, release, timeout and protected paths. |
| `[console.relay]` | `listen`, `base_path`, `password_hash` (scrypt), `agent_token_sha256`, `state_dir`, `pages_dir`, `login_days`, `max_upload_mb`, `legacy_machine_id` (default `computer`). See [CONSOLE.md](CONSOLE.md). |
| `[console.agent]` | `relay_url`, `display_name`, `machine_id` (empty = from the host name), token settings, `use_system_proxy`, `claude_dirs`, `claude_dir_labels`, `launch_shell`, `[[console.agent.launch]]` (`name`, `command`), `dir_roots`, `background_tmux_socket`, `max_background`, `window_command` (template with `{cwd}`/`{script}`/`{command}`), `upload_dir`, `hold_s`. |
| `[notify]` | `question_command` (command string, shell-style split into argv without a shell; no default), `question_timeout_s = 300` (positive seconds). Used only for requested question generation. |

Modules receive `Config`; credentials and machine-specific settings stay out of
source code. `TENTACLE_ASR_VERBOSE` enables verbose optional-backend output.

### 5.2 Phone client and file commands

`PhoneClient(cfg.phone)` provides `ping`, `ls`, `stat`, `find`, `download` and
`read_bytes`. It accepts only `app = "tentacle"` from ping. Requests carry
`User-Agent: tentacle/<version>` and a Bearer token. Base URL path prefixes are
preserved: `https://example.com/tentacle` →
`https://example.com/tentacle/v1/ping`. System proxies are bypassed unless
explicitly enabled; loopback, LAN, link-local and tailnet (100.64.0.0/10)
addresses always bypass them.

Path selection (`paths.py`): when `phone.urls` is non-empty it replaces
`phone.url`. The candidates are probed concurrently with `GET /v1/ping`
(2.5 s timeout) as a race decided as early as possible: a reachable LAN
address wins the moment it answers; otherwise the first good candidate in list
order wins after a 0.25 s grace for LAN answers; unfinished probes are left on
daemon threads. A tailnet candidate is checked with `tailscale status --json`
(run in parallel) when that CLI exists; if the peer owning that address is
relayed (no `CurAddr`) it is used only when nothing else works. `ping`, `pair`
and `doctor` wait for all probes to print the full table. The winner is cached for
60 s in `<data_dir>/path-cache.json` (keyed by the candidate list). A transport
error invalidates the cache and retries the request once on another candidate.
The global `--url URL` option overrides `phone.url` and `phone.urls`. `find` uses its dedicated timeout; other requests use
`timeout_s`. Errors become `PhoneError(code, message, status)`.

Downloads write a `.part` file, resume using HTTP Range and matching ETags,
verify size, and atomically replace the destination.

```text
tentacle config init|show|path
tentacle [--url URL] COMMAND ...
tentacle pair 'tentacle://pair?name=...&token=...&url=...&url=...'
tentacle ping
tentacle ls [PATH] [-a] [--json] [--local-time]
tentacle stat PATH [--json] [--local-time]
tentacle find [ROOT] [--ext aac,m4a] [--name TEXT] [--since 7d] [--until DATE]
              [--limit N] [--max-depth N] [--json] [--local-time]
tentacle recent [--since 1d] [--ext EXTENSIONS] [--json] [--local-time]
tentacle get PATH [DEST]
tentacle cat PATH [--max-bytes N]
tentacle discover [--since 90d] [--json]
tentacle code [--wait 120] [--from TEXT] [--since now|30s|2m] [--json]
tentacle sms [--since 10m|2d|ISO] [--from TEXT] [--grep TEXT] [--box inbox|sent|all]
             [--limit N] [--json] [--follow]
tentacle notify TEXT [--title T] [--level normal|ring|forced] [--urgent] [--wait-ack [SECONDS]] [--json]
tentacle notify questions [show]
tentacle notify questions push FILE|clear
tentacle notify questions generate [--count N] [--out FILE] [--no-push]
tentacle doctor [--json]
```

Human file timestamps use the phone's ping timezone, cached for the process;
`--local-time` chooses the PC's zone. JSON file entries retain epoch milliseconds.
Relative dates accept `m/h/d/w`; absolute dates accept `YYYY-MM-DD` or
`YYYY-MM-DDTHH:MM` and are interpreted in the selected zone.

`discover` searches these paths relative to the primary root, each with
`max_depth = 4`: `MIUI/sound_recorder`, `Recordings`, `Music/Recordings`,
`Recorder`, `Sounds`, `Download`, `Documents`, `Android/media/com.tencent.mm`,
`Android/media/com.ss.android.lark`, `Call`, `CallRecordings`. Missing locations
are skipped. Results are aggregated by parent directory with source suggestions.

`code` first makes a non-waiting code request to learn the phone clock. By
default it then accepts only codes received after that request; `--since 30s`
or `--since 2m` includes a recent code when the website was triggered first.
It long-polls in calls of at most 55 seconds until the overall `--wait` deadline
and optionally matches `--from` case-insensitively against sender or snippet.
Plain output contains only the code; `--json` returns its code object. A timeout
exits 1. Disabled relay exits 2 and tells the owner where to enable it.

`notify` generates an id and preserves it across transport retries. Normal is
the default; `--level ring` and legacy `--urgent` send `urgent` on the wire.
`--level forced` rejected with 400 retries once as `urgent` with the same id,
prints the fallback, and adds `fallback:"urgent"` in JSON. Delivery output
explains permission downgrades, including forced to ring/normal. `--wait-ack`
defaults to 300 seconds, polling at most 55 seconds per call. Acknowledged and
dismissed exit 0; forced `timeout` prints that the sound cap ended without an
answer and exits 1. Not shown, rate limits or no response also exit 1;
usage/configuration/pairing errors exit 2. JSON emits delivery, plus terminal
state as a second JSON line when waiting.

A first positional `questions` dispatches to show/push/clear/generate; the
single-word notification text `questions` is reserved. Push accepts a JSON
object or bare list. Generate invokes `[notify] question_command` with a fixed
stdin prompt for N questions per language (default 30), bounded by
`question_timeout_s`. It extracts a JSON object from optional prose/fences,
drops invalid items, deduplicates, and requires ten valid items per language;
output is never executed. `--out` saves validated JSON and `--no-push` prevents
upload. GET 404/PUT 405 diagnoses an old phone. Old computers retain normal/ring
behavior; new phones add question endpoints and forced without changing API v1.
See [NOTIFY.md](NOTIFY.md) for complete validation and compatibility.

`pair` stores every `url=` of a link in `phone.urls` (and the first one in
`phone.url`; a single-address link clears `phone.urls`), then selects a path.
With several candidates, `ping` and `pair` print each candidate with its result
(`ok`, `direct`, `relayed` or `unreachable`) and round trip, and mark the chosen
one; JSON output adds a `paths` list.

`doctor` checks config, writable data directory, phone route/ping, configured
source paths, ASR backend availability and CUDA. It has no agent, project,
queue, database or daemon checks.

### 5.3 App requests

`requests_cmd.py` owns the CLI, implementer prompt and watcher lifecycle.
`requests_git.py` is the single wrapper boundary for GitHub CLI calls and owns
shared Git/remote discovery. `requests_pr.py` owns upstream PR creation,
localized phone messages and atomic follow-up state. `requests_issue.py` owns
the optional per-request GitHub issue (lookup by request id, read-only triage,
comments and closing). `requests_review.py` owns
the separate read-only maintainer prompt, review worktrees, decisions, merge,
release-notes conflict updates, retries and the version-bump release flow. Their phone contract and security boundaries are
specified in [REQUESTS.md](REQUESTS.md).

### 5.4 Manual recordings — `calls.py`

```text
tentacle calls [--since 7d] [--until DATE] [--source NAME] [--with TEXT]
               [--app APP] [--limit 50] [--json] [--local-time]
tentacle pull PHONE_PATH... [--to DIR]
tentacle transcribe PHONE_PATH_OR_LOCAL_FILE [--json] [--force] [-o PREFIX]
```

`calls` makes one `/v1/find` request per selected source root, with its extensions,
phone-side `since_ms`/`until_ms` bounds (last seven days by default) and limit
(50 per source by default).
Rows are merged newest first. Fields are `app`, `counterpart`, `started_at`,
`size`, `source`, absolute phone `path`, `local` (cached path or null), and
`recording`. `--with` matches a case-insensitive counterpart substring; `--app`
matches the parsed app exactly. Human output aligns one recording per line;
JSON is a list of objects.

Filename parsing preserves the recorder conventions: source `name_pattern` has
optional named groups `app`, `counterpart`, `ts`; `ts_format` parses the latter.
App names normalise 微信 → wechat, 企业微信 → wecom, 飞书 → feishu, QQ → qq,
钉钉 → dingtalk, 腾讯会议 → tencent-meeting. A source named `call` without an app
group defaults to `phone`. Invalid or absent filename timestamps fall back to
mtime. `started_at` is ISO-8601 with offset, using `[calls].timezone`, then ping
`timezone`, then local time. An invalid nonempty timezone override is an error.
`--local-time` selects the PC zone for display.
Files within `min_age_s` of ping `time_ms` are retained with `recording = true`;
this uses the phone clock even when PC and phone clocks differ.

`pull` saves to `recordings/<source or other>/<original filename>` beneath the
data directory, or to `--to`. It resumes partial downloads and skips a complete
file of the same size. It prints the downloaded local paths.

`transcribe` pulls paths starting with `/storage/`, and relative paths that are
not existing local files. Other paths identify local files. SHA-256 of the
complete audio selects the transcript cache; a hit avoids ASR unless `--force`.
Stdout contains transcript text by default, or the unchanged JSON contract with
`--json`. `-o PREFIX` also exports `PREFIX.json` and `PREFIX.txt`.

### 5.5 ASR contract and cache

`asr.transcribe(audio_path, cfg.asr)` returns this fixed shape:

```json
{"backend":"faster-whisper","model":"large-v3","language":"zh","duration_s":1234.5,
 "segments":[{"id":0,"start":0.0,"end":3.2,"speaker":"S1","text":"..."}],
 "text":"full text"}
```

`speaker` may be null. Backends: `funasr` (default, optional speaker clustering),
`faster-whisper`, `command`, `none`. The command backend uses argv placeholders
`{input}` and `{output}`; it must write the JSON above. Heavy libraries load
lazily and models are cached per process. Text rendering uses
`[mm:ss] SPEAKER: text` lines, omitting the speaker label when unavailable.

```text
<data_dir>/
  recordings/<source or other>/<filename>
  transcripts/<audio sha256>.json
  transcripts/<audio sha256>.txt
```

There is no database. Cache files are local artifacts and must not be committed.

### 5.6 Exit codes

`0` means success; `1` means an operation failed (phone, transfer, ASR or
diagnostics); `2` means usage/configuration error, including missing pairing;
`130` means interrupted. An empty listing is successful. `tentacle sms` adds `3`
for a phone app too old to share SMS (see [SMS.md](SMS.md)).

## 6. Privacy

The phone API is token-protected. Anyone who has the phone token and can reach
the server can read codes held for their ten-minute lifetime. Keep code relay
off when it is not needed. Payment, purchase, transfer and withdrawal codes are
never relayed, regardless of settings. While SMS sharing is on, the same token
reads the whole SMS store (payment-like bodies hidden); keep it off when not
needed. Files stay read-only; API writes can
update an app request status, ask the phone to display an alert, or replace its
private question bank (see
[REQUESTS.md](REQUESTS.md) and [NOTIFY.md](NOTIFY.md)). Plain HTTP requires a trusted
network or encrypted transport. The optional console relay grants whoever knows its password read access to
every live interactive Codex or Claude Code session on every computer whose agent connects to it, and the ability to type
into them; see [CONSOLE.md](CONSOLE.md). Recordings and transcripts remain local; do not
upload phone content elsewhere without asking. Models may download on first
use. Recording consent requirements remain the owner's responsibility.

### AI Console: Codex adapter

The optional console also discovers interactive Codex TUI processes with a real
terminal by their open local rollout files. Only root CLI sessions are shown;
exec workers and child agents never become independent input targets. It reads
Codex JSONL message/tool records, omits injected instructions and reasoning,
and exposes the same additive event protocol with `agent = "codex"` on sessions.
`console.agent.codex_dirs` selects Codex homes (default `~/.codex`); no Codex
authentication files are read. Input still goes through the verified tmux pane.
A process with several open root threads is view only until a single target is
unambiguous. Codex launch/resume uses configured ordinary TUI commands; it never
uses `codex exec` for interactive console sessions.
