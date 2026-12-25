"""The extract stage against a real Postgres with the fake model. All data synthetic."""

import json
from datetime import date

import psycopg
import pytest

from scraper.core.fakes import FakeLLMClient
from scraper.core.models import summarise_result
from scraper.extract import extract_documents
from scraper.extract.prompt import REPLY_SCHEMA, SCHEMA_NAME

pytestmark = pytest.mark.db

PRODUCT = "nwb-aurora-credit"

MITC_PAGES = [
    [
        "Northwind Aurora Credit Card",
        "Most Important Terms and Conditions",
        "Effective from 1 January 2027",
    ],
    [
        "Schedule of charges",
        "Joining fee: Rs. 1,000 plus applicable taxes",
        "Annual fee: Rs. 1,000 plus applicable taxes",
    ],
    [
        "Lounge programme",
        "2 complimentary domestic lounge visits per calendar quarter on spends of",
        "Rs. 35,000 in the previous calendar quarter",
    ],
]


def fact(entity_type, entity_id, field, value, quote, page, start=None, end=None):
    return {
        "entity_type": entity_type,
        "entity_id": entity_id,
        "field": field,
        "value_json": json.dumps(value),
        "effective_from": start,
        "effective_to": end,
        "page": page,
        "quote": quote,
    }


FEES = fact(
    "card_product",
    PRODUCT,
    "fees",
    {"joining_paise": 100000, "annual_paise": 100000},
    "Annual fee: Rs. 1,000 plus applicable taxes",
    2,
    "2027-01-01",
    "2027-12-31",
)
LOUNGE_RULE = fact(
    "benefit_rule",
    f"{PRODUCT}.dom-lounge",
    "rule",
    {
        "product_id": PRODUCT,
        "benefit_type": "domestic_airport_lounge",
        "title": "Domestic airport lounge access",
        "period": "calendar_quarter",
        "quota": 2,
        "spend_gate": {"threshold_paise": 3500000, "measured_over": "previous_period"},
        "earn": None,
        "cap": None,
        "eligible_categories": [],
        "eligible_merchants": [],
        "excluded_categories": [],
        "upi_spend_counts": True,
        "delivery": "swipe",
        "reward_description": None,
    },
    # Spans a line break in the PDF: verifies after whitespace normalisation.
    "2 complimentary domestic lounge visits per calendar quarter on spends of Rs. 35,000 in "
    "the previous calendar quarter",
    3,
    "2027-01-01",
)
# The model invents a quote the document never says.
FABRICATED = fact(
    "issuer", "nwb", "typical_grace_days", 20, "Payment is due 20 days after the statement date", 1
)
# Right text, wrong page.
WRONG_PAGE = fact(
    "card_programme",
    f"{PRODUCT}:visa-domestic-lounges",
    "rule_series",
    f"{PRODUCT}.dom-lounge",
    "Northwind Aurora Credit Card",
    2,
)
NO_QUOTE = fact("issuer", "nwb", "typical_grace_days", 18, "   ", 1)
UNKNOWN_ENTITY = fact(
    "card_product",
    "nwb-imaginary-credit",
    "fees",
    {"joining_paise": 0, "annual_paise": 0},
    "Northwind Aurora Credit Card",
    1,
)


def facts_rows(conn, run_id):
    rows = conn.execute(
        "SELECT * FROM extracted_facts WHERE run_id = %s ORDER BY id", (run_id,)
    ).fetchall()
    conn.rollback()
    return rows


