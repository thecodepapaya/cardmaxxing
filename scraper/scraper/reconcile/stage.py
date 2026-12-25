"""Reconcile stage (server-interfaces.md 4.3 and 4.4).

Two housekeeping steps come first. Lounge facts stored under the old id, without
terminal and zone, get today's id (``_rekey_lounges``). Open
``same_tier_disagrees`` conflicts between tier 1 facts that no longer disagree
under the current rules are closed and their facts decided again
(``_release_settled``).

Then it works on every unreviewed ``staging`` fact, in id order. Those are tonight's
facts, plus any left by an earlier run that stopped between extract and publish.
A leftover fact from a document that is no longer its source's current one
(``sources.last_sha256``) is ``rejected`` first, ``status_reason =
'document_superseded'``, so it cannot compete with the newer document. So is a lounge or a
card link the owner refused before and that is read again in the same words
(``'refused_before'``). Then:

0. status_reason carries one of ``HELD_REASONS`` (the document names a spend
   category no spend_categories key fits, D86, or a merchant code the table cannot
   place, D106; a condition no field can state; a list, place, card or rule code
   could not settle, D108) -> ``conflict``
   (``needs_review``, detail = that text), so the owner sees the terms; with an unverified citation as well, kind
   ``citation_not_found`` with the same text in the detail. Checked before
   the unchanged rule, so such a fact never auto-publishes and is never
   quietly rejected as unchanged.
1. citation not verified -> ``conflict`` (``citation_not_found``; the detail names the
   numbers, codes or names when it is they that stand in no quote).
2. same value and same dates as the published fact covering that period ->
   ``rejected`` with ``status_reason = 'unchanged'``. When only the wording
   differs (``benefits.WORDING_FIELDS``) a tier 2 or 3 fact is ``rejected`` with
   ``'wording_only'``; a tier 1 fact goes on, so the newest wording publishes.
3. another of these staging facts for the same entity, field and an
   overlapping period disagrees on more than wording: same tier -> both ``conflict``
   (``same_tier_disagrees``); different tiers -> the lower-authority one
   (higher tier number) becomes ``conflict`` (``lower_tier_disagrees``). When
   they agree, one is enough: a tier 2 or 3 fact that a tier 1 fact publishing
   tonight already covers, or that a newer fact of its tier repeats, is
   ``rejected`` (``'unchanged'`` or ``'wording_only'``).
   A benefit_rule of a series with nothing published that looks like the same
   benefit as another published or about-to-publish series of that product
   (``benefits.same_benefit``) -> ``conflict`` (``needs_review``, status_reason
   ``duplicate_benefit``). So does a new version of a published series that would
   be a second quota series of its product and type (``benefits.quota_clash``).
4. tier 1 -> stays ``staging``: it publishes tonight, even when it changes a
   published value. One exception (D109): a card's ``not_earned`` from another source than
   the published one, or than one publishing before it tonight, that leaves out a category
   or code of it -> ``conflict`` (``needs_review``, detail starting ``shorter_list``).
5. tier 2 or 3 -> ``conflict``, kind by comparison with the published fact P
   for that period (``lower_tier_disagrees`` when P has more authority,
   ``higher_tier_disagrees`` when less, ``same_tier_disagrees`` when equal,
   ``needs_review`` when there is no P).

A lower tier never overwrites anything here: it only ever becomes a conflict.
Every fact moved to ``conflict`` gets exactly one open ``conflicts`` row.

Identity facts (``issuer``/``card_product``, field ``identity``, written by discover
only, and ``lounge_programme``, by extract) say that a bank, a card or a list exists. They never publish on their own, whatever their
tier: each goes to review (``needs_review``, detail starting ``identity``) and waits on
the review page's ``/discovered``. One that repeats the published identity is
``rejected`` as ``unchanged``; one that differs from it goes to review as a rename.
They are also not rejected as ``document_superseded``: discover stages an identity once,
when it mints the card, so a listing page that changed before the owner looked must not
leave a candidate with nothing to confirm.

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
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from datetime import date
from typing import Any

import psycopg

from scraper.core.codes import covers
from scraper.core.db import fetch_all, transaction
from scraper.core.log import get_logger
from scraper.core.models import IDENTITY_FIELD, ExtractedFactRow, ReconcileResult, Run
from scraper.lounges.normalise import listing_entity_id
from scraper.reconcile.benefits import engine_value, not_a_benefit, quota_clash, same_benefit
from scraper.reconcile.periods import contains, facts_overlap

log = get_logger(__name__)

# status_reason of a rule fact held back, or taken back, as a second copy of a benefit.
DUPLICATE_BENEFIT = "duplicate_benefit"
# First word of the conflict detail of a not_earned that would drop part of the list.
SHORTER_LIST = "shorter_list"
UNCHANGED = "unchanged"
WORDING_ONLY = "wording_only"
REFUSED_BEFORE = "refused_before"
# In the id of a lounge fact, the part (list, place, card or rule) code could not settle.
UNKNOWN = "x"
# Why extract holds a fact for the owner (server-interfaces.md 4.4): each is followed by
# ': "<printed words>"'. ``unknown_category`` always comes last.
HELD_REASONS = (
    "not_expressible",
    "list_unknown",
    "place_unknown",
    "card_unknown",
    "rule_unknown",
    "zones_unknown",
    "lounge_unknown",
    "programme_ambiguous",
    "unknown_category",
)
# First word of the conflict detail of every identity fact (the review page keeps these
# off /conflicts and shows them on /discovered).
IDENTITY_DETAIL = "identity"
IDENTITY_ENTITY_TYPES = ("issuer", "card_product", "lounge_programme")

FACT_COLUMNS = (
    "id, run_id, entity_type, entity_id, field, value, source_id, tier, effective_from,"
    " effective_to, citation_document_sha256, citation_page, citation_quote,"
    " citation_verified, status, status_reason, review_decision, reviewed_at, review_note,"
    " published_at, superseded_by, created_at, updated_at"
)


# extract writes 'citation_not_found: <why>' first and the held reasons after it in
# status_reason (extract/stage.py). A <why> that is one word is a code; any other says
# which number, code or name stands in no quote.
_HELD_RE = re.compile(rf"(?:^|; )((?:{'|'.join(HELD_REASONS)}): .*)\Z", re.DOTALL)
# "12. " or "12 " before a line of a list.
_LINE_NUMBER_RE = re.compile(r"\A\d{1,3}(?:[.):|]\s*|\s+)")
_WHY_RE = re.compile(r"citation_not_found: (.* .*)\Z", re.DOTALL)


def is_identity(entity_type: str, field: str) -> bool:
    """True for the fact that says an issuer or a card exists (discover writes it), or a
    list of lounges (extract does)."""
    return field == IDENTITY_FIELD and entity_type in IDENTITY_ENTITY_TYPES


def held_detail(status_reason: str | None) -> str | None:
    """Why only the owner can settle a staged fact, from its status_reason, if anything."""
    m = _HELD_RE.search(status_reason or "")
    return m.group(1) if m else None


def citation_detail(status_reason: str | None) -> str:
    """The conflict detail of a fact whose citation does not hold."""
    text = status_reason or ""
    held = _HELD_RE.search(text)
    m = _WHY_RE.match(text[: held.start()] if held else text)
    return m.group(1) if m else "quote not found in document"


@dataclass(frozen=True)
class Verdict:
    """What reconcile decided for one fact."""

    status: str  # 'staging' | 'conflict' | 'rejected'
    kind: str | None = None  # conflict kind
    existing_fact_id: int | None = None
    reason: str | None = None  # status_reason of a rejected fact / conflict detail
    status_reason: str | None = None  # of a conflict, when it is not the kind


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
    return p is not None and fact.value == p.value and _same_dates(fact, p)


def _agree(a: ExtractedFactRow, b: ExtractedFactRow) -> bool:
    """Equal in everything but wording."""
    return engine_value(a.entity_type, a.value) == engine_value(b.entity_type, b.value)


def _repeats(a: ExtractedFactRow, b: ExtractedFactRow) -> str:
    return UNCHANGED if a.value == b.value else WORDING_ONLY


def _disagree(a: ExtractedFactRow, b: ExtractedFactRow) -> bool:
    return _key(a) == _key(b) and facts_overlap(a, b) and not _agree(a, b)


def _same_dates(fact: ExtractedFactRow, p: ExtractedFactRow) -> bool:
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
    rules: Sequence[ExtractedFactRow] = (),
    categories: frozenset[str] = frozenset(),
    refused: frozenset[int] = frozenset(),
) -> dict[int, Verdict]:
    """Pure decision logic for the staging facts (in id order).

    ``rules``: every published benefit_rule fact, of any series. ``categories``: every
    spend category id. ``refused``: the published facts the owner marked as not right; the
    same in other words is a new statement, never a repetition."""
    verdicts: dict[int, Verdict] = {}

    # Identity facts are decided here, completely: they never reach step 4.
    waiting: dict[tuple[str, str, str], list[object]] = {}
    for f in facts:
        if is_identity(f.entity_type, f.field):
            verdicts[f.id] = _decide_identity(f, published.get(_key(f), []), night, waiting)

    # Steps 0, 1 and 2.
    for f in facts:
        if f.id in verdicts:
            continue
        held = held_detail(f.status_reason)
        if held is not None:
            if f.citation_verified:
                verdicts[f.id] = Verdict("conflict", "needs_review", None, held)
            else:
                verdicts[f.id] = Verdict(
                    "conflict",
                    "citation_not_found",
                    None,
                    f"{citation_detail(f.status_reason)}; {held}",
                )
            continue
        if not f.citation_verified:
            verdicts[f.id] = Verdict(
                "conflict", "citation_not_found", None, citation_detail(f.status_reason)
            )
            continue
        p = covering_published(f, published.get(_key(f), []), night)
        if (
            p is not None
            and p.id in refused
            and not same_words(f.entity_type, f.citation_quote, p.citation_quote)
        ):
            continue
        if is_unchanged(f, p):
            verdicts[f.id] = Verdict("rejected", reason=UNCHANGED)
        elif (
            p is not None
            and f.tier > 1
            and p.tier <= f.tier
            and _agree(f, p)
            and _same_dates(f, p)
            # One that is in no snapshot does not make a rule that names its reward redundant.
            and not (p.entity_type == "benefit_rule" and not_a_benefit(p.value))
        ):
            verdicts[f.id] = Verdict("rejected", reason=WORDING_ONLY)

    # Step 3: disagreement between the staging facts themselves.
    live = [f for f in facts if f.id not in verdicts]
    for i, a in enumerate(live):
        for b in live[i + 1 :]:
            if not _disagree(a, b):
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

    _drop_repeats(live, verdicts, night)
    _hold_duplicate_benefits(live, rules, verdicts, night, categories)

    _hold_shorter_lists(facts, published, verdicts, night)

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


def left_out(new: Mapping[str, Any], old: Mapping[str, Any]) -> list[str]:
    """What the ``not_earned`` value ``old`` names and ``new`` does not."""
    codes = [f"MCC {i}" for i in old["mcc"] if not covers(new["mcc"], i)]
    return [*(c for c in old["categories"] if c not in new["categories"]), *codes]


def _hold_shorter_lists(
    facts: list[ExtractedFactRow],
    published: dict[tuple[str, str, str], list[ExtractedFactRow]],
    verdicts: dict[int, Verdict],
    night: date,
) -> None:
    """Hold a tier 1 ``not_earned`` that would drop what another source says (D109).

    A bank lists its exclusions in several documents, and one that names fewer does not
    take the others back. The same source read again does: that is the bank's change."""
    coming: list[ExtractedFactRow] = []
    # In the order publish takes them: of two, the later one replaces the earlier.
    for f in sorted(facts, key=lambda f: (f.effective_from or date.min, f.id)):
        if f.field != "not_earned" or f.tier != 1 or f.id in verdicts:
            continue
        before = [o for o in coming if _key(o) == _key(f) and facts_overlap(o, f)]
        current = before[-1] if before else covering_published(f, published.get(_key(f), []), night)
        if current is not None and current.source_id != f.source_id:
            missing = left_out(f.value, current.value)
            if missing:
                verdicts[f.id] = Verdict(
                    "conflict",
                    "needs_review",
                    current.id,
                    f"{SHORTER_LIST}: leaves out {', '.join(missing)}, which fact {current.id}"
                    " from another source names",
                )
                continue
        coming.append(f)


