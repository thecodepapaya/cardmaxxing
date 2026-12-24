"""Extract's scope, work order and budgets (server-interfaces.md 4.4, extract; P37).

Any bank, any card: nothing here depends on which issuers exist. All data is
synthetic and every issuer name is invented.
"""

import hashlib
import json

import pytest

from scraper.core.config import Settings
from scraper.core.fakes import FakeLLMClient
from scraper.core.llm import ESTIMATE_CALL_USD
from scraper.extract import extract_documents, pending_documents, requeue
from scraper.extract.state import MAX_ATTEMPTS, RequeueError, recompute_priorities

pytestmark = pytest.mark.db

ISSUER = "nwb"
PRODUCT = "nwb-aurora-credit"
OTHER_ISSUER = "tdw"
OTHER_PRODUCT = "tdw-harbour-credit"
CANDIDATE = "nwb-zephyr-credit"
REJECTED = "nwb-gale-debit"
QUOTE = "Annual fee: Rs. 1,000"


def fees(product, quote=QUOTE):
    return {
        "entity_type": "card_product",
        "entity_id": product,
        "field": "fees",
        "value_json": json.dumps({"joining_paise": 0, "annual_paise": 100000}),
        "effective_from": None,
        "effective_to": None,
        "page": 1,
        "quote": quote,
        "unmapped_categories": [],
    }


def grace(issuer):
    return {**fees(issuer), "entity_type": "issuer", "field": "typical_grace_days"} | {
        "value_json": "20"
    }


def known_entities(call):
    """The "Known entities" JSON of one model call."""
    line = call.user.split("Known entities:\n", 1)[1].split("\n", 1)[0]
    return json.loads(line)


def ids(items):
    return [i["id"] for i in items]


@pytest.fixture
def wide(catalog):
    """The synthetic catalog plus a second issuer with a card, and two cards of the
    first issuer that nobody listed: a candidate (no network yet) and a rejected one."""
    c = catalog.conn
    c.execute(
        "INSERT INTO issuers (id, name, short_name, size_rank)"
        " VALUES (%s, 'Tidewater Bank', 'Tidewater', 7)",
        (OTHER_ISSUER,),
    )
    c.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle)"
        " VALUES (%s, %s, 'Tidewater Harbour Credit Card', 'Harbour', 'credit', 'visa', 'listed'),"
        "        (%s, %s, 'Northwind Zephyr Credit Card', 'Zephyr', 'credit', NULL, 'candidate'),"
        "        (%s, %s, 'Northwind Gale Debit Card', 'Gale', 'debit', 'rupay', 'rejected')",
        (OTHER_PRODUCT, OTHER_ISSUER, CANDIDATE, ISSUER, REJECTED, ISSUER),
    )
    c.commit()
    return catalog


def set_source(conn, source_id, **columns):
    sets = ", ".join(f"{name} = %s" for name in columns)
    conn.execute(f"UPDATE sources SET {sets} WHERE id = %s", (*columns.values(), source_id))
    conn.commit()


def priorities(conn):
    rows = conn.execute("SELECT id, priority FROM sources ORDER BY id").fetchall()
    conn.rollback()
    return {r["id"]: r["priority"] for r in rows}


def add_requests(conn, sender, issuer, n, *, days_ago=1):
    if issuer is not None:
        conn.execute(
            "INSERT INTO senders (id, issuer_id, display_name) VALUES (%s, %s, %s)"
            " ON CONFLICT (id) DO NOTHING",
            (sender, issuer, sender),
        )
    for k in range(n):
        text = f"Txn of INR <AMT> on card <CARD> at <MERCHANT> request {sender} {days_ago} {k}"
        conn.execute(
            "INSERT INTO template_generation_requests"
            " (sender_id, scrubbed_text, scrubbed_sha256, created_at)"
            " VALUES (%s, %s, %s, now() - make_interval(days => %s))",
            (sender, text, hashlib.sha256(text.encode()).hexdigest(), days_ago),
        )
    conn.commit()


# ---------------------------------------------------------------------------
# Scope: the message and the accepted facts are the source's issuer's
# ---------------------------------------------------------------------------


