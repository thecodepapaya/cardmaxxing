"""Reconcile stage (server-interfaces.md 4.3 and 4.4).

Works on every unreviewed ``staging`` fact, in id order. Those are tonight's
facts, plus any left by an earlier run that stopped between extract and publish.
A leftover fact from a document that is no longer its source's current one
(``sources.last_sha256``) is ``rejected`` first, ``status_reason =
'document_superseded'``, so it cannot compete with the newer document. Then:

0. status_reason carries ``unknown_category: ...`` (the document names a spend
   category no spend_categories key fits, D86) -> ``conflict``
   (``needs_review``, detail = the ``unknown_category: ...`` text), so the
   owner sees the terms; with an unverified citation as well, kind
   ``citation_not_found`` with the same text in the detail. Checked before
   the unchanged rule, so such a fact never auto-publishes and is never
   quietly rejected as unchanged.
1. citation not verified -> ``conflict`` (``citation_not_found``).
2. same value and same dates as the published fact covering that period ->
   ``rejected`` with ``status_reason = 'unchanged'``.
3. another of these staging facts for the same entity, field and an
   overlapping period disagrees: same tier -> both ``conflict``
   (``same_tier_disagrees``); different tiers -> the lower-authority one
   (higher tier number) becomes ``conflict`` (``lower_tier_disagrees``).
4. tier 1 -> stays ``staging``: it publishes tonight, even when it changes a
   published value.
5. tier 2 or 3 -> ``conflict``, kind by comparison with the published fact P
   for that period (``lower_tier_disagrees`` when P has more authority,
   ``higher_tier_disagrees`` when less, ``same_tier_disagrees`` when equal,
   ``needs_review`` when there is no P).

A lower tier never overwrites anything here: it only ever becomes a conflict.
Every fact moved to ``conflict`` gets exactly one open ``conflicts`` row.

Date handling. Periods are half-open (see ``periods``). An undated fact
(``effective_from`` NULL) states the value "as of the document", so it is
compared with the published fact in force on the run's night; it counts as
unchanged when the value matches and it names no different end date. A dated
fact is compared with the published fact that covers its start (or, failing
that, the first one it overlaps), and counts as unchanged only when value and
both dates match exactly. A future-dated fact therefore never matches the
current value: it reaches publish, which stores it as a dated successor.
"""

from __future__ import annotations

import re
from collections.abc import Iterable
from dataclasses import dataclass
from datetime import date

import psycopg

from scraper.core.db import fetch_all, transaction
from scraper.core.models import ExtractedFactRow, ReconcileResult, Run
from scraper.reconcile.periods import contains, facts_overlap

FACT_COLUMNS = (
    "id, run_id, entity_type, entity_id, field, value, source_id, tier, effective_from,"
    " effective_to, citation_document_sha256, citation_page, citation_quote,"
    " citation_verified, status, status_reason, review_decision, reviewed_at, review_note,"
    " published_at, superseded_by, created_at, updated_at"
)


# extract writes 'unknown_category: ...' last in status_reason (extract/stage.py).
_UNKNOWN_CATEGORY_RE = re.compile(r"(?:^|; )(unknown_category: .*)\Z", re.DOTALL)


def unknown_category_detail(status_reason: str | None) -> str | None:
    """The 'unknown_category: ...' part of a staged fact's status_reason, if any."""
    m = _UNKNOWN_CATEGORY_RE.search(status_reason or "")
    return m.group(1) if m else None


@dataclass(frozen=True)
class Verdict:
    """What reconcile decided for one fact."""

    status: str  # 'staging' | 'conflict' | 'rejected'
    kind: str | None = None  # conflict kind
    existing_fact_id: int | None = None
    reason: str | None = None  # status_reason / conflict detail


def published_for_key(
    conn: psycopg.Connection, entity_type: str, entity_id: str, field: str
) -> list[ExtractedFactRow]:
    """All published facts for one entity field, earliest start first."""
    return fetch_all(
        conn,
        ExtractedFactRow,
        f"SELECT {FACT_COLUMNS} FROM extracted_facts"
        " WHERE status = 'published' AND entity_type = %s AND entity_id = %s AND field = %s"
        " ORDER BY effective_from ASC NULLS FIRST, id",
        (entity_type, entity_id, field),
    )


def covering_published(
    fact: ExtractedFactRow, published: Iterable[ExtractedFactRow], night: date
) -> ExtractedFactRow | None:
    """The published fact that `fact` should be compared with.

    Undated facts are compared with the fact in force on `night`. Dated facts
    with the fact that covers their first day, else the first one they overlap.
    """
    published = list(published)
    day = fact.effective_from if fact.effective_from is not None else night
    for p in published:
        if contains(p.effective_from, p.effective_to, day):
            return p
    if fact.effective_from is None:
        return None
    for p in published:
        if facts_overlap(p, fact):
            return p
    return None


def is_unchanged(fact: ExtractedFactRow, p: ExtractedFactRow | None) -> bool:
    if p is None or fact.value != p.value:
        return False
    if fact.effective_from is None:
        # "As of the document": the value is the one in force; an end date,
        # when stated, must match too.
        return fact.effective_to is None or fact.effective_to == p.effective_to
    return fact.effective_from == p.effective_from and fact.effective_to == p.effective_to


