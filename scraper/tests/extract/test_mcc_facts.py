"""Merchant codes on a rule and on not_earned: kept as printed, checked against the quote,
mapped by the table (data-pack.md section 9). Every document and card is invented."""

import json
from datetime import UTC, datetime

import pytest

from scraper.core.fakes import FakeLLMClient
from scraper.core.models import summarise_result
from scraper.extract import extract_documents
from scraper.extract.facts import InvalidFact, KnownEntities, build_fact, missing_codes
from scraper.extract.mcc import Kind, MccTable, parse_items
from scraper.publish import publish
from scraper.reconcile import reconcile

CARD = "nwb-aurora-credit"
TABLE = MccTable(
    {
        "5541": Kind("fuel", True),
        "5542": Kind("fuel", True),
        "5812": Kind("dining", True),
        "5814": Kind("dining", False),
        "6513": Kind("rent", True),
        "7523": Kind("transport", False),
        "8211": Kind("education", False),
        "8220": Kind("education", False),
        "8299": Kind("education", False),
        "8999": Kind(None, False),
    },
    [("3000", "3350", Kind("travel", False))],
    {"education": ["8211", "8220", "8299"]},
)
KNOWN = KnownEntities(
    issuers=frozenset({"nwb"}),
    products=frozenset({CARD}),
    programmes=frozenset(),
    categories=frozenset({"fuel", "rent", "dining", "education", "transport", "travel"}),
    mcc=TABLE,
)
RATE = {
    "product_id": CARD, "benefit_type": "cashback", "title": "1% cashback",
    "period": "statement_cycle", "quota": None, "spend_gate": None,
    "earn": {"unit": "paise", "rate_bp": 100}, "cap": None, "eligible_categories": [],
    "eligible_merchants": [], "excluded_categories": [], "upi_spend_counts": True,
    "delivery": "statement_credit", "reward_description": None,
}  # fmt: skip


def item(value, quote, *, field="rule", page=1, unmapped=()):
    rule = field == "rule"
    return {
        "entity_type": "benefit_rule" if rule else "card_product",
        "entity_id": f"{CARD}.base" if rule else CARD,
        "field": field,
        "value_json": json.dumps(value),
        "effective_from": None,
        "effective_to": None,
        "page": page,
        "quote": quote,
        "unmapped_categories": [{"list": "excluded", "term": t} for t in unmapped],
    }


def build(raw):
    return build_fact(raw, document_sha256="a" * 64, chunk_pages=(1,), known=KNOWN)


def rule(quote="1% cashback", **over):
    return build(item(RATE | over, quote))


def not_earned(quote="No reward points on:", unmapped=(), **value):
    value = {"categories": [], "mcc": [], **value}
    return build(item(value, quote, field="not_earned", unmapped=unmapped))


# --- the mapping table of the spec, row by row


@pytest.mark.parametrize(
    ("codes", "categories", "held"),
    [
        (["6513"], ["rent"], ()),  # main
        (["7523"], [], ()),  # a corner: the code alone
        (["8999"], [], ()),  # no category
        (["9999"], [], (("excluded", "MCC 9999"),)),  # unknown
        (["3000-3299"], [], ()),  # a printed range inside a table range
        (["5541-5542"], ["fuel"], ()),  # every entry main and fuel
        (["5812-5814"], [], ()),  # one category, not all main
        (["5541-6513"], [], ()),  # several categories
        (["9990-9999"], [], (("excluded", "MCC 9990-9999"),)),
    ],
)
def test_excluded_codes(codes, categories, held):
    for fact, key, value_key in (
        (rule(mcc_exclude=codes), "excluded_categories", "mcc_exclude"),
        (not_earned(mcc=codes), "categories", "mcc"),
    ):
        assert (fact.value[key], fact.unmapped_categories) == (categories, held)
        assert fact.value[value_key] == codes  # never dropped


@pytest.mark.parametrize(
    ("codes", "words", "categories", "held"),
    [
        (["5812"], [], ["dining"], ()),
        (["5814"], [], [], ["5814"]),  # "5% on fast food" must not become all dining
        (["5814"], ["dining"], ["dining"], ()),
        (["5812", "5814"], [], ["dining"], ()),
        (["8999"], [], [], ["8999"]),
        (["8999"], ["dining"], ["dining"], ["8999"]),
        (["9999"], [], [], ["9999"]),
        (["5812-5814"], [], [], ["5812-5814"]),
    ],
)
def test_included_codes(codes, words, categories, held):
    fact = rule(mcc_include=codes, eligible_categories=words)
    assert fact.value["eligible_categories"] == categories
    assert fact.value["mcc_include"] == codes
    assert fact.unmapped_categories == tuple(("eligible", f"MCC {c}") for c in held)


