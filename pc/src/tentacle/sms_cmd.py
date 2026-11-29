"""List or follow SMS messages stored on the phone."""
from __future__ import annotations

import json
import shutil
import sys

from .notifications_cmd import _fit
from .phone import PhoneError
from .sms import BOXES, MAX_LIMIT, SmsFeed, SmsOff, SmsPermissionDenied, UnsupportedPhone
from .timeutil import from_ms

# Distinct from 2 (sharing off / usage) so scripts can tell an outdated phone app apart.
EXIT_OLD_APP = 3


def add_commands(subparsers) -> None:
    parser = subparsers.add_parser("sms", help="read SMS messages stored on the phone")
    parser.add_argument("--since", metavar="DURATION|ISO", help="received since 10m/2d ago or an ISO time")
    parser.add_argument("--from", dest="address", metavar="TEXT",
                        help="match part of the sender/recipient number or name, case-insensitively")
    parser.add_argument("--grep", metavar="TEXT", help="search message text, case-insensitively")
    parser.add_argument("--box", choices=BOXES, default="all", help="inbox, sent or all (default all)")
    parser.add_argument("--limit", type=int, default=50, help=f"maximum messages (1–{MAX_LIMIT}; default 50)")
    parser.add_argument("--json", action="store_true", help="print one JSON object per line, full text")
    parser.add_argument("--follow", action="store_true", help="keep printing new messages as they arrive")
    parser.set_defaults(func=_run)


def _row(time: str, box: str, address: str, body: str, width: int) -> str:
    address_width = min(18, max(6, width // 5))
    prefix = f"{_fit(time, 11, pad=True)}  {_fit(box, 6, pad=True)}  {_fit(address, address_width, pad=True)}  "
    return _fit(prefix + body, width)


def _run(args, cfg) -> int:
    try:
        if not 1 <= args.limit <= MAX_LIMIT:
            raise ValueError(f"--limit must be between 1 and {MAX_LIMIT}")
        feed = SmsFeed(cfg.phone, cfg.data_dir)
        filters = dict(since=args.since, box=args.box, address=args.address, grep=args.grep, limit=args.limit)
        messages = feed.follow(**filters) if args.follow else feed.fetch(**filters).messages
        if not args.json:
            print(_row("TIME", "BOX", "FROM/TO", "TEXT", shutil.get_terminal_size().columns), flush=True)
        for item in messages:
            if args.json:
                line = json.dumps(item.to_dict(), ensure_ascii=False)
            else:
                line = _row(from_ms(item.date_ms).strftime("%m-%d %H:%M"), item.box, item.address,
                            item.body, shutil.get_terminal_size().columns)
            print(line, flush=True)
        return 0
    except UnsupportedPhone as exc:
        print(exc.message, file=sys.stderr)
        return EXIT_OLD_APP
    except (SmsOff, SmsPermissionDenied) as exc:
        print(exc.message, file=sys.stderr)
        return 2
    except PhoneError as exc:
        print(f"SMS request failed ({exc.code}): {exc.message}", file=sys.stderr)
        return 2 if exc.code in {"not_paired", "unauthorized"} else 1
    except ValueError as exc:
        print(f"usage/config error: {exc}", file=sys.stderr)
        return 2
