"""A card's own page and documents wait for extract until the card is listed (P37, P63).

Discover adds them for a candidate, because the owner confirms a card only with one
of them at hand. Extract names only listed cards to the model and drops facts about any other, so
reading that page early would lose its facts and mark it extracted for good.
All data is synthetic and every name is invented.
"""

import json

import pytest

from scraper.core.fakes import FakeLLMClient
from scraper.extract import extract_documents, pending_documents

pytestmark = pytest.mark.db

ISSUER = "nwb"
CANDIDATE = "nwb-zephyr-credit"
QUOTE = "Annual fee: Rs. 1,000"


def fees(product):
    return {
        "entity_type": "card_product",
        "entity_id": product,
        "field": "fees",
        "value_json": json.dumps({"joining_paise": 0, "annual_paise": 100000}),
        "effective_from": None,
        "effective_to": None,
        "page": 1,
        "quote": QUOTE,
        "unmapped_categories": [],
    }


@pytest.fixture
def candidate_page(catalog):
    """A candidate card and its own page, fetched and stored."""
    c = catalog.conn
    c.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle)"
        " VALUES (%s, %s, 'Northwind Zephyr Credit Card', 'Zephyr', 'credit', NULL, 'candidate')",
        (CANDIDATE, ISSUER),
    )
    c.commit()
    doc = catalog.add_document(
        f"<html><body><p>Northwind Zephyr Credit Card</p><p>{QUOTE}</p></body></html>".encode(),
        source_type="issuer_page",
        fmt="html",
        content_type="text/html",
    )
    c.execute(
        "UPDATE sources SET role = 'product', origin = 'discovered', card_product_id = %s"
        " WHERE id = %s",
        (CANDIDATE, doc.source_id),
    )
    c.commit()
    return doc


def extraction_rows(conn):
    rows = conn.execute(
        "SELECT source_id, status, attempts FROM document_extractions ORDER BY source_id"
    ).fetchall()
    conn.rollback()
    return [(r["source_id"], r["status"], r["attempts"]) for r in rows]


def set_card(conn, **columns):
    sets = ", ".join(f"{name} = %s" for name in columns)
    conn.execute(f"UPDATE card_products SET {sets} WHERE id = %s", (*columns.values(), CANDIDATE))
    conn.commit()


def test_a_candidates_page_is_not_pending_and_uses_no_attempt(catalog, candidate_page):
    conn = catalog.conn
    for _night in range(4):  # more nights than MAX_ATTEMPTS
        pending = pending_documents(conn)
        assert candidate_page not in pending
        llm = FakeLLMClient()
        result = extract_documents(conn, catalog.run, pending, llm=llm)
        assert llm.calls == [] and result.partial_reason is None
    assert extraction_rows(conn) == []


def test_the_page_is_extracted_once_the_card_is_listed(catalog, candidate_page):
    conn = catalog.conn
    assert pending_documents(conn) == []

    # The owner confirms the card and publish lists it (a listed card has a network).
    set_card(conn, network="visa", lifecycle="listed")
    assert pending_documents(conn) == [candidate_page]

    llm = FakeLLMClient(replies=[{"facts": [fees(CANDIDATE)]}])
    result = extract_documents(conn, catalog.run, pending_documents(conn), llm=llm)
    assert len(llm.calls) == 1 and len(result.fact_ids) == 1
    fact = conn.execute(
        "SELECT entity_id, field, source_id FROM extracted_facts WHERE id = %s",
        (result.fact_ids[0],),
    ).fetchone()
    conn.rollback()
    assert (fact["entity_id"], fact["field"]) == (CANDIDATE, "fees")
    assert fact["source_id"] == candidate_page.source_id
    assert extraction_rows(conn) == [(candidate_page.source_id, "succeeded", 0)]
    assert pending_documents(conn) == []


def test_a_rejected_cards_page_stays_out(catalog, candidate_page):
    set_card(catalog.conn, lifecycle="rejected")
    assert pending_documents(catalog.conn) == []


def test_a_candidates_documents_wait_too_and_a_listed_cards_page_does_not(
    catalog, candidate_page, make_pdf
):
    conn = catalog.conn
    # A listed card's own page (the fixture's product) is pending as before.
    listed_page = catalog.add_document(
        f"<html><body><p>Northwind Aurora</p><p>{QUOTE}</p></body></html>".encode(),
        source_type="issuer_page",
        fmt="html",
        content_type="text/html",
    )
    conn.execute("UPDATE sources SET role = 'product' WHERE id = %s", (listed_page.source_id,))
    # The same rule for a document that names the candidate, and none for one that names no card.
    terms = catalog.add_document(make_pdf(["Northwind terms", QUOTE]))
    conn.execute(
        "UPDATE sources SET card_product_id = %s WHERE id = %s", (CANDIDATE, terms.source_id)
    )
    shared = catalog.add_document(make_pdf(["Northwind shared terms", QUOTE]))
    conn.execute("UPDATE sources SET card_product_id = NULL WHERE id = %s", (shared.source_id,))
    conn.commit()
    assert set(pending_documents(conn)) == {listed_page, shared}
    set_card(conn, lifecycle="listed", network="visa")
    assert set(pending_documents(conn)) == {listed_page, shared, terms, candidate_page}
