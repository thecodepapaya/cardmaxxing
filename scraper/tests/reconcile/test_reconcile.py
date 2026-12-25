"""Reconcile: tier precedence, conflicts, unchanged facts and future-dated changes."""

from __future__ import annotations

from dataclasses import replace
from datetime import UTC, date, datetime

import pytest

from scraper.core.models import ExtractedFactRow
from scraper.publish.facts import publish
from scraper.reconcile import reconcile
from scraper.reconcile.periods import contains, overlaps
from scraper.reconcile.stage import (
    citation_detail,
    covering_published,
    decide,
    held_detail,
    is_unchanged,
)

NIGHT = date(2026, 12, 23)
TS = datetime(2026, 12, 22, tzinfo=UTC)


def fact(
    id_: int,
    value: object,
    *,
    tier: int = 1,
    f: date | None = None,
    t: date | None = None,
    status: str = "staging",
    verified: bool = True,
    field: str = "typical_grace_days",
) -> ExtractedFactRow:
    return ExtractedFactRow(
        id=id_, run_id=1, entity_type="issuer", entity_id="zzb", field=field, value=value,
        source_id=tier, tier=tier, effective_from=f, effective_to=t,
        citation_document_sha256="0" * 64, citation_page=None, citation_quote="q",
        citation_verified=verified, status=status, status_reason=None, review_decision=None,
        reviewed_at=None, review_note=None, published_at=TS if status == "published" else None,
        superseded_by=None, created_at=TS, updated_at=TS,
    )  # fmt: skip


KEY = ("issuer", "zzb", "typical_grace_days")


# ---------------------------------------------------------------------------
# Pure logic
# ---------------------------------------------------------------------------


def test_periods_are_half_open() -> None:
    assert overlaps(date(2026, 1, 1), date(2026, 2, 1), date(2026, 1, 31), None)
    assert not overlaps(date(2026, 1, 1), date(2026, 2, 1), date(2026, 2, 1), None)
    assert overlaps(None, None, date(2030, 1, 1), date(2030, 1, 2))
    assert contains(None, date(2026, 2, 1), date(2026, 1, 31))
    assert not contains(None, date(2026, 2, 1), date(2026, 2, 1))


def test_tier1_without_published_value_is_auto_publishable() -> None:
    v = decide([fact(1, 18)], {}, NIGHT)
    assert v[1].status == "staging"


def test_lower_tier_against_published_higher_tier_is_a_conflict() -> None:
    p = fact(10, 18, tier=1, status="published")
    v = decide([fact(1, 21, tier=2)], {KEY: [p]}, NIGHT)
    assert (v[1].status, v[1].kind, v[1].existing_fact_id) == (
        "conflict",
        "lower_tier_disagrees",
        10,
    )


def test_higher_authority_tier2_against_published_tier3() -> None:
    p = fact(10, 18, tier=3, status="published")
    v = decide([fact(1, 21, tier=2)], {KEY: [p]}, NIGHT)
    assert (v[1].kind, v[1].existing_fact_id) == ("higher_tier_disagrees", 10)


def test_same_tier_2_against_published_tier2() -> None:
    p = fact(10, 18, tier=2, status="published")
    v = decide([fact(1, 21, tier=2)], {KEY: [p]}, NIGHT)
    assert v[1].kind == "same_tier_disagrees"


def test_tier2_with_nothing_published_needs_review() -> None:
    assert decide([fact(1, 21, tier=3)], {}, NIGHT)[1].kind == "needs_review"


def test_tier1_beats_tier2_in_the_same_run() -> None:
    v = decide([fact(1, 21, tier=2), fact(2, 18, tier=1)], {}, NIGHT)
    assert v[2].status == "staging"
    assert (v[1].status, v[1].kind, v[1].existing_fact_id) == (
        "conflict",
        "lower_tier_disagrees",
        2,
    )


def test_two_tier1_facts_that_disagree_both_wait_for_review() -> None:
    v = decide([fact(1, 21), fact(2, 18)], {}, NIGHT)
    assert v[1].kind == v[2].kind == "same_tier_disagrees"
    assert (v[1].existing_fact_id, v[2].existing_fact_id) == (2, 1)


def test_same_run_facts_for_different_periods_do_not_disagree() -> None:
    a = fact(1, 2, t=date(2027, 1, 1))
    b = fact(2, 1, f=date(2027, 1, 1))
    v = decide([a, b], {}, NIGHT)
    assert v[1].status == v[2].status == "staging"


def test_unverified_citation_is_a_conflict_even_for_tier1() -> None:
    v = decide([fact(1, 18, verified=False)], {}, NIGHT)
    assert (v[1].status, v[1].kind) == ("conflict", "citation_not_found")


