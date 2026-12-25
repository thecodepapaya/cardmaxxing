"""The extract stage (server-interfaces.md 4.3, 4.4).

For each new tier 1-3 document: write its per-page text to raw_document_pages,
ask the model for catalog facts chunk by chunk, check each fact's citation
against the stored page text, and write the facts to extracted_facts with
status 'staging'.

The citation check (D38): a fact whose quote is not found literally (after
whitespace normalisation only) is written with citation_verified = false and
status_reason 'citation_not_found: <why>'. Such a fact can never auto-publish:
reconcile turns it into a citation_not_found conflict for review, and the
database refuses to publish it without a human approval. Facts with no quote at
all are dropped and only counted.

Each document is its own unit of work. Its facts and its outcome
(document_extractions, see state.py) are committed together, and no transaction
is open while the model is working. A document that fails is recorded and
skipped, and stays pending for the next run until it has used up its attempts.
A failure that would hit every document (bad key, no credit, no endpoint, or
several provider failures in a row) stops the stage instead: it raises when no
document was extracted, else it returns what was done, so the later stages can
use it. Whatever is left over makes the result, and the run, partial.

Unmapped spend categories (D86): a benefit_rule fact whose document names a
spend category no spend_categories key fits keeps that term (facts.py) and is
written with status_reason 'unknown_category: <list> "<term>"; ...'. Reconcile
turns it into a needs_review conflict whose detail shows the terms, so a
category the document names is never silently lost. When the citation also
fails, the two reasons are joined: 'citation_not_found: <why>; unknown_category: ...'
(unknown_category always last). A merchant code the table cannot place is such a term
too, 'excluded "MCC 9999"' (mcc.py).

Everything else a fact states must be printed too (D108): every number of a rule in one of
its quotes, a lounge's name and place in or beside its quote, a markup's percentage. A fact
that misses one is unverified, and the reason names it.

What only the owner can settle (``ExtractedFact.held``: a condition no field can state, a
place, card, list or rule the document leaves open) is written between those two reasons:
'<citation>; not_expressible: "..."; unknown_category: ...'.

Merchant codes (D106) need a citation of their own: a fact with a code that stands in
neither its quote nor its mcc_quote, or whose mcc_quote is not in the document, is
unverified like one with a wrong quote.

Scope (P37). The model is told only about the source's issuer and that issuer's
listed cards (every issuer and listed card when the source names no issuer), so
the message does not grow with the catalog, and a fact about anything else is
dropped as an unknown entity. Candidate and rejected cards are never listed: a
document cannot bring a card nobody reviewed into the catalog.

Budgets. No new document is started after TIME_BUDGET_S, after
EXTRACT_MAX_CALLS model calls in this stage, or once the night's model cost
(discover's included) has reached LLM_MAX_COST_USD. What is left stays pending
and the result is partial.
"""

from __future__ import annotations

import json
import time
from collections.abc import Callable, Iterable, Mapping, Sequence
from dataclasses import asdict, dataclass, field, replace
from typing import Any

import psycopg

from scraper.core.config import Settings
from scraper.core.db import Jsonb, end_read, fetch_all, select_rows, transaction
from scraper.core.llm import LLMClient, LLMError, LLMUsage, stated_spend
from scraper.core.log import get_logger
from scraper.core.models import (
    ChangedDocument,
    ExtractedFact,
    ExtractedFactRow,
    ExtractResult,
    RawDocumentRow,
    Run,
    SourceRow,
    summarise_result,
)
from scraper.discover.names import fold, networks_named
from scraper.extract.chunking import DEFAULT_MAX_CHARS, chunk_pages
from scraper.extract.citations import citation_problem, normalise
from scraper.extract.facts import (
    LOUNGE_FIELDS,
    InvalidFact,
    KnownEntities,
    RuleRef,
    build_fact,
    check_text,
    codes_of,
    db_effective_to,
    merge_unmapped,
    missing_codes,
    quotes_of,
    reason,
)
from scraper.extract.lounge_lists import (
    Card,
    Context,
    LoungeReader,
    Programme,
    links_of_rules,
    place_beside,
    printed_terminal,
)
from scraper.extract.mcc import MccTable, load_table
from scraper.extract.prompt import (
    REPLY_SCHEMA,
    SCHEMA_NAME,
    SYSTEM_PROMPT,
    EntityContext,
    RuleSeries,
    user_message,
)
from scraper.extract.reading import CardName, cards_named, doubts, owners_of_lines
from scraper.extract.state import (
    close_earlier_facts,
    given_up_count,
    index_sources,
    is_extracted,
    record,
    refund_attempt,
)
from scraper.extract.stated import (
    around,
    missing_numbers,
    near,
    prints_percent,
    speaks_of_abroad,
    unnamed_type,
)
from scraper.extract.text import DocumentTextError, Page, extract_pages
from scraper.lounges.normalise import normalise_lounge_name
from scraper.reconcile.benefits import not_a_benefit, same_benefit
from scraper.reconcile.stage import DUPLICATE_BENEFIT, FACT_COLUMNS

log = get_logger(__name__)

CITATION_NOT_FOUND = "citation_not_found"
UNKNOWN_CATEGORY = "unknown_category"
MISSING = "not in the quote"

