"""Pack stage: assemble, sign and store the data pack (data-pack.md section 5).

Three parts come from the database (the latest catalog snapshot, the reviewed lounges, the
templates), two from the newest accepted header list (else PACK_DIR), and the rest from the files of
PACK_DIR; `fx_rates` also holds the days of the newest pack and those fetched tonight
(section 15). The API serves what is stored here unchanged.
"""

from __future__ import annotations

import json
from datetime import date, datetime
from pathlib import Path
from typing import Any

import psycopg
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from psycopg.rows import dict_row

from scraper.core.db import transaction
from scraper.core.log import get_logger
from scraper.core.models import PackResult, Run
from scraper.headers.parts import parts_in_force
from scraper.pack import PARTS, build_manifest, canonical, check_pack, sign
from scraper.pack.fx_rates import Table, merge, next_part, read_part
from scraper.pack.lounges import collect

log = get_logger(__name__)

FROM_DATABASE = ("catalog", "lounges", "templates")
FILES = {name: file for name, (file, _, _) in PARTS.items() if name not in FROM_DATABASE}
KEEP_PACKS = 30


def assemble_pack(
    conn: psycopg.Connection,
    run: Run | None,
    *,
    pack_dir: Path,
    signing_key: Ed25519PrivateKey,
    key_id: str,
    now: datetime,
    fx_fetched: Table | None = None,
) -> PackResult | None:
    """Store the next pack, or return None when nothing changed or there is no
    snapshot yet. Raises, and stores nothing, when a part breaks its rules."""
    with transaction(conn), conn.cursor(row_factory=dict_row) as cur:
        cur.execute("SELECT pg_advisory_xact_lock(hashtext('pack'))")
        snapshot = cur.execute(
            "SELECT content FROM catalog_snapshots ORDER BY version DESC LIMIT 1"
        ).fetchone()
        if snapshot is None:
            log.info("pack.no_snapshot")
            return None
        parts = {name: (pack_dir / file).read_bytes() for name, file in FILES.items()}
        parts.update(parts_in_force(conn, pack_dir))
        catalog = _catalog(snapshot["content"])
        parts["catalog"] = canonical(catalog)
        linked = {link["programme_id"] for link in catalog["card_programmes"]}
        parts["lounges"] = canonical(collect(cur, linked, now))
        parts["templates"] = canonical(_templates(cur))
        parts["fx_rates"] = _fx_rates(cur, parts["fx_rates"], fx_fetched, now)
        check_pack(parts)

        latest = cur.execute(
            "SELECT version, key_id FROM packs ORDER BY version DESC LIMIT 1"
        ).fetchone()
        previous = latest["version"] if latest else None
        manifest = build_manifest(parts, now, previous)
        doc = json.loads(manifest)
        entries = {(e["name"], e["format"], e["sha256"]) for e in doc["parts"]}
        if latest is not None and latest["key_id"] == key_id:
            cur.execute(
                "SELECT name, format, sha256 FROM pack_contents WHERE version = %s", (previous,)
            )
            if entries == {(r["name"], r["format"], r["sha256"]) for r in cur}:
                log.info("pack.unchanged", extra={"version": previous})
                return None

        version = doc["version"]
        cur.executemany(
            "INSERT INTO pack_parts (sha256, name, content, created_at) VALUES (%s, %s, %s, %s)"
            " ON CONFLICT (sha256) DO NOTHING",
            [(sha256, name, parts[name], now) for name, _, sha256 in entries],
        )
        cur.execute(
            "INSERT INTO packs (version, signed, key_id, run_id, created_at)"
            " VALUES (%s, %s, %s, %s, %s)",
            (version, sign(manifest, signing_key, key_id), key_id, run.id if run else None, now),
        )
        cur.executemany(
            "INSERT INTO pack_contents (version, name, format, sha256) VALUES (%s, %s, %s, %s)",
            [(version, *entry) for entry in entries],
        )
        cur.execute(
            "DELETE FROM packs WHERE version NOT IN"
            " (SELECT version FROM packs ORDER BY version DESC LIMIT %s)",
            (KEEP_PACKS,),
        )
        cur.execute(
            "DELETE FROM pack_parts p WHERE NOT EXISTS"
            " (SELECT 1 FROM pack_contents c WHERE c.sha256 = p.sha256)"
        )
    log.info("pack.stored", extra={"version": version, "key_id": key_id})
    return PackResult(version=version, key_id=key_id)


def _catalog(content: bytes) -> dict[str, Any]:
    """The newest snapshot. One stored before lounges moved to their own part (D108) loses
    them here, so the deploy that brings the part makes a pack at once and not the next
    night, whose run replaces that snapshot."""
    doc = json.loads(content)
    for gone in ("datasets", "lounge_programmes", "lounges"):
        doc.pop(gone, None)
    moved = ("lounge", "lounge_programme")
    doc["changelog"] = [e for e in doc["changelog"] if e["entity"] not in moved]
    return doc


def known_rates(conn: psycopg.Connection, pack_dir: Path) -> dict[date, dict[str, int]]:
    """The rates the next pack has without a fetch."""
    file = (pack_dir / FILES["fx_rates"]).read_bytes()
    with transaction(conn), conn.cursor() as cur:
        return merge(*map(read_part, _older_rates(cur, file)))


def _older_rates(cur: psycopg.Cursor, file: bytes) -> list[bytes]:
    row = cur.execute(
        "SELECT content FROM pack_contents JOIN pack_parts USING (sha256)"
        " WHERE pack_contents.name = 'fx_rates' ORDER BY version DESC LIMIT 1"
    ).fetchone()
    return [file, bytes(row["content"])] if row else [file]


def _fx_rates(cur: psycopg.Cursor, file: bytes, fetched: Table | None, now: datetime) -> bytes:
    """The committed table, over it the newest pack's, over that tonight's: a deploy
    keeps the days fetched since the file was made. A day to come would push out every
    real one (KEEP_DAYS), so it is left out."""
    older = _older_rates(cur, file)
    today = now.date()
    return next_part(older, {day: rates for day, rates in (fetched or {}).items() if day <= today})


def _templates(cur: psycopg.Cursor) -> dict[str, object]:
    """The templates part: active ones in full but for the sample and the
    description, and the ids of withdrawn ones. One query, so a decision the owner
    makes meanwhile cannot put a template in both lists or in neither."""
    rows = cur.execute(
        "SELECT format_version, id, version, senders, event_type, rail, funding_source, pattern,"
        " fields, priority, status, origin FROM sms_templates"
        " WHERE status IN ('active', 'withdrawn')"
    ).fetchall()
    rows.sort(key=lambda t: t["id"])
    return {
        "format": 1,
        "active": [t for t in rows if t["status"] == "active"],
        "withdrawn": [t["id"] for t in rows if t["status"] == "withdrawn"],
    }