def test_unchanged_undated_fact_is_rejected() -> None:
    p = fact(10, 18, f=date(2025, 4, 1), status="published")
    v = decide([fact(1, 18)], {KEY: [p]}, NIGHT)
    assert (v[1].status, v[1].reason) == ("rejected", "unchanged")


def test_unchanged_lower_tier_restatement_is_not_a_conflict() -> None:
    p = fact(10, 18, tier=1, status="published")
    v = decide([fact(1, 18, tier=3)], {KEY: [p]}, NIGHT)
    assert v[1].status == "rejected"


def test_future_dated_change_is_not_unchanged_and_publishes() -> None:
    p = fact(10, 2, f=date(2025, 4, 1), status="published")
    future = fact(1, 1, f=date(2027, 1, 1))
    v = decide([future], {KEY: [p]}, NIGHT)
    assert v[1].status == "staging"
    # Even the same value restated with a future start is a new dated fact.
    assert not is_unchanged(fact(2, 2, f=date(2027, 1, 1)), p)


def test_covering_published_uses_the_fact_in_force_tonight_for_undated_facts() -> None:
    old = fact(10, 2, f=date(2025, 1, 1), t=date(2027, 1, 1), status="published")
    new = fact(11, 1, f=date(2027, 1, 1), status="published")
    assert covering_published(fact(1, 2), [old, new], NIGHT) is old
    assert covering_published(fact(1, 2, f=date(2027, 3, 1)), [old, new], NIGHT) is new
    # Undated fact equal to tonight's value is unchanged, even with a known successor.
    assert is_unchanged(fact(1, 2), old)


UNMAPPED = (
    'unknown_category: excluded "Bridge Fees, Road Fees and Tolls"; eligible "Quick commerce"'
)


def test_held_detail_is_parsed_from_status_reason() -> None:
    assert held_detail(UNMAPPED) == UNMAPPED
    assert held_detail(f"citation_not_found: quote_not_in_document; {UNMAPPED}") == (UNMAPPED)
    assert held_detail("citation_not_found: quote_not_in_document") is None
    assert held_detail(None) is None
    held = 'place_unknown: "Goa"; card_unknown: "Zephyr"'
    assert held_detail(held) == held
    missing = "citation_not_found: numbers 6, 7 not in the quote"
    assert held_detail(f"{missing}; {held}") == held
    assert citation_detail(f"{missing}; {held}") == "numbers 6, 7 not in the quote"
    assert citation_detail("citation_not_found: quote_not_in_document") == (
        "quote not found in document"
    )


def test_unmapped_category_needs_review_even_when_unchanged_and_tier1() -> None:
    p = fact(10, 18, f=date(2025, 4, 1), status="published")
    staged = replace(fact(1, 18), status_reason=UNMAPPED)
    v = decide([staged], {KEY: [p]}, NIGHT)
    assert (v[1].status, v[1].kind, v[1].reason) == ("conflict", "needs_review", UNMAPPED)


def test_unmapped_category_with_unverified_citation_keeps_both() -> None:
    staged = replace(
        fact(1, 18, verified=False),
        status_reason=f"citation_not_found: quote_not_in_document; {UNMAPPED}",
    )
    v = decide([staged], {}, NIGHT)
    assert (v[1].status, v[1].kind) == ("conflict", "citation_not_found")
    assert v[1].reason is not None and v[1].reason.endswith(UNMAPPED)


def test_unmapped_category_fact_does_not_make_others_disagree() -> None:
    a = replace(fact(1, 21), status_reason=UNMAPPED)
    v = decide([a, fact(2, 18)], {}, NIGHT)
    assert v[1].kind == "needs_review" and v[2].status == "staging"


# ---------------------------------------------------------------------------
# Against Postgres
# ---------------------------------------------------------------------------


