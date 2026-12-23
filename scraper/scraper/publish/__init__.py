"""Publish stage, snapshot build, signing and rollback.

- ``publish``: staging and review-approved facts become published facts, each
  with a change-ledger row (server-interfaces.md 4.4, publish).
- ``build_snapshot``: the signed catalog snapshot (catalog-schema.md).
- ``rollback_snapshot``: re-publish an older version's content as a new version.
- ``signing``: SHA-256 plus Ed25519 over the digest, and the detached envelope.
"""

from scraper.publish.facts import publish
from scraper.publish.rollback import rollback_snapshot
from scraper.publish.signing import envelope, sign_snapshot, verify_snapshot
from scraper.publish.snapshot import SnapshotInvalid, build_snapshot

__all__ = [
    "SnapshotInvalid",
    "build_snapshot",
    "envelope",
    "publish",
    "rollback_snapshot",
    "sign_snapshot",
    "verify_snapshot",
]
