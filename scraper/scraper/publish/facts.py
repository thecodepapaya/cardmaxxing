"""Publish stage (server-interfaces.md 4.3 and 4.4, publish).

Publishes (a) every ``staging`` fact, which after reconcile are tier 1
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

Last, a published benefit rule that repeats another published series of its product
is taken back (``_withdraw_duplicates``): it goes to review as a ``needs_review``
conflict and the ledger gets a ``withdrawn`` row.

Identity facts (discover's, ``identity`` of an issuer or a card) publish only with the
owner's approval, whatever their tier. Publishing a card's identity makes the card
``listed`` in the same transaction (a ``rejected`` card stays rejected); that is the
only way a discovered card gets into the catalog. While the card's network is unknown
the fact is not published: it goes back to review with a ``needs_review`` conflict,
detail ``network_unknown``, because a snapshot cannot carry a card with no network.

A list of lounges works the same way (D108): approving its ``lounge_programme`` identity
makes it ``listed``. That is done first, so that what the owner approved of the list
publishes in the same night. Until then its listings and card links stay as they are; those
of a ``rejected`` list are rejected (``list_rejected``). A yes to a list is no yes to its rooms
and cards: of a list a run found, or that the owner said a found one is, a new room or link
publishes only with its own approval, tier 1 or not (``_owner_knows``, P86). An approved listing or link whose list,
place, card or rule code could not settle names nothing a row could be made of: it goes back
to review with the detail ``unresolved``.

Safety: a fact without review approval publishes only when it is tier 1 and
its citation is verified (the database repeats the citation rule).
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime

import psycopg

from scraper.core.db import Jsonb, fetch_all, transaction
from scraper.core.models import (
    CONFLICT_DETAIL_NETWORK_UNKNOWN,
    IDENTITY_FIELD,
    ExtractedFactRow,
    PublishResult,
    Run,
)
from scraper.reconcile.benefits import same_benefit
from scraper.reconcile.periods import facts_overlap, overlaps, starts_before
from scraper.reconcile.stage import (
    DUPLICATE_BENEFIT,
    FACT_COLUMNS,
    IDENTITY_DETAIL,
    IDENTITY_ENTITY_TYPES,
    UNKNOWN,
    is_identity,
    published_for_key,
    published_rules,
    spend_category_ids,
)

WOULD_SPLIT = "would_split_period"
ENDS_BEFORE_NIGHT = "ends_before_night"
# An approved identity fact that names no card_products row (never written by discover).
UNKNOWN_CARD = f"{IDENTITY_DETAIL}: no card_products row has this id"
UNRESOLVED = "unresolved: the list, place, card or rule it is about is not known"
LIST_REJECTED = "list_rejected"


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


def _candidates(conn: psycopg.Connection) -> list[ExtractedFactRow]:
    return fetch_all(
        conn,
        ExtractedFactRow,
        f"SELECT {FACT_COLUMNS} FROM extracted_facts"
        " WHERE (status = 'staging' AND review_decision IS NULL"
        "        AND tier = 1 AND citation_verified"
        "        AND NOT (field = %s AND entity_type = ANY(%s)))"
        "    OR (status IN ('staging', 'conflict') AND review_decision = 'approved')"
        " ORDER BY (entity_type = 'lounge_programme') DESC, effective_from ASC NULLS FIRST, id"
        " FOR UPDATE",
        (IDENTITY_FIELD, list(IDENTITY_ENTITY_TYPES)),
    )


def _list_and_unknowns(fact: ExtractedFactRow) -> tuple[str | None, bool]:
    """The lounge list a listing or link is about, and whether a part of its id is open."""
    if fact.entity_type == "lounge_listing":
        programme, place = (*fact.entity_id.split(":", 2), "")[:2]
        return programme, UNKNOWN in (programme, place.split("/", 1)[0])
    if fact.entity_type == "card_programme":
        parts = fact.entity_id.split(":", 2)
        return parts[1] if len(parts) > 1 else None, UNKNOWN in parts
    return None, False


# Whether the owner's list has the room or link of a staged fact already: confirmed by the
# owner, or published before. A lounge_listing's id ends in the room's place and name.
_ON_LIST = {
    "lounge_listing": """
