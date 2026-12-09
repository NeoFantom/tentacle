# AI Console (optional)

The console lets you follow and steer interactive Codex and Claude Code sessions running on your
computer from the phone: list the live sessions, read each session's full
history (Markdown and math rendered), see the sub-agents a session is running,
type messages and attachments into a session as if you were at its terminal,
recall a message within five seconds, start a new session (in the background or
in a terminal window on the computer) and end a session. The phone app shows it on its
**Console** screen; it is an ordinary web page, so a desktop browser works too.

It is opt-in and separate from the phone file server: nothing here changes the
phone HTTP API, and the computer side needs one optional Python package.

## How it fits together

```
computer with Codex / Claude Code                 relay (any host the phone can reach)        phone
┌──────────────────────────┐  wss, out   ┌──────────────────────────────────┐  http(s)  ┌──────────────┐
│ tentacle console agent   │ ──────────▶ │ tentacle console relay           │ ◀──────── │ Console      │
│ · reads ~/.claude*/      │ Bearer token│ · password login, HttpOnly cookie│           │ screen       │
│   sessions + transcripts │             │ · serves the web page            │           │ (WebView)    │
│ · types into tmux panes  │             │ · forwards; stores no content    │           └──────────────┘
└──────────────────────────┘             └──────────────────────────────────┘
```

- The **agent** runs on the computer with the AI sessions. It only
  connects out to the relay. Linux only (it uses `/proc` and inotify); WSL 2
  counts as Linux.
