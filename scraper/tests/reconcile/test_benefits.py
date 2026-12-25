"""Same benefit under two series ids, wording-only differences, lounge ids, old conflicts."""

from __future__ import annotations

from types import SimpleNamespace

import pytest
from psycopg.types.json import Jsonb

from scraper.reconcile import reconcile
from scraper.reconcile.benefits import engine_value, not_a_benefit, same_benefit, stated_numbers

PRODUCT = "zzb-orbit-credit"


def value(kind="cashback", **over):
    return {
        "product_id": PRODUCT, "benefit_type": kind, "title": "T", "period": "statement_cycle",
        "quota": None, "spend_gate": None, "earn": None, "cap": None, "eligible_categories": [],
        "eligible_merchants": [], "excluded_categories": [], "upi_spend_counts": True,
        "delivery": "statement_credit", "reward_description": None, **over,
    }  # fmt: skip


def earn(bp=100, kind="cashback", **over):
    return value(kind, earn={"unit": "paise", "rate_bp": bp}, **over)


def gate(rupees, kind="milestone_reward", period="calendar_quarter", **over):
    spend_gate = {"threshold_paise": rupees * 100, "measured_over": "current_period"}
    return value(kind, spend_gate=spend_gate, period=period, **over)


def rule(slug, v, doc="a"):
    return SimpleNamespace(entity_id=f"{PRODUCT}.{slug}", value=v, citation_document_sha256=doc)


