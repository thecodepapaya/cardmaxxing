"""The literal-presence rule (D38) and the shape checks on model replies, beyond the
happy path: amounts must appear exactly as printed, malformed values are refused,
and odd but legal dates do not crash the stage. Every document here is synthetic."""

from __future__ import annotations

import json
import random
from datetime import date

import pytest

from scraper.core.fakes import FakeLLMClient
from scraper.extract import extract_documents
from scraper.extract.citations import (
    REASON_NOT_IN_DOCUMENT,
    REASON_NOT_ON_PAGE,
    citation_problem,
    normalise,
    verify_citation,
)
from scraper.extract.facts import InvalidFact, KnownEntities, build_fact

PAGES = {
    1: "Zephyr Bank Nimbus Credit Card\nSchedule of Charges",
    2: (
        "Annual fee: Rs. 1,499 plus GST.\n"
        "Waived on annual spends of Rs. 1,50,000 or more.\n"
        "Fuel surcharge waiver: 1% on transactions between Rs. 400 and Rs. 5,000."
    ),
    3: "Cash advance fee: 2.5% (minimum Rs. 500).\nLate payment: Rs. 1,300 for dues above Rs. 50,000.",
}

# ---------------------------------------------------------------------------
# Amounts: a different spelling of the same number is not the literal text
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("quote", "page", "ok"),
    [
        ("Annual fee: Rs. 1,499 plus GST.", 2, True),
        ("Rs. 1,50,000", 2, True),  # Indian digit grouping as printed
        ("Rs. 150,000", 2, False),  # western grouping of the same amount
        ("Rs. 150000", 2, False),
        ("Rs. 1.5 lakh", 2, False),
        ("Rs 1,499", 2, False),  # missing full stop after Rs
        ("₹1,499", 2, False),  # different currency sign
        ("Rs. 1,499.00", 2, False),  # added paise
        ("Rs. 1,49", 2, True),  # a literal prefix of the printed amount is still literal
        ("Rs. 1,4999", 2, False),
        ("2.5%", 3, True),
        ("2.50%", 3, False),
        ("2,5%", 3, False),
        ("1%", 2, True),
        ("1 %", 2, False),  # whitespace may only be collapsed, never inserted
        ("Rs. 1,300", 3, True),
        ("Rs. 1,300", 2, False),  # right amount, wrong page
        ("Rs. 1,300", None, True),  # any page when none is cited
        ("Rs. 13,00", None, False),
    ],
)
def test_amounts_must_appear_exactly(quote, page, ok) -> None:
    assert verify_citation(quote, PAGES, page) is ok


def test_quote_spanning_two_pages_is_not_literal() -> None:
    # Pages are checked one at a time; text joined across a page break was never printed.
    quote = "Schedule of Charges Annual fee: Rs. 1,499"
    assert citation_problem(quote, PAGES, None) == REASON_NOT_IN_DOCUMENT
    assert citation_problem(quote, PAGES, 1) == REASON_NOT_ON_PAGE


@pytest.mark.parametrize(
    "invisible",
    ["\u200b", "\u00ad", "\u2060"],  # zero-width space, soft hyphen, word joiner
)
def test_invisible_characters_are_not_whitespace(invisible) -> None:
    # Only whitespace is folded. An invisible non-space character makes a different string.
    assert not verify_citation(f"Annual{invisible} fee: Rs. 1,499", PAGES, 2)


@pytest.mark.parametrize(
    "lookalike",
    [
        "Annual fee: Rs. l,499",  # letter l for digit 1
        "Annual fee: Rs. 1,499 plus GST\u3002",  # ideographic full stop
        "Annual fee: Rs. 1\u066c499",  # Arabic thousands separator
        "Annual fee: Rs. \uff11,499",  # full-width digit one
    ],
)
def test_lookalike_characters_do_not_verify(lookalike) -> None:
    assert not verify_citation(lookalike, PAGES, 2)


