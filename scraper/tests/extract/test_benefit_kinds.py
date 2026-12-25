"""Every kind of benefit, from a document's words to the snapshot (D108). The bank, its cards
and every sentence are invented; the model is the fake."""

import json
from datetime import UTC, datetime

import pytest

from scraper.core.fakes import FakeLLMClient
from scraper.extract import extract_documents
from scraper.extract.facts import BENEFIT_TYPES
from scraper.extract.reading import counts_printed
from scraper.extract.stated import denied, missing_numbers
from scraper.lounges import merge_lounges
from scraper.publish.facts import publish
from scraper.publish.snapshot import build_snapshot
from scraper.reconcile import reconcile

pytestmark = pytest.mark.db

CARD = "nwb-aurora-credit"
SECOND = "nwb-borealis-credit"
GATE = {"threshold_paise": 5000000, "measured_over": "previous_period"}
FIVE_X = {"unit": "points", "points": 5, "per_spend_paise": 10000}


def rule(kind, quote, *, card=CARD, slug=None, more=(), start=None, **over):
    value = {
        "product_id": card, "benefit_type": kind, "title": kind.replace("_", " "),
        "period": None, "quota": None, "spend_gate": None, "earn": None, "cap": None,
        "eligible_categories": [], "eligible_merchants": [], "excluded_categories": [],
        "upi_spend_counts": True, "delivery": "swipe", "reward_description": None, **over,
    }  # fmt: skip
    if more:
        value["more_quotes"] = [{"page": 1, "quote": q} for q in more]
    return {
        "entity_type": "benefit_rule",
        "entity_id": f"{card}.{slug or kind.replace('_', '-')}",
        "field": "rule",
        "value_json": json.dumps(value),
        "effective_from": start,
        "effective_to": None,
        "page": 1,
        "quote": quote,
        "unmapped_categories": [],
    }


Q, M, Y = "calendar_quarter", "calendar_month", "calendar_year"
# One line of a document for each kind, and what a model that reads it well replies.
KINDS = [
    rule("domestic_airport_lounge", "2 domestic lounge visits per quarter", quota=2, period=Q,
         spend_gate=GATE, more=["Spend Rs. 50,000 in the previous quarter to unlock them"]),
    rule("international_airport_lounge", "8 international lounge visits a calendar year, 2 a quarter",
         quota=8, period=Y, quota_limit={"quota": 2, "period": Q}, delivery="membership_card"),
    rule("airport_lounge", "Unlimited airport lounge access on Rs. 1 lakh in the previous three months",
         card=SECOND, unlimited=True,
         spend_gate={"threshold_paise": 10000000, "measured_over": "previous_months", "months": 3}),
    rule("railway_lounge", "Two railway lounge visits every quarter", quota=2, period=Q),
    rule("lounge_guest_visit", "One guest visit to a lounge every month", quota=1, period=M),
    rule("golf_round", "4 rounds of golf every calendar year", quota=4, period=Y,
         delivery="on_request"),
    rule("golf_lesson", "A golf lesson every month", quota=1, period=M),
    rule("meet_and_greet", "2 airport meet and greet services per quarter", quota=2, period=Q),
    rule("airport_transfer", "One airport transfer a quarter", quota=1, period=Q),
    rule("spa_visit", "1 spa session a month", quota=1, period=M),
    rule("movie_offer", "Buy one movie ticket, get one free, twice a month", quota=2, period=M,
         reward_description="Buy one ticket, get one free"),
    rule("dining_offer", "Up to 25% off at partner restaurants",
         reward_description="Up to 25% off at partner restaurants"),
    rule("concierge", "Round-the-clock concierge service", reward_description="Concierge service"),
    rule("membership", "Complimentary Meridian Club membership", reward_description="Meridian Club",
         note="Ask for it by phone."),
    rule("insurance_cover", "Air accident cover of Rs. 1 crore",
         reward_description="Air accident cover of Rs. 1 crore"),
    rule("milestone_reward", "Voucher of Rs. 500 on spends of Rs. 50,000 in a quarter", period=Q,
         spend_gate={**GATE, "measured_over": "current_period"},
         reward_description="Voucher of Rs. 500"),
    rule("fee_waiver", "Annual fee waived on Rs. 2,00,000 in the year", period=Y,
         spend_gate={"threshold_paise": 20000000, "measured_over": "current_period"}),
    rule("reward_rate", "5 points per Rs. 100 on international spends", period="statement_cycle",
         earn=FIVE_X, spend_region="foreign", delivery="reward_points"),
    rule("cashback", "1% cashback on dining", period="statement_cycle",
         earn={"unit": "paise", "rate_bp": 100}, eligible_categories=["dining"]),
    rule("fuel_surcharge_waiver", "1% fuel surcharge waived, up to Rs. 250 a month", period=M,
         earn={"unit": "paise", "rate_bp": 100}, cap={"amount": 25000},
         eligible_categories=["fuel"]),
    rule("welcome_benefit", "1,000 points on joining", reward_description="1,000 points"),
    rule("other", "Lost card reported by phone: Rs. 200 refunded",
         reward_description="Rs. 200 refunded"),
]  # fmt: skip
MARKUP = {
    **rule("other", "Foreign currency mark-up: 2% plus GST"),
    "entity_type": "card_product",
    "entity_id": CARD,
    "field": "forex_markup",
    "value_json": json.dumps({"rate_bp": 200}),
}