@pytest.mark.parametrize(
    ("a", "b", "want"),
    [
        # The two pairs of the first production run.
        (("other-spend-cashback", earn()), ("other-spends-cashback", earn(), "b"), "duplicate"),
        (("quarterly-milestone", gate(100000)),
         ("quarterly-spends-milestone", gate(100000), "b"), "duplicate"),
        # One document may have been misread, or the two differ: the owner decides.
        (("quarterly-milestone", gate(100000)),
         ("quarterly-spends-milestone", gate(10000), "b"), "possible"),
        # One name, but another threshold and period, or another rate and scope.
        (("milestone-reward", gate(50000)),
         ("spend-milestone", gate(400000, period="card_anniversary_year"), "b"), "possible"),
        (("cashback", earn()),
         ("cashback-offer", earn(500, eligible_categories=["dining"]), "b"), "possible"),
        # One name and gate, another reward.
        (("milestone", gate(50000, reward_description="Rs 500 voucher")),
         ("spend-milestone", gate(50000, reward_description="Rs 5,000 voucher"), "b"), "possible"),
        # One rate on one scope, but something else the engine reads differs.
        (("international", earn(title="1% international")),
         ("base", earn(title="1% base"), "b"), "possible"),
        (("base", earn()), ("everything-else", earn(cap={"amount": 5}), "b"), "possible"),
        (("base", earn()),
         ("everything-else", earn(excluded_categories=["fuel"]), "b"), "possible"),
        (("base", earn()),
         ("everything-else", earn(period="calendar_month"), "b"), "possible"),
        # Same rate on the same spend, unlike names.
        (("base", earn()), ("everything-else", earn(), "b"), "duplicate"),
        (("base", earn()), ("everything-else", earn(150), "b"), "possible"),
        # One quota series per product and benefit type (catalog rule 4): always asks, but
        # only equal ones are duplicates.
        (("lounge", value("domestic_airport_lounge", quota=2)),
         ("airport-visits", value("domestic_airport_lounge", quota=2)), "duplicate"),
        (("lounge", value("domestic_airport_lounge", quota=1)),
         ("airport-visits", value("domestic_airport_lounge", quota=2)), "possible"),
        (("lounge", value("domestic_airport_lounge", quota=2)),
         ("airport-visits", value("domestic_airport_lounge", quota=2, period="calendar_year")),
         "possible"),
        (("lounge", value("domestic_airport_lounge", quota=2)),
         ("intl-lounge", value("international_airport_lounge", quota=2)), None),
        # One count for both airport kinds stands beside neither of them; unlimited is a count.
        (("lounge", value("airport_lounge", quota=8)),
         ("dom-lounge", value("domestic_airport_lounge", quota=2)), "possible"),
        (("lounge", value("airport_lounge", unlimited=True)),
         ("lounge-visits", value("airport_lounge", quota=2)), "possible"),
        (("lounge", value("airport_lounge", quota=8)),
         ("rail", value("railway_lounge", quota=2)), None),
        # Other counted benefits may be several, but not one of them twice.
        (("golf", value("golf_round", quota=4)),
         ("golf-games", value("golf_round", quota=4), "b"), "duplicate"),
        (("golf", value("golf_round", quota=4)),
         ("green-fees", value("golf_round", quota=6), "b"), "possible"),
        (("golf", value("golf_round", quota=4)), ("green-fees", value("golf_round", quota=6)), None),
        # Covers are told apart by their words.
        (("air-cover", value("insurance_cover", reward_description="Air cover of Rs 1 crore")),
         ("lost-card", value("insurance_cover", reward_description="Lost card cover")), None),
        (("air-cover", value("insurance_cover", reward_description="Air cover of Rs 1 crore")),
         ("accident", value("insurance_cover", reward_description="Rs 1 crore if you fly"), "b"),
         "possible"),
        (("concierge-desk", value("concierge", reward_description="Concierge")),
         ("help", value("concierge", reward_description="A desk to call"), "b"), "possible"),
        # Abroad only, as a key of its own.
        (("forex", earn(500, spend_region="foreign")), ("base", earn(500), "b"), "possible"),
        # Genuinely different benefits of one type.
        (("dining", earn(500, eligible_categories=["dining"])),
         ("fuel", earn(500, eligible_categories=["fuel"]), "b"), None),
        (("partners", earn(500, eligible_merchants=["shop"])), ("other-spends", earn(), "b"), None),
        (("prime", earn(500, eligible_merchants=["shop"])),
         ("non-prime", earn(300, eligible_merchants=["shop"])), None),
        (("milestone-1", gate(50000)), ("milestone-2", gate(100000), "b"), None),
        # Two rewards at one threshold: ask, never withdraw.
        (("voucher", gate(100000)), ("lounge-pass", gate(100000), "b"), "possible"),
        (("fee-waiver", gate(100000, "fee_waiver")),
         ("annual-fee-waiver", gate(90000, "fee_waiver"), "b"), "possible"),
        # One document, one name, two numbers: it describes two benefits.
        (("milestone", gate(50000)), ("spend-milestone", gate(100000)), "possible"),
        (("base", earn()), ("base-rewards", earn(kind="reward_rate"), "b"), None),
        (("welcome-voucher", value("welcome_benefit")),
         ("joining-points", value("welcome_benefit"), "b"), None),
    ],
)  # fmt: skip
def test_same_benefit(a, b, want):
    assert same_benefit(rule(*a), rule(*b)) == want
    assert same_benefit(rule(*b), rule(*a)) == want


def test_versions_of_one_series_and_other_products_are_not_duplicates():
    assert same_benefit(rule("base", earn()), rule("base", earn(200))) is None
    other = rule("base-cashback", {**earn(), "product_id": "another"})
    assert same_benefit(rule("base", earn()), other) is None


def test_engine_value_ignores_wording_and_list_order_only():
    a = earn(eligible_categories=["fuel", "dining"], title="One", reward_description="x")
    b = earn(eligible_categories=["dining", "fuel"], title="Two")
    assert engine_value("benefit_rule", a) == engine_value("benefit_rule", b)
    assert engine_value("benefit_rule", a) != engine_value(
        "benefit_rule", {**a, "cap": {"amount": 1}}
    )
    assert engine_value("issuer", 20) == 20
    golf = value("golf_round", quota=4)
    noted = {**golf, "note": "Book ahead", "more_quotes": [{"page": 1, "quote": "4"}]}
    assert engine_value("benefit_rule", golf) == engine_value("benefit_rule", noted)
    assert engine_value("benefit_rule", golf) != engine_value(
        "benefit_rule", {**golf, "quota_limit": {"quota": 1, "period": "calendar_month"}}
    )