def test_message_lists_only_the_sources_issuer_and_its_listed_cards(wide, make_pdf):
    doc = wide.add_document(make_pdf(["Northwind terms", QUOTE]))
    llm = FakeLLMClient(replies=[{"facts": []}])
    extract_documents(wide.conn, wide.run, [doc], llm=llm)

    known = known_entities(llm.calls[0])
    assert ids(known["issuers"]) == [ISSUER]
    assert ids(known["card_products"]) == [PRODUCT]
    # No other issuer's data, and no card nobody reviewed, anywhere in the message.
    for absent in (OTHER_ISSUER, OTHER_PRODUCT, "Tidewater", CANDIDATE, "Zephyr", REJECTED, "Gale"):
        assert absent not in llm.calls[0].user
    # Lounge programmes and spend categories do not belong to an issuer.
    assert "visa-domestic-lounges" in ids(known["lounge_programmes"])
    assert "fuel" in ids(known["spend_categories"])


def test_message_for_a_source_with_no_issuer_lists_every_issuer_and_listed_card(wide):
    doc = wide.add_document(
        f"<html><body><p>Lounge terms</p><p>{QUOTE}</p></body></html>".encode(),
        source_type="lounge_programme_page",
        fmt="html",
        content_type="text/html",
        programme_id="visa-domestic-lounges",
    )
    set_source(wide.conn, doc.source_id, issuer_id=None)
    llm = FakeLLMClient(replies=[{"facts": [fees(PRODUCT), fees(OTHER_PRODUCT), fees(CANDIDATE)]}])
    result = extract_documents(wide.conn, wide.run, [doc], llm=llm)

    known = known_entities(llm.calls[0])
    assert ids(known["issuers"]) == [ISSUER, OTHER_ISSUER]
    assert ids(known["card_products"]) == [PRODUCT, OTHER_PRODUCT]
    assert CANDIDATE not in llm.calls[0].user and REJECTED not in llm.calls[0].user
    assert len(result.fact_ids) == 2 and result.invalid == 1  # the candidate's is dropped


def test_message_does_not_grow_with_other_issuers(wide, make_pdf):
    """Thousands of banks may be registered; one bank's document is asked about one bank."""
    doc = wide.add_document(make_pdf(["Northwind terms", QUOTE]))
    first = FakeLLMClient(replies=[{"facts": []}])
    extract_documents(wide.conn, wide.run, [doc], llm=first)

    for n in range(40):
        wide.conn.execute(
            "INSERT INTO issuers (id, name, short_name) VALUES (%s, %s, %s)",
            (f"zz{n}", f"Lakeshore Bank {n}", f"Lakeshore {n}"),
        )
        wide.conn.execute(
            "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network)"
            " VALUES (%s, %s, %s, %s, 'credit', 'visa')",
            (f"zz{n}-meridian-credit", f"zz{n}", f"Lakeshore Meridian {n}", f"Meridian {n}"),
        )
    wide.conn.commit()
    again = wide.add_document(make_pdf(["Northwind terms", QUOTE]), url="https://example.com/b")
    second = FakeLLMClient(replies=[{"facts": []}])
    extract_documents(wide.conn, wide.run, [again], llm=second)

    assert known_entities(first.calls[0]) == known_entities(second.calls[0])


@pytest.mark.parametrize("unlisted", [CANDIDATE, REJECTED])
def test_a_fact_about_an_unlisted_card_is_dropped(wide, make_pdf, unlisted):
    """Tier 1 says it, the quote is literal, and it still does not get in."""
    doc = wide.add_document(make_pdf(["Northwind terms", QUOTE]))
    rule = {
        **fees(f"{unlisted}.cashback"),
        "entity_type": "benefit_rule",
        "field": "rule",
        "value_json": json.dumps(
            {
                "product_id": unlisted,
                "benefit_type": "cashback",
                "title": "Cashback",
                "period": "statement_cycle",
                "quota": None,
                "spend_gate": None,
                "earn": {"unit": "paise", "rate_bp": 100},
                "cap": None,
                "eligible_categories": [],
                "eligible_merchants": [],
                "excluded_categories": [],
                "upi_spend_counts": False,
                "delivery": "statement_credit",
                "reward_description": None,
            }
        ),
    }
    programme = {
        **fees(f"{unlisted}:visa-domestic-lounges"),
        "entity_type": "card_programme",
        "field": "rule_series",
        "value_json": json.dumps(f"{unlisted}.dom-lounge"),
    }
    llm = FakeLLMClient(replies=[{"facts": [fees(unlisted), rule, programme, fees(PRODUCT)]}])
    result = extract_documents(wide.conn, wide.run, [doc], llm=llm)

    assert result.invalid == 3 and len(result.fact_ids) == 1
    rows = wide.conn.execute("SELECT entity_id FROM extracted_facts").fetchall()
    wide.conn.rollback()
    assert [r["entity_id"] for r in rows] == [PRODUCT]