@pytest.fixture
def world(catalog):
    catalog.conn.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network) VALUES"
        " (%s, 'nwb', 'Northwind Borealis Credit Card', 'Borealis', 'credit', 'visa')",
        (SECOND,),
    )
    catalog.conn.commit()
    return catalog


def read(world, lines, facts):
    """Extract one tier 1 page with these lines; its facts by entity id."""
    html = "<html><body>" + "".join(f"<p>{line}</p>" for line in lines) + "</body></html>"
    doc = world.add_document(html.encode(), fmt="html", content_type="text/html; charset=utf-8")
    result = extract_documents(
        world.conn, world.run, [doc], llm=FakeLLMClient(replies=[{"facts": facts}])
    )
    rows = world.conn.execute(
        "SELECT * FROM extracted_facts WHERE source_id = %s ORDER BY id", (doc.source_id,)
    ).fetchall()
    world.conn.rollback()
    return result, {r["entity_id"]: r for r in rows}


def lines_of(facts):
    out = []
    for f in facts:
        more = json.loads(f["value_json"]).get("more_quotes", ())
        out += [f["quote"], *(q["quote"] for q in more)]
    return out


def snapshot(world):
    now = datetime(2026, 12, 23, 20, 0, tzinfo=UTC)
    reconcile(world.conn, world.run)
    publish(world.conn, world.run, now=now)
    merge_lounges(world.conn, world.run)
    assert build_snapshot(world.conn, world.run, now=now) is not None
    row = world.conn.execute("SELECT content FROM catalog_snapshots").fetchone()
    world.conn.rollback()
    return json.loads(bytes(row["content"]))


def test_every_kind_reaches_the_snapshot_with_its_conditions(world):
    result, rows = read(world, lines_of([*KINDS, MARKUP]), [*KINDS, MARKUP])
    assert {r["status_reason"] for r in rows.values()} == {None}
    assert result.invalid == result.unverified == result.held == 0

    doc = snapshot(world)
    rules = {r["benefit_type"]: r for r in doc["benefit_rules"]}
    assert set(rules) == set(BENEFIT_TYPES) and len(BENEFIT_TYPES) == 22

    lounge = rules["domestic_airport_lounge"]
    assert (lounge["quota"], lounge["period"], lounge["spend_gate"]) == (2, Q, GATE)
    assert [c["quote"] for c in lounge["citations"]] == lines_of(KINDS[:1])
    assert "more_quotes" not in lounge
    assert rules["international_airport_lounge"]["quota_limit"] == {"quota": 2, "period": Q}
    both = rules["airport_lounge"]
    assert both["unlimited"] is True and both["quota"] is None and both["period"] is None
    assert both["spend_gate"]["months"] == 3
    assert rules["reward_rate"]["spend_region"] == "foreign"
    assert rules["membership"]["note"] == "Ask for it by phone."
    # What does not apply is left out, never null.
    assert not {"unlimited", "quota_limit", "spend_region", "note"} & set(rules["golf_round"])
    [card] = [p for p in doc["products"] if p["id"] == CARD]
    assert card["forex_markup_bp"] == 200


