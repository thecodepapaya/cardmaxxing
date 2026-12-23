"""Publish stage: precedence on dates, dated successors, ledger rows, review decisions."""

from __future__ import annotations

from datetime import UTC, date, datetime

import pytest

from scraper.core.models import ExtractedFactRow
from scraper.publish import publish
from scraper.publish.facts import plan_publication
from scraper.reconcile import reconcile

NIGHT = date(2026, 12, 23)
NOW = datetime(2026, 12, 22, 21, 30, tzinfo=UTC)


def fact(id_: int, value: object, f: date | None = None, t: date | None = None) -> ExtractedFactRow:
    return ExtractedFactRow(
        id=id_, run_id=1, entity_type="issuer", entity_id="zzb", field="typical_grace_days",
        value=value, source_id=1, tier=1, effective_from=f, effective_to=t,
        citation_document_sha256="0" * 64, citation_page=None, citation_quote="q",
        citation_verified=True, status="published", status_reason=None, review_decision=None,
        reviewed_at=None, review_note=None, published_at=NOW, superseded_by=None,
        created_at=NOW, updated_at=NOW,
    )  # fmt: skip


# ---------------------------------------------------------------------------
# plan_publication (pure)
# ---------------------------------------------------------------------------


def test_plan_added_when_nothing_published() -> None:
    plan = plan_publication(fact(1, 18), [], NIGHT)
    assert (plan.action, plan.change_kind, plan.effective_from) == ("publish", "added", None)


def test_plan_same_start_supersedes() -> None:
    p = fact(9, 18)
    plan = plan_publication(fact(1, 20), [p], NIGHT)
    assert (plan.change_kind, plan.supersede, plan.previous_fact_id) == ("corrected", (9,), 9)


def test_plan_undated_change_starts_tonight_and_ends_the_old_value() -> None:
    p = fact(9, 18, f=date(2025, 4, 1))
    plan = plan_publication(fact(1, 20), [p], NIGHT)
    assert plan.change_kind == "changed"
    assert (plan.effective_from, plan.effective_to) == (NIGHT, None)
    assert plan.trim == ((9, NIGHT),)


def test_plan_future_dated_change_becomes_a_successor() -> None:
    p = fact(9, 2, f=date(2025, 4, 1))
    plan = plan_publication(fact(1, 1, f=date(2027, 1, 1)), [p], NIGHT)
    assert plan.change_kind == "changed"
    assert plan.trim == ((9, date(2027, 1, 1)),)
    assert plan.supersede == ()
    assert (plan.effective_from, plan.effective_to) == (date(2027, 1, 1), None)


def test_plan_current_value_yields_to_a_known_future_successor() -> None:
    current = fact(9, 2, f=date(2025, 4, 1), t=date(2027, 1, 1))
    successor = fact(10, 1, f=date(2027, 1, 1))
    plan = plan_publication(fact(1, 3), [current, successor], NIGHT)
    assert (plan.effective_from, plan.effective_to) == (NIGHT, date(2027, 1, 1))
    assert plan.trim == ((9, NIGHT),)


def test_plan_backdated_fact_before_a_later_version() -> None:
    later = fact(10, 1, f=date(2027, 1, 1))
    plan = plan_publication(fact(1, 3, f=date(2026, 1, 1)), [later], NIGHT)
    assert (plan.effective_from, plan.effective_to) == (date(2026, 1, 1), date(2027, 1, 1))
    assert plan.previous_fact_id == 10
    assert plan.trim == () and plan.supersede == ()


def test_plan_bounded_fact_inside_a_published_period_would_split_it() -> None:
    p = fact(9, 2, f=date(2025, 1, 1))
    plan = plan_publication(fact(1, 5, f=date(2026, 6, 1), t=date(2026, 7, 1)), [p], NIGHT)
    assert plan.action == "split"


def test_plan_undated_fact_ending_before_tonight_is_its_own_case() -> None:
    p = fact(9, 2, f=date(2025, 1, 1))
    plan = plan_publication(fact(1, 5, t=date(2026, 12, 1)), [p], NIGHT)
    assert plan.action == "ends_before_night"


# ---------------------------------------------------------------------------
# Against Postgres
# ---------------------------------------------------------------------------


def _ledger(world) -> list[dict]:
    return world.rows("SELECT * FROM change_ledger ORDER BY id")


@pytest.mark.db
def test_tier1_fact_publishes_with_ledger_entry(world) -> None:
    run = world.run()
    fid = world.fact(run, 18, effective_from=date(2025, 4, 1))
    reconcile(world.conn, run)
    result = publish(world.conn, run, now=NOW)

    assert (result.published, result.superseded, result.rejected) == (1, 0, 0)
    f = world.row("extracted_facts", fid)
    assert (f["status"], f["published_at"]) == ("published", NOW)
    [entry] = _ledger(world)
    assert entry["id"] == result.ledger_ids[0]
    assert (entry["change_kind"], entry["reason"], entry["night"]) == (
        "added",
        "auto_publish_tier1",
        NIGHT,
    )
    assert (entry["source_id"], entry["tier"]) == (world.sources[1], 1)
    assert entry["citation_document_sha256"] == world.docs[1]
    assert entry["citation_quote"].startswith("The payment due date")
    assert entry["new_value"] == 18 and entry["old_value"] is None
    assert entry["snapshot_version"] is None


