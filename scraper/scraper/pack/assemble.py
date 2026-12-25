"""Pack stage: assemble, sign and store the data pack (data-pack.md section 5).

Two parts come from the database (the latest catalog snapshot, the templates), two
from the newest accepted header list (else PACK_DIR), three from the files of PACK_DIR. The API serves what is stored here unchanged.
"""

from __future__ import annotations

import json
from datetime import datetime
from pathlib import Path

import psycopg
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from psycopg.rows import dict_row

from scraper.core.db import transaction
from scraper.core.log import get_logger
from scraper.core.models import PackResult, Run
from scraper.headers.parts import parts_in_force
from scraper.pack import PARTS, build_manifest, canonical, check_pack, sign

log = get_logger(__name__)

FROM_DATABASE = ("catalog", "templates")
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
        parts["catalog"] = canonical(json.loads(snapshot["content"]))
        parts["templates"] = canonical(_templates(cur))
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
