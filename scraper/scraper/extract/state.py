"""Extraction state per document (document_extractions, migration 0004).

A document is pending when it is the current document of an active tier 1-3
source (``sources.last_sha256``) and has not been extracted: it has no row, or a
``failed`` row with fewer than MAX_ATTEMPTS counted attempts. Which run fetched
it does not matter, so a failed or interrupted extract resumes on the next run.
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any

import psycopg

from scraper.core.db import end_read, transaction
from scraper.core.models import ChangedDocument, Run

# After this many counted failures a document is left alone until its content
# changes (which gives it a new hash, and so a new row).
MAX_ATTEMPTS = 3
MAX_ERROR_CHARS = 500


def pending_documents(
    conn: psycopg.Connection, *, max_attempts: int = MAX_ATTEMPTS
) -> list[ChangedDocument]:
    """Documents still to be extracted, most authoritative tier first."""
    rows = conn.execute(
        """
        SELECT s.id, s.last_sha256, s.tier
          FROM sources s
          JOIN raw_documents d ON d.sha256 = s.last_sha256
          LEFT JOIN document_extractions e
                 ON e.source_id = s.id AND e.document_sha256 = s.last_sha256
         WHERE s.active AND s.tier BETWEEN 1 AND 3
           AND (e.source_id IS NULL OR (e.status = 'failed' AND e.attempts < %s))
         ORDER BY s.tier, s.id
        """,
        (max_attempts,),
    ).fetchall()
    end_read(conn)
    return [ChangedDocument(r["id"], r["last_sha256"], r["tier"]) for r in rows]


def given_up_count(conn: psycopg.Connection, *, max_attempts: int = MAX_ATTEMPTS) -> int:
    """Current documents that reached the attempt limit."""
    row = conn.execute(
        """
        SELECT count(*) AS n
          FROM sources s
          JOIN document_extractions e
            ON e.source_id = s.id AND e.document_sha256 = s.last_sha256
         WHERE s.active AND s.tier BETWEEN 1 AND 3 AND e.status = 'failed' AND e.attempts >= %s
        """,
        (max_attempts,),
    ).fetchone()
    end_read(conn)
    return row["n"]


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
            "SELECT s.id AS source_id, s.url, s.tier, s.active, s.last_sha256,"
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