def test_a_fact_about_another_issuer_is_dropped(wide, make_pdf):
    doc = wide.add_document(make_pdf(["Northwind terms", QUOTE]))
    llm = FakeLLMClient(
        replies=[{"facts": [fees(OTHER_PRODUCT), grace(OTHER_ISSUER), grace(ISSUER)]}]
    )
    result = extract_documents(wide.conn, wide.run, [doc], llm=llm)
    assert result.invalid == 2 and len(result.fact_ids) == 1


def test_a_source_filed_under_an_unlisted_card_does_not_name_it(wide, make_pdf):
    doc = wide.add_document(make_pdf(["Northwind terms", QUOTE]))
    set_source(wide.conn, doc.source_id, card_product_id=CANDIDATE)
    llm = FakeLLMClient(replies=[{"facts": [fees(CANDIDATE)]}])
    result = extract_documents(wide.conn, wide.run, [doc], llm=llm)
    assert CANDIDATE not in llm.calls[0].user
    assert result.fact_ids == [] and result.invalid == 1 and result.zero_fact_documents == 1


def test_a_card_is_accepted_once_it_is_listed(wide, make_pdf):
    """Listing is the only switch: the same reply is dropped before and staged after."""
    doc = wide.add_document(make_pdf(["Northwind terms", QUOTE]))
    reply = {"facts": [fees(CANDIDATE)]}
    before = extract_documents(wide.conn, wide.run, [doc], llm=FakeLLMClient(replies=[reply]))
    assert before.fact_ids == []

    wide.conn.execute(
        "UPDATE card_products SET lifecycle = 'listed', network = 'visa' WHERE id = %s",
        (CANDIDATE,),
    )
    wide.conn.commit()
    requeue(wide.conn, [doc.source_id])
    llm = FakeLLMClient(replies=[reply])
    after = extract_documents(wide.conn, wide.run, pending_documents(wide.conn), llm=llm)
    assert len(after.fact_ids) == 1
    assert ids(known_entities(llm.calls[0])["card_products"]) == [PRODUCT, CANDIDATE]


# ---------------------------------------------------------------------------
# Index sources are discover's
# ---------------------------------------------------------------------------


@pytest.fixture
def index_doc(wide):
    doc = wide.add_document(
        b"<html><body><p>Our credit cards</p><p>Northwind Aurora</p></body></html>",
        source_type="issuer_page",
        fmt="html",
        content_type="text/html",
    )
    set_source(wide.conn, doc.source_id, role="index", card_product_id=None)
    return doc


def test_index_sources_are_never_pending(wide, index_doc, make_pdf):
    doc = wide.add_document(make_pdf(["Northwind terms", QUOTE]))
    assert pending_documents(wide.conn) == [doc]


def test_an_index_document_handed_to_extract_is_not_sent_to_the_model(wide, index_doc):
    llm = FakeLLMClient()
    result = extract_documents(wide.conn, wide.run, [index_doc], llm=llm)
    assert llm.calls == [] and result.skipped_documents == 1
    assert result.partial_reason is None and result.fact_ids == []
    rows = wide.conn.execute("SELECT 1 FROM document_extractions").fetchall()
    wide.conn.rollback()
    assert rows == []


def test_a_product_page_is_extracted(wide):
    doc = wide.add_document(
        f"<html><body><p>Northwind Aurora</p><p>{QUOTE}</p></body></html>".encode(),
        source_type="issuer_page",
        fmt="html",
        content_type="text/html",
    )
    set_source(wide.conn, doc.source_id, role="product", origin="discovered")
    assert pending_documents(wide.conn) == [doc]
    llm = FakeLLMClient(replies=[{"facts": [fees(PRODUCT)]}])
    result = extract_documents(wide.conn, wide.run, [doc], llm=llm)
    assert len(result.fact_ids) == 1