@pytest.mark.db
def test_reconcile_writes_statuses_and_conflict_rows(world) -> None:
    yesterday = world.run(date(2026, 12, 22))
    published = world.fact(yesterday, 18, status="published", effective_from=date(2025, 4, 1))
    run = world.run()
    tier1_new = world.fact(run, 20)
    tier2_disagrees = world.fact(run, 25, tier=2)
    unchanged = world.fact(run, "Zephyr", field="short_name", tier=2, status="staging")
    world.fact(yesterday, "Zephyr", field="short_name", status="published")
    unverified = world.fact(run, 30, field="website", verified=False)
    tier3_new = world.fact(run, "Zephyr Bank", field="name", tier=3)

    result = reconcile(world.conn, run)

    assert (result.auto_publishable, result.conflicts, result.unchanged) == (1, 3, 1)
    assert world.row("extracted_facts", tier1_new)["status"] == "staging"
    assert world.row("extracted_facts", unchanged)["status"] == "rejected"
    assert world.row("extracted_facts", unchanged)["status_reason"] == "unchanged"
    # The published fact is never touched by a lower tier.
    p = world.row("extracted_facts", published)
    assert (p["status"], p["value"], p["effective_to"]) == ("published", 18, None)

    conflicts = {
        r["fact_id"]: r for r in world.rows("SELECT * FROM conflicts WHERE run_id = %s", (run.id,))
    }
    assert set(conflicts) == {tier2_disagrees, unverified, tier3_new}
    assert conflicts[tier2_disagrees]["kind"] == "lower_tier_disagrees"
    assert conflicts[tier2_disagrees]["existing_fact_id"] == tier1_new
    assert conflicts[unverified]["kind"] == "citation_not_found"
    assert conflicts[tier3_new]["kind"] == "needs_review"
    assert all(c["status"] == "open" for c in conflicts.values())
    assert world.row("extracted_facts", tier2_disagrees)["status"] == "conflict"


@pytest.mark.db
def test_reconcile_is_idempotent(world) -> None:
    run = world.run()
    world.fact(run, 20)
    world.fact(run, 25, tier=2)
    first = reconcile(world.conn, run)
    second = reconcile(world.conn, run)
    assert (first.auto_publishable, first.conflicts) == (1, 1)
    assert (second.auto_publishable, second.conflicts, second.unchanged) == (1, 0, 0)
    assert len(world.rows("SELECT id FROM conflicts")) == 1


@pytest.mark.db
def test_reconcile_ignores_reviewed_facts(world) -> None:
    run = world.run()
    reviewed = world.fact(run, 21, tier=2, review_decision="approved")
    result = reconcile(world.conn, run)
    assert (result.auto_publishable, result.conflicts, result.unchanged) == (0, 0, 0)
    assert world.row("extracted_facts", reviewed)["status"] == "staging"


@pytest.mark.db
def test_facts_left_by_a_stopped_run_are_reconciled_and_published(world) -> None:
    stopped = world.run(date(2026, 12, 20))
    left = world.fact(stopped, 20)
    left_tier2 = world.fact(stopped, "Zephyr", field="short_name", tier=2)
    run = world.run()
    result = reconcile(world.conn, run)
    assert (result.auto_publishable, result.conflicts) == (1, 1)
    assert publish(world.conn, run, now=datetime(2026, 12, 23, 21, 0, tzinfo=UTC)).published == 1
    assert world.row("extracted_facts", left)["status"] == "published"
    assert world.row("extracted_facts", left_tier2)["status"] == "conflict"
    [entry] = world.rows("SELECT * FROM change_ledger")
    assert (entry["run_id"], entry["night"]) == (run.id, run.run_date)


@pytest.mark.db
def test_leftover_fact_of_a_replaced_document_gives_way(world) -> None:
    stopped = world.run(date(2026, 12, 20))
    old = world.fact(stopped, 20)
    new_doc = world.add_document("the document that replaced it")
    world.conn.execute(
        "UPDATE sources SET last_sha256 = %s WHERE id = %s", (new_doc, world.sources[1])
    )
    world.conn.commit()
    run = world.run()
    new = world.fact(run, 21, doc=new_doc)
    result = reconcile(world.conn, run)
    assert (result.auto_publishable, result.conflicts) == (1, 0)
    row = world.row("extracted_facts", old)
    assert (row["status"], row["status_reason"]) == ("rejected", "document_superseded")
    assert world.row("extracted_facts", new)["status"] == "staging"


@pytest.mark.db
def test_reconcile_sends_unmapped_categories_to_review_with_the_terms(world) -> None:
    yesterday = world.run(date(2026, 12, 22))
    world.fact(yesterday, 18, status="published", effective_from=date(2025, 4, 1))
    run = world.run()
    same_value = world.fact(run, 18)
    world.conn.execute(
        "UPDATE extracted_facts SET status_reason = %s WHERE id = %s", (UNMAPPED, same_value)
    )
    world.conn.commit()

    result = reconcile(world.conn, run)

    assert (result.auto_publishable, result.conflicts, result.unchanged) == (0, 1, 0)
    assert world.row("extracted_facts", same_value)["status"] == "conflict"
    [c] = world.rows("SELECT * FROM conflicts WHERE fact_id = %s", (same_value,))
    assert (c["kind"], c["detail"], c["status"]) == ("needs_review", UNMAPPED, "open")
