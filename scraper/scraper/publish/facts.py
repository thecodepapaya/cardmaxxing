"""Publish stage (server-interfaces.md 4.3 and 4.4, publish).

Publishes (a) this run's ``staging`` facts, which after reconcile are tier 1
with a verified citation and no conflict, and (b) any ``staging`` or
``conflict`` fact a reviewer approved. Facts a reviewer rejected become
``rejected``. For each fact F, against the published facts P of the same
entity and field whose period overlaps F's (half-open ranges, see
``scraper.reconcile.periods``):

- no P -> publish F; ledger ``added``.
- P starts on the same date as F (both NULL counts) -> P becomes
  ``superseded`` by F; ledger ``corrected``.
- otherwise, an undated F starts on the run's night. A P that starts before F
  ends where F starts. A P that starts after F is a dated successor that is
  already known: F ends where P starts. Ledger ``changed``. This is also how a
  change announced for a future date is stored: F becomes the successor of the
  current value instead of overwriting it.
- F bounded inside P (P would be split in two) -> F is not published; a
  ``needs_review`` conflict with detail ``would_split_period`` is opened.
- an undated F whose stated end is on or before the run's night, while a
  published value exists -> not published; a ``needs_review`` conflict with
  detail ``ends_before_night`` is opened (nothing current to publish without
  rewriting history).

Every publication writes exactly one ``change_ledger`` row: night, run, old
and new value, both fact ids, source, tier, citation, and reason
``auto_publish_tier1`` or ``review_approved``.

Safety: a fact without review approval publishes only when it is tier 1 and
its citation is verified (the database repeats the citation rule).
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime

import psycopg

from scraper.core.db import Jsonb, fetch_all, transaction
from scraper.core.models import ExtractedFactRow, PublishResult, Run
from scraper.reconcile.periods import overlaps, starts_before
from scraper.reconcile.stage import FACT_COLUMNS, published_for_key

WOULD_SPLIT = "would_split_period"
ENDS_BEFORE_NIGHT = "ends_before_night"


@dataclass(frozen=True)
class Plan:
    """What publishing one fact does. Pure output of ``plan_publication``."""

    action: str  # 'publish' | 'split' | 'ends_before_night'
    change_kind: str | None = None  # 'added' | 'changed' | 'corrected'
    effective_from: date | None = None
    effective_to: date | None = None
    supersede: tuple[int, ...] = ()
    trim: tuple[tuple[int, date], ...] = ()  # (published fact id, new effective_to)
    previous_fact_id: int | None = None
    previous_value: object = None


def plan_publication(
    fact: ExtractedFactRow, published: list[ExtractedFactRow], night: date
) -> Plan:
    """Decide how `fact` joins the published timeline of its entity field."""
    f_from, f_to = fact.effective_from, fact.effective_to
    hits = [p for p in published if overlaps(p.effective_from, p.effective_to, f_from, f_to)]
    if not hits:
        return Plan("publish", "added", f_from, f_to)

    if f_from is None and not any(p.effective_from is None for p in hits):
        f_from = night
        if f_to is not None and f_to <= f_from:
            # A stated end on or before tonight with no start: nothing current
            # to publish without rewriting history. Leave it to review.
            return Plan("ends_before_night", effective_from=fact.effective_from, effective_to=f_to)
        hits = [p for p in published if overlaps(p.effective_from, p.effective_to, f_from, f_to)]
        if not hits:
            return Plan("publish", "added", f_from, f_to)

    # A published fact that starts after F is a later version that is already
    # known (for example a dated successor): F yields to it from its first day.
    for p in hits:
        if starts_before(f_from, p.effective_from):
            assert p.effective_from is not None
            if f_to is None or f_to > p.effective_from:
                f_to = p.effective_from
    hits = [p for p in hits if overlaps(p.effective_from, p.effective_to, f_from, f_to)]

    supersede: list[int] = []
    trim: list[tuple[int, date]] = []
    primary: ExtractedFactRow | None = None
    for p in hits:
        if p.effective_from == f_from:
            supersede.append(p.id)
        else:  # P starts before F
            assert f_from is not None
            if f_to is not None and (p.effective_to is None or p.effective_to > f_to):
                return Plan("split", effective_from=f_from, effective_to=f_to)
            trim.append((p.id, f_from))
        primary = primary or p
    if primary is None:  # only later versions overlapped; F now ends before them
        later = [p for p in published if starts_before(f_from, p.effective_from)]
        primary = later[0]
    kind = "corrected" if supersede else "changed"
    assert primary is not None
    return Plan(
        "publish",
        kind,
        f_from,
        f_to,
        tuple(supersede),
        tuple(trim),
        previous_fact_id=primary.id,
        previous_value=primary.value,
    )


def _candidates(conn: psycopg.Connection, run: Run) -> list[ExtractedFactRow]:
    return fetch_all(
        conn,
        ExtractedFactRow,
        f"SELECT {FACT_COLUMNS} FROM extracted_facts"
        " WHERE (status = 'staging' AND run_id = %s AND review_decision IS NULL"
        "        AND tier = 1 AND citation_verified)"
        "    OR (status IN ('staging', 'conflict') AND review_decision = 'approved')"
        " ORDER BY effective_from ASC NULLS FIRST, id"
        " FOR UPDATE",
        (run.id,),
    )


def publish(conn: psycopg.Connection, run: Run, *, now: datetime) -> PublishResult:
    """Publish tonight's facts and write the change ledger. One transaction."""
    published_n = superseded_n = rejected_n = 0
    ledger_ids: list[int] = []
    with transaction(conn), conn.cursor() as cur:
        cur.execute(
            "UPDATE extracted_facts SET status = 'rejected', status_reason = 'review_rejected'"
            " WHERE status IN ('staging', 'conflict') AND review_decision = 'rejected'"
        )
        rejected_n = cur.rowcount

        for fact in _candidates(conn, run):
            published = published_for_key(conn, fact.entity_type, fact.entity_id, fact.field)
            plan = plan_publication(fact, published, run.run_date)
            if plan.action in ("split", "ends_before_night"):
                detail = WOULD_SPLIT if plan.action == "split" else ENDS_BEFORE_NIGHT
                _hold_for_review(cur, run, fact, published, detail)
                continue

            for pid in plan.supersede:
                cur.execute(
                    "UPDATE extracted_facts SET status = 'superseded', superseded_by = %s"
                    " WHERE id = %s",
                    (fact.id, pid),
                )
                superseded_n += 1
            for pid, new_to in plan.trim:
                cur.execute(
                    "UPDATE extracted_facts SET effective_to = %s WHERE id = %s", (new_to, pid)
                )
            cur.execute(
                "UPDATE extracted_facts SET status = 'published', status_reason = NULL,"
                " effective_from = %s, effective_to = %s, published_at = %s WHERE id = %s",
                (plan.effective_from, plan.effective_to, now, fact.id),
            )
            published_n += 1

            reason = (
                "review_approved" if fact.review_decision == "approved" else "auto_publish_tier1"
            )
            cur.execute(
                """
                INSERT INTO change_ledger
                    (night, run_id, change_kind, reason, entity_type, entity_id, field,
                     old_value, new_value, effective_from, effective_to, fact_id,
                     previous_fact_id, source_id, tier, citation_document_sha256,
                     citation_page, citation_quote, note)
                VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
                RETURNING id
                """,
                (
                    run.run_date,
                    run.id,
                    plan.change_kind,
                    reason,
                    fact.entity_type,
                    fact.entity_id,
                    fact.field,
                    None if plan.previous_fact_id is None else Jsonb(plan.previous_value),
                    Jsonb(fact.value),
                    plan.effective_from,
                    plan.effective_to,
                    fact.id,
                    plan.previous_fact_id,
                    fact.source_id,
                    fact.tier,
                    fact.citation_document_sha256,
                    fact.citation_page,
                    fact.citation_quote,
                    _note(plan),
                ),
            )
            row = cur.fetchone()
            ledger_ids.append(row["id"] if isinstance(row, dict) else row[0])  # type: ignore[index]
    return PublishResult(
        published=published_n, superseded=superseded_n, rejected=rejected_n, ledger_ids=ledger_ids
    )