def test_requeue_refuses_an_index_source(wide, index_doc):
    with pytest.raises(RequeueError, match="index page"):
        requeue(wide.conn, [index_doc.source_id])


# ---------------------------------------------------------------------------
# Priority and order
# ---------------------------------------------------------------------------


def test_priority_is_recomputed_from_seed_requests_and_size_rank(wide, make_pdf):
    conn = wide.conn
    seeded_card = wide.add_document(make_pdf(["a", QUOTE]))  # seed, names a card, rank 0
    seeded_no_card = wide.add_document(make_pdf(["b", QUOTE]))
    set_source(conn, seeded_no_card.source_id, card_product_id=None)
    discovered = wide.add_document(make_pdf(["c", QUOTE]))  # names a card, but not typed by hand
    set_source(conn, discovered.source_id, origin="discovered")
    other = wide.add_document(make_pdf(["d", QUOTE]))  # the rank 7 issuer, 3 requests
    set_source(conn, other.source_id, issuer_id=OTHER_ISSUER, card_product_id=OTHER_PRODUCT)
    no_issuer = wide.add_document(
        b"<html><body><p>Lounges</p></body></html>",
        source_type="lounge_programme_page",
        fmt="html",
        content_type="text/html",
        programme_id="visa-domestic-lounges",
    )
    set_source(conn, no_issuer.source_id, issuer_id=None)
    add_requests(conn, "TDWTRB", OTHER_ISSUER, 3)
    # A stale value is overwritten, not added to.
    set_source(conn, seeded_no_card.source_id, priority=555)

    assert recompute_priorities(conn) > 0
    assert priorities(conn) == {
        seeded_card.source_id: 1000,
        seeded_no_card.source_id: 0,
        discovered.source_id: 0,
        other.source_id: 1000 + 30 + 7,
        no_issuer.source_id: 0,
    }
    assert recompute_priorities(conn) == 0  # nothing changed, nothing written


def test_template_requests_count_per_issuer_clamp_at_20_and_expire(wide, make_pdf):
    conn = wide.conn
    mine = wide.add_document(make_pdf(["a", QUOTE]))
    theirs = wide.add_document(make_pdf(["b", QUOTE]))
    set_source(conn, theirs.source_id, issuer_id=OTHER_ISSUER, card_product_id=None)
    # 25 requests over two senders of one issuer count as 20.
    add_requests(conn, "NWBANK", ISSUER, 15)
    add_requests(conn, "NWBCRD", ISSUER, 10)
    # Requests older than 30 days do not count; the two recent ones do.
    add_requests(conn, "TDWTRB", OTHER_ISSUER, 9, days_ago=31)
    add_requests(conn, "TDWTRB", OTHER_ISSUER, 2, days_ago=29)
    # A sender nobody has assigned to an issuer counts for nobody.
    conn.execute(
        "INSERT INTO senders (id, issuer_id, display_name, status)"
        " VALUES ('ZZTEST', NULL, 'ZZTEST', 'unverified')"
    )
    conn.commit()
    add_requests(conn, "ZZTEST", None, 5)

    recompute_priorities(conn)
    assert priorities(conn) == {
        mine.source_id: 1000 + 10 * 20,
        theirs.source_id: 10 * 2 + 7,
    }


def test_pending_order_is_priority_then_tier_then_id(wide, make_pdf):
    conn = wide.conn
    html = b"<html><body><p>page</p></body></html>"
    page = {"source_type": "issuer_page", "fmt": "html", "content_type": "text/html"}
    # Created in an order that is none of the sort keys.
    low_page = wide.add_document(html + b"1", **page)  # tier 2, priority 0
    low_doc_b = wide.add_document(make_pdf(["b", QUOTE]))  # tier 1, priority 0
    low_doc_a = wide.add_document(make_pdf(["a", QUOTE]))  # tier 1, priority 0, higher id
    high_page = wide.add_document(html + b"2", **page)  # tier 2, priority 1000
    asked_for = wide.add_document(html + b"3", **page)  # tier 2, priority 1000 + 10 + 7
    for doc in (low_page, low_doc_b, low_doc_a):
        set_source(conn, doc.source_id, card_product_id=None)
    set_source(conn, asked_for.source_id, issuer_id=OTHER_ISSUER, card_product_id=OTHER_PRODUCT)
    add_requests(conn, "TDWTRB", OTHER_ISSUER, 1)
    for age, doc in enumerate((high_page, low_doc_b, low_doc_a, low_page, asked_for), start=1):
        conn.execute(
            "UPDATE sources SET last_changed_at = now() - make_interval(days => %s) WHERE id = %s",
            (9 if doc == low_page else age, doc.source_id),
        )
    conn.commit()

    # The fourth place goes to the document that has waited longest (low_page).
    assert pending_documents(conn) == [asked_for, high_page, low_doc_b, low_page, low_doc_a]