def test_reading_the_same_words_again_changes_nothing(world):
    read(world, lines_of(KINDS), KINDS)
    snapshot(world)
    read(world, ["Another page", *lines_of(KINDS)], KINDS)
    done = reconcile(world.conn, world.run)
    assert (done.unchanged, done.conflicts, done.auto_publishable) == (len(KINDS), 0, 0)


GOLF = "4 rounds of golf every calendar year"


@pytest.mark.parametrize(
    ("line", "over", "missing"),
    [
        (GOLF, {"quota": 6}, "6"),
        (GOLF, {"title": "6 golf rounds"}, "6"),
        (GOLF, {"note": "Book 7 days ahead"}, "7"),
        (GOLF, {"spend_gate": GATE}, "50000"),
        (GOLF, {"quota_limit": {"quota": 1, "period": M}}, "1"),
        (GOLF, {"spend_gate": {"threshold_paise": 400, "measured_over": "previous_months",
                               "months": 5}}, "5"),
    ],
)  # fmt: skip
def test_a_number_the_document_does_not_print_is_never_published(world, line, over, missing):
    fact = rule("golf_round", line, **{"quota": 4, "period": Y, **over})
    result, rows = read(world, [line], [fact])
    [row] = rows.values()
    assert row["citation_verified"] is False and result.unverified == 1
    assert row["status_reason"] == f"citation_not_found: numbers {missing} not in the quote"
    reconcile(world.conn, world.run)
    [conflict] = world.conn.execute("SELECT kind, detail FROM conflicts").fetchall()
    assert conflict["kind"] == "citation_not_found"
    assert conflict["detail"] == f"numbers {missing} not in the quote"


def test_a_second_quote_must_be_literal_too(world):
    fact = rule("golf_round", "Golf at partner courses", quota=4, period=Y,
                more=["4 rounds every calendar year"])  # fmt: skip
    _, rows = read(world, ["Golf at partner courses", "Four rounds a year"], [fact])
    [row] = rows.values()
    assert row["status_reason"].startswith("citation_not_found: quote_not_on_cited_page")


@pytest.mark.parametrize(
    ("lines", "over", "reason"),
    [
        # Steps, carry-over, a shared count: held with the document's words.
        (["1 lounge visit a quarter, 2 on spends of Rs. 1 lakh"],
         {"quota": 1, "period": Q, "unexpressed": ["2 on spends of Rs. 1 lakh"]},
         'not_expressible: "2 on spends of Rs. 1 lakh"'),
        # A year that is said to be neither the calendar's nor the card's.
        (["4 lounge visits a year"], {"quota": 4, "period": Y}, 'not_expressible: "year"'),
        (["4 lounge visits a year", "Visits lapse on the card anniversary"],
         {"quota": 4, "period": "card_anniversary_year"}, None),
    ],
)  # fmt: skip
def test_what_no_field_can_state_waits_for_the_owner(world, lines, over, reason):
    fact = rule("domestic_airport_lounge", lines[0], **over)
    result, rows = read(world, lines, [fact])
    [row] = rows.values()
    assert row["status_reason"] == reason and row["citation_verified"] is True
    assert "unexpressed" not in row["value"]
    assert result.held == (reason is not None)
    done = reconcile(world.conn, world.run)
    assert done.auto_publishable == (reason is None)
    if reason:
        [conflict] = world.conn.execute("SELECT kind, detail FROM conflicts").fetchall()
        assert (conflict["kind"], conflict["detail"]) == ("needs_review", reason)