def _decide_identity(
    f: ExtractedFactRow,
    published: Sequence[ExtractedFactRow],
    night: date,
    waiting: dict[tuple[str, str, str], list[object]],
) -> Verdict:
    """An identity fact goes to review, unless it says what is published or what an
    earlier fact of this batch already asks the owner."""
    if not f.citation_verified:
        return Verdict(
            "conflict",
            "citation_not_found",
            None,
            f"{IDENTITY_DETAIL}: quote not found in document",
        )
    p = covering_published(f, published, night)
    if p is not None and f.value == p.value:
        return Verdict("rejected", reason=UNCHANGED)
    asked = waiting.setdefault(_key(f), [])
    if f.value in asked:
        return Verdict("rejected", reason=UNCHANGED)
    asked.append(f.value)
    if p is None:
        return Verdict(
            "conflict", "needs_review", None, f"{IDENTITY_DETAIL}: waits for owner review"
        )
    return Verdict(
        "conflict",
        "needs_review",
        p.id,
        f"{IDENTITY_DETAIL}: differs from published fact {p.id} (rename)",
    )


def _drop_repeats(live: list[ExtractedFactRow], verdicts: dict[int, Verdict], night: date) -> None:
    """Reject tier 2 and 3 facts that another of tonight's facts makes redundant."""
    for f in live:
        if f.tier == 1 or f.id in verdicts:
            continue
        for other in live:
            if other.id in verdicts or _key(other) != _key(f) or not _agree(f, other):
                continue
            covered = (
                other.tier == 1
                and _same_dates(f, other)
                and (
                    f.effective_from is not None
                    or contains(other.effective_from, other.effective_to, night)
                )
            )
            newer = (
                other.tier == f.tier
                and other.id > f.id
                and (other.effective_from, other.effective_to) == (f.effective_from, f.effective_to)
            )
            if covered or newer:
                verdicts[f.id] = Verdict("rejected", reason=_repeats(f, other))
                break


