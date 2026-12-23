"""Manual rollback (server-interfaces.md 4.3 and 4.4, rollback; catalog-schema.md 5).

A rollback never rewrites history: it publishes the content of an older
version as a new, higher version with ``rollback_of`` set, so phones (which
accept only higher versions) move to it on their next check. The changelog
lists what the rollback undoes, with reason ``rollback``. A
``snapshot_rollback`` ledger row records who-why, stamped with the new version.
"""

from __future__ import annotations

import json
from datetime import datetime

import psycopg
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

from scraper.core.db import transaction
from scraper.core.runs import night_of
from scraper.publish.changelog import COLLECTIONS, diff_entries, explain
from scraper.publish.snapshot import _rows, assemble, resolve_key_id, store_snapshot


class RollbackError(ValueError):
    pass


def rollback_snapshot(
    conn: psycopg.Connection,
    *,
    to_version: int,
    reason: str,
    signing_key: Ed25519PrivateKey,
    now: datetime,
    key_id: str | None = None,
) -> int:
    """Re-publish version `to_version` as latest + 1. Returns the new version."""
    if not reason or not reason.strip():
        raise RollbackError("a rollback needs a reason")
    key_id = resolve_key_id(key_id)
    with transaction(conn):
        conn.execute("SELECT pg_advisory_xact_lock(hashtext('catalog_snapshots_version'))")
        latest_rows = _rows(
            conn, "SELECT version, content FROM catalog_snapshots ORDER BY version DESC LIMIT 1"
        )
        target_rows = _rows(
            conn, "SELECT version, content FROM catalog_snapshots WHERE version = %s", (to_version,)
        )
        if not target_rows:
            raise RollbackError(f"snapshot version {to_version} does not exist")
        latest = latest_rows[0]
        if latest["version"] == to_version:
            raise RollbackError(f"version {to_version} is already the latest")

        current = json.loads(bytes(latest["content"]))
        target = json.loads(bytes(target_rows[0]["content"]))
        body = {coll: target[coll] for coll in COLLECTIONS}
        changelog = explain(diff_entries(current, body), {}, default_reason="rollback")
        version = latest["version"] + 1
        doc = assemble(
            version=version,
            previous=current,
            body=body,
            changelog=changelog,
            now=now,
            rollback_of=to_version,
        )
        store_snapshot(conn, doc, signing_key=signing_key, key_id=key_id, run_id=None)
        conn.execute(
            "INSERT INTO change_ledger (night, change_kind, reason, note, snapshot_version)"
            " VALUES (%s, 'snapshot_rollback', 'snapshot_rollback', %s, %s)",
            (night_of(now), f"rollback to version {to_version}: {reason.strip()}", version),
        )
    return version