@pytest.mark.parametrize(
    "fact",
    [
        rule("golf_round", "No golf benefit on this card", quota=1, period=M),
        rule("concierge", "Concierge service: not available", reward_description="Concierge"),
        rule("golf_round", "Golf privileges at partner courses"),  # no count: nothing to state
        rule("insurance_cover", "Insurance cover"),  # says not what it covers
        rule("golf_round", GOLF, quota=4, period=Y, unlimited=True),
        rule("golf_round", GOLF, quota=4, period=M, quota_limit={"quota": 1, "period": Q}),
        rule("golf_round", GOLF, quota=4, period=None),
        rule("golf_round", GOLF, quota=4, period=Y, spend_gate={**GATE, "months": 3}),
    ],
)
def test_a_benefit_that_is_not_stated_makes_no_fact(world, fact):
    result, rows = read(world, lines_of([fact]), [fact])
    assert rows == {} and result.invalid == 1


def test_a_type_the_page_never_names_is_not_believed(world):
    fact = rule("golf_round", "4 rounds every calendar year", quota=4, period=Y)
    _, rows = read(world, ["4 rounds every calendar year"], [fact])
    [row] = rows.values()
    assert row["status_reason"] == "citation_not_found: golf_round not named on the page"


def test_a_region_needs_its_words(world):
    fact = rule("reward_rate", "5 points per Rs. 100", period=M, earn=FIVE_X,
                spend_region="foreign")  # fmt: skip
    _, rows = read(world, ["5 points per Rs. 100"], [fact])
    [row] = rows.values()
    assert row["status_reason"] == "citation_not_found: spends abroad not in the quote"


@pytest.mark.parametrize(
    ("line", "bp", "ok"),
    [
        ("Forex mark-up 3.5% + GST", 350, True),
        ("Forex mark-up 3.5% + GST", 413, False),
        ("Zero forex mark-up", 0, True),
        ("Forex mark-up as per schedule", 0, False),
    ],
)
def test_markup_is_the_printed_percentage(world, line, bp, ok):
    fact = {**MARKUP, "quote": line, "value_json": json.dumps({"rate_bp": bp})}
    _, rows = read(world, [line], [fact])
    [row] = rows.values()
    assert row["citation_verified"] is ok


@pytest.mark.parametrize(
    ("kind", "quote", "want"),
    [
        ("golf_round", "No complimentary golf rounds", True),
        ("golf_round", "Golf | Nil", True),
        ("golf_round", "No spend needed for 2 golf rounds", False),
        ("insurance_cover", "Cover is not available for add-on cards, others get Rs. 5 lakh", False),
        ("domestic_airport_lounge", "No domestic lounge access", True),
        ("cashback", "No cashback", False),  # not_a_benefit reads these
    ],
)  # fmt: skip
def test_denied(kind, quote, want):
    assert denied(kind, quote) is want


@pytest.mark.parametrize(
    ("over", "quotes", "want"),
    [
        ({"quota": 2}, ["Two visits"], []),
        ({"quota": 1}, ["A visit a month"], []),
        ({"quota": 2}, ["Rs. 2 a visit"], ["2"]),  # an amount is no count
        ({"earn": {"unit": "points", "points": 5, "per_spend_paise": 10000}}, ["5% CashBack"], []),
        ({"earn": FIVE_X, "cap": {"amount": 1000}}, ["5 points per ₹100"], ["1000"]),
        ({"title": "₹1.5 lakh cover"}, ["cover of Rs 1,50,000"], []),
        ({"title": "5% off"}, ["Rs. 5 off"], ["5"]),
    ],
)
def test_missing_numbers(over, quotes, want):
    assert missing_numbers(over, quotes) == want


DOM, INTL, GUEST = "domestic_airport_lounge", "international_airport_lounge", "lounge_guest_visit"
SPEND = "Lounge access needs spends of Rs. 50,000 in the previous quarter"
MIXED = "8 domestic and 4 international lounge visits a calendar year"


