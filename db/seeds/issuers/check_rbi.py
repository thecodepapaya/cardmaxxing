#!/usr/bin/env python3
"""Check the issuer registry against the regulator's bank-wise card table.

    python3 db/seeds/issuers/check_rbi.py [--registry registry.json] [--table rbi_bankwise.csv]

Exits 1, naming each bank, when a bank in the table with cards outstanding is neither an
issuer in the registry (`rbi_name`) nor in its `skipped` list with a reason, or when the
registry names a bank the table does not have. `python3 db/seeds/build.py --check` runs the
same check. To move to a newer month: replace rbi_bankwise.csv (README.md here), run this,
and add or skip whatever it names.
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import registry as reg  # noqa: E402


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--registry", type=Path, default=reg.REGISTRY_JSON)
    ap.add_argument("--table", type=Path, default=reg.RBI_CSV)
    args = ap.parse_args(argv)
    registry = reg.load_registry(args.registry)
    rows = reg.load_rbi(args.table)
    errors = reg.check_rbi(registry, rows)
    if errors:
        print("check_rbi.py: the registry does not cover the regulator's table:", *errors, sep="\n  ", file=sys.stderr)
        return 1
    with_cards = [r for r in rows if reg.cards_outstanding(r) > 0]
    listed = sum(1 for i in registry["issuers"] if i.get("rbi_name"))
    print(f"check_rbi.py: {len(rows)} banks in the table, {len(with_cards)} with cards outstanding: "
          f"{listed} in the registry, {len(registry.get('skipped', []))} skipped with a reason")
    return 0


if __name__ == "__main__":
    sys.exit(main())
