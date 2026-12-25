"""Pipeline run records (pipeline_runs): one row per night, Asia/Kolkata."""

from __future__ import annotations

from datetime import UTC, date, datetime
from typing import Any, Literal
from zoneinfo import ZoneInfo

import psycopg

from scraper.core.db import Jsonb, end_read, fetch_one, transaction
from scraper.core.models import PipelineRunRow, Run

INDIA = ZoneInfo("Asia/Kolkata")


def night_of(now: datetime | None = None) -> date:
    """The calendar date in Asia/Kolkata for `now` (aware; default: current time)."""
    if now is None:
        now = datetime.now(UTC)
    if now.tzinfo is None:
        raise ValueError("night_of needs an aware datetime")
    return now.astimezone(INDIA).date()


def lock_pipeline(conn: psycopg.Connection) -> bool:
    """Take the one lock every command that runs stages holds until its connection
    closes; False when another holds it. Two at once would ask, and pay, for the same
    pages twice."""
    got = conn.execute(
        "SELECT pg_try_advisory_lock(hashtext('scraper_pipeline')) AS got"
    ).fetchone()
    end_read(conn)
    assert got is not None
    return bool(_get(got, "got", 0))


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
    status: Literal["succeeded", "partial", "failed"],
    stats: dict[str, Any],
    error: str | None = None,
) -> None:
    """Close the run. `stats` is merged (top-level keys) into the stored stats."""
    if status not in ("succeeded", "partial", "failed"):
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
        "SELECT id, run_date, status, started_at, finished_at, stats, error,"
        " scrapingbee_credits"
        " FROM pipeline_runs WHERE id = %s",
        (run.id,),
    )
    end_read(conn)
    return row


def _get(row: Any, key: str, index: int) -> Any:
    return row[key] if isinstance(row, dict) else row[index]