def _key(f: ExtractedFactRow) -> tuple[str, str, str]:
    return (f.entity_type, f.entity_id, f.field)


def decide(
    facts: list[ExtractedFactRow],
    published: dict[tuple[str, str, str], list[ExtractedFactRow]],
    night: date,
) -> dict[int, Verdict]:
    """Pure decision logic for the staging facts (in id order)."""
    verdicts: dict[int, Verdict] = {}

    # Steps 0, 1 and 2.
    for f in facts:
        unmapped = unknown_category_detail(f.status_reason)
        if unmapped is not None:
            if f.citation_verified:
                verdicts[f.id] = Verdict("conflict", "needs_review", None, unmapped)
            else:
                verdicts[f.id] = Verdict(
                    "conflict",
                    "citation_not_found",
                    None,
                    f"quote not found in document; {unmapped}",
                )
            continue
        if not f.citation_verified:
            verdicts[f.id] = Verdict(
                "conflict", "citation_not_found", None, "quote not found in document"
            )
            continue
        p = covering_published(f, published.get(_key(f), []), night)
        if is_unchanged(f, p):
            verdicts[f.id] = Verdict("rejected", reason="unchanged")

    # Step 3: disagreement between the staging facts themselves.
    live = [f for f in facts if f.id not in verdicts]
    for i, a in enumerate(live):
        for b in live[i + 1 :]:
            if _key(a) != _key(b) or a.value == b.value or not facts_overlap(a, b):
                continue
            if a.tier == b.tier:
                for x, y in ((a, b), (b, a)):
                    if x.id not in verdicts:
                        verdicts[x.id] = Verdict(
                            "conflict",
                            "same_tier_disagrees",
                            y.id,
                            f"fact {y.id} from the same tier gives a different value",
                        )
            else:
                lower, higher = (a, b) if a.tier > b.tier else (b, a)
                if lower.id not in verdicts:
                    verdicts[lower.id] = Verdict(
                        "conflict",
                        "lower_tier_disagrees",
                        higher.id,
                        f"tier {higher.tier} fact {higher.id} gives a different value",
                    )

    # Steps 4 and 5.
    for f in facts:
        if f.id in verdicts:
            continue
        if f.tier == 1:
            verdicts[f.id] = Verdict("staging")
            continue
        p = covering_published(f, published.get(_key(f), []), night)
        if p is None:
            verdicts[f.id] = Verdict(
                "conflict", "needs_review", None, "no published value to compare with"
            )
        elif p.tier < f.tier:
            verdicts[f.id] = Verdict(
                "conflict",
                "lower_tier_disagrees",
                p.id,
                f"published tier {p.tier} fact {p.id} has more authority",
            )
        elif p.tier > f.tier:
            verdicts[f.id] = Verdict(
                "conflict",
                "higher_tier_disagrees",
                p.id,
                f"differs from published tier {p.tier} fact {p.id}",
            )
        else:
            verdicts[f.id] = Verdict(
                "conflict",
                "same_tier_disagrees",
                p.id,
                f"differs from published tier {p.tier} fact {p.id}",
            )
    return verdicts


def reconcile(conn: psycopg.Connection, run: Run) -> ReconcileResult:
    """Classify the staging facts of this and earlier runs. One transaction; idempotent."""
    auto = conflicts = unchanged = 0
    with transaction(conn):
        conn.execute(
            "UPDATE extracted_facts f"
            " SET status = 'rejected', status_reason = 'document_superseded'"
            " FROM sources s"
            " WHERE s.id = f.source_id AND f.status = 'staging' AND f.review_decision IS NULL"
            " AND f.run_id <> %s AND s.last_sha256 <> f.citation_document_sha256",
            (run.id,),
        )
        facts = fetch_all(
            conn,
            ExtractedFactRow,
            f"SELECT {FACT_COLUMNS} FROM extracted_facts"
            " WHERE status = 'staging' AND review_decision IS NULL"
            " ORDER BY id FOR UPDATE",
        )
        published: dict[tuple[str, str, str], list[ExtractedFactRow]] = {}
        for key in {_key(f) for f in facts}:
            published[key] = published_for_key(conn, *key)

        verdicts = decide(facts, published, run.run_date)
        with conn.cursor() as cur:
            for f in facts:
                v = verdicts[f.id]
                if v.status == "staging":
                    auto += 1
                    continue
                if v.status == "rejected":
                    unchanged += 1
                    cur.execute(
                        "UPDATE extracted_facts SET status = 'rejected', status_reason = %s"
                        " WHERE id = %s",
                        (v.reason, f.id),
                    )
                    continue
                conflicts += 1
                cur.execute(
                    "UPDATE extracted_facts SET status = 'conflict', status_reason = %s"
                    " WHERE id = %s",
                    (v.kind, f.id),
                )
                cur.execute(
                    "INSERT INTO conflicts (run_id, fact_id, existing_fact_id, kind, detail)"
                    " SELECT %s, %s, %s, %s, %s"
                    " WHERE NOT EXISTS (SELECT 1 FROM conflicts"
                    "                    WHERE fact_id = %s AND status = 'open')",
                    (run.id, f.id, v.existing_fact_id, v.kind, v.reason, f.id),
                )
    return ReconcileResult(auto_publishable=auto, conflicts=conflicts, unchanged=unchanged)
