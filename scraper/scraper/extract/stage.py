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

Unmapped spend categories (D86): a benefit_rule fact whose document names a
spend category no spend_categories key fits keeps that term (facts.py) and is
written with status_reason 'unknown_category: <list> "<term>"; ...'. Reconcile
turns it into a needs_review conflict whose detail shows the terms, so a
category the document names is never silently lost. When the citation also
fails, the two reasons are joined: 'citation_not_found: <why>; unknown_category: ...'
(unknown_category always last).
"""

from __future__ import annotations

import json
from collections.abc import Sequence
from dataclasses import dataclass, replace
from typing import Any

import psycopg

from scraper.core.db import Jsonb, fetch_one, transaction
from scraper.core.llm import LLMClient
from scraper.core.log import get_logger
from scraper.core.models import (
    ChangedDocument,
    ExtractedFact,
    ExtractResult,
    RawDocumentRow,
    Run,
    SourceRow,
)
from scraper.extract.chunking import DEFAULT_MAX_CHARS, chunk_pages
from scraper.extract.citations import citation_problem
from scraper.extract.facts import (
    InvalidFact,
    KnownEntities,
    build_fact,
    db_effective_to,
    merge_unmapped,
)
from scraper.extract.prompt import (
    REPLY_SCHEMA,
    SCHEMA_NAME,
    SYSTEM_PROMPT,
    EntityContext,
    user_message,
)
from scraper.extract.text import DocumentTextError, Page, extract_pages

log = get_logger(__name__)

CITATION_NOT_FOUND = "citation_not_found"
UNKNOWN_CATEGORY = "unknown_category"


@dataclass(frozen=True)
class ExtractStageResult(ExtractResult):
    """ExtractResult plus the counts review needs to see in the run stats
    (summarise_result writes every field to pipeline_runs.stats.extract).

    invalid            facts the model proposed that do not fit the catalog
    skipped_documents  documents whose text could not be read (scanned or
                       encrypted PDF, unsupported type) or whose tier is not 1-3
    unreadable_sources ids of the sources behind those unreadable documents
    bad_replies        model replies with no "facts" list
    unmapped_categories  facts staged with spend-category terms no
                       spend_categories key fits (they go to review)
    """

    invalid: int = 0
    skipped_documents: int = 0
    unreadable_sources: tuple[int, ...] = ()
    bad_replies: int = 0
    unmapped_categories: int = 0


def extract_documents(
    conn: psycopg.Connection,
    run: Run,
    changed: Sequence[ChangedDocument],
    *,
    llm: LLMClient,
    max_chunk_chars: int = DEFAULT_MAX_CHARS,
) -> ExtractResult:
    """Extract cited facts from the changed documents of this run, in one transaction.

    Idempotent for a run: a document that already has facts from this run and
    source is not sent to the model again; its existing fact ids are returned.
    A document whose text cannot be extracted (for example a scanned PDF) is
    logged and skipped, and counted in the result (skipped_documents,
    unreadable_sources) so it shows in the run stats; the other documents
    still go ahead.
    """
    fact_ids: list[int] = []
    dropped_uncited = 0
    unverified = 0
    invalid = 0
    skipped_docs = 0
    bad_replies = 0
    unmapped = 0
    unreadable: list[int] = []

    with transaction(conn):
        known, ctx_lists = _load_entities(conn)
        seen: set[tuple[int, str]] = set()
        for doc in changed:
            if (doc.source_id, doc.sha256) in seen:
                continue
            seen.add((doc.source_id, doc.sha256))
            if doc.tier not in (1, 2, 3):
                log.warning(
                    "extract.skip_tier", extra={"source_id": doc.source_id, "tier": doc.tier}
                )
                skipped_docs += 1
                continue

            existing = conn.execute(
                "SELECT id, citation_verified, status_reason FROM extracted_facts"
                " WHERE run_id = %s AND source_id = %s AND citation_document_sha256 = %s"
                " ORDER BY id",
                (run.id, doc.source_id, doc.sha256),
            ).fetchall()
            if existing:
                fact_ids.extend(r["id"] for r in existing)
                unverified += sum(1 for r in existing if not r["citation_verified"])
                unmapped += sum(
                    1 for r in existing if f"{UNKNOWN_CATEGORY}: " in (r["status_reason"] or "")
                )
                continue

            source = fetch_one(
                conn, SourceRow, "SELECT * FROM sources WHERE id = %s", (doc.source_id,)
            )
            if source is None:
                raise LookupError(f"source {doc.source_id} does not exist")
            pages = _document_pages(conn, doc, source)
            if pages is None:
                skipped_docs += 1
                unreadable.append(source.id)
                continue

            ctx = EntityContext(
                issuers=ctx_lists["issuers"],
                products=ctx_lists["products"],
                programmes=ctx_lists["programmes"],
                categories=ctx_lists["categories"],
                source_hint=_source_hint(source),
            )
            facts, doc_dropped, doc_invalid, doc_bad = _ask_model(
                llm, ctx, doc.sha256, pages, known, max_chunk_chars
            )
            dropped_uncited += doc_dropped
            invalid += doc_invalid
            bad_replies += doc_bad

            page_map = {p.number: p.text for p in pages}
            for fact in facts:
                problem = citation_problem(fact.citation.quote, page_map, fact.citation.page)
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

    result = ExtractStageResult(
        fact_ids=fact_ids,
        dropped_uncited=dropped_uncited,
        unverified=unverified,
        invalid=invalid,
        skipped_documents=skipped_docs,
        unreadable_sources=tuple(unreadable),
        bad_replies=bad_replies,
        unmapped_categories=unmapped,
    )
    log.info(
        "extract.done",
        extra={
            "facts": len(fact_ids),
            "dropped_uncited": dropped_uncited,
            "unverified": unverified,
            "invalid": invalid,
            "skipped_documents": skipped_docs,
            "unreadable_sources": unreadable,
            "bad_replies": bad_replies,
            "unmapped_categories": unmapped,
        },
    )
    return result


def _load_entities(
    conn: psycopg.Connection,
) -> tuple[KnownEntities, dict[str, list[tuple[str, str]]]]:
    issuers = [
        (r["id"], r["name"]) for r in conn.execute("SELECT id, name FROM issuers ORDER BY id")
    ]
    products = [
        (r["id"], r["name"]) for r in conn.execute("SELECT id, name FROM card_products ORDER BY id")
    ]
    programmes = [
        (r["id"], r["name"])
        for r in conn.execute("SELECT id, name FROM lounge_programmes ORDER BY id")
    ]
    categories = [
        (r["id"], r["name"])
        for r in conn.execute("SELECT id, name FROM spend_categories ORDER BY id")
    ]
    known = KnownEntities(
        issuers=frozenset(i for i, _ in issuers),
        products=frozenset(i for i, _ in products),
        programmes=frozenset(i for i, _ in programmes),
        categories=frozenset(i for i, _ in categories),
    )
    return known, {
        "issuers": issuers,
        "products": products,
        "programmes": programmes,
        "categories": categories,
    }


def _document_pages(
    conn: psycopg.Connection, doc: ChangedDocument, source: SourceRow
) -> list[Page] | None:
    """Stored page text if this document was extracted before, else extract and store it."""
    rows = conn.execute(
        "SELECT page_no, text FROM raw_document_pages WHERE document_sha256 = %s ORDER BY page_no",
        (doc.sha256,),
    ).fetchall()
    if rows:
        return [Page(r["page_no"], r["text"]) for r in rows]

    raw = fetch_one(
        conn, RawDocumentRow, "SELECT * FROM raw_documents WHERE sha256 = %s", (doc.sha256,)
    )
    if raw is None:
        raise LookupError(f"raw document {doc.sha256} does not exist")
    try:
        pages = extract_pages(bytes(raw.content), raw.content_type, source.format)
    except DocumentTextError as exc:
        log.warning(
            "extract.document_failed",
            extra={
                "source_id": source.id,
                "sha256": doc.sha256,
                "error_type": type(exc).__name__,
                "error": str(exc),
            },
        )
        return None
    with conn.cursor() as cur:
        cur.executemany(
            "INSERT INTO raw_document_pages (document_sha256, page_no, text) VALUES (%s, %s, %s)"
            " ON CONFLICT (document_sha256, page_no) DO NOTHING",
            [(doc.sha256, p.number, p.text) for p in pages],
        )
    return pages


def _source_hint(source: SourceRow) -> str:
    about = []
    if source.issuer_id:
        about.append(f"issuer {source.issuer_id}")
    if source.card_product_id:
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
    sha256: str,
    pages: list[Page],
    known: KnownEntities,
    max_chunk_chars: int,
) -> tuple[list[ExtractedFact], int, int, int]:
    """Return (facts, dropped for no quote, invalid, bad replies). Duplicates within the
    document are collapsed, keeping a verified copy when there is one."""
    chunks = chunk_pages(pages, max_chunk_chars)
    page_map = {p.number: p.text for p in pages}
    facts: dict[tuple, ExtractedFact] = {}
    dropped = 0
    invalid = 0
    bad_replies = 0
    for chunk in chunks:
        result = llm.complete_json(
            system=SYSTEM_PROMPT,
            user=user_message(ctx, chunk, len(chunks)),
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
                fact = build_fact(
                    item, document_sha256=sha256, chunk_pages=chunk.pages, known=known
                )
            except InvalidFact as exc:
                invalid += 1
                log.info(
                    "extract.invalid_fact",
                    extra={
                        "sha256": sha256,
                        "entity_type": item.get("entity_type"),
                        "field": item.get("field"),
                        "reason": str(exc),
                    },
                )
                continue
            key = _dedupe_key(fact)
            prior = facts.get(key)
            if prior is None or (
                citation_problem(prior.citation.quote, page_map, prior.citation.page) is not None
                and citation_problem(fact.citation.quote, page_map, fact.citation.page) is None
            ):
                kept = fact
            else:
                kept = prior
            if prior is not None:
                # Keep every unmapped term either copy reported.
                kept = replace(
                    kept,
                    unmapped_categories=merge_unmapped(
                        prior.unmapped_categories, fact.unmapped_categories
                    ),
                )
            facts[key] = kept
    return list(facts.values()), dropped, invalid, bad_replies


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
            status_reason(problem, fact.unmapped_categories),
        ),
    ).fetchone()
    return row["id"]


def status_reason(problem: str | None, unmapped: Sequence[tuple[str, str]]) -> str | None:
    """The staged fact's status_reason: the citation problem, then the unmapped
    category terms, joined by '; ' (unknown_category always last, so reconcile
    can take everything from 'unknown_category: ' to the end)."""
    parts = []
    if problem is not None:
        parts.append(f"{CITATION_NOT_FOUND}: {problem}")
    if unmapped:
        terms = "; ".join(f'{lst} "{term}"' for lst, term in unmapped)
        parts.append(f"{UNKNOWN_CATEGORY}: {terms}")
    return "; ".join(parts) or None