def _note(plan: Plan) -> str | None:
    parts = []
    if plan.supersede:
        parts.append("supersedes " + ", ".join(f"fact {i}" for i in plan.supersede))
    if plan.trim:
        parts.append("; ".join(f"fact {i} now ends before {d.isoformat()}" for i, d in plan.trim))
    return "; ".join(parts) or None


def _hold_for_review(
    cur: psycopg.Cursor,
    run: Run,
    fact: ExtractedFactRow,
    published: list[ExtractedFactRow],
    detail: str,
) -> None:
    """F cannot join the timeline automatically: send it (back) to review."""
    existing = next(
        (
            p.id
            for p in published
            if overlaps(p.effective_from, p.effective_to, fact.effective_from, fact.effective_to)
        ),
        None,
    )
    cur.execute(
        "UPDATE extracted_facts SET status = 'conflict', status_reason = %s,"
        " review_decision = NULL, reviewed_at = NULL WHERE id = %s",
        (detail, fact.id),
    )
    cur.execute("SELECT id FROM conflicts WHERE fact_id = %s AND status = 'open'", (fact.id,))
    if cur.fetchone() is None:
        cur.execute(
            "INSERT INTO conflicts (run_id, fact_id, existing_fact_id, kind, detail)"
            " VALUES (%s, %s, %s, 'needs_review', %s)",
            (run.id, fact.id, existing, detail),
        )