# This many documents in a row failing without an answer from the model means the
# provider, not the documents: stop instead of trying the rest.
MAX_PROVIDER_FAILURES = 3
# Start no new document after this long, so the later stages run well inside the
# nightly time limit; `deadline` (scraper.core.deadline) ends it earlier when needed.
TIME_BUDGET_S = 2 * 60 * 60.0


@dataclass(frozen=True)
class ExtractStageResult(ExtractResult):
    """ExtractResult plus the counts review needs to see in the run stats
    (summarise_result writes every field to pipeline_runs.stats.extract).

    invalid            facts the model proposed that do not fit the catalog,
                       or a rule that gives the cardholder nothing
    skipped_documents  documents whose text could not be read (scanned or
                       encrypted PDF, unsupported type), whose tier is not 1-3,
                       or whose source is an index page (discover's)
    unreadable_sources ids of the sources behind those unreadable documents
    bad_replies        model replies with no "facts" list
    unmapped_categories  facts staged with spend-category terms no
                       spend_categories key fits (they go to review)
    held               facts staged with a condition, list, place, card or rule only the
                       owner can settle
    new_lounge_lists   lounge lists minted as candidates
    codes              merchant codes on the staged facts
    codes_held         those of them the table could not place (their facts go to
                       review)
    extracted_documents  documents extracted completely in this run
    failed_documents   documents that failed in this run
    deferred_documents documents not tried because the stage stopped early
    given_up_documents current documents that used up their attempts
    zero_fact_documents  documents extracted with nothing staged (each one is logged
                       as extract.zero_facts with its source and tier)
    closed_facts       waiting facts replaced by extracting their document again
    model_usage        calls, tokens and cost of this run's model replies
    partial_reason     why documents are left for a later run; None when none are
    """

    invalid: int = 0
    skipped_documents: int = 0
    unreadable_sources: tuple[int, ...] = ()
    bad_replies: int = 0
    unmapped_categories: int = 0
    held: int = 0
    new_lounge_lists: int = 0
    codes: int = 0
    codes_held: int = 0
    extracted_documents: int = 0
    failed_documents: int = 0
    deferred_documents: int = 0
    given_up_documents: int = 0
    zero_fact_documents: int = 0
    closed_facts: int = 0
    model_usage: LLMUsage = field(default_factory=LLMUsage)
    partial_reason: str | None = None


@dataclass(frozen=True)
class _DocumentResult:
    """What one extracted document produced."""

    fact_ids: list[int]
    dropped_uncited: int
    unverified: int
    invalid: int
    bad_replies: int
    unmapped: int
    codes: int
    codes_held: int
    closed: int
    held: int
    new_lists: int


class _OutOfBudget(Exception):
    """The money or the time ran out between two parts of a document."""


