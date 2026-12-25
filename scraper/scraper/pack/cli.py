"""`scraper pack-bundle` and `scraper pack-refresh` (data-pack.md section 7).

Neither needs a database, a signing key or any setting of the pipeline. Their
arguments are declared in scraper.core.cli, which imports this module only to run one.
"""

from __future__ import annotations

import argparse
import sys
from collections.abc import Mapping
from pathlib import Path
from typing import Any

import httpx

from scraper.core.config import pack_dir as configured_pack_dir
from scraper.pack import bundle
from scraper.pack.canonical import PackError


def run_command(args: argparse.Namespace, env: Mapping[str, str], out: Any) -> int:
    pack_dir = Path(args.dir) if args.dir else configured_pack_dir(env)
    try:
        if args.command == "pack-bundle":
            if args.check:
                bundle.check_bundle(pack_dir)
                print(f"scraper: {pack_dir} is current", file=out)
            else:
                print(f"scraper: wrote {bundle.write_bundle(pack_dir)}", file=out)
            return 0
        keys = bundle.parse_keys(args.keys)
        with httpx.Client(timeout=60.0) as http:
            done = bundle.refresh(pack_dir, args.api, keys, http)
    except (PackError, httpx.HTTPError, OSError) as exc:
        print(f"scraper: {args.command}: {exc}", file=sys.stderr)
        return 1
    print(f"scraper: bundled pack version {done.version} of {done.created_at}", file=out)
    if done.differing:
        print(
            "scraper: not yet what production serves (deploy first): " + ", ".join(done.differing),
            file=out,
        )
    return 0
