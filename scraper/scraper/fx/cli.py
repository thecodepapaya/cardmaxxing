"""`scraper fx-rates`: bring data/pack/fx_rates.json up to date from the ECB.

Needs no database and no setting. The nightly run does not use this command.
"""

from __future__ import annotations

import argparse
import sys
from collections.abc import Mapping
from pathlib import Path
from typing import Any

import httpx

from scraper.core.config import pack_dir as configured_pack_dir
from scraper.fx import DAILY_URL, HISTORY_URL, fetch, next_part, read_part, screen
from scraper.pack.canonical import PackError

FILE = "fx_rates.json"


def run_command(args: argparse.Namespace, env: Mapping[str, str], out: Any) -> int:
    path = (Path(args.dir) if args.dir else configured_pack_dir(env)) / FILE
    try:
        older = [path.read_bytes()] if path.exists() else []
        with httpx.Client(timeout=60.0) as http:
            fetched = fetch(http, HISTORY_URL if args.history else DAILY_URL)
        known = read_part(older[0]) if older else {}
        believed, refused = screen(known, fetched)
        content = next_part(older, believed)
        path.write_bytes(content)
    except (PackError, httpx.HTTPError, OSError) as exc:
        print(f"scraper: fx-rates: {exc}", file=sys.stderr)
        return 1
    for code, day in sorted(refused.items()):
        print(f"scraper: fx-rates: {code} of {day} is too far off, left out", file=sys.stderr)
    days = sorted(read_part(content))
    print(f"scraper: wrote {path}: {len(days)} days, {days[0]} to {days[-1]}", file=out)
    return 0