@pytest.mark.db
def test_future_dated_change_is_stored_as_a_dated_successor(world) -> None:
    old_run = world.run(date(2026, 12, 1))
    current = world.fact(old_run, 2, status="published", effective_from=date(2025, 4, 1))
    run = world.run()
    future = world.fact(run, 1, effective_from=date(2027, 1, 1))
    reconcile(world.conn, run)
    publish(world.conn, run, now=NOW)

    c = world.row("extracted_facts", current)
    f = world.row("extracted_facts", future)
    assert (c["status"], c["effective_from"], c["effective_to"]) == (
        "published", date(2025, 4, 1), date(2027, 1, 1),
    )  # fmt: skip
    assert (f["status"], f["effective_from"], f["effective_to"]) == (
        "published",
        date(2027, 1, 1),
        None,
    )
    [entry] = _ledger(world)
    assert (entry["change_kind"], entry["previous_fact_id"], entry["old_value"]) == (
        "changed",
        current,
        2,
    )
    assert entry["effective_from"] == date(2027, 1, 1)


@pytest.mark.db
def test_correction_for_the_same_period_supersedes(world) -> None:
    old_run = world.run(date(2026, 12, 1))
    wrong = world.fact(old_run, 15, status="published", effective_from=date(2025, 4, 1))
    run = world.run()
    right = world.fact(run, 18, effective_from=date(2025, 4, 1))
    reconcile(world.conn, run)
    result = publish(world.conn, run, now=NOW)

    assert result.superseded == 1
    w = world.row("extracted_facts", wrong)
    assert (w["status"], w["superseded_by"]) == ("superseded", right)
    [entry] = _ledger(world)
    assert entry["change_kind"] == "corrected"


@pytest.mark.db
def test_fact_that_would_split_a_period_waits_for_review(world) -> None:
    old_run = world.run(date(2026, 12, 1))
    current = world.fact(old_run, 2, status="published", effective_from=date(2025, 1, 1))
    run = world.run()
    promo = world.fact(run, 4, effective_from=date(2027, 2, 1), effective_to=date(2027, 3, 1))
    reconcile(world.conn, run)
    result = publish(world.conn, run, now=NOW)

    assert result.published == 0 and _ledger(world) == []
    assert world.row("extracted_facts", promo)["status"] == "conflict"
    assert world.row("extracted_facts", current)["effective_to"] is None
    [c] = world.rows("SELECT * FROM conflicts WHERE fact_id = %s", (promo,))
    assert (c["kind"], c["detail"], c["existing_fact_id"]) == (
        "needs_review",
        "would_split_period",
        current,
    )


@pytest.mark.db
def test_undated_fact_ending_before_tonight_waits_with_its_own_reason(world) -> None:
    old_run = world.run(date(2026, 12, 1))
    current = world.fact(old_run, 2, status="published", effective_from=date(2025, 1, 1))
    stale = world.fact(
        old_run, 4, status="conflict", review_decision="approved", effective_to=date(2026, 12, 1)
    )
    run = world.run()
    result = publish(world.conn, run, now=NOW)

    assert result.published == 0 and _ledger(world) == []
    s = world.row("extracted_facts", stale)
    assert (s["status"], s["status_reason"]) == ("conflict", "ends_before_night")
    [c] = world.rows("SELECT * FROM conflicts WHERE fact_id = %s", (stale,))
    assert (c["kind"], c["detail"], c["existing_fact_id"]) == (
        "needs_review",
        "ends_before_night",
        current,
    )


@pytest.mark.db
def test_review_decisions_take_effect_at_publish(world) -> None:
    old_run = world.run(date(2026, 12, 1))
    world.fact(old_run, 18, status="published", effective_from=date(2025, 4, 1))
    approved = world.fact(old_run, 20, tier=2, status="conflict", review_decision="approved")
    rejected = world.fact(old_run, 25, tier=3, status="conflict", review_decision="rejected")
    run = world.run()
    result = publish(world.conn, run, now=NOW)

    assert (result.published, result.rejected) == (1, 1)
    assert world.row("extracted_facts", approved)["status"] == "published"
    assert world.row("extracted_facts", rejected)["status"] == "rejected"
    [entry] = _ledger(world)
    assert (entry["reason"], entry["tier"], entry["fact_id"]) == ("review_approved", 2, approved)


@pytest.mark.db
def test_lower_tier_never_publishes_without_review(world) -> None:
    run = world.run()
    t2 = world.fact(run, 20, tier=2)
    unverified = world.fact(run, "Zephyr", field="short_name", verified=False)
    # Publish without reconcile first: the stage's own guard still holds them back.
    result = publish(world.conn, run, now=NOW)
    assert result.published == 0
    assert world.row("extracted_facts", t2)["status"] == "staging"
    assert world.row("extracted_facts", unverified)["status"] == "staging"


@pytest.mark.db
def test_unchanged_night_publishes_nothing(world) -> None:
    old_run = world.run(date(2026, 12, 1))
    world.fact(old_run, 18, status="published", effective_from=date(2025, 4, 1))
    run = world.run()
    world.fact(run, 18)
    reconcile(world.conn, run)
    result = publish(world.conn, run, now=NOW)
    assert (result.published, result.ledger_ids) == (0, [])
