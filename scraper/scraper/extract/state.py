"""Extraction state per document (document_extractions, migration 0004).

A document is pending when it is the current document of an active tier 1-3
source (``sources.last_sha256``) and has not been extracted: it has no row, or a
``failed`` row with fewer than MAX_ATTEMPTS counted attempts. Which run fetched
it does not matter, so a failed or interrupted extract resumes on the next run.
Index sources (``role = 'index'``, an issuer's listing page) are the discover
stage's and are never extracted; neither is a page known only from a sitemap
(``role = 'sitemap'``), which no card is tied to yet.

A card's own page and the documents linked from it wait while the card is not
``listed``: discover adds them for a candidate, because the owner confirms a card
only with a page or document of its own at hand (P63), but extract would drop every
fact about a card nobody reviewed and mark the document extracted, so it would never
be read again once the owner confirms the card. Such a document is not pending, gets
no ``document_extractions`` row and uses no attempt; it becomes pending the night after publish lists the card.

Work order (server-interfaces.md 4.4, extract): ``sources.priority`` descending,
then tier, then source id, but every fourth place goes to the document that has
waited longest, so one of a source with no issuer is always reached. The priority is recomputed here, in code, from what
the database holds; there is no list of popular cards or banks anywhere.
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any

import psycopg

from scraper.core.db import end_read, transaction
from scraper.core.models import ChangedDocument, Run
from scraper.core.order import with_share_for_oldest

# After this many counted failures a document is left alone until its content
# changes (which gives it a new hash, and so a new row).
MAX_ATTEMPTS = 3
MAX_ERROR_CHARS = 500

# The parts of sources.priority.
SEED_CARD_PRIORITY = 1000  # a hand-seeded source that names a card
REQUEST_PRIORITY = 10  # per template request for a sender of the source's issuer
MAX_REQUESTS_COUNTED = 20
REQUEST_WINDOW_DAYS = 30


def recompute_priorities(conn: psycopg.Connection) -> int:
    """Set ``sources.priority`` for every source; returns how many rows changed.

    1000 if the source was seeded by hand and names a card, plus 10 for each
    template request of the last 30 days for a sender of the source's issuer (at
    most 20 counted), plus the issuer's ``size_rank``. A source with no issuer
    gets only the first part. Commits its own transaction.
    """
    with transaction(conn):
        cur = conn.execute(
            """
            WITH requests AS (
                SELECT sn.issuer_id, count(*) AS n
                  FROM template_generation_requests t
                  JOIN senders sn ON sn.id = t.sender_id
                 WHERE sn.issuer_id IS NOT NULL
                   AND t.created_at > now() - make_interval(days => %s)
                 GROUP BY sn.issuer_id
            ), computed AS (
                SELECT s.id,
                       CASE WHEN s.origin = 'seed' AND s.card_product_id IS NOT NULL
                            THEN %s ELSE 0 END
                       + %s * LEAST(COALESCE(r.n, 0), %s)
                       + COALESCE(i.size_rank, 0) AS priority
                  FROM sources s
                  LEFT JOIN issuers i ON i.id = s.issuer_id
                  LEFT JOIN requests r ON r.issuer_id = s.issuer_id
            )
            UPDATE sources s SET priority = c.priority
              FROM computed c
             WHERE c.id = s.id AND s.priority IS DISTINCT FROM c.priority
            """,
            (REQUEST_WINDOW_DAYS, SEED_CARD_PRIORITY, REQUEST_PRIORITY, MAX_REQUESTS_COUNTED),
        )
        return cur.rowcount


def pending_documents(
    conn: psycopg.Connection, *, max_attempts: int = MAX_ATTEMPTS, recompute: bool = True
) -> list[ChangedDocument]:
    """Documents still to be extracted, in work order: priority descending, then
    tier, then source id, every fourth place to the longest waiting. The priorities are recomputed first (``recompute``).
    The sources of a card that is not listed are left out until the card is."""
    if recompute:
        recompute_priorities(conn)
    rows = conn.execute(
        """
        SELECT s.id, s.last_sha256, s.tier, coalesce(s.last_changed_at, s.created_at) AS since
          FROM sources s
          JOIN raw_documents d ON d.sha256 = s.last_sha256
          LEFT JOIN document_extractions e
                 ON e.source_id = s.id AND e.document_sha256 = s.last_sha256
          LEFT JOIN card_products p ON p.id = s.card_product_id
         WHERE s.active AND s.tier BETWEEN 1 AND 3 AND s.role NOT IN ('index', 'sitemap')
           AND (p.id IS NULL OR p.lifecycle = 'listed')
           AND (e.source_id IS NULL OR (e.status = 'failed' AND e.attempts < %s))
         ORDER BY s.priority DESC, s.tier, s.id
        """,
        (max_attempts,),
    ).fetchall()
    end_read(conn)
    return [
        ChangedDocument(r["id"], r["last_sha256"], r["tier"])
        for r in with_share_for_oldest(rows, lambda r: r["since"])
    ]


def given_up_count(conn: psycopg.Connection, *, max_attempts: int = MAX_ATTEMPTS) -> int:
    """Current documents that reached the attempt limit."""
    row = conn.execute(
        """
        SELECT count(*) AS n
          FROM sources s
          JOIN document_extractions e
            ON e.source_id = s.id AND e.document_sha256 = s.last_sha256
         WHERE s.active AND s.tier BETWEEN 1 AND 3 AND s.role NOT IN ('index', 'sitemap')
           AND e.status = 'failed' AND e.attempts >= %s
        """,
        (max_attempts,),
    ).fetchone()
    end_read(conn)
    return row["n"]


def index_sources(conn: psycopg.Connection, source_ids: Sequence[int]) -> frozenset[int]:
    """Which of these sources are index or sitemap pages (discover's, never extracted)."""
    rows = conn.execute(
        "SELECT id FROM sources WHERE role IN ('index', 'sitemap') AND id = ANY(%s)",
        (list(source_ids),),
    ).fetchall()
    end_read(conn)
    return frozenset(r["id"] for r in rows)


def is_extracted(conn: psycopg.Connection, doc: ChangedDocument) -> bool:
    row = conn.execute(
        "SELECT 1 FROM document_extractions"
        " WHERE source_id = %s AND document_sha256 = %s AND status = 'succeeded'",
        (doc.source_id, doc.sha256),
    ).fetchone()
    return row is not None


def record(
    conn: psycopg.Connection,
    run: Run,
    doc: ChangedDocument,
    status: str,
    *,
    error: str | None = None,
    counts: bool = True,
) -> None:
    """Write the outcome of one attempt. The caller owns the transaction.

    ``counts`` False records the error without using up an attempt.
    """
    conn.execute(
        """
        INSERT INTO document_extractions
            (source_id, document_sha256, status, attempts, last_run_id, last_error)
        VALUES (%s, %s, %s, %s, %s, %s)
        ON CONFLICT (source_id, document_sha256) DO UPDATE
           SET status = EXCLUDED.status,
               attempts = document_extractions.attempts + EXCLUDED.attempts,
               last_run_id = EXCLUDED.last_run_id,
               last_error = EXCLUDED.last_error
        """,
        (
            doc.source_id,
            doc.sha256,
            status,
            int(counts),
            run.id,
            None if error is None else error.replace("\x00", "")[:MAX_ERROR_CHARS],
        ),
    )


def refund_attempt(conn: psycopg.Connection, doc: ChangedDocument) -> None:
    """Take back one counted attempt: the failure was the provider's, not the document's."""
    conn.execute(
        "UPDATE document_extractions SET attempts = greatest(attempts - 1, 0)"
        " WHERE source_id = %s AND document_sha256 = %s",
        (doc.source_id, doc.sha256),
    )


class RequeueError(ValueError):
    """A chosen source has nothing that could be extracted again. The message says which."""


def requeue(
    conn: psycopg.Connection, source_ids: Sequence[int], *, dry_run: bool = False
) -> list[dict[str, Any]]:
    """Make the current documents of these sources pending again; all of them or none.

    The next extract asks the model about them once more. Nothing they gave so far changes
    until then (see ``close_earlier_facts``). Returns one row per source."""
    ids = sorted(set(source_ids))
    with transaction(conn):
        rows = conn.execute(
            "SELECT s.id AS source_id, s.url, s.tier, s.active, s.last_sha256, s.role,"
            "       e.status AS extraction"
            "  FROM sources s LEFT JOIN document_extractions e"
            "    ON e.source_id = s.id AND e.document_sha256 = s.last_sha256"
            " WHERE s.id = ANY(%s) ORDER BY s.id",
            (ids,),
        ).fetchall()
        problems = [
            f"source {i} does not exist" for i in ids if i not in {r["source_id"] for r in rows}
        ]
        for r in rows:
            if not r["active"]:
                problems.append(f"source {r['source_id']} is not active")
            elif r["tier"] not in (1, 2, 3):
                problems.append(
                    f"source {r['source_id']} is tier {r['tier']}, which gives no facts"
                )
            elif r["role"] in ("index", "sitemap"):
                problems.append(
                    f"source {r['source_id']} is an index page or one from a sitemap,"
                    " which discover reads, not extract"
                )
            elif r["last_sha256"] is None:
                problems.append(f"source {r['source_id']} has no document yet")
        if problems:
            raise RequeueError("; ".join(problems))
        if not dry_run:
            conn.execute(
                "UPDATE document_extractions e"
                "   SET status = 'failed', attempts = 0, last_error = 'requeued by hand'"
                "  FROM sources s"
                " WHERE s.id = ANY(%s) AND e.source_id = s.id AND e.document_sha256 = s.last_sha256",
                (ids,),
            )
    return [
        {
            "source_id": r["source_id"],
            "url": r["url"],
            "tier": r["tier"],
            "was": r["extraction"] or "never extracted",
        }
        for r in rows
    ]


def close_earlier_facts(
    conn: psycopg.Connection, run: Run, doc: ChangedDocument, new_ids: Sequence[int]
) -> int:
    """After a document was extracted again, reject what the earlier extraction left waiting.

    Only facts still in staging or review with no owner decision: the new facts replace
    them. Published facts stay; reconcile compares the new ones with them. The caller owns
    the transaction."""
    old = [
        r["id"]
        for r in conn.execute(
            "UPDATE extracted_facts SET status = 'rejected', status_reason = 'reextracted'"
            " WHERE source_id = %s AND citation_document_sha256 = %s AND id <> ALL(%s)"
            "   AND status IN ('staging', 'conflict') AND review_decision IS NULL"
            " RETURNING id",
            (doc.source_id, doc.sha256, list(new_ids)),
        ).fetchall()
    ]
    if old:
        conn.execute(
            "UPDATE conflicts SET status = 'resolved', resolution = 'keep_existing',"
            " resolved_at = now(), resolution_note = %s"
            " WHERE fact_id = ANY(%s) AND status = 'open'",
            (f"Closed by the scraper, run {run.id}: the document was extracted again.", old),
        )
    return len(old)
