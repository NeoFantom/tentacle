"""`tentacle console …`: the optional AI Console (docs/CONSOLE.md).

relay     serve the web console and forward between browsers and the agent
agent     connect this computer's Codex and Claude Code sessions to the relay
password  print a password hash for [console.relay] password_hash
token     print a new agent token and its sha256 for the two config sections
bg-hook   SessionStart hook that lists background sessions still running
"""
from __future__ import annotations

import asyncio
import getpass
import logging
import sys
from pathlib import Path

from .config import ConfigError, _expand

EXTRA_HINT = "the console needs the optional dependency: pip install -e './pc[console]' (or pip install 'websockets>=15')"


def add_commands(sub) -> None:
    p = sub.add_parser("console", help="optional web console for Codex and Claude Code sessions (see docs/CONSOLE.md)")
    s = p.add_subparsers(dest="console_cmd", required=True)
    r = s.add_parser("relay", help="serve the web console (run where the phone can reach it)")
    r.add_argument("--listen", help="HOST:PORT, overriding console.relay.listen")
    r.set_defaults(func=_relay)
    a = s.add_parser("agent", help="connect this computer's Codex and Claude Code sessions to the relay")
    a.set_defaults(func=_agent)
    pw = s.add_parser("password", help="print a hash of a new web password for console.relay.password_hash")
    pw.add_argument("--stdin", action="store_true", help="read the password from stdin instead of prompting")
    pw.set_defaults(func=_password, needs_config=False)
    t = s.add_parser("token", help="print a new agent token and its sha256")
    t.set_defaults(func=_token, needs_config=False)
    h = s.add_parser("bg-hook", help="Claude Code SessionStart hook: list running background sessions")
    h.set_defaults(func=_bg_hook)


def _logging() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    logging.getLogger("websockets").setLevel(logging.WARNING)   # one line per HTTP request otherwise


def _need_websockets() -> bool:
    try:
        import websockets  # noqa: F401
        from websockets.asyncio.client import connect  # noqa: F401  (websockets >= 13)
    except ImportError:
        print(EXTRA_HINT, file=sys.stderr)
        return False
    return True


def _relay(args, cfg) -> int:
    if not _need_websockets():
        return 2
    rc = cfg.console.relay
    if args.listen:
        from .config import ConsoleRelayConfig
        rc = ConsoleRelayConfig(**{**rc.__dict__, "listen": args.listen})
    from .console import relay
    _logging()
    state = Path(_expand(rc.state_dir)) if rc.state_dir else cfg.data_dir / "console-relay"
    try:
        asyncio.run(relay.run(rc, state))
    except OSError as e:
        print(f"console relay: {e}", file=sys.stderr)
        return 1
    return 0


def _agent(args, cfg) -> int:
    if sys.platform != "linux":
        print("console agent: Linux only (it reads /proc and uses inotify)", file=sys.stderr)
        return 2
    if not _need_websockets():
        return 2
    ac = cfg.console.agent
    if not ac.relay_url:
        raise ConfigError("[console.agent] relay_url is empty")
    token = ac.resolved_token()
    if not token:
        raise ConfigError("[console.agent] no agent token (token, token_file or token_env)")
    from .console import agent
    try:
        url = agent.agent_ws_url(ac.relay_url)
    except ValueError as e:
        raise ConfigError(f"[console.agent] {e}") from e
    upload_dir = _expand(ac.upload_dir) if ac.upload_dir else str(cfg.data_dir / "console-uploads")
    _logging()
    try:
        asyncio.run(agent.Agent(ac, token, upload_dir,
                                runtime_dir=str(cfg.data_dir / "console-runtime")).main(url))
    except KeyboardInterrupt:
        return 130
    return 0


def _bg_hook(args, cfg) -> int:
    from .console import hook
    return hook.run(cfg.console.agent)


def _password(args, _cfg) -> int:
    from .console.auth import hash_password
    if args.stdin:
        pw = sys.stdin.readline().rstrip("\n")
    else:
        pw = getpass.getpass("New console password: ")
        if pw != getpass.getpass("Again: "):
            print("passwords differ", file=sys.stderr)
            return 1
    if len(pw) < 8:
        print("use at least 8 characters", file=sys.stderr)
        return 1
    print(f'password_hash = "{hash_password(pw)}"')
    return 0


def _token(args, _cfg) -> int:
    from .console.auth import new_token, sha256_hex
    tok = new_token()
    print("# [console.agent] on the computer with Claude Code (keep it secret):")
    print(f'token = "{tok}"')
    print("# [console.relay] on the relay:")
    print(f'agent_token_sha256 = "{sha256_hex(tok)}"')
    return 0