def test_a_category_is_never_put_on_both_sides():
    fact = rule(eligible_categories=["fuel"], mcc_exclude=["5542"])
    assert (fact.value["eligible_categories"], fact.value["excluded_categories"]) == (["fuel"], [])
    assert fact.unmapped_categories == (("excluded", "MCC 5542"),)

    fact = rule(mcc_include=["5541"], mcc_exclude=["5542"])
    assert (fact.value["eligible_categories"], fact.value["excluded_categories"]) == ([], [])
    assert fact.unmapped_categories == (("eligible", "MCC 5541"), ("excluded", "MCC 5542"))


@pytest.mark.parametrize(
    ("codes", "found", "from_codes"),
    [
        (["8211", "8220", "8299"], True, ["8211", "8220", "8299"]),
        (["6513", "8211", "8220", "8299"], True, ["8211", "8220", "8299"]),
        (["8211-8220", "8299"], True, ["8211-8220", "8299"]),
        (["8200-8299"], True, ["8200-8299"]),
        (["8211", "8220"], False, None),  # one missing: no category
        (["8211-8220"], False, None),
    ],
)
def test_all_core_codes_together_stand_for_the_category(codes, found, from_codes):
    for fact, key in (
        (rule(mcc_exclude=codes), "excluded_categories"),
        (not_earned(mcc=codes), "categories"),
        (rule(mcc_include=codes), "eligible_categories"),
    ):
        assert ("education" in fact.value[key]) is found
        assert fact.value.get("mcc_categories", {}).get("education") == from_codes
        # A part of the codes on the earning side waits for the owner, as before.
        held = key == "eligible_categories" and not found
        assert bool(fact.unmapped_categories) is held


def test_core_codes_never_put_a_category_on_both_sides():
    codes = ["8211", "8220", "8299"]
    fact = rule(eligible_categories=["education"], mcc_exclude=codes)
    assert fact.value["excluded_categories"] == [] and "mcc_categories" not in fact.value
    assert fact.unmapped_categories == tuple(("excluded", f"MCC {c}") for c in codes)
    # Split over the two lists they are complete on neither side.
    fact = rule(mcc_include=codes[:1], mcc_exclude=codes[1:])
    assert (fact.value["eligible_categories"], fact.value["excluded_categories"]) == ([], [])


def test_only_code_writes_where_a_category_came_from():
    fact = rule(excluded_categories=["rent"], mcc_exclude=["5541", "6513"])
    assert fact.value["mcc_categories"] == {"fuel": ["5541"]}  # rent was named in words
    with pytest.raises(InvalidFact, match="mcc_categories"):
        rule(mcc_categories={"fuel": ["5541"]})


def test_words_stand_whatever_the_codes_say():
    fact = rule(excluded_categories=["dining", "wallets"], mcc_exclude=["6513"])
    assert fact.value["excluded_categories"] == ["dining", "rent"]
    assert fact.unmapped_categories == (("excluded", "wallets"),)


def test_a_rule_without_codes_has_no_code_keys():
    fact = rule(mcc_include=[], mcc_exclude=[], mcc_quote={"page": 1, "quote": "x"})
    assert fact.value == RATE


# --- how codes are written


def test_items_are_sorted_unique_and_whole():
    raw = ["6513", "3299 to 3000", "MCC 5541", "3000\u20133299", "6513"]
    assert parse_items(raw) == (["3000-3299", "5541", "6513"], [])
    assert parse_items([6513, "3000\u20113299"]) == (["3000-3299", "6513"], [])
    for bad in ([None], [True], [["6513"]], "6513"):
        with pytest.raises(InvalidFact, match="mcc_exclude"):
            rule(mcc_exclude=bad)
    with pytest.raises(InvalidFact, match="both included and excluded"):
        rule(mcc_include=["6513"], mcc_exclude=["6513"])