def _hold_duplicate_benefits(
    live: list[ExtractedFactRow],
    rules: Sequence[ExtractedFactRow],
    verdicts: dict[int, Verdict],
    night: date,
    categories: frozenset[str],
) -> None:
    """Send a new rule series that repeats a known benefit to review.

    A new version of a published series is held only when it would put a second quota
    series of its product and type in force, which no snapshot can carry."""
    known = list(rules)
    published_series = {p.entity_id for p in rules}
    pending = [f for f in live if f.entity_type == "benefit_rule" and f.id not in verdicts]
    for f in sorted(pending, key=lambda f: (f.tier, f.entity_id not in published_series, f.id)):
        for other in known:
            if not facts_overlap(f, other):
                continue
            if f.entity_id in published_series and not (
                quota_clash(f, other) and (other.effective_to is None or other.effective_to > night)
            ):
                continue
            match = same_benefit(f, other, categories)
            if match is not None:
                prefix = "" if match == "duplicate" else "possible_"
                verdicts[f.id] = Verdict(
                    "conflict",
                    "needs_review",
                    other.id,
                    f"{prefix}{DUPLICATE_BENEFIT}: series {f.entity_id} looks like the same"
                    f" benefit as series {other.entity_id} (fact {other.id})",
                    DUPLICATE_BENEFIT,
                )
                break
        if f.tier == 1 and f.id not in verdicts:
            known.append(f)