- The **relay** serves the web page, checks the password and forwards messages
  between logged-in pages and the agents, one per computer (see
  [Several computers](#several-computers)). It keeps the session list and
  in-flight messages in memory only. On disk it stores the sha256 of each login
  cookie and its expiry (`<state_dir>/logins.json`); the config holds a scrypt
  hash of the password and the sha256 of the agent token.
- Both can run on the same computer when the phone reaches it over the LAN, or
  over Tailscale with the Tailscale app running on the phone (see the note in
  step 4 about Tentacle's built-in Tailscale). Otherwise run the relay on a
  server you control behind HTTPS.

## Install

```bash
cd tentacle
pc/.venv/bin/pip install -e './pc[console]'     # adds `websockets`
```

## Set up

1. Secrets. On any machine with Tentacle:

   ```bash
   tentacle console password      # prompts; prints password_hash = "scrypt$…"
   tentacle console token         # prints token = "…" and agent_token_sha256 = "…"
   ```

2. Relay config (`[console.relay]` in the relay host's `config.toml`):

   ```toml
   [console.relay]
   listen = "127.0.0.1:9876"
   base_path = "/console/"          # "/" when nothing else shares the host
   password_hash = "scrypt$…"
   agent_token_sha256 = "…"
   ```

   Start it with `tentacle console relay` (keep it running, e.g. as a systemd
   service). Behind HTTPS, forward the path and WebSocket upgrades and pass the
   scheme, for example with nginx:

   ```nginx
   location /console/ {
       proxy_pass http://127.0.0.1:9876;
       proxy_http_version 1.1;
       proxy_set_header Upgrade $http_upgrade;
       proxy_set_header Connection "upgrade";
       proxy_set_header Host $host;
       proxy_set_header X-Real-IP $remote_addr;
       proxy_set_header X-Forwarded-Proto $scheme;
       proxy_read_timeout 1h;
       client_max_body_size 1m;
   }
   ```

   The login cookie is marked `Secure` when `X-Forwarded-Proto` is `https`.
   Plain HTTP (`listen = "0.0.0.0:9876"`) is only for a trusted network such as
   your LAN or tailnet: the password and the session content travel unencrypted.

3. Agent config (`[console.agent]` on the computer with Codex / Claude Code):

   ```toml
   [console.agent]
   relay_url = "https://example.com/console/"   # the same address the phone opens
   display_name = ""                            # empty = system friendly name or host name
   machine_id = ""                              # stable id (a-z, 0-9, -); empty = from the host name
   token = "…"                                  # or token_file / token_env
   codex_dirs = ["~/.codex"]                  # Codex homes; no authentication files are read
   claude_dirs = ["~/.claude"]                  # every CLAUDE_CONFIG_DIR you use; globs allowed
   claude_dir_labels = { "~/.claude" = "main" } # optional names in the session list
   antigravity_dirs = []                        # optional Antigravity CLI dirs, e.g. ["~/.gemini/antigravity-cli"]
   antigravity_dir_labels = {}                  # optional names, e.g. { "~/.gemini/antigravity-cli" = "agy" }
   antigravity_quota_file = ""                  # optional cached 4-bucket quota JSON fallback
   launch_shell = ["bash", "-ic"]
   dir_roots = ["~/projects"]

   [[console.agent.launch]]
   name = "Codex"
   command = "codex"

   [[console.agent.launch]]
   name = "claude"
   command = "claude"

   [[console.agent.launch]]
   name = "claude-haiku"
   command = "claude --model haiku"
   ```

   Start it with `tentacle console agent`. A systemd user unit is a good fit:

   ```ini
   # ~/.config/systemd/user/tentacle-console-agent.service
   [Unit]
   Description=Tentacle console agent
   After=network-online.target

   [Service]
   ExecStart=%h/path/to/tentacle/pc/.venv/bin/tentacle console agent
   Restart=always
   RestartSec=3

   [Install]
   WantedBy=default.target
   ```

   `systemctl --user enable --now tentacle-console-agent`.

4. Phone: **Settings → Console → Console address**, enter the relay's web
   address (for example `https://example.com/console/`, or a LAN address such
   as `http://192.168.1.20:9876/`), Save, then open **Console** on the main
   screen and log in with the password. The login is remembered.

   **Tailscale addresses (100.x) need the Tailscale app on the phone.**
   Tentacle's built-in Tailscale only lets the computer reach the phone's file
   server; it does not carry the app's own outgoing traffic, so the Console
   screen cannot open a 100.x address through it. With built-in Tailscale, put
   the relay on a public HTTPS address or on the LAN; to use a tailnet address
   such as `http://100.64.0.1:9876/`, run the Tailscale app (a VPN) on the
   phone.

## Several computers

Any number of computers can connect an agent to the same relay, all with the
same agent token. The page merges their sessions into one list; with more than
one computer connected the list is grouped under each computer's name, the
session header starts with it, the app bar says "2 computers" and **New
session** first asks which computer. A computer that is off, asleep or not
running its agent simply is not listed; nothing else changes.

Each computer is identified by its `machine_id` (`[console.agent]`; empty =
the host name in lower case, e.g. `laptop`), shown by its `display_name`.
Session keys and page addresses carry the id (`#s/laptop:12345`), so give
every computer a different one: when two agents use the same id, the newer
connection replaces the older one and they keep taking turns.

Agents older than this (and the private tool the console was ported from) send
no id. The relay gives each of them `legacy_machine_id` (`[console.relay]`,
default `computer`); set it to the id that computer would use, so its sessions
keep their addresses after it updates. Only one such agent can be connected at
a time.

## Two machines, one phone

The console and Tentacle's native screens are siblings: the same type,
shapes, neutrals and header structure (a status pill, the device's name),
with one accent each. The console is **the computer** — orange-yellow, a
monitor glyph and the computer's name (`display_name` in `[console.agent]`,
default the system's friendly computer name, falling back to the host name).
On Linux the agent reads the friendly name with `hostnamectl --pretty`; if that
is unavailable or empty it uses the host name. A nonempty `display_name` always
takes precedence. The native screens are **this phone** — blue with green
status, a phone glyph and the name you gave the phone in system settings (or
its model), shown as "This phone" when that does not fit next to the ball.
The phone name includes the vendor device-name setting used by Xiaomi, and
refreshes when you return from system settings.

In the app the two are the two faces of one card with the same 60 dp top bar:
a pill on the left that says what is running on this face and opens its
overview, an empty slot in the middle, the device's name right next to that
slot and the face's actions at the right. In the slot sits a ball — the flip
button — over a hole through both faces. At rest the ball shows the face you
are on: its blue "phone" hemisphere over the phone face, its amber "computer"
one over the console. Tapping it lifts the card, tips it away and turns it
over on damped springs while the ball rolls the other way to the other
hemisphere; the next tap turns the card back. Both faces stay live: the console page loads when the app starts, and
while it is still loading or unreachable a native placeholder with the same
amber bar stands in for it. With system animations turned off the switch is
instant.

Inside the app the console page shows that top bar itself (in an ordinary
browser it keeps its usual header and has no ball, since there is nothing to
flip to): the pill "☰ 12 sessions" (or "Offline") both says how many sessions
there are and opens the session list, with a dot when the phone side needs
attention; the computer's name sits right of the ball and ⋯ holds "Collapse
all" and "Exit". On the phone face the pill shows the file service's state
(running, stopped, failed; its dot turns amber while something needs fixing)
and returns to Home; the alert button (! in a circle) at the right opens the alert history.

Inside the app:

- **The console is home.** With a console address set, launching Tentacle opens
  the console; Back at the bottom of the console leaves the app. Notification
  taps, update and request flows still open their native screens.
- **Back closes the page's layers first**: full-screen editor, dialogs, the
  attach menu, then the session drawer, and only then leaves. This uses
  ordinary browser history entries, so Back works the same in a phone browser.
- **"This phone"** at the bottom of the session drawer shows the phone side —
  service running or stopped, which ways in are up, new alerts from the
  computer, an available update — and flips to the phone face. Back on the
  phone face flips back to the console. A dot on
  "☰ Select session" means something there needs you.
- **Attention pill**: when the phone side needs you (an alert from
  `tentacle notify`, the phone service stopped or without a way in, an update),
  a dark pill appears at the top center and takes you straight to the alert
  inbox, the status screen or the update; untouched, it shrinks to a dot after a
  few seconds.

These in-app parts come from a small read-only bridge the app adds to the page
(`window.TentaclePhone`: `status()` returns the phone status as JSON, `open()`
opens one of three native screens). The app answers only while the page is the
configured console origin and not a display page under `pages/`; it exposes no
files, tokens or settings. In an ordinary browser there is no bridge and
nothing of this appears.

## Sending messages: run the AI agent inside tmux

The console types a message into a session by pasting it into the session's
tmux pane and pressing Enter — exactly what you would do at the keyboard, so
Claude Code treats it as your own input. Sessions not running inside tmux are
**view only**; the page says so. Start Claude Code inside tmux, for example
`tmux new -s work claude`, or make your shell start it in tmux.

The agent finds the pane from the Claude process's `TMUX`/`TMUX_PANE`
environment (checked against the process's terminal), otherwise by terminal
among the panes of the default tmux server and the background server.

A sent message waits five seconds (`hold_s`) before it is typed in; until then
**Recall** cancels it and puts the text back in the box, and **Send now** skips
the wait. Once typed in it cannot be taken back. Messages that could not reach
the agent stay on the page and are sent when it reconnects; each carries an id,
so a resend is never typed twice. Attachments (up to 10 per message, about
30 MB) are saved under `upload_dir` (default `<data_dir>/console-uploads/`) and
their paths are appended to the message for Claude to read.

While Claude is busy with a long step, a typed-in message waits in the
session's queue ("Claude will read it after the current step"). **Interrupt &
send** on that bubble (after a short confirmation) makes it read the queue now,
the way you would at the keyboard: the agent looks at the pane and presses
Claude Code's own "send now" chord (`ctrl+x ctrl+s`, shown under queued input;
it stops the current step and a running command continues in the background),
or Escape where that chord is not offered. It never re-types the message: if an
older Claude Code put the interrupted queue back into the input box, the agent
presses Enter once. A session that is not working at all is left alone.

### Usage bars

The line under the input box shows the account's usage the way a Claude Code
status line does: the 5-hour and weekly limits, a per-model weekly bucket (for
example Fable) with time to reset, and this session's context use. Claude Code
gives these numbers only to its status-line command, so the agent reads
snapshots that the status line saves: set `usage_dir` in `[console.agent]` to a
folder where your status-line script writes one `<session id>.json` per
session:

```json
{"v": 1, "session_id": "…", "config_dir": "/home/you/.claude", "at": 1700000000,
 "rate_limits": {"five_hour": {"used_percentage": 31, "resets_at": 1700003600},
                 "seven_day": {"used_percentage": 11, "resets_at": 1700500000}},
 "scoped": {"label": "Fable", "used_percentage": 40, "resets_at": 1700500000, "stale": false},
 "context": {"used_percentage": 20}}
```

Limits belong to the account (`config_dir`), so the newest snapshot of any
session of that account is used; context use comes from the session's own
snapshot (shown in the footer as remaining context percentage, plus remaining
tokens when the window size is known). Only these numbers are read and sent to
the page. Without `usage_dir` (or before a snapshot exists) the line keeps its
usual hint, and errors or "view only" notes still take the line when they apply.

For **Antigravity (`agy`)** sessions, snapshots may also include
`"agent": "antigravity"`, `"quota_group": "gemini" | "3p"`,
`"quota_groups": {"gemini": {...}, "3p": {...}}`, and context fields
`remaining_percentage`, `remaining_tokens` and `context_window_size`. The agent
picks the 5-hour and weekly buckets matching each session's active model group
(`gemini` vs third-party `3p`) so concurrent Gemini and Claude/GPT sessions do
not mix quotas. When a session snapshot does not exist yet, 5-hour and weekly
limits can fall back to `antigravity_quota_file` (a 4-bucket JSON cache with
`fetched_at` and `buckets.{gemini,3p}-{5h,weekly}`), and context remaining can
fall back to the live transcript's latest token counts and model window size.

## Background sessions and launch commands

**New session** starts one of the configured `[[console.agent.launch]]`
commands in a chosen directory, in its own tmux server
(`tmux -L tentacle-console`), so it appears in no terminal window. The command
runs as `launch_shell + ['<command> "$@"', …]`; with `["bash", "-ic"]` your
`~/.bashrc` functions and aliases work (for example a function that sets
`CLAUDE_CONFIG_DIR` and a proxy). The directory and the optional first message
are passed as separate arguments, never pasted into a shell string. The agent
answers Claude Code's first-run "trust this folder" and "allow external
imports" prompts for the directory you chose; any other prompt makes the start
fail after 45 seconds with the last screen shown. At most `max_background`
background sessions run at once. Attach to one in a terminal with
`tmux -L tentacle-console attach -t <name>` (`tmux -L tentacle-console ls`).
When the agent runs as a systemd service, the background tmux server is started
in its own scope, so restarting the agent does not end background sessions.

**Foreground (on the computer's screen)** (shown when `window_command` is set)
starts the launch command in a terminal on the computer instead, so a session
started from the phone is also on the computer's screen and you can continue at
the keyboard later. `window_command` is a list of arguments with
placeholders: `{cwd}`, `{script}` (a small shell script the agent writes that
changes into the directory, exports a one-time marker and runs the launch
command with the optional first message; it deletes itself) and `{command}`
(the same as one shell command line). Examples:

```toml
window_command = ["gnome-terminal", "--working-directory={cwd}", "--", "bash", "-i", "{script}"]
# Windows Terminal from WSL: a new tab in the most recently used window (-w 0; it opens a window if
# there is none). Profile and distribution names as shown in Windows Terminal / `wsl -l`.
window_command = ["wt.exe", "-w", "0", "new-tab", "-p", "Ubuntu", "--", "wsl.exe", "-d", "Ubuntu", "--", "bash", "-i", "{script}"]
# The same, but every session in a new window:
window_command = ["wt.exe", "-w", "new", "-p", "Ubuntu", "--", "wsl.exe", "-d", "Ubuntu", "--cd", "{cwd}", "--", "bash", "-i", "{script}"]
```

`wt.exe` needs WSL interop, and interop is usually missing for programs that
systemd starts (the agent as a service), or turned off in `/etc/wsl.conf`. Then
point `window_command` at your own small script (`["/path/open-tab.sh",
"{script}"]`) that reaches Windows another way, for example over SSH to the
Windows OpenSSH server: an SSH login has no desktop, but a scheduled task
created with `/IT` (interactive only) runs on the desktop of the logged-on user:

```sh
#!/bin/sh
# open-tab.sh <script>: a Windows Terminal tab on the desktop, from WSL without interop
tr="C:\\Users\\you\\AppData\\Local\\Microsoft\\WindowsApps\\wt.exe -w 0 new-tab -p Ubuntu -- wsl.exe -d Ubuntu -- bash -i $1"
exec 9>/tmp/open-tab.lock; flock 9   # one task definition at a time
ssh windows-host "schtasks /create /f /it /sc once /st 00:00 /tn console-tab /tr \"$tr\" >nul && schtasks /run /tn console-tab"
sleep 2                              # let the task start before the next call redefines it
```

(Task Scheduler does not resolve the `wt.exe` app alias by name; give its full
path.)

`bash -i <script>` reads `~/.bashrc` first, so shell functions work as launch
commands. The agent finds the new Claude Code process by the marker in its
environment and the page switches to it once it registers. If that process runs
inside tmux (for example because the launch command starts Claude Code in
tmux), the agent answers the same first-run prompts and you can send to it;
otherwise it is view only.

**Exit** ends a session the way quitting it in the terminal does: the agent
sends SIGTERM to the Claude Code process (background sessions: closes their
tmux session) and waits until the process is gone. Sessions started by a
program through the Agent SDK and sessions without a terminal cannot be ended
from the console.

## Sub-agent panel

Above the conversation a one-line panel shows how many sub-agents the session
is running ("3 sub-agents running · 2 finished"); tap it for the list: each
sub-agent's description, type, how long it has run and its latest activity (its
current tool call, or the first line of its latest reply), with finished ones
collapsed below. It updates every two seconds while you view the session.

Claude Code writes sub-agent transcripts to
`projects/<encoded cwd>/<sessionId>/subagents/agent-<id>.jsonl` with a
`.meta.json` beside each (`description`, `name`, `agentType`). The agent reads
the first line (start time) and only the end of each file (they can be very
large). A sub-agent counts as finished once its last record is a reply that
ended its turn; otherwise it counts as running while its transcript changed in
the last 90 seconds, or while its latest tool call has no result yet and started less
than 30 minutes ago (a long command writes nothing until it returns);
otherwise it is listed as finished (done, stopped, or idle and waiting for
messages). Only sub-agents active since the session process started are listed.

## Display pages (optional)

With `pages_dir` set, the relay serves `<pages_dir>/<name>/…` at
`<base>pages/<name>/` to logged-in users, e.g. a report an agent produced.
Copy a page there with any tool (`rsync report/ host:<pages_dir>/report/`).
Pages run sandboxed (`Content-Security-Policy: sandbox …`): their scripts run in
an opaque origin with no access to the console's cookie or API, and
`localStorage` throws. Because a sandboxed page's own requests carry no cookie,
a logged-in visit is redirected to `<base>pages/~<expiry>.<signature>/<name>/`;
that token is valid for that page name only, for 7 days, and forwarding the link
shares that page until then. Without a login, the page redirects to the login
form and back.

## Terminal reminder for background sessions

`tentacle console bg-hook` is a Claude Code SessionStart hook: when you start or
resume a session in a terminal, it lists background sessions started from the
console that are still running (shown to you, not added to Claude's context).
Add it to the `settings.json` of each Claude config dir:

```json
"hooks": {
  "SessionStart": [
    { "matcher": "startup|resume",
      "hooks": [{ "type": "command", "command": "/path/to/venv/bin/tentacle console bg-hook", "timeout": 5 }] }
  ]
}
```

## What the agent reads

For each `claude_dirs` entry the agent watches `sessions/<pid>.json` (Claude
Code's registry of running sessions; a record counts only when the process
start time matches, so stale records are ignored) and the session's transcript
`projects/<encoded cwd>/<sessionId>.jsonl`. Transcripts are parsed into a
compact event stream: prompts, replies, tool calls (inputs clipped to 3000
characters, results to 1500, both fetched only when opened), task
notifications and compaction notices. Thinking blocks and sub-agent internals
are not shown. These files are Claude Code internals rather than a public
interface; if a Claude Code update changes them, sessions may disappear from
the list until the agent is updated.

For each configured `antigravity_dirs` entry, the agent finds live `agy`
processes via `/proc/<pid>/fd/*` locks pointing to
`<ag_dir>/presence/<conversation_id>.lock`, reads session metadata and
child sub-agents in read-only mode from `conversation_summaries.db`, and
incrementally parses `brain/<conversation_id>/.system_generated/logs/transcript.jsonl`
into the same compact event stream (stripping wrapper tags on prompts and
skipping thinking blocks). Sessions started inside tmux support sending
messages and exiting just like Claude Code sessions.

## Protocol (agent ↔ relay ↔ page)

JSON text frames over WebSocket. Page → relay: `sub` (keys of sessions being
viewed), `ping`, and `req` with `op` ∈ `history`, `detail`, `send`, `recall`,
`flush`, `retry`, `dismiss`, `force`, `dirs`, `spawn` (`mode` = `background` or
`window`), `kill`. The relay assigns an id,
forwards to the agent of the computer named by the session key, and routes the
agent's `reply` back (or a `transient` error when that computer is offline or
does not answer). Agent → relay: `hello` (`name`, the computer's display name;
`machine`, its id; optional `os`: `wsl`, `linux`, `macos` or `windows`, from
`platform.system()`, with Linux counted as WSL when `/proc/version` says
"microsoft" or `WSL_DISTRO_NAME` is set), `sessions` (the full list, broadcast), `events`, `pending`,
`agents` (sub-agent list with the computer's `now`), `usage` (the usage
bars; also in the first `history` reply), and `notify` (a lightweight
reply-complete event broadcast to all authenticated `/ws` clients). The middle
four (`events`, `pending`, `agents`, `usage`) go only to pages viewing that
session.

When a session finishes a reply (on `busy → idle`, or when a new reply text
settles while idle; never for historical messages loaded at startup), the agent
sends:

```json
{"t": "notify", "key": "<pid>", "sid": "<session id>", "title": "…",
 "account": "…", "cwd": "…", "preview": "…", "ts": 1700000000000}
```

The relay prefixes `key` with `<machine id>:`, adds `machine` and `machineName`,
and broadcasts the frame to every authenticated `/ws` client without persisting
it. Older browsers ignore unknown `t: "notify"` frames.

## Background reply notifications (Android)

While Tentacle's foreground service (`ServerService`) is running on the phone, a
console address is configured, **Settings → Console → Reply notifications** is
enabled (on by default), and you are signed in to the Console, the app keeps a
lightweight native WebSocket subscription to `<base>ws` using the WebView's
`tcs` login cookie — even when the Console page is closed or the app is in the
background.

- Each completed reply posts a high-priority system notification on the
  dedicated `console_replies` channel (vibration and default notification sound
  enabled, separate from the low-priority file-service notification) so phones
  and wearable companion apps can alert immediately.
- Notifications are keyed by session (`<machine id>:<pid>`), updating in place
  for newer replies in the same session and grouping automatically when several
  sessions reply.
- Tapping a notification opens Tentacle directly on the Console face at
  `<console address>#s/<key>`.
- Replies for the session you are currently viewing in the foreground Console
  are suppressed to avoid duplicate alerts.
- Reconnects use exponential backoff (2s to 60s) and pause on HTTP 401/403 until
  you sign in again on the Console screen.

Agents know only their own keys (the process id). The relay prefixes every key
it passes to pages with `<machine id>:` (sessions, pushes, the `key` of a
`spawn` reply), adds `machine` and `host` (display name) to each session, and
strips the prefix again on the way to the agent; each agent's `subs` lists only
its own keys. `dirs` and `spawn` take `machine` (optional while one computer is
connected). The page's `agent` status carries `machines`
(`[{id, name, since, os}]`, connected computers only; `os` is `""` for
agents that do not report it, and the page then shows a plain computer icon) besides `online`, `since`
and `name` (the names joined with " · "), and `web`: a hash of the relay's
page files, also stamped into the served `index.html` as
`<meta name="tentacle-web">`. A page whose stamp differs (left open across a
relay upgrade) reloads itself once, when nothing typed, attached or open would
be lost. The page's bars name a computer as follows: the session list's header
says how many computers are connected (or the one's name); the app bar and the
tab title name the open session's computer, or fall back to the list header's
label when no session is open. With several computers the session list groups
sessions under a heading per computer (OS icon, name, `· <session count>`);
tapping a heading folds or unfolds that computer's sessions, remembered per
computer in the browser's `localStorage`.
`force` (with `cid`) replies `{"how": "send-now" | "interrupt" | "idle"}`. HTTP: `GET <base>api/me`, `GET <base>api/login` with
`X-Console-Password: base64(UTF-8 password)`, `GET <base>api/logout` with
`X-Console-Logout: 1`; WebSocket endpoints `<base>ws` (login cookie; browsers
must send an `Origin` matching the host, while authenticated native clients
with a valid `Cookie: tcs=…` may omit `Origin` or send a same-origin `Origin`;
any present mismatched `Origin` is rejected with 403) and `<base>agent`
(`Authorization: Bearer <token>`).
The agent protocol is the same as the one used by the private tool this module
was ported from, so the agent also works with a relay of that tool.

## Security and limits

- Anyone with the password can read every live session's history and type into
  sessions as you, on every connected computer. Anyone with the agent token can
  connect a computer and show sessions on the page. Use a long password, HTTPS, and keep the relay's port closed
  to the public unless it is behind HTTPS.
- Logins are limited to 5 failures per address per 10 minutes and 30 overall
  per hour. Log out on the page, or delete `logins.json` and restart the relay
  to end every login.
- The page uses a strict Content Security Policy (scripts only from the relay)
  and sanitises rendered Markdown with DOMPurify. Third-party code bundled with
  the page: marked, DOMPurify and KaTeX (see
  `pc/src/tentacle/console/web/vendor/LICENSES.md`).
- `index.html` refers to `app.js` and `app.css` with a content hash in the
  query, so a CDN or browser that caches scripts for hours (some rewrite
  `Cache-Control`) still loads a new version right after an update.
- The phone's Console screen keeps links to the console's own origin inside the
  app and opens every other link in the system browser.

## Troubleshooting

- A computer is missing from the list, or the page shows "agent offline": the
  computer is off or asleep, or the agent is not
  running (`journalctl --user -u tentacle-console-agent`). An HTTP 403 in the
  agent log means the token does not match `agent_token_sha256`.
- A session is missing: check that its config dir is in `claude_dirs` and that
  `sessions/<pid>.json` exists.
- Sending is disabled: the session is not inside tmux (see above).
- A new background session fails with a screen dump: Claude Code showed a prompt
  the agent does not answer (for example an expired login); start it once in a
  terminal.

## Codex

AI Console discovers Codex TUI processes with real terminals through their open
`<codex home>/sessions/…/rollout-….jsonl` files. Only root interactive CLI threads
are input targets: background `codex exec` workers and Codex child agents are
excluded. Child agents appear in the parent's sub-agent panel instead. It shows
prompts, replies, tool calls/results, busy/idle status and locally recorded quota
and context numbers. Runtime instructions, reasoning and encrypted content are
omitted. This uses local Codex implementation details; an update that changes
rollout format may need an adapter update. No API key or OAuth file is read.

The same verified tmux pane handles send, five-second recall and attachments.
Start the ordinary TUI with `tmux new -s work codex`, or use a shell wrapper that
puts each invocation in its own tmux server. An existing TUI outside tmux remains
view only. If multiple root threads share one process, the console shows them
as view only rather than guessing which thread the terminal is presenting.

Configure a launch command named `Codex` (or one that includes `codex`, or the
shell command `cx`). **New session** then starts its ordinary TUI inside tmux;
**Resume session ID** optionally appends `resume <id>` to that command. The first
message remains an argument, not interpolated shell text. The agent accepts
Codex's explicit folder-trust prompt for the directory the owner selected;
unknown prompts are left alone. After an exit, use this field or `codex resume`
in a terminal to continue the saved thread.

The session protocol adds optional `agent` = `codex` or `claude`; older agents
and relay deployments remain compatible. `console.agent.codex_dirs` defaults
to `["~/.codex"]`; set it to `[]` to disable Codex discovery.

At an empty Codex prompt, before the first rollout exists, the single open
thread-writer lock supplies the new thread ID. The first message creates the
rollout and the same console session starts streaming its history.
