"""Fixtures for publish tests. Reuses the synthetic ``World`` of tests/reconcile."""

from __future__ import annotations

import base64
import hashlib
import importlib.util
from collections.abc import Iterator
from datetime import date
from pathlib import Path
from typing import Any

import psycopg
import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from psycopg.types.json import Jsonb

from scraper.core.models import Run

_spec = importlib.util.spec_from_file_location(
    "reconcile_world", Path(__file__).resolve().parents[1] / "reconcile" / "conftest.py"
)
assert _spec and _spec.loader
_world_mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_world_mod)
World = _world_mod.World
NOW = _world_mod.NOW
NIGHT = _world_mod.NIGHT


@pytest.fixture
def world(pg_conn: psycopg.Connection) -> Iterator[object]:
    yield World(pg_conn)


@pytest.fixture
def signing_key(test_signing_key: dict[str, str]) -> Ed25519PrivateKey:
    seed = base64.b64decode(test_signing_key["private_seed_base64"])
    return Ed25519PrivateKey.from_private_bytes(seed)


# ---------------------------------------------------------------------------
# "Any bank, any card" catalog (P37 to P39): banks and cards known by name only
# ---------------------------------------------------------------------------

AURORA_RATE = "nwb-aurora-credit.dining-cashback"
EARN_RULE = {
    "benefit_type": "cashback",
    "title": "Cashback on dining",
    "period": "statement_cycle",
    "quota": None,
    "spend_gate": None,
    "earn": {"unit": "paise", "rate_bp": 500},
    "cap": {"amount": 100000},
    "eligible_categories": ["dining"],
    "eligible_merchants": [],
    "excluded_categories": [],
    "upi_spend_counts": False,
    "delivery": "statement_credit",
    "reward_description": None,
}
# Header letters only: 24 more sender keys for one bank, so "many senders" is tested.
MANY_SENDERS = [f"NWB{chr(65 + i)}{chr(65 + (i * 7) % 26)}X" for i in range(24)]


