"""Extraction state per document: resume, partial results, attempt limit, stopping early."""

import json

import psycopg
import pytest

from scraper.core.fakes import FakeLLMClient
from scraper.core.llm import LLMError
from scraper.extract import extract_documents, pending_documents
from scraper.extract.state import MAX_ATTEMPTS

pytestmark = pytest.mark.db

FEES = {
    "entity_type": "card_product",
    "entity_id": "nwb-aurora-credit",
    "field": "fees",
    "value_json": json.dumps({"joining_paise": 0, "annual_paise": 100000}),
    "effective_from": None,
    "effective_to": None,
    "page": 1,
    "quote": "Annual fee: Rs. 1,000",
}
OK = {"facts": [FEES]}
CUT_OFF = LLMError("model reply was cut off", status=200, cut_off=True)
OUTAGE = LLMError("OpenRouter HTTP 503", status=503, retryable=True)
REJECTED = LLMError("OpenRouter HTTP 400", status=400)
NO_ENDPOINT = LLMError("OpenRouter HTTP 404: No endpoints found", status=404)


@pytest.fixture
def docs(catalog, make_pdf):
    return [
        catalog.add_document(make_pdf([f"Document {n}", "Annual fee: Rs. 1,000"])) for n in range(5)
    ]


def states(conn):
    rows = conn.execute(
        "SELECT source_id, status, attempts FROM document_extractions ORDER BY source_id"
    ).fetchall()
    conn.rollback()
    return [(r["status"], r["attempts"]) for r in rows]


def extract(catalog, replies, docs=None, **kwargs):
    llm = FakeLLMClient(replies=list(replies))
    pending = pending_documents(catalog.conn) if docs is None else docs
    return extract_documents(catalog.conn, catalog.run, pending, llm=llm, **kwargs), llm


def fact_count(conn):
    n = conn.execute("SELECT count(*) AS n FROM extracted_facts").fetchone()["n"]
    conn.rollback()
    return n


def test_documents_of_a_failed_run_are_pending_without_a_new_fetch(catalog, docs):
    """The state production was in: stored, current, and never extracted."""
    assert pending_documents(catalog.conn) == docs
    with pytest.raises(LLMError):
        extract(catalog, [NO_ENDPOINT])
    assert pending_documents(catalog.conn) == docs
    result, llm = extract(catalog, [OK] * 5)
    assert len(llm.calls) == 5 and len(result.fact_ids) == 5
    assert result.partial_reason is None and result.extracted_documents == 5
    assert pending_documents(catalog.conn) == []


def test_pending_skips_inactive_community_and_unfetched_sources(catalog, docs):
    community = catalog.add_document(b"stub", source_type="community", fmt="html")
    catalog.conn.execute("UPDATE sources SET active = false WHERE id = %s", (docs[0].source_id,))
    catalog.conn.execute(
        "UPDATE sources SET last_sha256 = NULL WHERE id = %s", (docs[1].source_id,)
    )
    catalog.conn.commit()
    pending = pending_documents(catalog.conn)
    assert pending == docs[2:] and community not in pending


def test_document_without_facts_is_not_pending_again(catalog, docs):
    extract(catalog, [{"facts": []}] * 5)
    assert pending_documents(catalog.conn) == []


def test_one_failed_document_does_not_cost_the_others(catalog, docs):
    result, _ = extract(catalog, [OK, CUT_OFF, OK, OK, OK])
    assert (result.extracted_documents, result.failed_documents) == (4, 1)
    assert result.partial_reason == "4 documents extracted, 1 failed, 0 not tried"
    assert states(catalog.conn)[1] == ("failed", 1)
    assert pending_documents(catalog.conn) == [docs[1]]


def test_attempt_limit(catalog, docs):
    for n in range(MAX_ATTEMPTS):
        result, llm = extract(catalog, [CUT_OFF], [docs[0]])
        assert len(llm.calls) == 1 and result.given_up_documents == (n == MAX_ATTEMPTS - 1)
    assert docs[0] not in pending_documents(catalog.conn)
    result, _ = extract(catalog, [OK] * 4)
    assert result.given_up_documents == 1 and result.partial_reason is None


@pytest.mark.parametrize("status", [401, 402, 403, 404])
def test_stop_failure_ends_the_stage_at_once(catalog, docs, status):
    llm = FakeLLMClient(replies=[LLMError("no", status=status)])
    with pytest.raises(LLMError):
        extract_documents(catalog.conn, catalog.run, docs, llm=llm)
    assert len(llm.calls) == 1
    assert states(catalog.conn) == [("failed", 0)]


def test_stop_failure_after_progress_is_partial(catalog, docs):
    result, llm = extract(catalog, [OK, OK, LLMError("no credit", status=402)])
    assert len(llm.calls) == 3 and fact_count(catalog.conn) == 2
    assert (result.failed_documents, result.deferred_documents) == (1, 2)
    assert "stopped: LLMError: no credit" in result.partial_reason
    assert pending_documents(catalog.conn) == docs[2:]


@pytest.mark.parametrize("failure", [OUTAGE, REJECTED])
def test_repeated_provider_failures_stop_without_using_attempts(catalog, docs, failure):
    llm = FakeLLMClient(replies=[failure] * 3)
    with pytest.raises(LLMError):
        extract_documents(catalog.conn, catalog.run, docs, llm=llm)
    assert len(llm.calls) == 3
    assert states(catalog.conn) == [("failed", 0)] * 3
    assert pending_documents(catalog.conn) == docs


def test_failures_with_a_success_between_do_not_stop(catalog, docs):
    result, llm = extract(catalog, [OUTAGE, REJECTED, OK, OUTAGE, REJECTED])
    assert len(llm.calls) == 5 and result.failed_documents == 4
    assert [s[1] for s in states(catalog.conn)] == [0, 1, 0, 0, 1]


def test_unexpected_error_is_kept_to_its_document(catalog, docs):
    result, _ = extract(catalog, [RuntimeError("bug"), OK, OK, OK, OK])
    assert (result.extracted_documents, result.failed_documents) == (4, 1)
    assert states(catalog.conn)[0] == ("failed", 1)


def test_lost_connection_is_not_blamed_on_a_document(catalog, docs):
    with pytest.raises(psycopg.OperationalError):
        extract(catalog, [psycopg.OperationalError("gone")])
    catalog.conn.rollback()
    assert states(catalog.conn) == []


def test_time_budget_leaves_the_rest_pending(catalog, docs):
    ticks = iter([0, 0, 50, 100])
    result, llm = extract(catalog, [OK, OK], time_budget=100, clock=lambda: next(ticks))
    assert len(llm.calls) == 2 and result.deferred_documents == 3
    assert "time budget" in result.partial_reason
    assert pending_documents(catalog.conn) == docs[2:]


def test_unreadable_document_is_not_retried(catalog, make_pdf, pdf_page):
    catalog.add_document(make_pdf(pdf_page(image_only=True)))
    result, _ = extract(catalog, [])
    assert result.skipped_documents == 1 and result.partial_reason is None
    assert pending_documents(catalog.conn) == []


def test_no_transaction_is_open_during_the_model_call(catalog, docs):
    seen = []

    def responder(call):
        seen.append(catalog.conn.info.transaction_status)
        return OK

    extract_documents(catalog.conn, catalog.run, docs[:1], llm=FakeLLMClient(responder=responder))
    assert seen == [psycopg.pq.TransactionStatus.IDLE]