def published_rules(conn: psycopg.Connection) -> list[ExtractedFactRow]:
    """Every published benefit rule, the most authoritative and oldest first.

    One that is no benefit (``not_a_benefit``) is in no snapshot, so it is left out here
    too: a real benefit is never held back or withdrawn as its duplicate."""
    rows = fetch_all(
        conn,
        ExtractedFactRow,
        f"SELECT {FACT_COLUMNS} FROM extracted_facts"
        " WHERE status = 'published' AND entity_type = 'benefit_rule' AND field = 'rule'"
        " ORDER BY tier, id",
    )
    return [f for f in rows if not_a_benefit(f.value) is None]


def spend_category_ids(conn: psycopg.Connection) -> frozenset[str]:
    return frozenset(r["id"] for r in conn.execute("SELECT id FROM spend_categories"))


def _rekey_lounges(conn: psycopg.Connection) -> int:
    """Give lounge facts stored as <programme>:<CODE>:<name> the id with terminal and zone.

    Only the key changes, so there is nothing for the ledger to record. A published fact
    whose new id is already published for the same days keeps the old one."""
    rows = conn.execute(
        "SELECT id, entity_id, value FROM extracted_facts"
        " WHERE entity_type = 'lounge_listing' AND field = 'listing'"
        "   AND status IN ('staging', 'conflict', 'published')"
        "   AND split_part(entity_id, ':', 2) NOT LIKE '%/%'"
        " ORDER BY id"
    ).fetchall()
    changed = 0
    for r in rows:
        try:
            new_id = listing_entity_id(r["entity_id"].split(":", 1)[0], r["value"])
        except (KeyError, TypeError, AttributeError) as exc:
            log.warning(
                "reconcile.lounge_not_rekeyed", extra={"fact_id": r["id"], "error": repr(exc)}
            )
            continue
        changed += conn.execute(
            "UPDATE extracted_facts f SET entity_id = %(new)s WHERE f.id = %(id)s"
            " AND NOT (f.status = 'published' AND EXISTS (SELECT 1 FROM extracted_facts o"
            "   WHERE o.status = 'published' AND o.entity_type = f.entity_type"
            "     AND o.field = f.field AND o.entity_id = %(new)s"
            "     AND daterange(o.effective_from, o.effective_to, '[)')"
            "      && daterange(f.effective_from, f.effective_to, '[)')))",
            {"new": new_id, "id": r["id"]},
        ).rowcount
    return changed