def extract_documents(
    conn: psycopg.Connection,
    run: Run,
    changed: Sequence[ChangedDocument],
    *,
    llm: LLMClient,
    max_chunk_chars: int = DEFAULT_MAX_CHARS,
    time_budget: float = TIME_BUDGET_S,
    clock: Callable[[], float] = time.monotonic,
    deadline: float | None = None,
    settings: Settings | None = None,
    max_calls: int | None = None,
    max_cost_usd: float | None = None,
    cost_before_usd: float | None = None,
    mcc: MccTable | None = None,
) -> ExtractResult:
    """Extract cited facts from `changed`, one transaction per document, in the
    order given.

    `changed` is normally ``pending_documents(conn)``, which sets the work order.
    A document already extracted is not sent to the model again; facts it got
    from this run are returned. A document whose text cannot be read (for example
    a scanned PDF) is skipped for good and counted (skipped_documents,
    unreadable_sources). An index source's document is skipped too.

    Budgets: ``max_calls`` (default ``settings.extract_max_calls``) model calls
    in this stage and ``max_cost_usd`` (default ``settings.llm_max_cost_usd``)
    for the night; without ``settings`` the defaults of ``Settings`` apply.
    ``cost_before_usd`` is what the night's model calls cost before this stage
    (discover). When it is None it is taken from what `llm` has already been
    billed (a client shared with discover) or, if larger, from this run's stored
    ``stats.discover.model_usage``. Replies that state no cost count at a high
    estimate (LLMUsage.spend_usd). ``deadline`` is a value of ``clock``: the run's
    own limit for this stage, besides ``time_budget``. ``mcc`` defaults to the table in
    ``settings.pack_dir``.

    The call budget is checked before each document, money and time also between the
    parts of one: a document cut short there is not extracted and stays pending. It
    uses up an attempt only if it had the night's budget to itself, so a document no
    night can pay for is given up instead of being paid for every night.

    Raises LLMError when the model cannot be used and nothing was extracted, and
    psycopg.OperationalError when the database connection is lost.
    """
    fact_ids: list[int] = []
    dropped_uncited = unverified = invalid = bad_replies = unmapped = 0
    held = new_lists = 0
    skipped_docs = extracted = failed = zero_facts = closed = codes = codes_held = 0
    usage_before = replace(llm.usage)
    unreadable: list[int] = []
    # Documents that failed in a row with no answer from the model, and whether
    # each failure used up an attempt.
    streak: list[tuple[ChangedDocument, bool]] = []
    stopped: str | None = None
    handled = 0

    limits = settings if settings is not None else Settings
    if max_calls is None:
        max_calls = limits.extract_max_calls
    if max_cost_usd is None:
        max_cost_usd = limits.llm_max_cost_usd
    if cost_before_usd is None:
        cost_before_usd = max(usage_before.spend_usd, _discover_cost(conn, run))

    catalog = _load_catalog(conn, mcc if mcc is not None else load_table(limits.pack_dir))
    docs = list(dict.fromkeys(changed))
    index = index_sources(conn, [d.source_id for d in docs])
    end_read(conn)
    started = clock()

    def overrun() -> str | None:
        """Why not even the next part of a document may be sent, or None."""
        if clock() - started >= time_budget:
            return "time budget used up"
        if deadline is not None and clock() >= deadline:
            return "time budget used up (the run's RUN_TIME_LIMIT_S)"
        cost = cost_before_usd + llm.usage.since(usage_before).spend_usd
        if cost >= max_cost_usd:
            return f"cost budget used up (${cost:.2f} of LLM_MAX_COST_USD ${max_cost_usd:.2f})"
        return None

    for doc in docs:
        spent = llm.usage.since(usage_before)
        if spent.calls >= max_calls:
            stopped = f"call budget used up ({spent.calls} of EXTRACT_MAX_CALLS {max_calls})"
            break
        if stopped := overrun():
            break
        handled += 1
        if doc.tier not in (1, 2, 3):
            log.warning("extract.skip_tier", extra={"source_id": doc.source_id, "tier": doc.tier})
            skipped_docs += 1
            continue
        if doc.source_id in index:
            log.warning("extract.skip_index", extra={"source_id": doc.source_id})
            skipped_docs += 1
            continue
        if is_extracted(conn, doc):
            existing = conn.execute(
                "SELECT id, citation_verified, status_reason FROM extracted_facts"
                " WHERE run_id = %s AND source_id = %s AND citation_document_sha256 = %s"
                " ORDER BY id",
                (run.id, doc.source_id, doc.sha256),
            ).fetchall()
            end_read(conn)
            fact_ids.extend(r["id"] for r in existing)
            unverified += sum(1 for r in existing if not r["citation_verified"])
            unmapped += sum(
                1 for r in existing if f"{UNKNOWN_CATEGORY}: " in (r["status_reason"] or "")
            )
            continue
        end_read(conn)

        try:
            done = _extract_document(conn, run, doc, llm, catalog, max_chunk_chars, overrun)
        except _OutOfBudget as exc:
            stopped = str(exc)
            alone = spent.calls == 0 and cost_before_usd < max_cost_usd / 2
            if alone:
                with transaction(conn):
                    record(conn, run, doc, "failed", error=f"stopped part-way: {exc}")
                failed += 1
            else:
                handled -= 1
            log.warning("extract.document_cut_short", extra=_failure(doc, exc))
            break
        except DocumentTextError as exc:
            with transaction(conn):
                record(conn, run, doc, "unreadable", error=_describe(exc), counts=False)
            log.warning("extract.document_unreadable", extra=_failure(doc, exc))
            skipped_docs += 1
            unreadable.append(doc.source_id)
        except LLMError as exc:
            counts = exc.scope == "input"
            with transaction(conn):
                record(conn, run, doc, "failed", error=_describe(exc), counts=counts)
            log.warning("extract.document_failed", extra=_failure(doc, exc))
            failed += 1
            streak = [] if exc.answered else [*streak, (doc, counts)]
            if exc.scope == "stop" or len(streak) >= MAX_PROVIDER_FAILURES:
                # The provider is at fault, so none of these used up an attempt.
                with transaction(conn):
                    for failed_doc, counted in streak:
                        if counted:
                            refund_attempt(conn, failed_doc)
                if not extracted:
                    usage = llm.usage.since(usage_before)
                    log.info("extract.model_usage", extra=asdict(usage))
                    raise
                stopped = _describe(exc)
                break
        except psycopg.OperationalError:
            raise  # the connection, not the document
        except Exception as exc:  # one bad document must not stop the night
            if conn.closed:
                raise
            conn.rollback()
            with transaction(conn):
                record(conn, run, doc, "failed", error=_describe(exc))
            log.exception("extract.document_failed", extra=_failure(doc, exc))
            failed += 1
        else:
            extracted += 1
            streak = []
            fact_ids.extend(done.fact_ids)
            dropped_uncited += done.dropped_uncited
            unverified += done.unverified
            invalid += done.invalid
            bad_replies += done.bad_replies
            unmapped += done.unmapped
            held += done.held
            new_lists += done.new_lists
            codes += done.codes
            codes_held += done.codes_held
            closed += done.closed
            if not done.fact_ids:
                zero_facts += 1
                log.warning(
                    "extract.zero_facts",
                    extra={
                        "source_id": doc.source_id,
                        "tier": doc.tier,
                        "dropped_uncited": done.dropped_uncited,
                        "invalid": done.invalid,
                        "bad_replies": done.bad_replies,
                    },
                )

    deferred = len(docs) - handled
    result = ExtractStageResult(
        fact_ids=fact_ids,
        dropped_uncited=dropped_uncited,
        unverified=unverified,
        invalid=invalid,
        skipped_documents=skipped_docs,
        unreadable_sources=tuple(unreadable),
        bad_replies=bad_replies,
        unmapped_categories=unmapped,
        held=held,
        new_lounge_lists=new_lists,
        codes=codes,
        codes_held=codes_held,
        extracted_documents=extracted,
        failed_documents=failed,
        deferred_documents=deferred,
        given_up_documents=given_up_count(conn),
        zero_fact_documents=zero_facts,
        closed_facts=closed,
        model_usage=llm.usage.since(usage_before),
        partial_reason=_partial_reason(extracted, failed, deferred, stopped),
    )
    log.info("extract.done", extra=summarise_result(result))
    return result