@pytest.mark.parametrize(
    ("lines", "kind", "over"),
    [
        # A count of another benefit, of the other zone or of the other limit.
        (["Lounge access and 8 golf rounds a quarter"], DOM, {"quota": 8, "period": Q}),
        ([MIXED], DOM, {"quota": 4, "period": Y}),
        ([MIXED], INTL, {"quota": 8, "period": Y}),
        ([MIXED], "airport_lounge", {"quota": 8, "period": Y}),
        (["4 rounds of golf and 12 lessons a calendar year"], "golf_round",
         {"quota": 12, "period": Y}),
        (["8 domestic lounge visits a calendar year, 2 a quarter"], DOM, {"quota": 8, "period": Q}),
        (["8 domestic lounge visits a calendar year, 2 a quarter"], DOM,
         {"quota": 8, "period": Y, "quota_limit": {"quota": 8, "period": Q}}),
        # One count for both zones is no count of one of them.
        (["8 domestic and international lounge visits a calendar year"], DOM,
         {"quota": 8, "period": Y}),
        # A number that counts something else: a date, a terminal, a footnote, months, a step.
        (["Domestic lounge visits every quarter from 1 April 2027"], DOM,
         {"quota": 1, "period": Q}),
        (["Domestic lounge visits every quarter at Terminal 2"], DOM, {"quota": 2, "period": Q}),
        (["Domestic lounge visits every quarter\u00b2"], DOM, {"quota": 2, "period": Q}),
        (["Domestic lounge visits a quarter, 3 months after issue"], DOM,
         {"quota": 3, "period": Q}),
        (["Domestic lounge visits a quarter"], DOM, {"quota": 1, "period": Q}),
        (["2 domestic lounge visits a quarter"], DOM,
         {"quota": 2, "period": Q, "title": "Six lounge visits"}),
        # Rupees only.
        (["2 domestic lounge visits a quarter on AED 5,000 spent in the previous quarter"], DOM,
         {"quota": 2, "period": Q, "spend_gate": {**GATE, "threshold_paise": 500000}}),
        (["2 domestic lounge visits a quarter on 5,000 dollars spent in the previous quarter"], DOM,
         {"quota": 2, "period": Q, "spend_gate": {**GATE, "threshold_paise": 500000}}),
        # The period and the gate as printed.
        (["2 domestic lounge visits a quarter"], DOM, {"quota": 2, "period": M}),
        (["2 domestic lounge visits"], DOM, {"quota": 2, "period": M}),
        (["4 domestic lounge visits every half year, reset on 1 January to 31 December"], DOM,
         {"quota": 4, "period": Y}),
        (["4 domestic lounge visits a calendar year", "Fee is due on the card anniversary"], DOM,
         {"quota": 4, "period": "card_anniversary_year"}),
        (["4 domestic lounge visits a year", "Fee is due on the card anniversary",
          "Points lapse each calendar year"], DOM, {"quota": 4, "period": Y}),
        (["4 domestic lounge visits a financial year", "Points lapse each calendar year"], DOM,
         {"quota": 4, "period": Y}),
        ([f"2 domestic lounge visits a quarter. {SPEND}"], DOM, {"quota": 2, "period": Q}),
        (["2 domestic lounge visits a quarter", "Fees and charges", "Other terms", "More terms",
          SPEND], DOM, {"quota": 2, "period": Q}),
        (["2 domestic lounge visits a quarter on Rs. 50,000 in the previous 3 months"], DOM,
         {"quota": 2, "period": Q, "spend_gate": GATE}),
        (["2 domestic lounge visits a quarter, on spends of Rs. 50,000 in the previous quarter,"
          " up to 3 a day"], DOM, {"quota": 2, "period": Q, "spend_gate":
         {"threshold_paise": 5000000, "measured_over": "previous_months", "months": 3}}),
        (["2 domestic lounge visits a quarter on Rs. 50,000 in the previous quarter"], DOM,
         {"quota": 2, "period": Q, "spend_gate": {**GATE, "measured_over": "current_period"}}),
        (["2 domestic lounge visits a quarter on spends of Rs. 50,000"], DOM,
         {"quota": 2, "period": Q, "spend_gate": GATE}),
        # Another card's, or the add-on card's.
        (["Borealis Credit Card: 2 domestic lounge visits a quarter"], DOM,
         {"quota": 2, "period": Q}),
        (["Northwind Aurora Credit Card", "No lounges", "Northwind Borealis Credit Card",
          "Travel", "2 domestic lounge visits a quarter"], DOM, {"quota": 2, "period": Q}),
        (["2 domestic lounge visits a quarter for add-on cardholders"], DOM,
         {"quota": 2, "period": Q}),
        # It has ended.
        (["2 domestic lounge visits a quarter, discontinued from 1 January 2027"], DOM,
         {"quota": 2, "period": Q}),
        (["2 domestic lounge visits a quarter", "Lounge access is discontinued from 1 January 2027"],
         DOM, {"quota": 2, "period": Q}),
        (["2 domestic lounge visits a quarter are no longer available"], DOM,
         {"quota": 2, "period": Q}),
        (["2 domestic lounge visits a quarter. Not applicable on this variant."], DOM,
         {"quota": 2, "period": Q}),
    ],
)  # fmt: skip
def test_a_misread_rule_is_never_published(world, lines, kind, over):
    _, rows = read(world, lines, [rule(kind, lines[-1] if "Travel" in lines else lines[0], **over)])
    reconcile(world.conn, world.run)
    publish(world.conn, world.run, now=datetime(2026, 12, 23, 20, 0, tzinfo=UTC))
    got = world.conn.execute(
        "SELECT value FROM extracted_facts WHERE status = 'published'"
    ).fetchall()
    assert got == [], rows


