"""Published duplicates of one benefit are taken back, recorded, and gone from the snapshot."""

from __future__ import annotations

import json
from datetime import UTC, date, datetime, timedelta

import pytest

from scraper.publish import build_snapshot, publish
from scraper.reconcile import reconcile

pytestmark = pytest.mark.db

NIGHT = date(2026, 12, 24)
NOW = datetime(2026, 12, 23, 21, 30, tzinfo=UTC)
KEY_ID = "test-2026-01"
PRODUCT = "zzb-orbit-credit"


def rule(**over):
    return {
        "product_id": PRODUCT, "benefit_type": "cashback", "title": "1% on other spends",
        "period": "statement_cycle", "quota": None, "spend_gate": None,
        "earn": {"unit": "paise", "rate_bp": 100}, "cap": None, "eligible_categories": [],
        "eligible_merchants": [], "excluded_categories": [], "upi_spend_counts": True,
        "delivery": "statement_credit", "reward_description": None, **over,
    }  # fmt: skip


MILESTONE = rule(
    benefit_type="milestone_reward", title="Quarterly milestone", period="calendar_quarter",
    earn=None, spend_gate={"threshold_paise": 10000000, "measured_over": "current_period"},
    reward_description="A gift voucher",
)  # fmt: skip


def night(world, signing_key, day):
    run = world.run(NIGHT + timedelta(days=day))
    now = NOW + timedelta(days=day)
    reconcile(world.conn, run)
    result = publish(world.conn, run, now=now)
    snap = build_snapshot(world.conn, run, signing_key=signing_key, now=now, key_id=KEY_ID)
    return result, snap


def latest(world):
    [row] = world.rows("SELECT content FROM catalog_snapshots ORDER BY version DESC LIMIT 1")
    return json.loads(bytes(row["content"]))


def series(doc):
    return [r["series"].removeprefix(f"{PRODUCT}.") for r in doc["benefit_rules"]]


@pytest.fixture
def production(world, signing_key):
    """Snapshot v1 as the first production run left it: two benefits published twice."""
    run = world.run(NIGHT)
    other_doc = world.add_document("another tier 1 document")
    ids = {}
    for slug, value, doc in (
        ("other-spend-cashback", rule(), None),
        ("quarterly-milestone", MILESTONE, None),
        ("other-spends-cashback", rule(title="Other spends"), other_doc),
        ("quarterly-spends-milestone", MILESTONE, other_doc),
        ("dining", rule(eligible_categories=["dining"]), other_doc),
    ):
        ids[slug] = world.fact(
            run, value, entity_type="benefit_rule", entity_id=f"{PRODUCT}.{slug}", field="rule",
            doc=doc, status="published",
        )  # fmt: skip
        world.conn.execute(
            "INSERT INTO change_ledger (night, run_id, change_kind, reason, entity_type, entity_id,"
            " field, new_value, fact_id, source_id, tier, citation_document_sha256, citation_quote)"
            " SELECT %s, run_id, 'added', 'auto_publish_tier1', entity_type, entity_id, field,"
            " value, id, source_id, tier, citation_document_sha256, citation_quote"
            " FROM extracted_facts WHERE id = %s",
            (NIGHT, ids[slug]),
        )
    world.conn.commit()
    snap = build_snapshot(world.conn, run, signing_key=signing_key, now=NOW, key_id=KEY_ID)
    assert snap.version == 1 and len(latest(world)["benefit_rules"]) == 5
    return ids