@pytest.mark.parametrize(
    ("quote", "missing"),
    [
        ("Not on MCC 6513, 3000 - 3299", []),
        ("Not on (6513)/3000\u20133299.", []),
        ("Not on MCC 6513", ["3000-3299"]),
        ("Not on 16513, 3000, 32990", ["3000-3299", "6513"]),
        ("Not on rent and airlines", ["3000-3299", "6513"]),
    ],
)
def test_a_code_counts_only_as_four_digits_of_its_own(quote, missing):
    assert missing_codes(rule(quote, mcc_exclude=["6513", "3000-3299"])) == missing


@pytest.mark.parametrize("bad", ["30xx", "651", "65133", "\u096c\u096b\u0967\u0969", "rent"])
def test_an_item_that_is_no_code_is_held_and_the_rest_kept(bad):
    fact = rule("1% cashback, not on 6513", mcc_exclude=[bad, "6513"])
    assert fact.value["mcc_exclude"] == ["6513"]
    assert fact.unmapped_categories == (("excluded", f"MCC {bad}"),)
    assert not_earned(mcc=[bad]).unmapped_categories == (("excluded", f"MCC {bad}"),)
    assert rule(mcc_include=[bad]).unmapped_categories == (("eligible", f"MCC {bad}"),)


@pytest.mark.parametrize(
    ("code", "quote"),
    [
        ("6513", "account 465130"),
        ("5541", "above \u20b95,541"),
        ("5541", "above Rs. 5541"),
        ("5541", "above INR 5541.00"),
        ("4900", "a fee of 4900/-"),
        ("6513", "card XX6513"),
        ("6513", "call 022-6513-4784"),
        ("6513", "call +91 6513478499"),
        ("6513", "65\n13"),
        ("6513", "\u096c\u096b\u0967\u0969"),  # the same number in Devanagari digits
        ("3000-3299", "3000, 3299"),
        ("3000-3299", "Airlines 3000 and hotels 3299"),
        ("3000-3299", "30xx to 32xx"),
        ("3000-3299", "3000 - Airline 3299"),
    ],
)
def test_other_numbers_are_no_codes(code, quote):
    assert missing_codes(rule(quote, mcc_exclude=[code])) == [code]


@pytest.mark.parametrize(
    ("code", "quote"),
    [
        ("5541", "Fuel* 5541, 5542"),
        ("5542", "5541/5542/5983"),
        ("5542", "5541,5542,5983"),
        ("6513", "MCC6513"),
        ("6513", "Rent (MCC: 6513)."),
        ("6513", "\u2022 6513"),
        ("3000-3299", "MCCs 3000 to\n3299"),
        ("3000-3299", "MCC 3000 - MCC 3299"),
        ("3000-3299", "3299 to 3000"),
    ],
)
def test_codes_as_documents_print_them(code, quote):
    assert missing_codes(rule(quote, mcc_exclude=[code])) == []


# --- not_earned


def test_not_earned_is_sorted_and_joins_words_and_codes():
    fact = not_earned(categories=["rent", "dining"], mcc=["7523", "5541"])
    assert fact.value == {
        "categories": ["dining", "fuel", "rent"],
        "mcc": ["5541", "7523"],
        "mcc_categories": {"fuel": ["5541"]},
    }
    assert fact.unmapped_categories == ()


def test_not_earned_with_unknown_terms_only_is_held_and_with_nothing_is_no_fact():
    fact = not_earned(unmapped=["Property Management"])
    assert fact.value == {"categories": [], "mcc": []}
    assert fact.unmapped_categories == (("excluded", "Property Management"),)
    with pytest.raises(InvalidFact, match="names nothing"):
        not_earned()


@pytest.mark.parametrize(
    ("quote", "is_fact"),
    [
        ("No accelerated points on rent", False),
        ("Rent is not eligible for 10X reward points", False),
        ("No additional 5% cashback on rent", False),
        ("Accelerated/Bonus Reward Points will not accrue on rent", False),
        ("No reward points on rent", True),
        ("No reward points, nor accelerated reward points, on rent", True),
        ("Rent 6513", True),
    ],
)
def test_only_the_cards_own_rewards_count(quote, is_fact):
    if is_fact:
        assert not_earned(quote, categories=["rent"]).value["categories"] == ["rent"]
    else:
        with pytest.raises(InvalidFact, match="bonus rewards only"):
            not_earned(quote, categories=["rent"])