@pytest.mark.parametrize(
    ("a", "b", "same"),
    [
        ("Rs 500 voucher", "Voucher worth ₹500", True),
        ("Rs 1.5 lakh", "INR 1,50,000/-", True),
        ("Rs.10k", "10,000 rupees", True),
        ("2 crore", "20000000", True),
        ("5% back", "5 percent cashback", True),
        ("Rs 500 voucher", "Rs 5,000 voucher", False),
        ("Rs 500", "500 points", False),
        ("5%", "5", False),
        ("$100", "Rs 100", False),
        ("2 ₹500 vouchers", "2 vouchers of Rs500", True),
        ("1 voucher", "A voucher", False),
        ("Lounge pass", None, True),
    ],
)
def test_stated_numbers(a, b, same):
    assert (stated_numbers(a) == stated_numbers(b)) is same


def test_numbers_in_text_count_only_without_earn_and_quota():
    def equal(make, **kw):
        a, b = (make(reward_description=t, **kw) for t in ("Rs 500 off", "Rs 5,000 off"))
        return engine_value("benefit_rule", a) == engine_value("benefit_rule", b)

    assert equal(earn)
    assert equal(value, quota=2)
    assert not equal(value)
    a, b = (gate(1000, title=t) for t in ("Rs 500 voucher", "Rs 5,000 voucher"))
    assert engine_value("benefit_rule", a) != engine_value("benefit_rule", b)


CATEGORIES = frozenset({"dining", "travel", "fuel", "rent"})


def points(n=1, per=10000, title="1% CashBack on other spends", **over):
    return value(
        earn={"unit": "points", "points": n, "per_spend_paise": per}, title=title, **over
    )  # fmt: skip


def test_one_cashback_stated_in_percent_and_in_points_is_one_benefit():
    # As two documents of one bank gave it: 1% capped at Rs 1,000 with exclusions, and
    # 1 point per Rs 100 capped at 1,000 points on every category but the excluded ones.
    a = earn(cap={"amount": 100000}, excluded_categories=["fuel", "rent"])
    b = points(
        cap={"amount": 1000},
        eligible_categories=["dining", "travel"],
        excluded_categories=["rent", "fuel"],
    )
    pair = rule("other-spend-cashback", a), rule("other-spends-cashback", b, "b")
    assert same_benefit(*pair, CATEGORIES) == "duplicate"
    assert same_benefit(*reversed(pair), CATEGORIES) == "duplicate"
    # Without the category list nothing says that the two scopes are equal.
    assert same_benefit(*pair) == "possible"
    short = rule("other-spends-cashback", {**b, "eligible_categories": ["dining"]}, "b")
    assert same_benefit(pair[0], short, CATEGORIES) == "possible"


@pytest.mark.parametrize(
    "b",
    [
        points(title="CashBack on other spends"),  # no percentage: a point's worth is unknown
        points(4),  # 4 points per Rs 100 is 1%: a point is worth 25 paise
        points(cap={"amount": 500}),
    ],
)
def test_points_are_rupees_only_when_the_rule_says_so(b):
    a = rule("other-spend-cashback", earn())
    assert same_benefit(a, rule("other-spends-cashback", b, "b"), CATEGORIES) == "possible"


REWARD_POINTS = {"delivery": "reward_points"}