def _partial_reason(extracted: int, failed: int, deferred: int, stopped: str | None) -> str | None:
    if not failed and not deferred:
        return None
    text = f"{extracted} documents extracted, {failed} failed, {deferred} not tried"
    return f"{text}; stopped: {stopped}" if stopped else text


def _describe(exc: Exception) -> str:
    return f"{type(exc).__name__}: {exc}"


def _failure(doc: ChangedDocument, exc: Exception) -> dict[str, Any]:
    return {
        "source_id": doc.source_id,
        "sha256": doc.sha256,
        "error_type": type(exc).__name__,
        "error": str(exc)[:500],
    }


def _extract_document(
    conn: psycopg.Connection,
    run: Run,
    doc: ChangedDocument,
    llm: LLMClient,
    catalog: _Catalog,
    max_chunk_chars: int,
    overrun: Callable[[], str | None],
) -> _DocumentResult:
    """Extract one document and commit its facts together with its outcome."""
    with transaction(conn):
        rules = _known_rules(conn, frozenset(i for i, _ in catalog.categories))
        found = select_rows(conn, SourceRow, "sources", "id = %s", (doc.source_id,))
        if not found:
            raise LookupError(f"source {doc.source_id} does not exist")
        source = found[0]
        pages = _document_pages(conn, doc, source)

    # What this source may speak about, and so all the model is told and all a
    # fact may name: its issuer and that issuer's listed cards.
    issuers, products = catalog.scope(source.issuer_id)
    known = KnownEntities(
        issuers=frozenset(i for i, _ in issuers),
        products=frozenset(i for i, _, _ in products),
        categories=frozenset(i for i, _ in catalog.categories),
        mcc=catalog.mcc,
    )
    ctx = EntityContext(
        issuers=issuers,
        products=products,
        categories=catalog.categories,
        source_hint=_source_hint(source, known),
        rule_series=_rule_series(rules, known.products),
    )
    lounges = _lounge_context(conn, catalog, source, doc)
    facts, new_lists, dropped, invalid, bad_replies = _ask_model(
        llm, ctx, lounges, rules, doc.sha256, pages, known, max_chunk_chars, overrun,
        source.card_product_id if source.source_type == "issuer_page" else None,
    )  # fmt: skip

    fact_ids: list[int] = []
    unverified = unmapped = held = codes = codes_held = 0
    page_map = {p.number: p.text for p in pages}
    with transaction(conn):
        _insert_lists(conn, new_lists)
        for fact in facts:
            problem = _problem(fact, page_map)
            codes += len(codes_of(fact))
            codes_held += sum(term.startswith("MCC ") for _, term in fact.unmapped_categories)
            fact_ids.append(_insert_fact(conn, run, source, fact, problem))
            if problem is not None:
                unverified += 1
                log.info(
                    "extract.citation_not_found",
                    extra={
                        "source_id": source.id,
                        "entity_type": fact.entity_type,
                        "entity_id": fact.entity_id,
                        "field": fact.field,
                        "reason": problem,
                    },
                )
            if fact.held:
                held += 1
                log.info(
                    "extract.held",
                    extra={"entity_id": fact.entity_id, "reasons": list(fact.held)},
                )
            if fact.unmapped_categories:
                unmapped += 1
                log.warning(
                    "extract.unmapped_category",
                    extra={
                        "source_id": source.id,
                        "entity_id": fact.entity_id,
                        "terms": [f"{lst}: {term}" for lst, term in fact.unmapped_categories],
                    },
                )
        # A second extraction that found nothing must not empty the review queue.
        closed = close_earlier_facts(conn, run, doc, fact_ids) if fact_ids else 0
        record(conn, run, doc, "succeeded", counts=False)
    catalog.programmes.extend(new_lists)
    return _DocumentResult(
        fact_ids, dropped, unverified, invalid, bad_replies, unmapped, codes, codes_held, closed,
        held, len(new_lists),
    )  # fmt: skip


def _insert_lists(conn: psycopg.Connection, lists: Sequence[Programme]) -> None:
    """A list found in a document exists as a candidate, so that its rooms have an id to be
    staged under. Only the owner makes it 'listed' (its identity fact, publish)."""
    for p in lists:
        conn.execute(
            "INSERT INTO lounge_programmes (id, name, operator, issuer_id, label, lifecycle)"
            " VALUES (%s, %s, %s, %s, %s, 'candidate')",
            (p.id, p.name, p.operator, p.issuer_id, p.label),
        )
        log.info("extract.lounge_list_found", extra={"programme_id": p.id, "list_name": p.name})