def test_extracts_verifies_and_stages_facts(catalog, make_pdf):
    doc = catalog.add_document(make_pdf(*MITC_PAGES))
    llm = FakeLLMClient(
        replies=[
            {
                "facts": [FEES, LOUNGE_RULE, FABRICATED, WRONG_PAGE, NO_QUOTE, UNKNOWN_ENTITY, FEES]
            },  # duplicate collapses
        ]
    )

    result = extract_documents(catalog.conn, catalog.run, [doc], llm=llm)

    assert len(llm.calls) == 1
    call = llm.calls[0]
    assert call.schema == REPLY_SCHEMA and call.schema_name == SCHEMA_NAME
    assert "=== Page 2 ===" in call.user and PRODUCT in call.user

    assert result.dropped_uncited == 1
    assert result.unverified == 2
    assert result.invalid == 1  # UNKNOWN_ENTITY
    assert result.skipped_documents == 0 and result.bad_replies == 0
    assert '"id": "fuel"' in call.user  # spend categories are offered to the model
    assert len(result.fact_ids) == 4

    rows = facts_rows(catalog.conn, catalog.run.id)
    assert [r["id"] for r in rows] == result.fact_ids
    by_field = {r["field"]: r for r in rows}
    assert set(by_field) == {"fees", "rule", "typical_grace_days", "rule_series"}
    assert all(r["status"] == "staging" and r["tier"] == 1 for r in rows)
    assert all(
        r["source_id"] == doc.source_id and r["citation_document_sha256"] == doc.sha256
        for r in rows
    )

    fees = by_field["fees"]
    assert fees["citation_verified"] is True and fees["status_reason"] is None
    assert fees["value"] == {"joining_paise": 100000, "annual_paise": 100000}
    assert fees["citation_page"] == 2
    assert fees["effective_from"] == date(2027, 1, 1)
    assert fees["effective_to"] == date(2028, 1, 1)  # inclusive 2027-12-31 -> exclusive end

    assert by_field["rule"]["citation_verified"] is True
    assert by_field["rule"]["entity_type"] == "benefit_rule"

    fabricated = by_field["typical_grace_days"]
    assert fabricated["citation_verified"] is False
    assert fabricated["status_reason"] == "citation_not_found: quote_not_on_cited_page"
    wrong_page = by_field["rule_series"]
    assert wrong_page["citation_verified"] is False
    assert wrong_page["status_reason"] == "citation_not_found: quote_not_on_cited_page"

    pages = catalog.conn.execute(
        "SELECT page_no, text FROM raw_document_pages WHERE document_sha256 = %s ORDER BY page_no",
        (doc.sha256,),
    ).fetchall()
    catalog.conn.rollback()
    assert [p["page_no"] for p in pages] == [1, 2, 3]
    assert "Annual fee: Rs. 1,000" in pages[1]["text"]


def test_fabricated_citation_can_never_publish(catalog, make_pdf):
    doc = catalog.add_document(make_pdf(*MITC_PAGES))
    fabricated = fact(
        "card_product",
        PRODUCT,
        "fees",
        {"joining_paise": 0, "annual_paise": 0},
        "Lifetime free: no joining or annual fee",
        None,
    )
    result = extract_documents(
        catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[{"facts": [fabricated]}])
    )
    assert result.unverified == 1
    [row] = facts_rows(catalog.conn, catalog.run.id)
    assert row["citation_verified"] is False
    assert row["status_reason"] == "citation_not_found: quote_not_in_document"
    # The database refuses to publish it without a human approval.
    with pytest.raises(psycopg.errors.CheckViolation):
        catalog.conn.execute(
            "UPDATE extracted_facts SET status = 'published', published_at = now() WHERE id = %s",
            (row["id"],),
        )
    catalog.conn.rollback()


def test_rerun_is_idempotent(catalog, make_pdf):
    doc = catalog.add_document(make_pdf(*MITC_PAGES))
    first = extract_documents(
        catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[{"facts": [FEES, FABRICATED]}])
    )
    again_llm = FakeLLMClient()  # any call would raise
    second = extract_documents(catalog.conn, catalog.run, [doc, doc], llm=again_llm)
    assert again_llm.calls == []
    assert second.fact_ids == first.fact_ids
    assert second.unverified == first.unverified == 1
    assert len(facts_rows(catalog.conn, catalog.run.id)) == 2


def test_scanned_pdf_is_skipped_and_others_continue(catalog, make_pdf, pdf_page):
    scanned = catalog.add_document(make_pdf(pdf_page(image_only=True)))
    good = catalog.add_document(make_pdf(*MITC_PAGES))
    llm = FakeLLMClient(replies=[{"facts": [FEES]}])
    result = extract_documents(catalog.conn, catalog.run, [scanned, good], llm=llm)
    assert len(llm.calls) == 1  # the scanned document never reaches the model
    assert len(result.fact_ids) == 1
    # Visible in the run stats, not only in a log line.
    assert result.skipped_documents == 1
    assert result.unreadable_sources == (scanned.source_id,)
    stats = summarise_result(result)
    assert stats["skipped_documents"] == 1 and stats["unreadable_sources"] == 1
    n = catalog.conn.execute(
        "SELECT count(*) AS n FROM raw_document_pages WHERE document_sha256 = %s", (scanned.sha256,)
    ).fetchone()["n"]
    catalog.conn.rollback()
    assert n == 0


