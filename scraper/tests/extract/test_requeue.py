"""Extracting a document again, zero-fact documents, usage and known rule series."""

import json

import pytest

from scraper.core.fakes import FakeLLMClient
from scraper.core.llm import LLMResult
from scraper.core.models import summarise_result
from scraper.extract import extract_documents, pending_documents, requeue
from scraper.reconcile import reconcile

pytestmark = pytest.mark.db

PRODUCT = "nwb-aurora-credit"


def rule(slug, quote, rate_bp=100, **over):
    value = {
        "product_id": PRODUCT, "benefit_type": "cashback", "title": f"Title of {slug}",
        "period": "statement_cycle", "quota": None, "spend_gate": None,
        "earn": {"unit": "paise", "rate_bp": rate_bp}, "cap": None, "eligible_categories": [],
        "eligible_merchants": [], "excluded_categories": [], "upi_spend_counts": True,
        "delivery": "statement_credit", "reward_description": None, **over,
    }  # fmt: skip
    return {
        "entity_type": "benefit_rule", "entity_id": f"{PRODUCT}.{slug}", "field": "rule",
        "value_json": json.dumps(value), "effective_from": None, "effective_to": None,
        "page": 1, "quote": quote,
    }  # fmt: skip


def extract(catalog, *replies):
    llm = FakeLLMClient(replies=[r if isinstance(r, LLMResult) else {"facts": r} for r in replies])
    return extract_documents(
        catalog.conn, catalog.run, pending_documents(catalog.conn), llm=llm
    ), llm


def facts(conn):
    out = conn.execute(
        "SELECT id, entity_id, status, status_reason FROM extracted_facts ORDER BY id"
    ).fetchall()
    conn.rollback()
    return [
        (r["entity_id"].removeprefix(f"{PRODUCT}."), r["status"], r["status_reason"]) for r in out
    ]


def open_conflicts(conn):
    n = conn.execute("SELECT count(*) AS n FROM conflicts WHERE status = 'open'").fetchone()["n"]
    conn.rollback()
    return n


def test_requeued_document_replaces_only_what_still_waits(catalog, make_pdf):
    doc = catalog.add_document(make_pdf(["1% cashback on other spends"]))
    stitched = rule("fuel", "a row put back together", eligible_categories=["fuel"])
    extract(catalog, [rule("base", "1% cashback on other spends"), stitched])
    reconcile(catalog.conn, catalog.run)
    catalog.conn.execute(
        "UPDATE extracted_facts SET status = 'published', published_at = now()"
        " WHERE status = 'staging'"
    )
    catalog.conn.commit()
    assert open_conflicts(catalog.conn) == 1

    requeue(catalog.conn, [doc.source_id])
    # Nothing found the second time: the review queue is left as it was.
    result, _ = extract(catalog, [])
    assert (result.closed_facts, result.zero_fact_documents) == (0, 1)
    assert open_conflicts(catalog.conn) == 1

    requeue(catalog.conn, [doc.source_id])
    good = rule("fuel", "1% cashback", eligible_categories=["fuel"])
    result, _ = extract(catalog, [good])
    assert result.closed_facts == 1
    assert facts(catalog.conn) == [
        ("base", "published", None),
        ("fuel", "rejected", "reextracted"),
        ("fuel", "staging", None),
    ]
    assert open_conflicts(catalog.conn) == 0
    assert pending_documents(catalog.conn) == []


def test_zero_fact_document_is_logged_without_its_text(catalog, make_pdf, caplog):
    doc = catalog.add_document(make_pdf(["Nothing about any card"]))
    result, _ = extract(catalog, [])
    assert result.zero_fact_documents == result.extracted_documents == 1
    [record] = [r for r in caplog.records if r.getMessage() == "extract.zero_facts"]
    assert (record.source_id, record.tier) == (doc.source_id, 1)
    assert "Nothing about" not in str(vars(record))


def test_model_usage_is_in_the_run_stats(catalog, make_pdf):
    for n in range(2):
        catalog.add_document(make_pdf([f"Document {n}"]))
    result, _ = extract(catalog, *[LLMResult({"facts": []}, "m", 100, 20)] * 2)
    assert summarise_result(result)["model_usage"] == {
        "calls": 2, "prompt_tokens": 200, "completion_tokens": 40, "reasoning_tokens": 0,
        "cost_usd": 0.0, "estimated_cost_usd": 0.0,
    }  # fmt: skip


def test_later_documents_and_parts_are_told_the_known_series(catalog, make_pdf):
    for n in range(2):
        catalog.add_document(make_pdf([f"Document {n}: 1% cashback"]))
    _, llm = extract(catalog, [rule("other-spend-cashback", "1% cashback")], [])
    first, second = (json.loads(c.user.split("\n")[2]) for c in llm.calls)
    assert first["known_rule_series"] == []
    assert second["known_rule_series"] == [
        {
            "id": f"{PRODUCT}.other-spend-cashback",
            "product_id": PRODUCT,
            "benefit_type": "cashback",
            "title": "Title of other-spend-cashback",
        }
    ]