def test_property_every_window_of_a_page_verifies_and_any_digit_change_fails() -> None:
    """Every whitespace-normalised substring of a page is literal; changing one digit in it
    never is (seeded sample)."""
    rng = random.Random(1499)
    for number, text in PAGES.items():
        flat = normalise(text)
        for _ in range(200):
            i = rng.randrange(len(flat))
            j = rng.randrange(i + 1, len(flat) + 1)
            window = flat[i:j]
            if not window.strip():
                continue
            assert verify_citation(window, PAGES, number), window
            # re-wrap with arbitrary whitespace: still literal
            assert verify_citation(window.replace(" ", "\n  \t"), PAGES, number)
            digits = [k for k, ch in enumerate(window) if ch.isdigit()]
            if digits:
                k = rng.choice(digits)
                changed = window[:k] + str((int(window[k]) + 1) % 10) + window[k + 1 :]
                if changed not in flat:  # the new digit string may happen to occur elsewhere
                    assert not verify_citation(changed, PAGES, number), changed


# ---------------------------------------------------------------------------
# build_fact: malformed values and dates
# ---------------------------------------------------------------------------

KNOWN = KnownEntities(
    issuers=frozenset({"zph"}),
    products=frozenset({"zph-nimbus-credit"}),
    programmes=frozenset({"visa-domestic-lounges"}),
)


def _item(**kw):
    base = {
        "entity_type": "card_product",
        "entity_id": "zph-nimbus-credit",
        "field": "fees",
        "value_json": json.dumps({"joining_paise": 0, "annual_paise": 149900}),
        "effective_from": None,
        "effective_to": None,
        "page": 2,
        "quote": "Annual fee: Rs. 1,499 plus GST.",
    }
    base.update(kw)
    return base


def _build(**kw):
    return build_fact(_item(**kw), document_sha256="b" * 64, chunk_pages=(1, 2, 3), known=KNOWN)


def _fees(joining, annual):
    return json.dumps({"joining_paise": joining, "annual_paise": annual})


@pytest.mark.parametrize(
    "value_json",
    [
        _fees(True, 0),  # a boolean is not an amount
        _fees(0, 1499.0),  # amounts are whole paise
        _fees(0, "149900"),
        _fees(0, None),
        _fees(-1, 0),
        json.dumps({"joining_paise": 0, "annual_paise": 0, "gst_paise": 0}),  # unknown key
        json.dumps([0, 149900]),
        "null",
        "149900",
        "",  # not JSON
    ],
)
def test_malformed_fee_values_are_invalid(value_json) -> None:
    with pytest.raises(InvalidFact):
        _build(value_json=value_json)


@pytest.mark.parametrize(
    ("joining", "annual"),
    [(0, 0), (0, 149900), (50000000, 50000000), (10**12, 1)],
)
def test_fee_amounts_are_kept_exactly(joining, annual) -> None:
    assert _build(value_json=_fees(joining, annual)).value == {
        "joining_paise": joining,
        "annual_paise": annual,
    }


def test_value_may_arrive_as_an_object_not_a_string() -> None:
    f = _build(value_json={"joining_paise": 0, "annual_paise": 149900})
    assert f.value == {"joining_paise": 0, "annual_paise": 149900}


@pytest.mark.parametrize(
    ("value_json", "ok"),
    [("0", True), ("60", True), ("null", True), ("-1", False), ("61", False), ("true", False),
     ("20.0", False), ('"20"', False)],
)  # fmt: skip
def test_grace_days_bounds(value_json, ok) -> None:
    kw = {"entity_type": "issuer", "entity_id": "zph", "field": "typical_grace_days"}
    if ok:
        assert _build(value_json=value_json, **kw).value == json.loads(value_json)
    else:
        with pytest.raises(InvalidFact):
            _build(value_json=value_json, **kw)