@pytest.mark.parametrize(
    ("lines", "kind", "over"),
    [
        ([MIXED], DOM, {"quota": 8, "period": Y}),
        ([MIXED], INTL, {"quota": 4, "period": Y}),
        (["Lounge visits a calendar year: Domestic - 8, International - 4"], INTL,
         {"quota": 4, "period": Y}),
        (["8 domestic (max 2 per quarter) and 4 international visits a calendar year to lounges"],
         DOM, {"quota": 8, "period": Y, "quota_limit": {"quota": 2, "period": Q}}),
        (["2 domestic lounge visits per quarter, up to 8 per calendar year"], DOM,
         {"quota": 8, "period": Y, "quota_limit": {"quota": 2, "period": Q}}),
        (["Domestic lounge | 2 visits | per quarter"], DOM, {"quota": 2, "period": Q}),
        (["8 visits a calendar year to domestic and international lounges"], "airport_lounge",
         {"quota": 8, "period": Y}),
        (["2 domestic lounge visits every calendar quarter on spends of INR 50,000 or more in the"
          " preceding calendar quarter"], DOM, {"quota": 2, "period": Q, "spend_gate": GATE}),
        (["2 domestic lounge visits a quarter", "Spend Rs. 1 lakh and get a voucher of Rs. 500"],
         DOM, {"quota": 2, "period": Q}),
        (["Northwind Borealis Credit Card", "Northwind Aurora Credit Card",
          "2 domestic lounge visits a quarter"], DOM, {"quota": 2, "period": Q}),
        (["2 domestic lounge visits a quarter for primary and add-on cardholders"], DOM,
         {"quota": 2, "period": Q}),
        (["Quarterly benefits", "2 domestic lounge visits"], DOM, {"quota": 2, "period": Q}),
        (["1 guest visit to a lounge every month"], GUEST, {"quota": 1, "period": M}),
    ],
)  # fmt: skip
def test_a_rule_read_well_is_published(world, lines, kind, over):
    quote = next(line for line in lines if any(c.isdigit() for c in line))
    _, rows = read(world, lines, [rule(kind, quote, **over)])
    assert [r["status_reason"] for r in rows.values()] == [None]
    assert all(r["citation_verified"] for r in rows.values())


def test_an_ending_with_its_day_closes_the_rule(world):
    line = "2 domestic lounge visits a quarter, discontinued from 1 January 2027"
    fact = {**rule(DOM, line, quota=2, period=Q), "effective_to": "2026-12-31"}
    _, rows = read(world, [line], [fact])
    [row] = rows.values()
    assert row["status_reason"] is None and str(row["effective_to"]) == "2027-01-01"


