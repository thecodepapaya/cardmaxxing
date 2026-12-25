"""Which two sender parts of the data pack are in force (server-interfaces.md 4.4, headers).

`parts_in_force` is what the pack is assembled from: the parts of the newest list the
nightly stage accepted, or the ones committed in data/pack/ when those are newer.
"""

from __future__ import annotations

import hashlib
import json
from collections.abc import Mapping
from dataclasses import dataclass
from datetime import date
from functools import cache
from pathlib import Path
from typing import Any

import psycopg
from psycopg.rows import dict_row

from scraper.core.log import get_logger
from scraper.headers.lists import RULES, read_phone_asset
from scraper.pack.canonical import PackError
from scraper.pack.manifest import PARTS
from scraper.pack.parts import check_part, pack_key

log = get_logger(__name__)

# Raise it when lists.py makes other parts from the same list, so that tonight's list is
# read again although the file is the one of last night.
DERIVATION = 1
# The image has the file beside this module (deploy/scraper.Dockerfile); a checkout has it once.
_ALIASES = (
    Path(__file__).resolve().with_name("aliases.json"),
    Path(__file__).resolve().parents[3] / "db" / "seeds" / "senders" / "aliases.json",
)


@dataclass(frozen=True)
class InForce:
    parts: Mapping[str, bytes]  # bank_senders and sender_headers
    as_on: date  # the list they come from
    # The accepted list, when there is one: its row of header_list without the parts.
    accepted: Mapping[str, Any] | None
    from_database: bool


def aliases_path() -> Path:
    return next((p for p in _ALIASES if p.exists()), _ALIASES[-1])


def load_aliases() -> dict[str, Any]:
    return json.loads(aliases_path().read_text(encoding="utf-8"))


@cache
def inputs_sha256() -> str:
    """What the parts are made with besides the list. A deploy that changes it has the list
    read again, whether or not the list changed."""
    h = hashlib.sha256(f"{DERIVATION}\n".encode())
    for path in (RULES, aliases_path()):
        h.update(hashlib.sha256(path.read_bytes()).digest())
    return h.hexdigest()


def check_sender_parts(parts: Mapping[str, bytes]) -> None:
    """The rules a pack is checked by (data-pack.md 2): a part that breaks one would stop
    every later pack. Raises PackError."""
    banks = check_part("bank_senders", parts["bank_senders"])
    others = set(check_part("sender_headers", parts["sender_headers"]))
    if any(pack_key(h) in others for i in banks["issuers"] for h in i["headers"]):
        raise PackError("part", "a header would be in both sender parts")


def in_force(conn: psycopg.Connection, pack_dir: Path) -> InForce:
    """The committed parts win over the accepted list's when their list is newer, or the same
    day's and the rules or aliases have changed since: a correction deployed today counts
    before the next night. They also win when a release no longer takes the stored ones."""
    bundled = {
        name: (pack_dir / PARTS[name][0]).read_bytes()
        for name in ("bank_senders", "sender_headers")
    }
    with conn.cursor(row_factory=dict_row) as cur:
        row = cur.execute(
            "SELECT file_name, file_size, file_sha256, as_on, row_count, inputs_sha256,"
            " checked_on, bank_senders, sender_headers FROM header_list"
        ).fetchone()
    committed_on = date.fromisoformat(read_phone_asset(bundled["sender_headers"])[0])
    if row is None:
        return InForce(bundled, committed_on, None, False)
    stored = {name: bytes(row.pop(name)) for name in bundled}
    same_inputs = row["inputs_sha256"] == inputs_sha256()
    if (row["as_on"], same_inputs) < (committed_on, True):
        return InForce(bundled, committed_on, row, False)
    try:
        check_sender_parts(stored)
    except PackError as exc:
        log.warning("headers.stored_parts_refused", extra={"reason": str(exc)[:500]})
        return InForce(bundled, committed_on, None, False)
    return InForce(stored, row["as_on"], row, True)


def parts_in_force(conn: psycopg.Connection, pack_dir: Path) -> dict[str, bytes]:
    """The bytes of `bank_senders` and `sender_headers` the next pack holds. Reads inside the
    caller's transaction, if one is open."""
    return dict(in_force(conn, pack_dir).parts)