@pytest.mark.parametrize(
    ("v", "want"),
    [
        # As published in the second production snapshot.
        (value("other", title="No reward points on rent", excluded_categories=["rent"],
               reward_description="No reward points will be provided for transactions falling"
               " under the Rent category.", **REWARD_POINTS), "exclusion_only"),
        (value("other", title="CashPoints for UPI purchases", reward_description="Cardholders can"
               " earn CashPoints for UPI purchases made using the credit card.", **REWARD_POINTS),
         "no_rate_stated"),
        (gate(100000, title="Quarterly net-spend milestone"), "no_reward_stated"),
        # Exclusions in other words, with a number, or with a category the catalog lacks.
        (value("other", title="Fuel", reward_description="Reward points are not earned on fuel"
               " above Rs 5,000.", **REWARD_POINTS), "exclusion_only"),
        (value("other", title="EMI", reward_description="EMI spends are not eligible for"
               " cashback"), "exclusion_only"),
        (value("other", title="Wallet loads excluded from reward points",
               reward_description="Wallet loads"), "exclusion_only"),
        (gate(50000, "other", title="No bonus points on utilities"), "exclusion_only"),
        (value("other", title="Rent", excluded_categories=["rent"]), "exclusion_only"),
        (value("welcome_benefit", title="Welcome gift"), "no_reward_stated"),
        # Benefits.
        (earn(excluded_categories=["rent"]), None),
        (value("domestic_airport_lounge", quota=2), None),
        (value("airport_lounge", unlimited=True), None),
        (value("concierge", reward_description="Concierge service"), None),
        (gate(100000, reward_description="Gift voucher"), None),
        (gate(100000, reward_description="Gift voucher. Reward points are not earned on rent",
              excluded_categories=["rent"]), None),
        (gate(100000, "fee_waiver", title="Renewal fee waiver"), None),
        (value("welcome_benefit", reward_description="1,000 reward points"), None),
        (value("other", title="Accident cover", reward_description="Air accident cover of"
               " Rs 50 lakh"), None),
        (value("other", title="Concierge", reward_description="Round-the-clock concierge"), None),
        (value("other", title="Zero forex markup", reward_description="No forex markup on spends"
               " abroad"), None),
        (value("other", title="Birthday points", reward_description="500 bonus points in the"
               " birthday month. No reward points on rent.", **REWARD_POINTS), None),
        (value("other", title="No fee on reward points redemption",
               reward_description="Redemption fee waived, normally Rs 99"), None),
        # The title alone names the reward.
        (gate(400000, title="10,000 bonus points on spends of Rs 4 lakh"), None),
        (value("welcome_benefit", title="Rs 500 Amazon voucher on joining"), None),
        (value("other", title="Concierge"), None),
        # An exclusion in one clause does not undo what another clause gives.
        (value("other", title="Fuel surcharge waiver", excluded_categories=["fuel"],
               reward_description="Fuel surcharge waived at all pumps, and no reward points on"
               " fuel"), None),
        (value("other", title="Free Swiggy One membership", reward_description="Membership for 3"
               " months, points not applicable"), None),
        (gate(100000, "fee_waiver", title="Fee waiver (no reward points on rent)"), None),
        # Exclusions beside something given, and rewards given without a number.
        (value("other", title="Purchase protection", excluded_categories=["jewellery"],
               reward_description="Protection for purchases against theft and fire"), None),
        (value("other", title="Birthday benefit", reward_description="Double reward points on"
               " your birthday", **REWARD_POINTS), None),
        (value("other", title="Points transfer", reward_description="Transfer reward points to"
               " airline partners", **REWARD_POINTS), None),
        (value("other", title="Never expiring rewards", reward_description="Points you earn have"
               " no expiry", **REWARD_POINTS), None),
        (value("other", title="Meet and assist", reward_description="Airport meet and assist,"
               " cashback is not applicable"), None),
        (value("other", title="Exclusions", reward_description="Rent, fuel, tax payments do not"
               " earn reward points"), "exclusion_only"),
        (value("other", title="Rent", excluded_categories=["rent"], reward_description="Rent"
               " payments don\u2019t earn any rewards"), "exclusion_only"),
    ],
)  # fmt: skip
def test_not_a_benefit(v, want):
    assert not_a_benefit(v) == want


# --- against Postgres --------------------------------------------------------


def add_rule(world, run, slug, v, **kw):
    return world.fact(
        run, v, entity_type="benefit_rule", entity_id=f"{PRODUCT}.{slug}", field="rule", **kw
    )


def add_listing(world, run, *, terminal="T3", zone="domestic", legacy=True, **kw):
    v = {"name": "ZZ Lounge", "location_code": "DEL", "terminal": terminal, "kind": "airport",
         "zone": zone, "city": kw.pop("city", "New Delhi")}  # fmt: skip
    place = "DEL" if legacy else f"DEL/{terminal}/{zone}"
    return world.fact(
        run, v, entity_type="lounge_listing", field="listing",
        entity_id=f"{world.programme}:{place}:zz lounge", **kw,
    )  # fmt: skip


