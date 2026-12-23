"""Pipeline run records (pipeline_runs): one row per night, Asia/Kolkata."""

from __future__ import annotations

from datetime import UTC, date, datetime
from typing import Any, Literal
from zoneinfo import ZoneInfo

import psycopg

from scraper.core.db import Jsonb, end_read, fetch_one, transaction
from scraper.core.models import ChangedDocument, PipelineRunRow, Run

INDIA = ZoneInfo("Asia/Kolkata")


def night_of(now: datetime | None = None) -> date:
    """The calendar date in Asia/Kolkata for `now` (aware; default: current time)."""
    if now is None:
        now = datetime.now(UTC)
    if now.tzinfo is None:
        raise ValueError("night_of needs an aware datetime")
    return now.astimezone(INDIA).date()


def start_run(conn: psycopg.Connection, run_date: date) -> Run:
    """Upsert the pipeline_runs row for the night and mark it running.

    A re-run on the same night reuses the row: status goes back to 'running',
    finished_at and error are cleared, stats are kept.
    """
    with transaction(conn), conn.cursor() as cur:
        cur.execute(
            """
            INSERT INTO pipeline_runs (run_date, status)
            VALUES (%s, 'running')
            ON CONFLICT (run_date) DO UPDATE
               SET status = 'running', started_at = now(), finished_at = NULL, error = NULL
            RETURNING id, run_date
            """,
            (run_date,),
        )
        row = cur.fetchone()
    assert row is not None
    return Run(id=_get(row, "id", 0), run_date=_get(row, "run_date", 1))


def finish_run(
    conn: psycopg.Connection,
    run: Run,
    *,
    status: Literal["succeeded", "failed"],
    stats: dict[str, Any],
    error: str | None = None,
) -> None:
    """Close the run. `stats` is merged (top-level keys) into the stored stats."""
    if status not in ("succeeded", "failed"):
        raise ValueError(f"invalid final status {status!r}")
    with transaction(conn), conn.cursor() as cur:
        cur.execute(
            """
            UPDATE pipeline_runs
               SET status = %s, finished_at = now(), stats = stats || %s, error = %s
             WHERE id = %s
            """,
            (status, Jsonb(stats), error, run.id),
        )
        if cur.rowcount != 1:
            raise LookupError(f"pipeline run {run.id} not found")


def get_run_row(conn: psycopg.Connection, run: Run) -> PipelineRunRow | None:
    row = fetch_one(
        conn,
        PipelineRunRow,
        "SELECT id, run_date, status, started_at, finished_at, stats, error"
        " FROM pipeline_runs WHERE id = %s",
        (run.id,),
    )
    end_read(conn)
    return row


def changed_documents_for_run(conn: psycopg.Connection, run: Run) -> list[ChangedDocument]:
    """Documents the fetch stage recorded as `new` for this run, tiers 1 to 3.

    Lets `scraper extract` run on its own after an earlier `scraper fetch`.
    """
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT sf.source_id, sf.document_sha256, s.tier
              FROM source_fetches sf
              JOIN sources s ON s.id = sf.source_id
             WHERE sf.run_id = %s AND sf.outcome = 'new' AND s.tier BETWEEN 1 AND 3
             ORDER BY sf.source_id
            """,
            (run.id,),
        )
        rows = cur.fetchall()
    end_read(conn)
    return [
        ChangedDocument(
            source_id=_get(r, "source_id", 0),
            sha256=_get(r, "document_sha256", 1),
            tier=_get(r, "tier", 2),
        )
        for r in rows
    ]


def _get(row: Any, key: str, index: int) -> Any:
    return row[key] if isinstance(row, dict) else row[index]
