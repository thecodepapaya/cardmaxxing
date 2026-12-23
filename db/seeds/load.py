#!/usr/bin/env python3
"""Load every seed into a Postgres database, in order, idempotently.

    uv run --no-project --python 3.12 --with "psycopg[binary]" python db/seeds/load.py \\
        --database-url postgres://... [--migrate]

(db/seeds/load.sh runs exactly that, after checking the generated files are current.)

What it applies: the NNNN_*.sql files directly in db/seeds, in lexical order, which is
the set and order the API's migration runner applies from SEEDS_DIR (server-interfaces.md
3.2). Each file runs in its own transaction together with its schema_migrations row,
`seed:<file name without .sql>`, the name the API records, so the API later sees it as done.

Unlike the API runner, which applies a seed once, this loader re-applies every file on
every run. Every seed statement skips rows that already exist, so a second run changes
nothing; re-applying also adds rows that a later edit put into an already recorded file.

--migrate first applies the db/migrations/*.sql files not yet recorded, exactly as the
API does, so an empty database can be seeded in one step. Without it the database must
already be migrated.
"""
from __future__ import annotations

import argparse
import os
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
MIGRATIONS = HERE.parent / "migrations"

LOCK = "SELECT pg_advisory_lock(hashtext('schema_migrations'))"
UNLOCK = "SELECT pg_advisory_unlock(hashtext('schema_migrations'))"
MIGRATIONS_TABLE = ("CREATE TABLE IF NOT EXISTS schema_migrations ("
                    "name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())")


def seed_files(seeds_dir: Path = HERE) -> list[Path]:
    """Top-level seed files in apply order. Only names starting with a digit, so nothing
    else that ends in .sql at the top level is picked up by accident."""
    return sorted(p for p in seeds_dir.glob("[0-9]*.sql") if p.is_file())


def load(database_url: str, migrate: bool = False, seeds_dir: Path = HERE,
         migrations_dir: Path = MIGRATIONS, out=sys.stdout) -> list[str]:
    import psycopg

    files = seed_files(seeds_dir)
    if not files:
        raise SystemExit(f"load.py: no NNNN_*.sql seed files in {seeds_dir}")
    done: list[str] = []
    with psycopg.connect(database_url, autocommit=True) as conn:
        conn.execute(LOCK)
        try:
            conn.execute(MIGRATIONS_TABLE)
            if migrate:
                for p in sorted(migrations_dir.glob("*.sql")):
                    name = p.stem
                    with conn.transaction():
                        if conn.execute("SELECT 1 FROM schema_migrations WHERE name = %s", (name,)).fetchone():
                            continue
                        conn.execute(p.read_text(encoding="utf-8"))
                        conn.execute("INSERT INTO schema_migrations (name) VALUES (%s)", (name,))
                    print(f"migration applied: {p.name}", file=out)
            for p in files:
                name = "seed:" + p.stem
                try:
                    with conn.transaction():
                        conn.execute(p.read_text(encoding="utf-8"))
                        conn.execute("INSERT INTO schema_migrations (name) VALUES (%s) "
                                     "ON CONFLICT (name) DO NOTHING", (name,))
                except psycopg.Error as e:
                    raise SystemExit(f"load.py: {p.name} failed: {e}") from e
                done.append(p.name)
                print(f"seed applied: {p.name}", file=out)
            counts = conn.execute(
                "SELECT (SELECT count(*) FROM spend_categories), (SELECT count(*) FROM issuers),"
                " (SELECT count(*) FROM card_products), (SELECT count(*) FROM lounge_programmes),"
                " (SELECT count(*) FROM sources), (SELECT count(*) FROM lounges),"
                " (SELECT count(*) FROM senders), (SELECT count(*) FROM sms_templates)").fetchone()
            print("rows: spend_categories={} issuers={} card_products={} lounge_programmes={} "
                  "sources={} lounges={} senders={} sms_templates={}".format(*counts), file=out)
        finally:
            conn.execute(UNLOCK)
    return done


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--database-url", default=os.environ.get("DATABASE_URL"),
                    help="Postgres URL (default: $DATABASE_URL)")
    ap.add_argument("--migrate", action="store_true", help="apply pending db/migrations first")
    ap.add_argument("--list", action="store_true", help="print the seed files in apply order and exit")
    args = ap.parse_args(argv)
    if args.list:
        for p in seed_files():
            print(p.name)
        return 0
    if not args.database_url:
        ap.error("set --database-url or DATABASE_URL")
    load(args.database_url, migrate=args.migrate)
    return 0


if __name__ == "__main__":
    sys.exit(main())