def hold(world, run, a, b):
    """The same_tier_disagrees conflicts the first production run opened."""
    for x, y in ((a, b), (b, a)):
        world.conn.execute(
            "UPDATE extracted_facts SET status = 'conflict',"
            " status_reason = 'same_tier_disagrees' WHERE id = %s", (x,),
        )  # fmt: skip
        world.conn.execute(
            "INSERT INTO conflicts (run_id, fact_id, existing_fact_id, kind)"
            " VALUES (%s, %s, %s, 'same_tier_disagrees')", (run.id, x, y),
        )  # fmt: skip
    world.conn.commit()


def status(world, fact_id):
    row = world.row("extracted_facts", fact_id)
    return row["status"], row["status_reason"]


pg = pytest.mark.db


@pg
def test_new_series_of_a_published_benefit_goes_to_review(world):
    run = world.run()
    known = add_rule(world, run, "other-spend-cashback", earn(), status="published")
    copy = add_rule(world, run, "other-spends-cashback", earn(), doc=world.add_document("b"))
    dining = add_rule(world, run, "dining", earn(500, eligible_categories=["dining"]))
    result = reconcile(world.conn, run)
    assert (result.duplicate_benefits, result.auto_publishable) == (1, 1)
    assert status(world, copy) == ("conflict", "duplicate_benefit")
    assert status(world, dining) == ("staging", None)
    [conflict] = world.rows("SELECT * FROM conflicts")
    assert (conflict["kind"], conflict["existing_fact_id"]) == ("needs_review", known)
    assert conflict["detail"].startswith("duplicate_benefit: series zzb-orbit-credit.other-spends")


@pg
def test_two_new_series_of_one_benefit_publish_once(world):
    run = world.run()
    first = add_rule(world, run, "lounge", value("domestic_airport_lounge", quota=2))
    second = add_rule(world, run, "airport-visits", value("domestic_airport_lounge", quota=2))
    reconcile(world.conn, run)
    assert status(world, first) == ("staging", None)
    assert status(world, second) == ("conflict", "duplicate_benefit")


@pg
def test_new_value_of_a_published_series_is_not_a_duplicate(world):
    run = world.run()
    add_rule(world, run, "base", earn(), status="published")
    changed = add_rule(world, run, "base", earn(200))
    reconcile(world.conn, run)
    assert status(world, changed) == ("staging", None)


@pg
def test_wording_never_makes_a_conflict(world):
    run = world.run()
    one = add_rule(world, run, "base", earn(title="One"))
    two = add_rule(world, run, "base", earn(title="Two"))
    page = add_rule(world, run, "base", earn(title="Page"), tier=2)
    result = reconcile(world.conn, run)
    assert result.conflicts == 0
    # Both tier 1 facts publish in order, so the newer wording stands.
    assert status(world, one) == status(world, two) == ("staging", None)
    assert status(world, page) == ("rejected", "wording_only")


@pg
def test_a_named_reward_is_not_only_other_words_for_an_unnamed_one(world):
    run = world.run()
    unnamed = gate(100000, title="Quarterly spend milestone")
    known = add_rule(world, run, "milestone", unnamed, status="published")
    named = {**unnamed, "reward_description": "Gift voucher"}
    page = add_rule(world, run, "milestone", named, tier=2)
    reconcile(world.conn, run)
    assert status(world, page) == ("conflict", "lower_tier_disagrees")
    [conflict] = world.rows("SELECT * FROM conflicts")
    assert conflict["existing_fact_id"] == known


def reward(text):
    return gate(100000, reward_description=text)


@pg
def test_held_facts_with_different_reward_amounts_stay_with_the_owner(world):
    run = world.run()
    a = add_rule(world, run, "milestone", reward("Rs 500 voucher"))
    b = add_rule(world, run, "milestone", reward("Rs 5,000 voucher"))
    hold(world, run, a, b)
    result = reconcile(world.conn, run)
    assert (result.released_conflicts, result.auto_publishable) == (0, 0)
    assert status(world, a) == status(world, b) == ("conflict", "same_tier_disagrees")