def test_html_page_is_page_one(catalog):
    html = (
        b"<html><body><nav>Cards | Loans</nav><main><h1>Aurora</h1>"
        b"<p>Annual fee of Rs. 499, no joining fee.</p>"
        b"</main></body></html>"
    )
    doc = catalog.add_document(
        html, source_type="issuer_page", fmt="html", content_type="text/html; charset=utf-8"
    )
    fees = fact(
        "card_product",
        PRODUCT,
        "fees",
        {"joining_paise": 0, "annual_paise": 49900},
        "Annual fee of Rs. 499",
        None,
    )
    result = extract_documents(
        catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[{"facts": [fees]}])
    )
    [row] = facts_rows(catalog.conn, catalog.run.id)
    assert row["id"] == result.fact_ids[0]
    assert row["tier"] == 2
    assert row["citation_page"] == 1  # the only page of the chunk
    assert row["citation_verified"] is True
    [page] = catalog.conn.execute(
        "SELECT page_no, text FROM raw_document_pages WHERE document_sha256 = %s", (doc.sha256,)
    ).fetchall()
    catalog.conn.rollback()
    assert page["page_no"] == 1 and "Cards | Loans" not in page["text"]


def test_lounge_list_with_table(catalog, make_pdf, pdf_page):
    pdf = make_pdf(
        pdf_page(
            lines=["Participating lounges"],
            table=[["Airport", "Terminal", "Lounge"], ["BLR", "T1", "Sky Lounge (Domestic)"]],
        )
    )
    doc = catalog.add_document(
        pdf, source_type="lounge_programme_page", programme_id="visa-domestic-lounges"
    )
    listing = fact(
        "lounge_listing",
        "visa-domestic-lounges",
        "listing",
        {
            "name": "Sky Lounge (Domestic)",
            "location_code": "BLR",
            "terminal": "T1",
            "kind": "airport",
            "zone": "domestic",
            "city": "Bengaluru",
        },
        "BLR T1 Sky Lounge (Domestic)",
        1,
    )
    extract_documents(
        catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[{"facts": [listing]}])
    )
    [row] = facts_rows(catalog.conn, catalog.run.id)
    assert row["entity_id"] == "visa-domestic-lounges:BLR/T1/domestic:sky lounge domestic"
    assert row["tier"] == 3 and row["citation_verified"] is True


def test_large_document_is_chunked(catalog, make_pdf):
    filler = [f"Clause {i}: the cardholder agrees to the terms set out herein." for i in range(30)]
    doc = catalog.add_document(make_pdf(filler, filler, MITC_PAGES[1]))
    seen_pages = []

    def responder(call):
        pages = [
            int(line.split()[2]) for line in call.user.splitlines() if line.startswith("=== Page ")
        ]
        seen_pages.append(pages)
        return {"facts": [FEES]} if 3 in pages else {"facts": []}

    llm = FakeLLMClient(responder=responder)
    result = extract_documents(catalog.conn, catalog.run, [doc], llm=llm, max_chunk_chars=1500)
    assert len(llm.calls) >= 3
    assert sorted({p for pages in seen_pages for p in pages}) == [1, 2, 3]
    assert len(result.fact_ids) == 1 and result.unverified == 1
    # FEES cites page 2 but the fee text is on page 3 of this document.
    [row] = facts_rows(catalog.conn, catalog.run.id)
    assert row["citation_verified"] is False


def test_malformed_reply_is_ignored(catalog, make_pdf):
    doc = catalog.add_document(make_pdf(*MITC_PAGES))
    result = extract_documents(
        catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[{"answer": "no facts here"}])
    )
    assert result.fact_ids == [] and result.dropped_uncited == 0
    assert result.bad_replies == 1