SELECT 1 FROM programme_lounges pl JOIN lounges l ON pl.lounge_id IN (l.id, l.same_as)
 WHERE pl.programme_id = split_part(%(id)s, ':', 1)
   AND split_part(%(id)s, ':', 2) = l.location_code || '/' || coalesce(l.terminal, 'x')
                                     || '/' || coalesce(l.zone, 'x')
   AND (l.normalised_name = split_part(%(id)s, ':', 3) OR EXISTS (
        SELECT 1 FROM lounge_aliases a WHERE a.lounge_id = pl.lounge_id
           AND a.programme_id = pl.programme_id AND a.normalised_name = split_part(%(id)s, ':', 3)))
   AND (pl.owner_decision = 'confirmed' OR (pl.owner_decision IS NULL AND pl.fact_id IS NOT NULL))
 LIMIT 1""",
    "card_programme": """
SELECT 1 FROM card_programmes c
 WHERE c.card_product_id = split_part(%(id)s, ':', 1) AND c.programme_id = split_part(%(id)s, ':', 2)
   AND c.rule_series = split_part(%(id)s, ':', 3)
   AND (c.owner_decision = 'confirmed' OR (c.owner_decision IS NULL AND c.fact_id IS NOT NULL))
 LIMIT 1""",
}


def _owner_knows(cur: psycopg.Cursor, fact: ExtractedFactRow) -> bool:
    cur.execute(_ON_LIST[fact.entity_type], {"id": fact.entity_id})
    return cur.fetchone() is not None


def _card_identity_block(cur: psycopg.Cursor, fact: ExtractedFactRow) -> str | None:
    """Why a card's identity fact cannot publish now, or None. Locks the card row."""
    cur.execute(
        "SELECT lifecycle, network FROM card_products WHERE id = %s FOR UPDATE",
        (fact.entity_id,),
    )
    row = cur.fetchone()
    if row is None:
        return UNKNOWN_CARD
    lifecycle, network = (
        (row["lifecycle"], row["network"]) if isinstance(row, dict) else (row[0], row[1])
    )
    if network is None and lifecycle != "rejected":
        return CONFLICT_DETAIL_NETWORK_UNKNOWN
    return None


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

        cur.execute(
            "SELECT g.id, g.lifecycle, EXISTS (SELECT 1 FROM extracted_facts f"
            "    WHERE f.entity_type = 'lounge_programme' AND f.entity_id = g.id)"
            "  OR EXISTS (SELECT 1 FROM lounge_programmes o WHERE o.same_as = g.id) AS found"
            " FROM lounge_programmes g"
        )
        rows = cur.fetchall()
        lists = {r["id"]: r["lifecycle"] for r in rows}
        found = {r["id"] for r in rows if r["found"]}
        for fact in _candidates(conn):
            list_id, unresolved = _list_and_unknowns(fact)
            if unresolved:
                _hold_for_review(cur, run, fact, [], UNRESOLVED)
                continue
            if lists.get(list_id) == "rejected":
                cur.execute(
                    "UPDATE extracted_facts SET status = 'rejected', status_reason = %s"
                    " WHERE id = %s",
                    (LIST_REJECTED, fact.id),
                )
                rejected_n += 1
                continue
            if lists.get(list_id) == "candidate":
                continue
            published = published_for_key(conn, fact.entity_type, fact.entity_id, fact.field)
            if (
                list_id in found
                and fact.review_decision is None
                and not published
                and not _owner_knows(cur, fact)
            ):
                continue
            card_identity = fact.entity_type == "card_product" and is_identity(
                fact.entity_type, fact.field
            )
            if card_identity:
                blocked = _card_identity_block(cur, fact)
                if blocked is not None:
                    _hold_for_review(cur, run, fact, published, blocked)
                    continue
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
            if card_identity:
                # The only way a discovered card becomes listed. A rejected card stays
                # rejected; a listed one is already there (a rename).
                cur.execute(
                    "UPDATE card_products SET lifecycle = 'listed'"
                    " WHERE id = %s AND lifecycle = 'candidate'",
                    (fact.entity_id,),
                )

            if fact.entity_type == "lounge_programme" and is_identity(fact.entity_type, fact.field):
                cur.execute(
                    "UPDATE lounge_programmes SET lifecycle = 'listed'"
                    " WHERE id = %s AND lifecycle = 'candidate' RETURNING id",
                    (fact.entity_id,),
                )
                if cur.fetchone() is not None:
                    lists[fact.entity_id] = "listed"

            reason = (
                "review_approved" if fact.review_decision == "approved" else "auto_publish_tier1"
            )
            ledger_ids.append(
                _write_ledger(
                    cur,
                    run,
                    fact,
                    change_kind=plan.change_kind,
                    reason=reason,
                    old_value=None if plan.previous_fact_id is None else Jsonb(plan.previous_value),
                    new_value=Jsonb(fact.value),
                    effective=(plan.effective_from, plan.effective_to),
                    previous_fact_id=plan.previous_fact_id,
                    note=_note(plan),
                )
            )
        withdrawn = _withdraw_duplicates(conn, cur, run)
        ledger_ids.extend(withdrawn)
    return PublishResult(
        published=published_n,
        superseded=superseded_n,
        rejected=rejected_n,
        ledger_ids=ledger_ids,
        withdrawn=len(withdrawn),
    )


