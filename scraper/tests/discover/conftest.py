"""Helpers for the discover tests: an invented issuer, its listing pages and a
scripted model. Every bank, card and host here is made up."""

from __future__ import annotations

import hashlib
from dataclasses import dataclass, field
from datetime import date, timedelta
from typing import Any

import psycopg
import pytest

from scraper.core.config import Settings
from scraper.core.fakes import FakeLLMClient
from scraper.core.models import Run
from scraper.core.runs import start_run
from scraper.discover import discover_products

HOST = "northwind.example"
LISTING = f"https://{HOST}/cards"
SETTINGS = Settings(database_url="postgres://unused", openrouter_api_key="test-key-not-real")


def html(*lines: str, links: dict[str, str] | None = None, title: str = "Northwind Bank") -> bytes:
    """A page whose main text is `title` and `lines`, with `links` (text -> href)."""
    body = "".join(f"<p>{line}</p>" for line in lines)
    anchors = "".join(f'<p><a href="{href}">{text}</a></p>' for text, href in (links or {}).items())
    # Padding keeps the page well clear of a "script shell" and gives it ordinary prose.
    filler = "<p>Compare the cards we offer and apply online in a few minutes.</p>" * 4
    return (
        f"<html><head><title>{title}</title></head><body><main><h1>{title}</h1>"
        f"{body}{anchors}{filler}</main></body></html>"
    ).encode()


def card(name: str, kind: str = "credit", **kw: Any) -> dict[str, Any]:
    """One item of the model's reply. `networks` maps a network to the quote said to
    state it; `network` is short for one stated in the card's own quote."""
    quote = kw.get("quote", name)
    networks = kw.get("networks") or ({kw["network"]: quote} if kw.get("network") else {})
    return {
        "name": name,
        "kind": kind,
        "networks": [{"network": n, "quote": q} for n, q in networks.items()],
        "co_brand": kw.get("co_brand"),
        "quote": quote,
        "product_url": kw.get("url"),
    }


def cards(*items: dict[str, Any]) -> dict[str, Any]:
    return {"cards": list(items)}