def _lounge_context(
    conn: psycopg.Connection, catalog: _Catalog, source: SourceRow, doc: ChangedDocument
) -> Context:
    """What lounge_lists.py needs of the catalog for a document of this source."""
    rooms: dict[str, dict[str, set[str]]] = {}
    for r in conn.execute(
        "SELECT p.programme_id, l.id, l.normalised_name,"
        "       array(SELECT a.normalised_name FROM lounge_aliases a"
        "              WHERE a.lounge_id = l.id AND a.programme_id = p.programme_id) AS others"
        "  FROM programme_lounges p JOIN lounges l ON l.id = p.lounge_id"
        " WHERE l.status = 'active' AND p.owner_decision IS DISTINCT FROM 'rejected'"
    ):
        rooms.setdefault(r["programme_id"], {})[r["id"]] = {
            normalise_lounge_name(n) for n in (r["normalised_name"], *r["others"])
        }
    linked = conn.execute(
        "SELECT card_product_id, rule_series FROM card_programmes"
        " WHERE rule_series IS NOT NULL AND owner_decision IS DISTINCT FROM 'rejected'"
    ).fetchall()
    asked = conn.execute(
        "SELECT DISTINCT entity_id FROM extracted_facts"
        " WHERE entity_type = 'lounge_programme' AND field = 'identity'"
        "   AND status IN ('staging', 'conflict', 'published')"
        "   AND (source_id, citation_document_sha256) <> (%s, %s)",
        (source.id, doc.sha256),
    ).fetchall()
    end_read(conn)
    return Context(
        issuer_id=source.issuer_id,
        programme_id=source.programme_id,
        cards=[c for c in catalog.cards if source.issuer_id in (None, c.issuer_id)],
        programmes=catalog.programmes,
        rooms=rooms,
        linked={(r["card_product_id"], r["rule_series"]) for r in linked},
        asked={r["entity_id"] for r in asked},
    )


def _known_rules(conn: psycopg.Connection, categories: frozenset[str]) -> list[ExtractedFactRow]:
    """One rule fact per benefit the catalog has: published ones first, then those waiting
    for review whose benefit is not listed already. A rule that is no benefit is not
    offered: the model would be told to state it again."""
    rows = fetch_all(
        conn,
        ExtractedFactRow,
        f"SELECT {FACT_COLUMNS} FROM extracted_facts"
        " WHERE entity_type = 'benefit_rule' AND field = 'rule'"
        "   AND (status = 'published'"
        "        OR (status IN ('staging', 'conflict')"
        "            AND status_reason IS DISTINCT FROM %s))"
        " ORDER BY (status = 'published') DESC, tier, id",
        (DUPLICATE_BENEFIT,),
    )
    known: dict[str, ExtractedFactRow] = {}
    for f in rows:
        if f.entity_id in known or not_a_benefit(f.value) is not None:
            continue
        if f.status == "published" or not any(
            same_benefit(f, k, categories) for k in known.values()
        ):
            known[f.entity_id] = f
    return list(known.values())


def _rule_series(
    facts: Iterable[ExtractedFactRow | ExtractedFact], products: frozenset[str] | None = None
) -> list[RuleSeries]:
    series = {
        f.entity_id: RuleSeries(
            f.entity_id, f.value["product_id"], f.value["benefit_type"], f.value["title"]
        )
        for f in facts
        if f.entity_type == "benefit_rule"
        and (products is None or f.value["product_id"] in products)
    }
    return [series[i] for i in sorted(series)]


@dataclass(frozen=True)
class _Catalog:
    """The entities a fact may name, read once per stage. Cards are the listed ones
    only: a candidate or rejected card is never offered to the model, so a fact
    about one is an unknown entity."""

    issuers: list[tuple[str, str]]  # (id, name)
    cards: list[Card]  # the 'listed' ones
    programmes: list[Programme]  # grows by the candidates this run finds
    categories: list[tuple[str, str]]
    mcc: MccTable

    def scope(
        self, issuer_id: str | None
    ) -> tuple[list[tuple[str, str]], list[tuple[str, str, str]]]:
        """(issuers, products) for a source of `issuer_id`: that issuer and its
        listed cards, or every issuer and listed card when the source names none."""
        products = [
            (c.id, c.name, c.network) for c in self.cards if issuer_id in (None, c.issuer_id)
        ]
        return [(i, n) for i, n in self.issuers if issuer_id in (None, i)], products