@pytest.mark.parametrize(
    ("raw", "parsed"),
    [
        ("2028-02-29", date(2028, 2, 29)),  # leap day
        ("2000-02-29", date(2000, 2, 29)),
        (" 2027-01-31 ", date(2027, 1, 31)),
        ("", None),
        (None, None),
    ],
)
def test_valid_dates(raw, parsed) -> None:
    assert _build(effective_from=raw).effective_from == parsed


@pytest.mark.parametrize(
    "raw",
    [
        "2027-02-29",  # not a leap year
        "2100-02-29",  # nor is 2100
        "2027-04-31",  # April has 30 days
        "2027-13-01",
        "2027-00-10",
        "31/12/2027",
        "31-12-2027",
        "December 31, 2027",
        "2027-1-1",
        20271231,
        ["2027-12-31"],
    ],
)
def test_invalid_dates_are_refused(raw) -> None:
    with pytest.raises(InvalidFact, match="YYYY-MM-DD"):
        _build(effective_to=raw)


@pytest.mark.parametrize(
    ("start", "end", "ok"),
    [
        ("2027-03-01", "2027-03-01", True),  # a one-day period
        ("2027-03-01", "2027-02-28", False),
        ("2028-03-01", "2028-02-29", False),
        ("2028-02-29", "2028-02-29", True),
        (None, "2027-01-01", True),
        ("2027-01-01", None, True),
    ],
)
def test_period_order(start, end, ok) -> None:
    if ok:
        _build(effective_from=start, effective_to=end)
    else:
        with pytest.raises(InvalidFact, match="before"):
            _build(effective_from=start, effective_to=end)


@pytest.mark.parametrize("page", [0, -1, True, False, 1.0, "2"])
def test_page_must_be_a_positive_integer(page) -> None:
    with pytest.raises(InvalidFact, match="page"):
        _build(page=page)


@pytest.mark.parametrize(
    "item",
    [
        {},
        {"entity_type": None},
        {"entity_type": "card_product", "field": None},
        {"entity_type": "card_product", "field": ["fees"]},
    ],
)
def test_reply_items_missing_keys_are_invalid(item) -> None:
    with pytest.raises(InvalidFact):
        build_fact(item, document_sha256="b" * 64, chunk_pages=(1,), known=KNOWN)


@pytest.mark.parametrize("entity_id", [None, "", "   ", 42])
def test_blank_entity_id_is_invalid(entity_id) -> None:
    with pytest.raises(InvalidFact, match="entity_id"):
        _build(entity_id=entity_id)


# ---------------------------------------------------------------------------
# The stage end to end (real Postgres, fake model)
# ---------------------------------------------------------------------------

LINES = [
    ["Northwind Aurora Credit Card", "Schedule of Charges"],
    ["Annual fee: Rs. 1,000 plus applicable taxes", "Joining fee: Rs. 1,000 plus applicable taxes"],
]
PRODUCT = "nwb-aurora-credit"


def _fee_fact(quote, page, start=None, end=None, annual=100000):
    return {
        "entity_type": "card_product",
        "entity_id": PRODUCT,
        "field": "fees",
        "value_json": _fees(100000, annual),
        "effective_from": start,
        "effective_to": end,
        "page": page,
        "quote": quote,
    }


def _rows(conn, run_id):
    rows = conn.execute(
        "SELECT * FROM extracted_facts WHERE run_id = %s ORDER BY id", (run_id,)
    ).fetchall()
    conn.rollback()
    return rows


@pytest.mark.db
def test_last_representable_day_is_stored_as_open_ended(catalog, make_pdf) -> None:
    """'Valid till 9999-12-31' used to overflow when converted to the exclusive end and
    roll back the whole extract stage."""
    doc = catalog.add_document(make_pdf(*LINES))
    reply = {
        "facts": [
            _fee_fact("Annual fee: Rs. 1,000 plus applicable taxes", 2, "2027-01-01", "9999-12-31")
        ]
    }
    result = extract_documents(catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[reply]))
    assert len(result.fact_ids) == 1
    [row] = _rows(catalog.conn, catalog.run.id)
    assert row["effective_from"] == date(2027, 1, 1)
    assert row["effective_to"] is None
    assert row["citation_verified"] is True