def test_rule_with_unknown_category_is_staged_with_the_terms(catalog, make_pdf):
    doc = catalog.add_document(make_pdf(*MITC_PAGES))
    value = json.loads(LOUNGE_RULE["value_json"])
    known_cat = {
        **LOUNGE_RULE,
        "value_json": json.dumps({**value, "excluded_categories": ["fuel"]}),
    }
    unknown_key = {
        **LOUNGE_RULE,
        "entity_id": f"{PRODUCT}.dom-lounge-2",
        "value_json": json.dumps({**value, "excluded_categories": ["fuel", "casino"]}),
    }
    reported = {
        **LOUNGE_RULE,
        "entity_id": f"{PRODUCT}.dom-lounge-3",
        "unmapped_categories": [
            {"list": "excluded", "term": "Bridge Fees, Road Fees and Tolls"},
            {"list": "eligible", "term": "Quick commerce"},
        ],
    }
    # Unverified quote plus an unmapped term: both reasons are kept.
    both = {
        **reported,
        "entity_id": f"{PRODUCT}.dom-lounge-4",
        "quote": "Lounge visits on quick commerce spends",
        "unmapped_categories": [{"list": "eligible", "term": "Quick commerce"}],
    }
    result = extract_documents(
        catalog.conn,
        catalog.run,
        [doc],
        llm=FakeLLMClient(replies=[{"facts": [known_cat, unknown_key, reported, both]}]),
    )
    assert len(result.fact_ids) == 4 and result.invalid == 0
    assert result.unmapped_categories == 3
    assert summarise_result(result)["unmapped_categories"] == 3

    rows = {r["entity_id"]: r for r in facts_rows(catalog.conn, catalog.run.id)}
    assert rows[f"{PRODUCT}.dom-lounge"]["status_reason"] is None
    stripped = rows[f"{PRODUCT}.dom-lounge-2"]
    assert stripped["value"]["excluded_categories"] == ["fuel"]
    assert stripped["status_reason"] == 'unknown_category: excluded "casino"'
    assert rows[f"{PRODUCT}.dom-lounge-3"]["status_reason"] == (
        'unknown_category: excluded "Bridge Fees, Road Fees and Tolls"; eligible "Quick commerce"'
    )
    combined = rows[f"{PRODUCT}.dom-lounge-4"]
    assert combined["citation_verified"] is False
    assert combined["status_reason"] == (
        'citation_not_found: quote_not_on_cited_page; unknown_category: eligible "Quick commerce"'
    )

    # A rerun of the same run counts them again from the stored rows.
    again = extract_documents(catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[]))
    assert again.unmapped_categories == 3


def test_reply_without_unmapped_categories_still_works(catalog, make_pdf):
    doc = catalog.add_document(make_pdf(*MITC_PAGES))
    legacy = {k: v for k, v in LOUNGE_RULE.items() if k != "unmapped_categories"}
    result = extract_documents(
        catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[{"facts": [legacy]}])
    )
    assert len(result.fact_ids) == 1 and result.unmapped_categories == 0


def test_a_rule_for_one_network_of_a_card_stays_with_that_card(catalog, make_pdf):
    """P45: the model is told so; code refuses a quote about the other network only."""
    rupay = f"{PRODUCT}-rupay"
    catalog.conn.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network)"
        " SELECT %s, issuer_id, name, short_name, card_kind, 'rupay' FROM card_products"
        " WHERE id = %s",
        (rupay, PRODUCT),
    )
    catalog.conn.commit()
    lines = [
        "Joining fee on the RuPay card: Rs. 500",
        "Annual fee on Visa and RuPay: Rs. 1,000",
        "Annual fee: Rs. 2,000",
    ]
    doc = catalog.add_document(make_pdf(lines))
    amounts = (50000, 100000, 200000)
    facts = [
        fact("card_product", p, "fees", {"joining_paise": 0, "annual_paise": amount}, line, 1)
        for line, amount in zip(lines, amounts, strict=True)
        for p in (PRODUCT, rupay)
    ]
    result = extract_documents(
        catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[{"facts": facts}])
    )
    assert result.invalid == 1
    got = {
        (r["entity_id"], r["value"]["annual_paise"])
        for r in facts_rows(catalog.conn, catalog.run.id)
    }
    assert got == {(rupay, a) for a in amounts} | {(PRODUCT, a) for a in amounts[1:]}
