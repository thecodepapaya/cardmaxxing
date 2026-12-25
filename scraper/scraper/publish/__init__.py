"""Publish stage, snapshot build and rollback.

- ``publish``: staging and review-approved facts become published facts, each
  with a change-ledger row (server-interfaces.md 4.4, publish).
- ``build_snapshot``: the catalog snapshot (catalog-schema.md). It reaches phones
  as the ``catalog`` part of the signed data pack (``scraper.pack``).
- ``rollback_snapshot``: re-publish an older version's content as a new version.
"""

from scraper.publish.facts import publish
from scraper.publish.rollback import rollback_snapshot
from scraper.publish.snapshot import SnapshotInvalid, build_snapshot

__all__ = [
    "SnapshotInvalid",
    "build_snapshot",
    "publish",
    "rollback_snapshot",
]