def _release_settled(conn: psycopg.Connection, run: Run) -> int:
    """Decide again on tier 1 facts held only by a disagreement the current rules do not see.

    A fact is released when it agrees with the fact its conflict names, whatever became of
    that one, and with every other pending or published fact of its key. Anything the owner
    has decided, and anything that still disagrees, stays as it is."""
    held = conn.execute(
        "SELECT c.id AS conflict_id, c.fact_id, c.existing_fact_id"
        "  FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id"
        " WHERE c.status = 'open' AND c.kind = 'same_tier_disagrees'"
        "   AND c.existing_fact_id IS NOT NULL"
        "   AND f.status = 'conflict' AND f.review_decision IS NULL AND f.tier = 1"
        " ORDER BY c.id FOR UPDATE OF c, f"
    ).fetchall()
    if not held:
        return 0
    ids = [i for h in held for i in (h["fact_id"], h["existing_fact_id"])]
    facts = fetch_all(
        conn,
        ExtractedFactRow,
        f"SELECT {FACT_COLUMNS} FROM extracted_facts WHERE id = ANY(%(ids)s)"
        "    OR (status IN ('staging', 'conflict', 'published') AND citation_verified"
        "        AND tier = 1 AND (entity_type, entity_id, field) IN"
        "            (SELECT entity_type, entity_id, field FROM extracted_facts"
        "              WHERE id = ANY(%(ids)s)))",
        {"ids": ids},
    )
    by_id = {f.id: f for f in facts}
    current = [
        f
        for f in facts
        if f.status in ("staging", "conflict", "published") and held_detail(f.status_reason) is None
    ]
    released = [
        h
        for h in held
        if not _disagree(by_id[h["fact_id"]], by_id[h["existing_fact_id"]])
        and not any(_disagree(by_id[h["fact_id"]], o) for o in current)
        and not any(
            o.review_decision is not None and _key(o) == _key(by_id[h["fact_id"]]) for o in facts
        )
    ]
    for h in released:
        conn.execute(
            "UPDATE conflicts SET status = 'resolved', resolution = 'accept_new',"
            " resolved_at = now(), resolution_note = %s WHERE id = %s",
            (
                f"Closed by the scraper, run {run.id}: the two facts do not disagree under the"
                " current rules; the fact is decided again.",
                h["conflict_id"],
            ),
        )
        conn.execute(
            "UPDATE extracted_facts SET status = 'staging', status_reason = NULL WHERE id = %s",
            (h["fact_id"],),
        )
    return len(released)


def same_words(entity_type: str, a: str, b: str) -> bool:
    """Whether two quotes say the same: case and spaces aside and, for a lounge, the number
    its list gives the line, which moves when another lounge is added above it."""

    def words(quote: str) -> str:
        text = " ".join(quote.split()).casefold()
        return _LINE_NUMBER_RE.sub("", text) if entity_type == "lounge_listing" else text

    return words(a) == words(b)