def test_a_rule_that_only_lists_codes_is_still_no_benefit():
    nothing = {"benefit_type": "other", "earn": None, "title": "Reward programme"}
    with pytest.raises(InvalidFact, match=r"exclusion_only.*6513"):
        rule(**nothing, mcc_exclude=["6513"])
    with pytest.raises(InvalidFact, match="not a benefit"):
        rule(**{**nothing, "title": "No reward points on MCC 6513"}, mcc_exclude=["6513"])


# --- the stage, reconcile and publish, over a document

PAGES = [
    ["1% cashback on all spends except those in Annexure A."],
    ["Annexure A", "Rent 6513", "Fuel 5541, 5542", "Other 9999"],
]
db = pytest.mark.db


def run(conn, catalog, make_pdf, *items):
    doc = catalog.add_document(make_pdf(*PAGES))
    result = extract_documents(
        conn, catalog.run, [doc], llm=FakeLLMClient([{"facts": list(items)}]), mcc=TABLE
    )
    reconcile(conn, catalog.run)
    publish(conn, catalog.run, now=datetime(2026, 12, 23, tzinfo=UTC))
    facts = conn.execute(
        "SELECT f.*, c.kind, c.detail FROM extracted_facts f"
        " LEFT JOIN conflicts c ON c.fact_id = f.id ORDER BY f.id"
    ).fetchall()
    return result, facts


@db
def test_codes_elsewhere_in_the_document_carry_their_own_quote(conn, catalog, make_pdf):
    value = RATE | {
        "mcc_exclude": ["5541", "5542", "6513"],
        "mcc_quote": {"page": 2, "quote": "Rent 6513 Fuel 5541, 5542"},
    }
    result, [fact] = run(conn, catalog, make_pdf, item(value, PAGES[0][0]))
    assert fact["status"] == "published" and fact["citation_verified"]
    assert fact["value"] == value | {
        "excluded_categories": ["fuel", "rent"],
        "mcc_categories": {"fuel": ["5541", "5542"], "rent": ["6513"]},
    }
    stats = summarise_result(result)
    assert (stats["codes"], stats["codes_held"]) == (3, 0)


@db
@pytest.mark.parametrize(
    "mcc_quote",
    [
        None,
        {"page": 2, "quote": "Fuel 5541, 5542"},  # literal, but not where 6513 stands
        {"page": 2, "quote": "Rent MCC 6513"},  # has the code, but is not in the document
        {"page": 1, "quote": "Rent 6513"},  # on another page
    ],
)
def test_a_code_in_neither_quote_goes_to_review(conn, catalog, make_pdf, mcc_quote):
    value = RATE | {"mcc_exclude": ["6513"], "mcc_quote": mcc_quote}
    _, [fact] = run(conn, catalog, make_pdf, item(value, PAGES[0][0]))
    assert (fact["status"], fact["kind"]) == ("conflict", "citation_not_found")
    assert fact["detail"] == "MCC 6513 not in the quote"
    assert fact["value"]["mcc_exclude"] == ["6513"]


@db
def test_an_unknown_code_waits_for_the_owner(conn, catalog, make_pdf):
    value = {"categories": [], "mcc": ["9999", "6513"]}
    quote = "Rent 6513 Fuel 5541, 5542 Other 9999"
    result, [fact] = run(conn, catalog, make_pdf, item(value, quote, field="not_earned", page=2))
    assert (fact["status"], fact["kind"]) == ("conflict", "needs_review")
    assert fact["detail"] == 'unknown_category: excluded "MCC 9999"'
    assert fact["value"] == {
        "categories": ["rent"],
        "mcc": ["6513", "9999"],
        "mcc_categories": {"rent": ["6513"]},
    }
    assert (result.codes, result.codes_held) == (2, 1)


@db
def test_a_list_repeated_in_part_is_one_fact(conn, catalog, make_pdf):
    part = item({"categories": ["rent"], "mcc": []}, "Rent 6513", field="not_earned", page=2)
    whole = item(
        {"categories": ["rent", "fuel"], "mcc": ["6513"]}, "Rent 6513 Fuel 5541, 5542",
        field="not_earned", page=2,
    )  # fmt: skip
    _, [fact] = run(conn, catalog, make_pdf, part, whole, part)
    assert fact["status"] == "published"
    assert fact["value"] == {"categories": ["fuel", "rent"], "mcc": ["6513"]}