def _load_catalog(conn: psycopg.Connection, mcc: MccTable) -> _Catalog:
    def pairs(table: str) -> list[tuple[str, str]]:
        return [
            (r["id"], r["name"]) for r in conn.execute(f"SELECT id, name FROM {table} ORDER BY id")
        ]

    return _Catalog(
        issuers=pairs("issuers"),
        cards=[
            Card(
                r["id"],
                r["name"],
                r["network"],
                r["card_kind"],
                tuple(r["aliases"] or ()),
                r["issuer_id"],
                (r["issuer_name"], r["issuer_short"]),
            )
            for r in conn.execute(
                "SELECT c.id, c.name, c.network, c.card_kind, c.aliases, c.issuer_id,"
                "       i.name AS issuer_name, i.short_name AS issuer_short"
                "  FROM card_products c JOIN issuers i ON i.id = c.issuer_id"
                " WHERE c.lifecycle = 'listed' ORDER BY c.id"
            )
        ],
        programmes=[
            Programme(
                r["id"],
                r["name"],
                r["operator"],
                r["issuer_id"],
                r["label"],
                tuple(r["aliases"]),
                r["lifecycle"],
                r["same_as"],
            )
            for r in conn.execute(
                "SELECT id, name, operator, issuer_id, label, aliases, lifecycle, same_as"
                "  FROM lounge_programmes ORDER BY id"
            )
        ],
        categories=pairs("spend_categories"),
        mcc=mcc,
    )


def _discover_cost(conn: psycopg.Connection, run: Run) -> float:
    """What discover's model calls cost in this run, as its stats recorded it (0
    when it has not run, or stated no cost)."""
    row = conn.execute(
        "SELECT stats #> '{discover,model_usage}' AS usage FROM pipeline_runs WHERE id = %s",
        (run.id,),
    ).fetchone()
    return stated_spend(row["usage"]) if row else 0.0


def _document_pages(
    conn: psycopg.Connection, doc: ChangedDocument, source: SourceRow
) -> list[Page]:
    """Stored page text if this document was read before, else extract and store it.

    Raises DocumentTextError when the text cannot be read."""
    rows = conn.execute(
        "SELECT page_no, text FROM raw_document_pages WHERE document_sha256 = %s ORDER BY page_no",
        (doc.sha256,),
    ).fetchall()
    if rows:
        return [Page(r["page_no"], r["text"]) for r in rows]

    found = select_rows(conn, RawDocumentRow, "raw_documents", "sha256 = %s", (doc.sha256,))
    if not found:
        raise LookupError(f"raw document {doc.sha256} does not exist")
    raw = found[0]
    pages = extract_pages(bytes(raw.content), raw.content_type, source.format)
    with conn.cursor() as cur:
        cur.executemany(
            "INSERT INTO raw_document_pages (document_sha256, page_no, text) VALUES (%s, %s, %s)"
            " ON CONFLICT (document_sha256, page_no) DO NOTHING",
            [(doc.sha256, p.number, p.text) for p in pages],
        )
    return pages


def _source_hint(source: SourceRow, known: KnownEntities) -> str:
    about = []
    if source.issuer_id:
        about.append(f"issuer {source.issuer_id}")
    # A card that is not listed is not named: the model may use only listed ids.
    if source.card_product_id in known.products:
        about.append(f"card product {source.card_product_id}")
    if source.programme_id:
        about.append(f"lounge programme {source.programme_id}")
    hint = f"{source.source_type} ({source.format}, tier {source.tier}) {source.url}"
    if about:
        hint += "; about " + ", ".join(about)
    if source.description:
        hint += f"; {source.description}"
    return hint