def test_next_run_withdraws_the_later_duplicates(world, signing_key, production):
    result, snap = night(world, signing_key, 1)
    assert (result.withdrawn, result.published) == (2, 0)
    assert snap.version == 2
    doc = latest(world)
    assert doc["previous_version"] == 1
    assert series(doc) == ["dining", "other-spend-cashback", "quarterly-milestone"]

    gone = production["other-spends-cashback"]
    fact = world.row("extracted_facts", gone)
    assert (fact["status"], fact["status_reason"]) == ("conflict", "duplicate_benefit")
    [ledger] = world.rows("SELECT * FROM change_ledger WHERE change_kind = 'withdrawn'"
                          " AND fact_id = %s", (gone,))  # fmt: skip
    assert ledger["reason"] == "duplicate_benefit" and ledger["snapshot_version"] == 2
    assert ledger["old_value"] == fact["value"] and ledger["new_value"] is None
    assert f"fact {production['other-spend-cashback']}" in ledger["note"]
    [conflict] = world.rows("SELECT * FROM conflicts WHERE fact_id = %s", (gone,))
    assert (conflict["kind"], conflict["status"]) == ("needs_review", "open")
    assert conflict["existing_fact_id"] == production["other-spend-cashback"]
    [entry] = [e for e in doc["changelog"] if e["id"].endswith(f"other-spends-cashback.v{gone}")]
    assert (entry["op"], entry["reason"]) == ("remove", "correction")

    # Once is enough.
    result, snap = night(world, signing_key, 2)
    assert result.withdrawn == 0 and snap is None


def test_one_cashback_in_percent_and_in_points(world, signing_key):
    run = world.run(NIGHT)
    categories = [r["id"] for r in world.rows("SELECT id FROM spend_categories")]
    percent = rule(cap={"amount": 100000}, excluded_categories=["fuel", "rent"])
    in_points = rule(
        earn={"unit": "points", "points": 1, "per_spend_paise": 10000}, cap={"amount": 1000},
        eligible_categories=[c for c in categories if c not in ("fuel", "rent")],
        excluded_categories=["fuel", "rent"],
    )  # fmt: skip
    for slug, value in (("other-spend-cashback", percent), ("other-spends-cashback", in_points)):
        world.fact(
            run, value, entity_type="benefit_rule", entity_id=f"{PRODUCT}.{slug}", field="rule",
            status="published",
        )  # fmt: skip
    world.conn.commit()
    result, _ = night(world, signing_key, 0)
    assert result.withdrawn == 1
    assert series(latest(world)) == ["other-spend-cashback"]


@pytest.mark.parametrize(
    ("a", "b"),
    [
        (("milestone-reward", {"spend_gate": {"threshold_paise": 5000000,
                                              "measured_over": "current_period"}}),
         ("spend-milestone", {"spend_gate": {"threshold_paise": 40000000,
                                             "measured_over": "current_period"},
                              "period": "card_anniversary_year"})),
        (("milestone", {"reward_description": "Rs 500 voucher"}),
         ("spend-milestone", {"reward_description": "Rs 5,000 voucher"})),
        (("cashback", rule()),
         ("cashback-offer", rule(earn={"unit": "paise", "rate_bp": 500},
                                 eligible_categories=["dining"]))),
        (("international", rule(title="1% international")), ("base", rule(title="1% base"))),
        (("base", rule()), ("everything-else", rule(cap={"amount": 100000}))),
    ],
)  # fmt: skip
def test_published_rules_that_differ_are_left_alone(world, a, b):
    run = world.run(NIGHT)
    for slug, v in (a, b):
        world.fact(
            run, {**MILESTONE, **v}, entity_type="benefit_rule", entity_id=f"{PRODUCT}.{slug}",
            field="rule", status="published",
        )  # fmt: skip
    assert publish(world.conn, run, now=NOW).withdrawn == 0


@pytest.mark.parametrize(("decision", "back"), [("approved", True), ("rejected", False)])
def test_the_owner_has_the_last_word(world, signing_key, production, decision, back):
    night(world, signing_key, 1)
    gone = production["other-spends-cashback"]
    world.conn.execute(
        "UPDATE extracted_facts SET review_decision = %s, reviewed_at = now() WHERE id = %s",
        (decision, gone),
    )
    world.conn.commit()
    result, _ = night(world, signing_key, 2)
    assert result.published == int(back)
    assert night(world, signing_key, 3)[0].withdrawn == 0
    assert ("other-spends-cashback" in series(latest(world))) is back


def test_a_past_period_is_history(world, signing_key):
    run = world.run(NIGHT)
    for slug, end in (("base", None), ("base-spends", date(2026, 1, 1))):
        world.fact(
            run, rule(), entity_type="benefit_rule", entity_id=f"{PRODUCT}.{slug}", field="rule",
            effective_to=end, status="published",
        )  # fmt: skip
    assert publish(world.conn, run, now=NOW).withdrawn == 0
