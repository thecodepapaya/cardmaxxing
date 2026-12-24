"""Same benefit under two series ids, wording-only differences, lounge ids, old conflicts."""

from __future__ import annotations

from types import SimpleNamespace

import pytest
from psycopg.types.json import Jsonb

from scraper.reconcile import reconcile
from scraper.reconcile.benefits import engine_value, same_benefit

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


def gate(rupees, kind="milestone_reward", **over):
    spend_gate = {"threshold_paise": rupees * 100, "measured_over": "current_period"}
    return value(kind, spend_gate=spend_gate, period="calendar_quarter", **over)


def rule(slug, v, doc="a"):
    return SimpleNamespace(entity_id=f"{PRODUCT}.{slug}", value=v, citation_document_sha256=doc)


@pytest.mark.parametrize(
    ("a", "b", "want"),
    [
        # The two pairs of the first production run.
        (("other-spend-cashback", earn()), ("other-spends-cashback", earn(), "b"), "duplicate"),
        (("quarterly-milestone", gate(100000)),
         ("quarterly-spends-milestone", gate(100000), "b"), "duplicate"),
        # ... also when one document was misread.
        (("quarterly-milestone", gate(100000)),
         ("quarterly-spends-milestone", gate(10000), "b"), "duplicate"),
        # Same rate on the same spend, unlike names.
        (("base", earn()), ("everything-else", earn(), "b"), "duplicate"),
        (("base", earn()), ("everything-else", earn(150), "b"), "possible"),
        # One quota series per product and benefit type (catalog rule 4).
        (("lounge", value("domestic_airport_lounge", quota=1)),
         ("airport-visits", value("domestic_airport_lounge", quota=2)), "duplicate"),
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