def _ask_model(
    llm: LLMClient,
    ctx: EntityContext,
    lounges: Context,
    rules: Sequence[ExtractedFactRow],
    sha256: str,
    pages: list[Page],
    known: KnownEntities,
    max_chunk_chars: int,
    overrun: Callable[[], str | None],
    about_card: str | None = None,
) -> tuple[list[ExtractedFact], list[Programme], int, int, int]:
    """Return (facts, lounge lists to mint, dropped for no quote, invalid, bad replies).
    Duplicates within the document are collapsed, keeping a verified copy when there is one."""
    chunks = chunk_pages(pages, max_chunk_chars)
    page_map = {p.number: p.text for p in pages}
    facts: dict[tuple, ExtractedFact] = {}
    dropped = 0
    invalid = 0
    bad_replies = 0
    known_series = {r.id for r in ctx.rule_series}
    variants = _variant_networks(ctx.products)
    names = [CardName(c.id, c.name, c.issuer_names) for c in lounges.cards]
    reader = LoungeReader()

    def keep(fact: ExtractedFact) -> None:
        key = _dedupe_key(fact)
        prior = facts.get(key)
        kept = fact
        if prior is not None:
            if _problem(prior, page_map) is None or _problem(fact, page_map) is not None:
                kept = prior
            # Keep whatever either copy would ask the owner.
            kept = replace(
                kept,
                unmapped_categories=merge_unmapped(
                    prior.unmapped_categories, fact.unmapped_categories
                ),
                held=tuple(dict.fromkeys((*prior.held, *fact.held))),
            )
        facts[key] = kept

    for number, chunk in enumerate(chunks):
        if number and (over := overrun()):
            raise _OutOfBudget(over)
        # Rules found in earlier parts of this document count as known too.
        found = [r for r in _rule_series(facts.values()) if r.id not in known_series]
        ctx_now = replace(ctx, rule_series=[*ctx.rule_series, *found], lounge_lists=reader.labels())
        result = llm.complete_json(
            system=SYSTEM_PROMPT,
            user=user_message(ctx_now, chunk, len(chunks)),
            schema=REPLY_SCHEMA,
            schema_name=SCHEMA_NAME,
        )
        items = result.content.get("facts") if isinstance(result.content, dict) else None
        if not isinstance(items, list):
            log.warning("extract.bad_reply", extra={"sha256": sha256, "chunk": chunk.index})
            bad_replies += 1
            continue
        for item in items:
            if not isinstance(item, dict):
                invalid += 1
                continue
            quote = item.get("quote")
            if not isinstance(quote, str) or not quote.strip():
                dropped += 1
                continue
            try:
                check_text(item)
                if str(item.get("entity_type")) in LOUNGE_FIELDS:
                    reader.add(item, chunk.pages)
                    continue
                fact = build_fact(
                    item, document_sha256=sha256, chunk_pages=chunk.pages, known=known
                )
                _check_variant(fact, variants)
                _check_card(fact, names)
            except InvalidFact as exc:
                invalid += 1
                log.info(
                    "extract.invalid_fact",
                    extra={
                        "sha256": sha256,
                        "entity_type": item.get("entity_type"),
                        "entity_id": item.get("entity_id"),
                        "field": item.get("field"),
                        "reason": str(exc),
                    },
                )
                continue
            keep(fact)

    stated = [f for f in facts.values() if f.entity_type == "benefit_rule"]
    refs = [
        RuleRef(f.entity_id, f.value["product_id"], f.value["benefit_type"], quote)
        for f, quote in (
            *((r, r.citation_quote) for r in rules),
            *((f, f.citation.quote) for f in stated),
        )
    ]
    about_lounges, new_lists, refused = reader.resolve(lounges, sha256, page_map, refs)
    for why in refused:
        invalid += 1
        log.info("extract.invalid_fact", extra={"sha256": sha256, "reason": why})
    for fact in about_lounges:
        keep(fact)
    links = {f.entity_id for f in about_lounges}
    for fact in links_of_rules(lounges, [f for f in stated if _problem(f, page_map) is None]):
        if fact.entity_id not in links:
            keep(fact)
    lines = [x for n in sorted(page_map) for x in page_map[n].splitlines() if x.strip()]
    owners = owners_of_lines(lines, names)
    done = [
        replace(f, held=(*f.held, *_rule_doubts(f, page_map, lines, owners, names, about_card)))
        if f.field == "rule"
        else f
        for f in _one_not_earned_per_card(facts.values(), page_map)
    ]
    return done, new_lists, dropped, invalid, bad_replies


def _rule_doubts(
    fact: ExtractedFact,
    pages: Mapping[int, str],
    lines: Sequence[str],
    owners: Sequence[set[str]],
    cards: Sequence[CardName],
    about_card: str | None,
) -> list[str]:
    """What the document says of a rule and the rule does not (reading.py), as held reasons."""
    if fact.held or _problem(fact, pages) is not None:
        return []  # it waits for the owner already
    card, quote = fact.value["product_id"], fact.citation.quote
    page = fact.citation.page
    text = pages.get(page, "") if page is not None else "\n".join(pages.values())

    def anothers(i: int) -> bool:
        return bool(owners[i]) and card not in owners[i]

    held = [
        reason("not_expressible", words)
        for words in doubts(
            fact.value,
            quotes_of(fact),
            [line for window in around(quote, text) for line in window],
            lines,
            ended=fact.effective_to is not None,
            others_line=anothers,
        )
    ]
    # A card's own page speaks of that card, whatever cards its menu names. A document linked
    # from it (one PDF of every card's benefits) may not.
    if about_card != card and not any(card in cards_named(q, cards) for q in quotes_of(fact)):
        wanted = normalise(quote)
        at = [i for i in range(len(lines)) if wanted in normalise(" ".join(lines[i : i + 4]))
              and wanted not in normalise(" ".join(lines[i + 1 : i + 4]))]  # fmt: skip
        if at and all(anothers(i) for i in at):
            names = [c.name for c in cards if c.id in owners[at[0]]]
            held.append(reason("card_unknown", ", ".join(names)))
    return held


def _problem(fact: ExtractedFact, pages: Mapping[int, str]) -> str | None:
    """Why the fact's citation does not hold, or which number, code or name of the fact is
    not printed where it says."""
    problem = citation_problem(fact.citation.quote, pages, fact.citation.page)
    if problem is not None or not isinstance(fact.value, dict):
        return problem
    value = fact.value
    second = value.get("mcc_quote")
    literal = second and citation_problem(second["quote"], pages, second.get("page")) is None
    missing = missing_codes(fact, *([second["quote"]] if second and literal else []))
    if missing:
        return f"MCC {', '.join(missing)} {MISSING}"
    page = fact.citation.page
    text = pages[page] if page is not None else "\n".join(pages.values())
    if fact.field == "rule":
        for q in value.get("more_quotes", ()):
            if problem := citation_problem(q["quote"], pages, q.get("page")):
                return problem
        quotes = quotes_of(fact)
        if numbers := missing_numbers(value, quotes):
            return f"numbers {', '.join(numbers)} {MISSING}"
        if value.get("spend_region") and not speaks_of_abroad(" ".join(quotes)):
            return f"spends abroad {MISSING}"
        if unnamed_type(value["benefit_type"], text):
            return f"{value['benefit_type']} not named on the page"
    elif fact.field == "forex_markup" and not prints_percent(value["rate_bp"], quotes_of(fact)[0]):
        return f"numbers {value['rate_bp'] / 100:g} {MISSING}"
    elif fact.field == "listing":
        for key in ("name", "place_text"):
            if not near(value[key], fact.citation.quote, text):
                return f"{key} {normalise(value[key])!r} not near the quote"
        if other := place_beside(value["kind"], value["place_text"], fact.citation.quote, text):
            return f"place_text {normalise(value['place_text'])!r} is not {other!r}, on its line"
        if value["terminal"] and not printed_terminal(value["terminal"], fact.citation.quote, text):
            return f"terminal {value['terminal']!r} not near the quote"
    return None