def test_a_source_without_an_issuer_is_not_starved_by_a_full_queue(wide, make_pdf):
    """Priority 0 behind a queue that never empties: its turn comes by age."""
    conn = wide.conn
    lounge = wide.add_document(make_pdf(["lounges", QUOTE]))
    set_source(conn, lounge.source_id, issuer_id=None, card_product_id=None)
    conn.execute("UPDATE sources SET last_changed_at = now() - interval '9 days'")
    conn.commit()
    for n in range(8):
        wide.add_document(make_pdf([f"card {n}", QUOTE]))
    conn.execute("UPDATE sources SET last_changed_at = coalesce(last_changed_at, now())")
    conn.commit()
    queue = pending_documents(conn)
    assert priorities(conn)[lounge.source_id] == 0
    assert queue.index(lounge) == 3


def test_pending_documents_recomputes_priority_first(wide, make_pdf):
    conn = wide.conn
    first = wide.add_document(make_pdf(["a", QUOTE]))
    second = wide.add_document(make_pdf(["b", QUOTE]))
    set_source(conn, first.source_id, card_product_id=None, priority=5000)  # stale
    assert pending_documents(conn, recompute=False) == [first, second]
    assert pending_documents(conn) == [second, first]
    assert priorities(conn) == {first.source_id: 0, second.source_id: 1000}


def test_documents_are_extracted_in_pending_order(wide, make_pdf):
    conn = wide.conn
    plain = wide.add_document(make_pdf(["plain document", QUOTE]))
    set_source(conn, plain.source_id, card_product_id=None)
    wide.add_document(make_pdf(["seeded card document", QUOTE]))
    llm = FakeLLMClient(replies=[{"facts": []}, {"facts": []}])
    extract_documents(conn, wide.run, pending_documents(conn), llm=llm)
    assert ["seeded card document" in c.user for c in llm.calls] == [True, False]


# ---------------------------------------------------------------------------
# Budgets: calls and cost
# ---------------------------------------------------------------------------


@pytest.fixture
def docs(catalog, make_pdf):
    return [catalog.add_document(make_pdf([f"Document {n}", QUOTE])) for n in range(5)]


def costing(usd):
    """A fake model whose every reply costs `usd`, as OpenRouter's usage object reports."""
    return FakeLLMClient(responder=lambda _call: {"facts": [fees(PRODUCT)]}, cost=usd)


def test_call_cap_leaves_the_rest_pending(catalog, docs):
    llm = FakeLLMClient(replies=[{"facts": [fees(PRODUCT)]}] * 5)
    result = extract_documents(catalog.conn, catalog.run, docs, llm=llm, max_calls=2)

    assert len(llm.calls) == 2
    assert result.extracted_documents == 2 and result.deferred_documents == 3
    assert result.failed_documents == 0
    assert "call budget used up" in result.partial_reason
    assert "EXTRACT_MAX_CALLS 2" in result.partial_reason
    assert pending_documents(catalog.conn) == docs[2:]
    # Nothing was written for the documents left: no attempt was used.
    rows = catalog.conn.execute("SELECT count(*) AS n FROM document_extractions").fetchone()
    catalog.conn.rollback()
    assert rows["n"] == 2

    # The next night picks up exactly those.
    rest = FakeLLMClient(replies=[{"facts": [fees(PRODUCT)]}] * 3)
    done = extract_documents(catalog.conn, catalog.run, pending_documents(catalog.conn), llm=rest)
    assert done.extracted_documents == 3 and done.partial_reason is None
    assert pending_documents(catalog.conn) == []


def test_call_cap_comes_from_settings(catalog, docs):
    settings = Settings(database_url="x", openrouter_api_key="x", extract_max_calls=3)
    llm = FakeLLMClient(replies=[{"facts": []}] * 5)
    result = extract_documents(catalog.conn, catalog.run, docs, llm=llm, settings=settings)
    assert len(llm.calls) == 3 and result.deferred_documents == 2