@pytest.mark.db
def test_leap_day_end_is_stored_exclusive(catalog, make_pdf) -> None:
    doc = catalog.add_document(make_pdf(*LINES))
    reply = {
        "facts": [
            _fee_fact("Annual fee: Rs. 1,000 plus applicable taxes", 2, "2028-01-01", "2028-02-29")
        ]
    }
    extract_documents(catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[reply]))
    [row] = _rows(catalog.conn, catalog.run.id)
    assert row["effective_to"] == date(2028, 3, 1)


@pytest.mark.db
def test_model_amount_not_in_the_text_never_verifies(catalog, make_pdf) -> None:
    """The model may paraphrase or misread the amount; only the literal printed text counts."""
    doc = catalog.add_document(make_pdf(*LINES))
    reply = {
        "facts": [
            _fee_fact("Annual fee: Rs. 1000 plus applicable taxes", 2),  # grouping dropped
            _fee_fact("Annual fee: Rs. 10,000 plus applicable taxes", None, annual=1000000),
            _fee_fact("annual fee: rs. 1,000 plus applicable taxes", 2, "2027-01-01"),
        ]
    }
    result = extract_documents(catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[reply]))
    assert result.unverified == 3
    rows = _rows(catalog.conn, catalog.run.id)
    assert [r["citation_verified"] for r in rows] == [False, False, False]
    assert all(r["status_reason"].startswith("citation_not_found:") for r in rows)


@pytest.mark.db
def test_duplicate_facts_keep_the_verified_copy(catalog, make_pdf) -> None:
    doc = catalog.add_document(make_pdf(*LINES))
    bad = _fee_fact("Annual fee: Rs. 1,000 + taxes", 2)
    good = _fee_fact("Annual fee: Rs. 1,000 plus applicable taxes", 2)
    result = extract_documents(
        catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[{"facts": [bad, good, bad]}])
    )
    assert result.unverified == 0
    [row] = _rows(catalog.conn, catalog.run.id)
    assert row["citation_verified"] is True
    assert row["citation_quote"] == "Annual fee: Rs. 1,000 plus applicable taxes"


@pytest.mark.db
def test_non_object_items_and_missing_quotes_are_counted(catalog, make_pdf) -> None:
    doc = catalog.add_document(make_pdf(*LINES))
    good = _fee_fact("Annual fee: Rs. 1,000 plus applicable taxes", 2)
    no_quote = {**good, "quote": None}
    numeric_quote = {**good, "quote": 1000}
    reply = {"facts": ["a string", 7, None, no_quote, numeric_quote, good]}
    result = extract_documents(catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[reply]))
    assert result.invalid == 3
    assert result.dropped_uncited == 2
    assert len(result.fact_ids) == 1


@pytest.mark.db
@pytest.mark.parametrize("reply", [{"facts": None}, {"facts": "none"}, {"facts": {}}, {}])
def test_reply_without_a_fact_list_is_a_bad_reply(catalog, make_pdf, reply) -> None:
    doc = catalog.add_document(make_pdf(*LINES))
    result = extract_documents(catalog.conn, catalog.run, [doc], llm=FakeLLMClient(replies=[reply]))
    assert result.bad_replies == 1 and result.fact_ids == []


@pytest.mark.db
def test_community_tier_never_reaches_the_model(catalog) -> None:
    doc = catalog.add_document(
        b"<html><body><main><p>Forum: the annual fee is now Rs. 0</p></main></body></html>",
        source_type="community",
        fmt="html",
        content_type="text/html",
    )
    llm = FakeLLMClient()  # any call would raise
    result = extract_documents(catalog.conn, catalog.run, [doc], llm=llm)
    assert llm.calls == [] and result.fact_ids == [] and result.skipped_documents == 1