@pytest.mark.parametrize(
    "bad",
    [
        {**rule(DOM, "x"), "value_json": '{"quota": ' + "9" * 5000 + "}"},
        {**rule(DOM, "x"), "value_json": "[" * 100_000},
        rule(DOM, "2 domestic lounge visits a quarter", quota=2**31, period=Q),
        rule(DOM, "2 domestic lounge visits a quarter", quota=2, period=Q, title="A\0B"),
        rule(DOM, "2 domestic lounge visits a quarter", quota=2, period=Q, title="A\ud800"),
        rule(DOM, "2 domestic lounge\0 visits a quarter", quota=2, period=Q),
        rule(DOM, "2 domestic lounge visits a quarter", quota=2, period=Q, more=["2"] * 6),
        {**rule(DOM, "2 domestic lounge visits a quarter", quota=2, period=Q), "page": 10**12},
        {**rule(DOM, "2 domestic lounge visits a quarter", quota=2, period=Q), "entity_type": []},
        rule(DOM, "2 domestic lounge visits a quarter", quota=2, period=Q, benefit_type=[]),
        rule(DOM, "2 domestic lounge visits a quarter", quota=2, period=Q,
             spend_gate={"threshold_paise": 10**30, "measured_over": "previous_period"}),
    ],
)  # fmt: skip
def test_one_absurd_item_costs_only_itself(world, bad):
    good = rule("golf_round", GOLF, quota=4, period=Y)
    result, rows = read(world, ["2 domestic lounge visits a quarter", GOLF], [bad, good])
    assert result.failed_documents == 0 and result.invalid == 1
    assert list(rows) == [f"{CARD}.golf-round"]


@pytest.mark.parametrize(
    ("line", "bp"),
    [("No hidden charges. Forex mark-up 3.5%", 0), ("5% cashback, forex mark-up 3.5%", 500)],
)
def test_a_markup_is_not_another_percentage(world, line, bp):
    fact = {**MARKUP, "quote": line, "value_json": json.dumps({"rate_bp": bp})}
    _, rows = read(world, [line], [fact])
    [row] = rows.values()
    assert row["citation_verified"] is False


@pytest.mark.parametrize(
    ("n", "quote", "kind", "period", "want"),
    [
        (2, "2 visits a month", DOM, M, True),
        (2, "2 per month", DOM, M, True),
        (8, "8 domestic/4 international visits a year", DOM, Y, True),
        (4, "8 domestic/4 international visits a year", DOM, Y, False),
        (4, "Lounge access: 8 (domestic) and 4 (international)", INTL, Y, True),
        (4, "Lounge access: 8 (domestic) and 4 (international)", DOM, Y, False),
        (8, "Domestic | 8 | International | 4", DOM, Y, True),
        (4, "Domestic | 8 | International | 4", DOM, Y, False),
        (4, "Domestic | 8 | International | 4", INTL, Y, True),
        (2, "2 visits each to domestic and international lounges a quarter", INTL, Q, True),
        (2, "4 lounge visits a year and 2 guest visits", GUEST, Y, True),
        (2, "4 domestic visits a year and 2 guest visits", DOM, Y, False),
        (1, "One complimentary golf game every month", "golf_round", M, True),
        (1, "One of the best golf clubs, every month", "golf_round", M, False),
        (6, "6 (six) visits per calendar year", DOM, Y, True),
        (2, "Get 2 (max.) lounge visits per quarter", DOM, Q, True),
        (12, "12 golf rounds in a year (1 per month)", "golf_round", Y, True),
        (1, "12 golf rounds in a year (1 per month)", "golf_round", M, True),
        (3, "2 visits a quarter on spends in the previous 3 months", DOM, Q, False),
        (2, "Rs. 2 a visit", DOM, Q, False),
        (2, "Visit \u20b92 lounges", DOM, Q, False),
        (2, "1. Lounge\u00b2 access: 4 visits", DOM, Q, False),
        (2, "2 lounge visits to Terminal 3, T2", DOM, Q, True),
        (3, "2 lounge visits to Terminal 3, T2", DOM, Q, False),
    ],
)
def test_which_count_a_line_prints(n, quote, kind, period, want):
    assert counts_printed(n, [quote], kind, period) is want
