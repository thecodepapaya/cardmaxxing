"""Published rules that give the cardholder nothing are in no snapshot (catalog-schema.md 3)."""

from __future__ import annotations

import json
from datetime import UTC, date, datetime, timedelta

import pytest

from scraper.core.models import summarise_result
from scraper.publish import build_snapshot, publish, rollback_snapshot, snapshot
from scraper.publish.released import released_app_problems
from scraper.reconcile import reconcile

pytestmark = pytest.mark.db

NIGHT = date(2026, 12, 24)
NOW = datetime(2026, 12, 23, 21, 30, tzinfo=UTC)
KEY_ID = "test-2026-01"
CARD = "zzb-orbit-credit"


def rule(**over):
    return {
        "product_id": CARD, "benefit_type": "other", "title": "T", "period": "statement_cycle",
        "quota": None, "spend_gate": None, "earn": None, "cap": None, "eligible_categories": [],
        "eligible_merchants": [], "excluded_categories": [], "upi_spend_counts": False,
        "delivery": "reward_points", "reward_description": None, **over,
    }  # fmt: skip


def no_points(category):
    return rule(
        title=f"No reward points on {category}",
        reward_description=f"No reward points are provided for {category} transactions.",
        excluded_categories=[category],
    )


GATE = {"threshold_paise": 10000000, "measured_over": "current_period"}
MILESTONE = rule(
    benefit_type="milestone_reward", title="Quarterly net-spend milestone",
    period="calendar_quarter", delivery="voucher", spend_gate=GATE,
)  # fmt: skip
# The shapes of the second production snapshot.
NOTHING = {
    "no-rewards-rent": no_points("rent"),
    "no-rewards-fuel": no_points("fuel"),
    "cashpoints-for-upi": rule(
        title="CashPoints for UPI purchases",
        reward_description="Cardholders can earn CashPoints for UPI purchases.",
    ),
    "quarterly-milestone": MILESTONE,
}
VOUCHER = {**MILESTONE, "reward_description": "Gift voucher worth Rs. 1000."}


def add(world, run, slug, value, **kw):
    return world.fact(
        run, value, entity_type="benefit_rule", entity_id=f"{CARD}.{slug}", field="rule", **kw
    )


def build(world, signing_key, day):
    run, now = world.run(NIGHT + timedelta(days=day)), NOW + timedelta(days=day)
    reconcile(world.conn, run)
    publish(world.conn, run, now=now)
    return build_snapshot(world.conn, run, signing_key=signing_key, now=now, key_id=KEY_ID)


def latest(world):
    [row] = world.rows("SELECT content FROM catalog_snapshots ORDER BY version DESC LIMIT 1")
    return json.loads(bytes(row["content"]))


@pytest.fixture
def old_snapshot(world, signing_key, monkeypatch):
    """Version 1 as an earlier scraper built it, with the empty rules in it."""
    run = world.run(NIGHT)
    ids = {slug: add(world, run, slug, v, status="published") for slug, v in NOTHING.items()}
    world.conn.commit()
    with monkeypatch.context() as m:
        m.setattr(snapshot, "not_a_benefit", lambda rule: None)
        assert build(world, signing_key, 0).version == 1
    assert len(latest(world)["benefit_rules"]) == len(NOTHING)
    return ids


def test_the_next_build_drops_them_with_nothing_else_new(world, signing_key, old_snapshot):
    result = build(world, signing_key, 1)
    assert result.version == 2
    assert summarise_result(result)["not_benefits"] == len(NOTHING)
    doc = latest(world)
    assert doc["benefit_rules"] == []
    assert released_app_problems(doc) == []

    # The card stays, cited as before, though these rules were all that is known of it.
    [card] = [p for p in doc["products"] if p["id"] == CARD]
    assert card["citations"]

    entries = {e["id"]: e for e in doc["changelog"]}
    assert len(entries) == len(NOTHING)
    rent = entries[f"{CARD}.no-rewards-rent.v{old_snapshot['no-rewards-rent']}"]
    assert (rent["op"], rent["reason"]) == ("remove", "correction")
    assert rent["summary"].endswith("Not a benefit: it says only what earns nothing.")
    assert rent["citation"]["quote"]

    # Once is enough.
    assert build(world, signing_key, 2) is None


def test_a_rollback_still_holds(world, signing_key, old_snapshot):
    build(world, signing_key, 1)
    rollback_snapshot(
        world.conn, to_version=1, reason="test", signing_key=signing_key,
        now=NOW + timedelta(days=1), key_id=KEY_ID,
    )  # fmt: skip
    assert build(world, signing_key, 2) is None


def test_a_real_benefit_is_not_held_as_the_duplicate_of_an_empty_one(
    world, signing_key, old_snapshot
):
    run = world.run(NIGHT + timedelta(days=1))
    add(world, run, "quarterly-spends-milestone", VOUCHER, doc=world.add_document("another one"))
    world.conn.commit()
    build(world, signing_key, 1)
    assert [r["series"] for r in latest(world)["benefit_rules"]] == [
        f"{CARD}.quarterly-spends-milestone"
    ]


def test_the_owner_cannot_approve_one_into_a_snapshot(world, signing_key):
    run = world.run(NIGHT)
    add(world, run, "no-rewards-rent", no_points("rent"), review_decision="approved")
    add(world, run, "milestone", VOUCHER)
    world.conn.commit()
    build(world, signing_key, 0)
    assert [r["series"] for r in latest(world)["benefit_rules"]] == [f"{CARD}.milestone"]