class KnownWorld:
    """A catalog as discovery leaves it, with fixed ids, URLs and times.

    Everything is invented. Banks: Northwind (cards with rules, cards known by name,
    cards that must stay out), Tidewater (confirmed, no card at all), Meridian (confirmed,
    one card known by name), Lakeshore (nobody confirmed it). The facts are staged the
    way discover and extract stage them; ``night_one`` then runs reconcile, the owner's
    decisions and publish. Row ids are serial in a fresh database, so two builds give
    the same bytes.
    """

    def __init__(self, conn: psycopg.Connection) -> None:
        self.conn = conn
        self.sources: dict[str, int] = {}
        self.docs: dict[str, str] = {}
        self.facts: dict[str, int] = {}
        self.run = self._run(NIGHT)
        c = conn
        c.execute(
            "INSERT INTO issuers (id, name, short_name, website, issuer_type, domains, size_rank)"
            " VALUES"
            " ('nwb', 'Northwind Bank Ltd', 'Northwind', 'https://example.com/northwind',"
            "  'private', '{example.com}', 9),"
            " ('tdw', 'Tidewater Small Finance Bank', 'Tidewater', NULL, 'small_finance',"
            "  '{example.com}', 2),"
            " ('mrd', 'Meridian Co-operative Bank', 'Meridian', NULL, 'cooperative',"
            "  '{example.com}', 0),"
            " ('lks', 'Lakeshore Bank', 'Lakeshore', NULL, NULL, '{}', 0)"
        )
        cards = [
            # id, issuer, name, short name, kind, network, lifecycle, product_url
            ("nwb-aurora-credit", "nwb", "Northwind Aurora Credit Card", "Northwind Aurora Credit",
             "credit", "visa", "listed", None),
            ("nwb-zenith-credit", "nwb", "Northwind Zenith Credit Card", "Zenith",
             "credit", "mastercard", "candidate", "https://example.com/northwind/cards/zenith"),
            ("nwb-ember-credit", "nwb", "Northwind Ember Credit Card", "Ember",
             "credit", "visa", "candidate", None),
            ("nwb-quartz-credit", "nwb", "Northwind Quartz Credit Card", "Quartz",
             "credit", None, "candidate", None),
            ("nwb-relic-credit", "nwb", "Northwind Relic Credit Card", "Relic",
             "credit", "visa", "rejected", None),
            ("mrd-compass-debit", "mrd", "Meridian Compass Debit Card", "Compass",
             "debit", "rupay", "candidate", None),
        ]  # fmt: skip
        for card in cards:
            c.execute(
                "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network,"
                " lifecycle, product_url) VALUES (%s, %s, %s, %s, %s, %s, %s, %s)",
                card,
            )
        for cat, name in (("dining", "Dining"), ("fuel", "Fuel")):
            c.execute("INSERT INTO spend_categories (id, name) VALUES (%s, %s)", (cat, name))
        senders = [
            ("NWBANK", "nwb", "transactional", "active"),
            *[(key, "nwb", "transactional", "active") for key in MANY_SENDERS],
            ("TDWTRB", "tdw", "transactional", "active"),
            ("TDWOTP", "tdw", "service", "active"),
            ("TDWPRM", "tdw", "promotional", "active"),
            ("TDWOLD", "tdw", "transactional", "retired"),
            ("MRDNBK", "mrd", "transactional", "active"),
            ("LKSHOR", "lks", "transactional", "active"),  # its bank is in no snapshot
            ("ZZTEST", None, "transactional", "unverified"),  # recorded by the API (P38)
        ]
        for key, issuer, kind, status in senders:
            c.execute(
                "INSERT INTO senders (id, issuer_id, display_name, kind, status)"
                " VALUES (%s, %s, %s, %s, %s)",
                (key, issuer, f"Sender {key}", kind, status),
            )
        self._source("nwb-index", "nwb", "https://example.com/northwind/cards", role="index")
        self._source("tdw-index", "tdw", "https://example.com/tidewater/cards", role="index")
        self._source("mrd-index", "mrd", "https://example.com/meridian/cards", role="index")
        self._source("nwb-mitc", "nwb", "https://example.com/northwind/aurora-mitc.pdf", tier=1)
        c.commit()

        # What discover stages: one identity fact per bank and per card it minted.
        self._identity("nwb", "issuer", "nwb", {"name": "Northwind Bank Ltd"}, "Northwind Bank")
        self._identity("tdw", "issuer", "tdw", {"name": "Tidewater Small Finance Bank"},
                       "Tidewater Small Finance Bank")  # fmt: skip
        self._identity("mrd", "issuer", "mrd", {"name": "Meridian Co-operative Bank"},
                       "Meridian Co-operative Bank")  # fmt: skip
        for key, issuer, name, _short, kind, network, _lifecycle, url in cards[1:]:
            value = {"issuer_id": issuer, "name": name, "kind": kind, "network": network,
                     "product_url": url}  # fmt: skip
            self._identity(key, "card_product", key, value, name)
        # What extract stages from the bank's own document (tier 1).
        self._fact("grace", "issuer", "nwb", "typical_grace_days", 20,
                   "The payment due date is 20 days after the statement date.")  # fmt: skip
        self._fact("fees", "card_product", "nwb-aurora-credit", "fees",
                   {"joining_paise": 49900, "annual_paise": 49900},
                   "Annual fee: Rs. 499 plus taxes")  # fmt: skip
        self._fact("rule", "benefit_rule", AURORA_RATE, "rule",
                   dict(EARN_RULE, product_id="nwb-aurora-credit"),
                   "5% cashback on dining spends", effective_from=date(2026, 4, 1))  # fmt: skip
        # A tier 1 document that names a card nobody reviewed. Extract drops such facts;
        # these stand for one that got through, and still must not reach a snapshot.
        self._fact("ember-rule", "benefit_rule", "nwb-ember-credit.dining-cashback", "rule",
                   dict(EARN_RULE, product_id="nwb-ember-credit"),
                   "5% cashback on dining spends with Ember")  # fmt: skip
        self._fact("ember-fees", "card_product", "nwb-ember-credit", "fees",
                   {"joining_paise": 0, "annual_paise": 0}, "Ember has no annual fee")  # fmt: skip

    # --- building blocks

    def _run(self, night: date) -> Run:
        row = self.conn.execute(
            "INSERT INTO pipeline_runs (run_date) VALUES (%s)"
            " ON CONFLICT (run_date) DO UPDATE SET status = 'running' RETURNING id",
            (night,),
        ).fetchone()
        self.conn.commit()
        return Run(id=row["id"], run_date=night)

    def _source(self, key: str, issuer: str, url: str, *, tier: int = 2, role: str = "document"):
        text = f"The page at {url} as fetched for the tests."
        sha = hashlib.sha256(text.encode()).hexdigest()
        c = self.conn
        c.execute(
            "INSERT INTO raw_documents (sha256, content, content_type, byte_size, first_seen_at)"
            " VALUES (%s, %s, 'text/plain', %s, %s)",
            (sha, text.encode(), len(text.encode()), NOW),
        )
        row = c.execute(
            "INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id, role,"
            " last_sha256) VALUES (%s, %s, %s, %s, %s, %s, %s, %s) RETURNING id",
            (
                url,
                tier,
                "issuer_document" if tier == 1 else "issuer_page",
                "pdf" if tier == 1 else "html",
                "weekly" if role == "index" else "monthly",
                issuer,
                role,
                sha,
            ),
        ).fetchone()
        c.execute(
            "INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome, document_sha256)"
            " VALUES (%s, %s, %s, 'new', %s)",
            (self.run.id, row["id"], NOW, sha),
        )
        self.sources[key], self.docs[key] = row["id"], sha

    def _fact(
        self,
        key: str,
        entity_type: str,
        entity_id: str,
        field: str,
        value: Any,
        quote: str,
        *,
        source: str = "nwb-mitc",
        tier: int = 1,
        effective_from: date | None = None,
        run: Run | None = None,
    ) -> int:
        row = self.conn.execute(
            "INSERT INTO extracted_facts (run_id, entity_type, entity_id, field, value, source_id,"
            " tier, effective_from, citation_document_sha256, citation_page, citation_quote,"
            " citation_verified) VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, 1, %s, true)"
            " RETURNING id",
            (
                (run or self.run).id,
                entity_type,
                entity_id,
                field,
                Jsonb(value),
                self.sources[source],
                tier,
                effective_from,
                self.docs[source],
                quote,
            ),
        ).fetchone()
        self.conn.commit()
        self.facts[key] = row["id"]
        return row["id"]

    def _identity(self, key: str, entity_type: str, entity_id: str, value: Any, quote: str) -> int:
        issuer = value.get("issuer_id", entity_id)
        return self._fact(
            key, entity_type, entity_id, "identity", value, quote, source=f"{issuer}-index", tier=2
        )

    # --- the owner, as the review page acts (server-interfaces.md 3.5)

    def decide(self, key: str, decision: str = "approved") -> None:
        fid = self.facts[key]
        self.conn.execute(
            "UPDATE extracted_facts SET review_decision = %s, reviewed_at = %s WHERE id = %s",
            (decision, NOW, fid),
        )
        self.conn.execute(
            "UPDATE conflicts SET status = 'resolved', resolution = %s, resolved_at = %s"
            " WHERE fact_id = %s AND status = 'open'",
            ("accept_new" if decision == "approved" else "keep_existing", NOW, fid),
        )
        self.conn.commit()

    def night_one(self) -> Run:
        """Reconcile, the owner's decisions, publish. Ember is left waiting."""
        from scraper.publish import publish
        from scraper.reconcile import reconcile

        reconcile(self.conn, self.run)
        for key in ("nwb", "tdw", "mrd", "nwb-zenith-credit", "mrd-compass-debit"):
            self.decide(key)
        self.decide("nwb-quartz-credit")  # approved although its network is unknown
        self.decide("nwb-relic-credit", "rejected")
        publish(self.conn, self.run, now=NOW)
        return self.run

    def next_run(self, night: date) -> Run:
        return self._run(night)

    def rows(self, query: str, params: Any = None) -> list[dict[str, Any]]:
        out = self.conn.execute(query, params).fetchall()
        self.conn.rollback()
        return out

    def one(self, query: str, params: Any = None) -> dict[str, Any]:
        [row] = self.rows(query, params)
        return row


@pytest.fixture
def known(pg_conn: psycopg.Connection) -> Iterator[KnownWorld]:
    yield KnownWorld(pg_conn)