def _drop_refused_lounges(conn: psycopg.Connection) -> int:
    """Reject a room or card link the owner refused before, read again in the same words.

    A line that says anything else is a new statement, and waits for the owner again."""
    rows = conn.execute(
        "SELECT f.id, f.entity_type, f.citation_quote AS quote, o.citation_quote AS refused"
        "  FROM extracted_facts f JOIN extracted_facts o"
        "    ON o.entity_type = f.entity_type AND o.entity_id = f.entity_id"
        "   AND o.field = f.field AND o.id < f.id AND o.review_decision = 'rejected'"
        " WHERE f.status = 'staging' AND f.review_decision IS NULL"
        "   AND f.entity_type IN ('lounge_listing', 'card_programme')"
        "   AND NOT EXISTS (SELECT 1 FROM extracted_facts y"
        "     WHERE y.entity_type = o.entity_type AND y.entity_id = o.entity_id"
        "       AND y.field = o.field AND y.id > o.id AND y.review_decision = 'approved')"
    ).fetchall()
    ids = {r["id"] for r in rows if same_words(r["entity_type"], r["quote"], r["refused"])}
    return conn.execute(
        "UPDATE extracted_facts SET status = 'rejected', status_reason = %s WHERE id = ANY(%s)",
        (REFUSED_BEFORE, sorted(ids)),
    ).rowcount


def _refused_published(conn: psycopg.Connection) -> frozenset[int]:
    """Published lounge facts whose row the owner marked "Not right": the row still has the
    fact, or the owner kept the refusal when the fact came."""
    rows = conn.execute(
        "SELECT fact_id AS id FROM programme_lounges"
        "  WHERE fact_id IS NOT NULL AND owner_decision = 'rejected'"
        " UNION SELECT fact_id FROM card_programmes"
        "  WHERE fact_id IS NOT NULL AND owner_decision = 'rejected'"
        " UNION SELECT fact_id FROM conflicts"
        "  WHERE kind = 'owner_review_disagrees' AND status = 'resolved'"
        "    AND resolution = 'keep_existing' AND detail LIKE '%; owner rejected %'"
    ).fetchall()
    return frozenset(r["id"] for r in rows)


def reconcile(conn: psycopg.Connection, run: Run) -> ReconcileResult:
    """Classify the staging facts of this and earlier runs. One transaction; idempotent."""
    auto = conflicts = unchanged = duplicates = 0
    with transaction(conn):
        rekeyed = _rekey_lounges(conn)
        released = _release_settled(conn, run)
        conn.execute(
            "UPDATE extracted_facts f"
            " SET status = 'rejected', status_reason = 'document_superseded'"
            " FROM sources s"
            " WHERE s.id = f.source_id AND f.status = 'staging' AND f.review_decision IS NULL"
            " AND f.run_id <> %s AND s.last_sha256 <> f.citation_document_sha256"
            " AND NOT (f.field = %s AND f.entity_type = ANY(%s))",
            (run.id, IDENTITY_FIELD, list(IDENTITY_ENTITY_TYPES)),
        )
        unchanged += _drop_refused_lounges(conn)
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

        verdicts = decide(
            facts,
            published,
            run.run_date,
            published_rules(conn),
            spend_category_ids(conn),
            _refused_published(conn),
        )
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
                duplicates += v.status_reason == DUPLICATE_BENEFIT
                cur.execute(
                    "UPDATE extracted_facts SET status = 'conflict', status_reason = %s"
                    " WHERE id = %s",
                    (v.status_reason or v.kind, f.id),
                )
                cur.execute(
                    "INSERT INTO conflicts (run_id, fact_id, existing_fact_id, kind, detail)"
                    " SELECT %s, %s, %s, %s, %s"
                    " WHERE NOT EXISTS (SELECT 1 FROM conflicts"
                    "                    WHERE fact_id = %s AND status = 'open')",
                    (run.id, f.id, v.existing_fact_id, v.kind, v.reason, f.id),
                )
    return ReconcileResult(
        auto_publishable=auto,
        conflicts=conflicts,
        unchanged=unchanged,
        duplicate_benefits=duplicates,
        released_conflicts=released,
        rekeyed_lounges=rekeyed,
    )