def _write_ledger(
    cur: psycopg.Cursor,
    run: Run,
    fact: ExtractedFactRow,
    *,
    change_kind: str | None,
    reason: str,
    old_value: Jsonb | None,
    new_value: Jsonb,
    effective: tuple[date | None, date | None],
    previous_fact_id: int | None,
    note: str | None,
) -> int:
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
            change_kind,
            reason,
            fact.entity_type,
            fact.entity_id,
            fact.field,
            old_value,
            new_value,
            *effective,
            fact.id,
            previous_fact_id,
            fact.source_id,
            fact.tier,
            fact.citation_document_sha256,
            fact.citation_page,
            fact.citation_quote,
            note,
        ),
    )
    row = cur.fetchone()
    return row["id"] if isinstance(row, dict) else row[0]  # type: ignore[index]


def _withdraw_duplicates(conn: psycopg.Connection, cur: psycopg.Cursor, run: Run) -> list[int]:
    """Take back published rules that say what another published series already says.

    The fact with more authority stays, then the older one. The other becomes a conflict
    the owner can reject, or accept if the two really differ. A pair in which the owner
    approved either fact is left alone, so an accepted fact is not taken back again.
    Periods already over are history and stay. Returns the ledger row ids."""
    ledger_ids: list[int] = []
    kept: list[ExtractedFactRow] = []
    categories = spend_category_ids(conn)
    for fact in published_rules(conn):
        if fact.effective_to is not None and fact.effective_to <= run.run_date:
            continue
        stays = next(
            (
                k
                for k in kept
                if "approved" not in (fact.review_decision, k.review_decision)
                and facts_overlap(fact, k)
                and same_benefit(fact, k, categories) == "duplicate"
            ),
            None,
        )
        if stays is None:
            kept.append(fact)
            continue
        detail = (
            f"{DUPLICATE_BENEFIT}: series {fact.entity_id} was published and repeats series"
            f" {stays.entity_id} (fact {stays.id}); withdrawn"
        )
        cur.execute(
            "UPDATE extracted_facts SET status = 'conflict', status_reason = %s WHERE id = %s",
            (DUPLICATE_BENEFIT, fact.id),
        )
        cur.execute(
            "INSERT INTO conflicts (run_id, fact_id, existing_fact_id, kind, detail)"
            " SELECT %s, %s, %s, 'needs_review', %s"
            " WHERE NOT EXISTS (SELECT 1 FROM conflicts WHERE fact_id = %s AND status = 'open')",
            (run.id, fact.id, stays.id, detail, fact.id),
        )
        ledger_ids.append(
            _write_ledger(
                cur,
                run,
                fact,
                change_kind="withdrawn",
                reason=DUPLICATE_BENEFIT,
                old_value=Jsonb(fact.value),
                new_value=Jsonb(None),
                effective=(fact.effective_from, fact.effective_to),
                previous_fact_id=None,
                note=f"repeats series {stays.entity_id} (fact {stays.id}), which stays published",
            )
        )
    return ledger_ids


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