@dataclass
class World:
    conn: psycopg.Connection
    night: date = date(2026, 12, 1)
    run: Run | None = None
    llm: FakeLLMClient = field(default_factory=FakeLLMClient)

    def next_night(self) -> Run:
        self.night += timedelta(days=1)
        self.run = start_run(self.conn, self.night)
        return self.run

    def issuer(
        self,
        issuer_id: str = "northwind",
        name: str = "Northwind Bank",
        short: str = "Northwind",
        domains: tuple[str, ...] = (HOST,),
        size_rank: int = 5,
    ) -> str:
        self.conn.execute(
            "INSERT INTO issuers (id, name, short_name, issuer_type, domains, size_rank)"
            " VALUES (%s, %s, %s, 'private', %s, %s)",
            (issuer_id, name, short, list(domains), size_rank),
        )
        self.conn.commit()
        return issuer_id

    def source(self, url: str, issuer_id: str = "northwind", role: str = "index", **kw: Any) -> int:
        sid = self.conn.execute(
            "INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id,"
            " card_product_id, role, origin)"
            " VALUES (%s, 2, 'issuer_page', 'html', 'weekly', %s, %s, %s, %s) RETURNING id",
            (url, issuer_id, kw.get("card"), role, kw.get("origin", "seed")),
        ).fetchone()["id"]
        self.conn.commit()
        return sid

    def serve(self, source_id: int, content: bytes) -> str:
        """What fetch does when a page is new: store it and point the source at it."""
        if self.run is None:
            self.next_night()
        sha = hashlib.sha256(content).hexdigest()
        self.conn.execute(
            "INSERT INTO raw_documents (sha256, content, content_type, byte_size)"
            " VALUES (%s, %s, 'text/html; charset=utf-8', %s) ON CONFLICT DO NOTHING",
            (sha, content, len(content)),
        )
        self.conn.execute(
            "INSERT INTO source_fetches (run_id, source_id, outcome, http_status, document_sha256)"
            " VALUES (%s, %s, 'new', 200, %s)"
            " ON CONFLICT (run_id, source_id) DO UPDATE SET document_sha256 = excluded.document_sha256",
            (self.run.id, source_id, sha),
        )
        self.conn.execute(
            "UPDATE sources SET last_sha256 = %s, last_fetched_at = now() WHERE id = %s",
            (sha, source_id),
        )
        self.conn.commit()
        return sha

    def product(self, card_id: str, name: str, **kw: Any) -> str:
        self.conn.execute(
            "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network,"
            " aliases, lifecycle, product_url) VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s)",
            (
                card_id,
                kw.get("issuer", "northwind"),
                name,
                name[:40],
                kw.get("kind", "credit"),
                kw.get("network", "visa"),
                list(kw.get("aliases", ())),
                kw.get("lifecycle", "listed"),
                kw.get("url"),
            ),
        )
        self.conn.commit()
        return card_id

    def discover(self, *replies: dict[str, Any] | Exception, **settings: Any):
        if self.run is None:
            self.next_night()
        self.llm.replies = list(replies)
        self.llm.calls.clear()
        stage = {
            k: settings.pop(k)
            for k in ("now", "clock", "deadline", "max_chunk_chars")
            if k in settings
        }
        cfg = Settings(**{**SETTINGS.__dict__, **settings})
        result = discover_products(self.conn, self.run, llm=self.llm, settings=cfg, **stage)
        assert self.conn.info.transaction_status == psycopg.pq.TransactionStatus.IDLE
        return result

    def rows(self, query: str, params: Any = None) -> list[dict[str, Any]]:
        out = self.conn.execute(query, params).fetchall()
        self.conn.rollback()
        return out

    def products(self) -> dict[str, dict[str, Any]]:
        return {r["id"]: r for r in self.rows("SELECT * FROM card_products ORDER BY id")}

    def facts(self, entity_type: str = "card_product") -> list[dict[str, Any]]:
        return self.rows(
            "SELECT * FROM extracted_facts WHERE entity_type = %s ORDER BY id", (entity_type,)
        )

    def conflicts(self) -> list[dict[str, Any]]:
        return self.rows("SELECT * FROM conflicts ORDER BY id")

    def approve(self, card_id: str) -> None:
        """What review and publish do when the owner confirms a candidate."""
        self.conn.execute(
            "UPDATE conflicts SET status = 'resolved', resolution = 'accept_new',"
            " resolved_at = now() WHERE status = 'open' AND fact_id IN"
            " (SELECT id FROM extracted_facts WHERE entity_id = %s)",
            (card_id,),
        )
        self.conn.execute(
            "UPDATE extracted_facts SET status = 'published', published_at = now(),"
            " review_decision = 'approved', reviewed_at = now(), status_reason = NULL"
            " WHERE entity_type = 'card_product' AND entity_id = %s AND field = 'identity'",
            (card_id,),
        )
        self.conn.execute(
            "UPDATE card_products SET lifecycle = 'listed',"
            " network = coalesce(network, 'visa') WHERE id = %s",
            (card_id,),
        )
        self.conn.commit()

    def reject(self, card_id: str) -> None:
        """What review and publish do when the owner rejects a candidate."""
        self.conn.execute(
            "UPDATE extracted_facts SET status = 'rejected', review_decision = 'rejected',"
            " reviewed_at = now(), status_reason = 'review_rejected'"
            " WHERE entity_type = 'card_product' AND entity_id = %s AND field = 'identity'",
            (card_id,),
        )
        self.conn.execute(
            "UPDATE card_products SET lifecycle = 'rejected' WHERE id = %s", (card_id,)
        )
        self.conn.commit()

    def undo_reject(self, card_id: str) -> None:
        """What the review page's Undo does (api/internal/review/undo.go)."""
        self.conn.execute(
            "UPDATE extracted_facts f SET status = 'staging', review_decision = NULL,"
            " reviewed_at = NULL, status_reason ="
            " CASE WHEN p.network IS NULL THEN 'network_unknown' END FROM card_products p"
            " WHERE p.id = f.entity_id AND f.entity_type = 'card_product'"
            " AND f.entity_id = %s AND f.field = 'identity'",
            (card_id,),
        )
        self.conn.execute(
            "UPDATE card_products SET lifecycle = 'candidate' WHERE id = %s", (card_id,)
        )
        self.conn.execute(
            "UPDATE sources s SET active = true FROM card_products p WHERE p.id = %s"
            " AND p.id = s.card_product_id"
            " AND (s.role = 'document' OR (s.role = 'product' AND s.url = p.product_url))"
            " AND s.origin = 'discovered' AND s.fetch_state NOT IN ('blocked', 'disallowed')",
            (card_id,),
        )
        self.conn.commit()


@pytest.fixture
def world(pg_conn: psycopg.Connection) -> World:
    return World(pg_conn)