def test_call_cap_counts_this_stage_only(catalog, docs):
    """Discover has its own allowance (DISCOVER_MAX_CALLS); its calls on a shared
    client do not use up extract's."""
    llm = FakeLLMClient(replies=[{"facts": []}] * 5)
    llm.usage.calls = 30
    result = extract_documents(catalog.conn, catalog.run, docs, llm=llm, max_calls=4)
    assert len(llm.calls) == 4 and result.model_usage.calls == 4


def test_a_document_already_started_is_finished_past_the_call_cap(catalog, make_pdf):
    big = catalog.add_document(make_pdf(*[[f"Part {n}", QUOTE] for n in range(3)]))
    small = catalog.add_document(make_pdf(["Small", QUOTE]))
    llm = FakeLLMClient(replies=[{"facts": []}] * 4)
    result = extract_documents(
        catalog.conn, catalog.run, [big, small], llm=llm, max_calls=2, max_chunk_chars=40
    )
    assert len(llm.calls) == 3  # every part of the first document, none of the second
    assert result.extracted_documents == 1 and result.deferred_documents == 1


def test_cost_cap_leaves_the_rest_pending(catalog, docs):
    llm = costing(0.40)
    result = extract_documents(catalog.conn, catalog.run, docs, llm=llm, max_cost_usd=1.00)

    assert len(llm.calls) == 3  # 0.40, 0.80, 1.20: the cap is seen before the fourth
    assert result.extracted_documents == 3 and result.deferred_documents == 2
    assert "cost budget used up" in result.partial_reason
    assert "LLM_MAX_COST_USD $1.00" in result.partial_reason
    assert result.model_usage.cost_usd == pytest.approx(1.20)
    assert pending_documents(catalog.conn) == docs[3:]


def test_cost_cap_comes_from_settings(catalog, docs):
    settings = Settings(database_url="x", openrouter_api_key="x", llm_max_cost_usd=0.50)
    llm = costing(0.30)
    result = extract_documents(catalog.conn, catalog.run, docs, llm=llm, settings=settings)
    assert len(llm.calls) == 2 and result.deferred_documents == 3


def test_cost_cap_counts_discovers_cost_given_by_the_caller(catalog, docs):
    llm = costing(0.40)
    result = extract_documents(
        catalog.conn, catalog.run, docs, llm=llm, max_cost_usd=1.00, cost_before_usd=0.50
    )
    assert len(llm.calls) == 2  # 0.50 + 0.40 + 0.40 reaches the cap
    assert result.deferred_documents == 3
    assert "$1.30 of LLM_MAX_COST_USD $1.00" in result.partial_reason
    # The stage's own usage is still only its own.
    assert result.model_usage.cost_usd == pytest.approx(0.80)


def test_cost_cap_counts_discovers_cost_on_a_shared_client(catalog, docs):
    llm = costing(0.40)
    llm.usage.cost_usd = 0.50  # what discover's calls on this client cost
    result = extract_documents(catalog.conn, catalog.run, docs, llm=llm, max_cost_usd=1.00)
    assert len(llm.calls) == 2 and result.deferred_documents == 3
    assert result.model_usage.cost_usd == pytest.approx(0.80)


def test_cost_cap_counts_discovers_cost_from_the_runs_stats(catalog, docs):
    """`scraper discover` then `scraper extract` as two commands on one night."""
    catalog.conn.execute(
        "UPDATE pipeline_runs SET stats = %s::jsonb WHERE id = %s",
        (json.dumps({"discover": {"calls": 9, "model_usage": {"cost_usd": 0.50}}}), catalog.run.id),
    )
    catalog.conn.commit()
    llm = costing(0.40)
    result = extract_documents(catalog.conn, catalog.run, docs, llm=llm, max_cost_usd=1.00)
    assert len(llm.calls) == 2 and result.deferred_documents == 3


def test_discover_having_spent_the_budget_defers_everything_without_raising(catalog, docs):
    llm = costing(0.40)
    result = extract_documents(
        catalog.conn, catalog.run, docs, llm=llm, max_cost_usd=1.00, cost_before_usd=1.00
    )
    assert llm.calls == [] and result.extracted_documents == 0
    assert result.deferred_documents == 5 and result.fact_ids == []
    assert result.partial_reason.startswith("0 documents extracted, 0 failed, 5 not tried")
    assert pending_documents(catalog.conn) == docs