def _one_not_earned_per_card(
    facts: Iterable[ExtractedFact], pages: Mapping[int, str]
) -> list[ExtractedFact]:
    """Drop a card's not_earned fact when another of the document, cited as well, says all
    it says: a list repeated in part on a later page is no disagreement."""
    kept: list[ExtractedFact] = []
    for fact in facts:
        if fact.field == "not_earned":
            if any(_covers(k, fact, pages) for k in kept):
                continue
            kept = [k for k in kept if not _covers(fact, k, pages)]
        kept.append(fact)
    return kept


def _covers(a: ExtractedFact, b: ExtractedFact, pages: Mapping[int, str]) -> bool:
    def about(f: ExtractedFact) -> tuple[Any, ...]:
        return (f.entity_type, f.entity_id, f.field, f.effective_from, f.effective_to)

    return (
        about(a) == about(b)
        and all(set(a.value[k]) >= set(b.value[k]) for k in ("categories", "mcc"))
        and set(a.unmapped_categories) >= set(b.unmapped_categories)
        and _problem(a, pages) is None
    )


def _variant_networks(products: Sequence[tuple[str, str, str]]) -> dict[str, str]:
    """The network of each card that shares its name with a card on another one (P45)."""
    networks: dict[str, set[str]] = {}
    for _, name, network in products:
        networks.setdefault(fold(name), set()).add(network)
    return {i: network for i, name, network in products if len(networks[fold(name)]) > 1}


def _check_variant(fact: ExtractedFact, variants: Mapping[str, str]) -> None:
    """Raise InvalidFact for a fact about one network of a card whose quote names only
    other networks: "1% on UPI (RuPay cards only)" is not a rule of the Visa one."""
    product = fact.value.get("product_id") if fact.entity_type == "benefit_rule" else fact.entity_id
    network = variants.get(product)
    named = networks_named(fact.citation.quote)
    if network is not None and named and network not in named:
        raise InvalidFact(f"quote is about {', '.join(named)}, the card is on {network}")


def _check_card(fact: ExtractedFact, cards: Sequence[CardName]) -> None:
    """Raise InvalidFact for a fact about one card whose quote names only others."""
    if fact.entity_type not in ("benefit_rule", "card_product"):
        return
    card = fact.value["product_id"] if fact.entity_type == "benefit_rule" else fact.entity_id
    named = set().union(*(cards_named(q, cards) for q in quotes_of(fact)))
    if named and card not in named:
        raise InvalidFact(f"quote is about {', '.join(sorted(named))}, not {card}")


def _dedupe_key(fact: ExtractedFact) -> tuple[Any, ...]:
    return (
        fact.entity_type,
        fact.entity_id,
        fact.field,
        json.dumps(fact.value, sort_keys=True, ensure_ascii=False),
        fact.effective_from,
        fact.effective_to,
    )


def _insert_fact(
    conn: psycopg.Connection,
    run: Run,
    source: SourceRow,
    fact: ExtractedFact,
    problem: str | None,
) -> int:
    row = conn.execute(
        """
        INSERT INTO extracted_facts (
            run_id, entity_type, entity_id, field, value, source_id, tier,
            effective_from, effective_to,
            citation_document_sha256, citation_page, citation_quote, citation_verified,
            status, status_reason
        ) VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, 'staging', %s)
        RETURNING id
        """,
        (
            run.id,
            fact.entity_type,
            fact.entity_id,
            fact.field,
            Jsonb(fact.value),
            source.id,
            source.tier,
            fact.effective_from,
            db_effective_to(fact.effective_to),
            fact.citation.document_sha256,
            fact.citation.page,
            fact.citation.quote,
            problem is None,
            status_reason(problem, fact.unmapped_categories, fact.held),
        ),
    ).fetchone()
    return row["id"]


def status_reason(
    problem: str | None, unmapped: Sequence[tuple[str, str]], held: Sequence[str] = ()
) -> str | None:
    """The staged fact's status_reason: the citation problem, then what else holds it, then
    the unmapped category terms, joined by '; ' (unknown_category always last, so reconcile
    can take everything from 'unknown_category: ' to the end)."""
    parts = []
    if problem is not None:
        parts.append(f"{CITATION_NOT_FOUND}: {problem}")
    parts.extend(held)
    if unmapped:
        terms = "; ".join(f'{lst} "{term}"' for lst, term in unmapped)
        parts.append(f"{UNKNOWN_CATEGORY}: {terms}")
    return "; ".join(parts) or None