@pg
def test_a_tier_2_reward_amount_that_differs_is_a_conflict(world):
    run = world.run()
    add_rule(world, run, "milestone", reward("Rs 500 voucher"), status="published")
    changed = add_rule(world, run, "milestone", reward("Rs 5,000 voucher"), tier=2)
    same = add_rule(world, run, "milestone", reward("Voucher of ₹500"), tier=2,
                    doc=world.add_document("b"))  # fmt: skip
    reconcile(world.conn, run)
    assert status(world, changed) == ("conflict", "lower_tier_disagrees")
    assert status(world, same) == ("rejected", "wording_only")


@pg
def test_a_new_version_never_makes_a_second_quota_series(world):
    run = world.run()
    add_rule(world, run, "lounge", value("domestic_airport_lounge", quota=2), status="published")
    intl = value("international_airport_lounge", quota=4)
    add_rule(world, run, "intl-lounge", intl, status="published")
    ok = add_rule(world, run, "lounge", value("domestic_airport_lounge", quota=3))
    mistyped = add_rule(world, run, "intl-lounge", value("domestic_airport_lounge", quota=4))
    reconcile(world.conn, run)
    assert status(world, ok) == ("staging", None)
    assert status(world, mistyped) == ("conflict", "duplicate_benefit")


@pg
def test_only_the_newest_of_tier_2_repeats_asks_the_owner(world):
    run = world.run()
    old = add_rule(world, run, "base", earn(title="One"), tier=2)
    new = add_rule(world, run, "base", earn(title="Two"), tier=2)
    reconcile(world.conn, run)
    assert status(world, old) == ("rejected", "wording_only")
    assert status(world, new) == ("conflict", "needs_review")


@pg
def test_engine_fields_still_conflict(world):
    run = world.run()
    ids = [add_rule(world, run, "base", earn(bp)) for bp in (100, 150)]
    reconcile(world.conn, run)
    assert [status(world, i)[1] for i in ids] == ["same_tier_disagrees"] * 2


@pg
def test_old_lounge_ids_get_terminal_and_zone_and_false_conflicts_are_released(world):
    run = world.run()
    dom = add_listing(world, run, zone="domestic")
    intl = add_listing(world, run, zone="international")
    hold(world, run, dom, intl)
    published = add_listing(world, run, terminal="Terminal 1", status="published")
    result = reconcile(world.conn, run)
    assert (result.rekeyed_lounges, result.released_conflicts) == (3, 2)
    assert status(world, dom) == status(world, intl) == ("staging", None)
    ids = [world.row("extracted_facts", i)["entity_id"] for i in (dom, intl, published)]
    assert ids == [
        "zz-lounge-club:DEL/T3/domestic:zz lounge",
        "zz-lounge-club:DEL/T3/international:zz lounge",
        "zz-lounge-club:DEL/T1/domestic:zz lounge",
    ]
    closed = world.rows("SELECT status, resolution_note FROM conflicts")
    assert {c["status"] for c in closed} == {"resolved"}
    assert all("Closed by the scraper" in c["resolution_note"] for c in closed)
    again = reconcile(world.conn, run)
    assert (again.rekeyed_lounges, again.released_conflicts) == (0, 0)


@pg
def test_a_listing_extracted_again_matches_the_published_one(world):
    run = world.run()
    add_listing(world, run, status="published")
    again = add_listing(world, run, legacy=False)
    reconcile(world.conn, run)
    assert status(world, again) == ("rejected", "unchanged")


@pg
def test_real_and_owner_settled_disagreements_are_not_released(world):
    run = world.run()
    a = add_rule(world, run, "base", earn(title="One"))
    b = add_rule(world, run, "base", earn(title="Two"))
    hold(world, run, a, b)
    c = add_rule(world, run, "base", earn(200), status="conflict")
    # a and b agree with each other but not with c, which waits too.
    assert reconcile(world.conn, run).released_conflicts == 0
    # The owner publishes c. What is left of the disagreement stays the owner's too.
    world.conn.execute(
        "UPDATE extracted_facts SET status = 'published', review_decision = 'approved',"
        " reviewed_at = now(), published_at = now(), value = %s WHERE id = %s",
        (Jsonb(earn(title="Three")), c),
    )
    world.conn.commit()
    assert reconcile(world.conn, run).released_conflicts == 0
    assert status(world, a) == status(world, b) == ("conflict", "same_tier_disagrees")
