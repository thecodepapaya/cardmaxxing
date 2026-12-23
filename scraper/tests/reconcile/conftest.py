"""Fixtures for reconcile tests (and reused by tests/publish).

``world`` builds a small synthetic catalog in a fresh migrated database: one
fictional issuer, credit and debit products, one source per tier, raw
documents, and helpers to add facts in any status. Every name, URL and quote
is invented.
"""

from __future__ import annotations

import hashlib
import itertools
from collections.abc import Iterator
from datetime import UTC, date, datetime
from typing import Any

import psycopg
import pytest
from psycopg.types.json import Jsonb

from scraper.core.models import Run

NOW = datetime(2026, 12, 22, 21, 30, tzinfo=UTC)  # 23 Dec 03:00 in India
NIGHT = date(2026, 12, 23)
_counter = itertools.count(1)


class World:
    def __init__(self, conn: psycopg.Connection) -> None:
        self.conn = conn
        self.issuer = "zzb"
        self.credit = "zzb-orbit-credit"
        self.debit = "zzb-pebble-debit"
        self.programme = "zz-lounge-club"
        self.sources: dict[int, int] = {}
        self.docs: dict[int, str] = {}
        with conn.cursor() as cur:
            cur.execute(
                "INSERT INTO issuers (id, name, short_name, website)"
                " VALUES (%s, 'Zephyr Bank Ltd', 'Zephyr', 'https://example.com/zephyr')",
                (self.issuer,),
            )
            cur.execute(
                "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network)"
                " VALUES (%s, %s, 'Zephyr Orbit Credit Card', 'Zephyr Orbit Credit', 'credit', 'visa'),"
                "        (%s, %s, 'Zephyr Pebble Debit Card', 'Zephyr Pebble Debit', 'debit', 'rupay')",
                (self.credit, self.issuer, self.debit, self.issuer),
            )
            cur.execute(
                "INSERT INTO lounge_programmes (id, name, operator)"
                " VALUES (%s, 'ZZ Lounge Club', 'aggregator')",
                (self.programme,),
            )
            for cat, name in (("dining", "Dining"), ("fuel", "Fuel"), ("rent", "Rent")):
                cur.execute(
                    "INSERT INTO spend_categories (id, name) VALUES (%s, %s)"
                    " ON CONFLICT (id) DO NOTHING",
                    (cat, name),
                )
            cur.execute(
                "INSERT INTO senders (id, issuer_id, display_name, kind)"
                " VALUES ('ZZBANK', %s, 'Zephyr Bank', 'transactional')",
                (self.issuer,),
            )
            types = {1: "issuer_document", 2: "issuer_page", 3: "network_page"}
            for tier, stype in types.items():
                cur.execute(
                    "INSERT INTO sources (url, tier, source_type, format, issuer_id)"
                    " VALUES (%s, %s, %s, %s, %s) RETURNING id",
                    (
                        f"https://example.com/zephyr/tier{tier}-{next(_counter)}",
                        tier,
                        stype,
                        "pdf" if tier == 1 else "html",
                        self.issuer,
                    ),
                )
                self.sources[tier] = _first(cur.fetchone())
                self.docs[tier] = self.add_document(f"tier {tier} document {next(_counter)}")
        conn.commit()

    def add_document(self, text: str) -> str:
        content = text.encode()
        sha = hashlib.sha256(content).hexdigest()
        self.conn.execute(
            "INSERT INTO raw_documents (sha256, content, content_type, byte_size)"
            " VALUES (%s, %s, 'text/plain', %s) ON CONFLICT DO NOTHING",
            (sha, content, len(content)),
        )
        return sha

    def run(self, night: date = NIGHT) -> Run:
        with self.conn.cursor() as cur:
            cur.execute(
                "INSERT INTO pipeline_runs (run_date) VALUES (%s)"
                " ON CONFLICT (run_date) DO UPDATE SET status = 'running'"
                " RETURNING id",
                (night,),
            )
            run_id = _first(cur.fetchone())
        self.conn.commit()
        return Run(id=run_id, run_date=night)

    def fact(
        self,
        run: Run,
        value: Any,
        *,
        entity_type: str = "issuer",
        entity_id: str | None = None,
        field: str = "typical_grace_days",
        tier: int = 1,
        effective_from: date | None = None,
        effective_to: date | None = None,
        status: str = "staging",
        verified: bool = True,
        review_decision: str | None = None,
        quote: str = "The payment due date is 20 days after the statement date.",
        doc: str | None = None,
    ) -> int:
        published = status in ("published", "superseded")
        with self.conn.cursor() as cur:
            cur.execute(
                """
                INSERT INTO extracted_facts
                    (run_id, entity_type, entity_id, field, value, source_id, tier,
                     effective_from, effective_to, citation_document_sha256, citation_page,
                     citation_quote, citation_verified, status, review_decision, reviewed_at,
                     published_at)
                VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, 2, %s, %s, %s, %s, %s, %s)
                RETURNING id
                """,
                (
                    run.id,
                    entity_type,
                    entity_id or self.issuer,
                    field,
                    Jsonb(value),
                    self.sources[tier],
                    tier,
                    effective_from,
                    effective_to,
                    doc or self.docs[tier],
                    quote,
                    verified,
                    status,
                    review_decision,
                    NOW if review_decision else None,
                    NOW if published else None,
                ),
            )
            fid = _first(cur.fetchone())
        self.conn.commit()
        return fid

    def row(self, table: str, id_: int) -> dict[str, Any]:
        with self.conn.cursor() as cur:
            cur.execute(f"SELECT * FROM {table} WHERE id = %s", (id_,))
            r = cur.fetchone()
        self.conn.rollback()
        assert r is not None
        return r  # type: ignore[return-value]

    def rows(self, query: str, params: Any = None) -> list[dict[str, Any]]:
        with self.conn.cursor() as cur:
            cur.execute(query, params)
            out = cur.fetchall()
        self.conn.rollback()
        return out  # type: ignore[return-value]


def _first(row: Any) -> Any:
    assert row is not None
    return next(iter(row.values())) if isinstance(row, dict) else row[0]


@pytest.fixture
def world(pg_conn: psycopg.Connection) -> Iterator[World]:
    yield World(pg_conn)