def test_a_model_that_states_no_cost_still_reaches_the_cost_cap(catalog, docs):
    llm = FakeLLMClient(replies=[{"facts": []}] * 5, cost=None)
    result = extract_documents(
        catalog.conn, catalog.run, docs, llm=llm, max_cost_usd=2 * ESTIMATE_CALL_USD
    )
    assert len(llm.calls) == 2 and result.deferred_documents == 3
    assert "cost budget used up" in result.partial_reason
    assert result.model_usage.cost_usd is None
    assert result.model_usage.estimated_cost_usd == pytest.approx(2 * ESTIMATE_CALL_USD)


@pytest.fixture
def three_parts(catalog, make_pdf):
    return catalog.add_document(make_pdf(*[[f"Part {n}", QUOTE] for n in range(3)]))


def attempts(catalog, doc):
    row = catalog.conn.execute(
        "SELECT status, attempts FROM document_extractions WHERE source_id = %s", (doc.source_id,)
    ).fetchone()
    catalog.conn.rollback()
    return row and (row["status"], row["attempts"])


def test_cost_cap_is_seen_between_the_parts_of_a_document(catalog, docs, three_parts):
    """One huge document must not run past the cap: 2 small ones, then its first part."""
    llm = costing(0.40)
    order = [docs[0], docs[1], three_parts]
    result = extract_documents(
        catalog.conn, catalog.run, order, llm=llm, max_cost_usd=1.00, max_chunk_chars=40
    )
    assert len(llm.calls) == 3
    assert (result.extracted_documents, result.failed_documents) == (2, 0)
    assert result.deferred_documents == 1 and "cost budget used up" in result.partial_reason
    # Other documents had spent the money, so it keeps its attempts and stays pending.
    assert attempts(catalog, three_parts) is None and three_parts in pending_documents(catalog.conn)


def test_a_document_no_night_can_pay_for_is_given_up(catalog, three_parts):
    for n in range(1, MAX_ATTEMPTS + 1):
        llm = costing(0.60)
        result = extract_documents(
            catalog.conn, catalog.run, [three_parts], llm=llm, max_cost_usd=1.0, max_chunk_chars=40
        )
        assert len(llm.calls) == 2 and result.failed_documents == 1
        assert attempts(catalog, three_parts) == ("failed", n)
    assert pending_documents(catalog.conn) == []


def test_deadline_stops_before_the_next_document_and_the_next_part(catalog, docs, three_parts):
    ticks = [0.0]
    llm = FakeLLMClient()

    def reply(_call):
        ticks[0] += 10
        return {"facts": [fees(PRODUCT)]}

    llm.responder = reply
    result = extract_documents(
        catalog.conn, catalog.run, [docs[0], three_parts, docs[1]],
        llm=llm, clock=lambda: ticks[0], deadline=25, max_chunk_chars=40,
    )  # fmt: skip
    assert len(llm.calls) == 3  # the small document, then two of three parts
    assert result.extracted_documents == 1 and result.deferred_documents == 2
    assert "RUN_TIME_LIMIT_S" in result.partial_reason


def test_a_column_this_code_does_not_know_is_ignored(catalog, make_pdf):
    """After `make rollback` the older scraper runs on the newer schema (H1)."""
    doc = catalog.add_document(make_pdf(["Terms", QUOTE]))
    for table in ("sources", "raw_documents", "extracted_facts", "issuers", "card_products"):
        catalog.conn.execute(f"ALTER TABLE {table} ADD COLUMN added_later text")
    catalog.conn.commit()
    llm = FakeLLMClient(replies=[{"facts": [fees(PRODUCT)]}])
    result = extract_documents(catalog.conn, catalog.run, [doc], llm=llm)
    assert result.extracted_documents == 1 and len(result.fact_ids) == 1


def test_default_budgets_are_the_settings_defaults(catalog, docs):
    llm = FakeLLMClient(replies=[{"facts": []}] * 5)
    result = extract_documents(catalog.conn, catalog.run, docs, llm=llm)
    assert Settings.extract_max_calls == 150 and Settings.llm_max_cost_usd == 2.00
    assert len(llm.calls) == 5 and result.partial_reason is None
