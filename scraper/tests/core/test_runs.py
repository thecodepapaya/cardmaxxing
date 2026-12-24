from datetime import UTC, date, datetime, timedelta, timezone

import pytest

from scraper.core.runs import finish_run, get_run_row, night_of, start_run


def test_night_of_uses_india_time():
    # 2026-12-23 19:00 UTC is 2026-12-24 00:30 in Asia/Kolkata
    assert night_of(datetime(2026, 12, 23, 19, 0, tzinfo=UTC)) == date(2026, 12, 24)
    assert night_of(datetime(2026, 12, 23, 18, 29, tzinfo=UTC)) == date(2026, 12, 23)
    ist = timezone(timedelta(hours=5, minutes=30))
    assert night_of(datetime(2026, 12, 24, 0, 5, tzinfo=ist)) == date(2026, 12, 24)
    with pytest.raises(ValueError):
        night_of(datetime(2026, 12, 23, 12, 0))


def test_start_and_finish(pg_conn):
    run = start_run(pg_conn, date(2026, 12, 23))
    assert run.run_date == date(2026, 12, 23)
    row = get_run_row(pg_conn, run)
    assert row.status == "running" and row.finished_at is None
    finish_run(pg_conn, run, status="succeeded", stats={"fetch": {"unchanged": 2}})
    row = get_run_row(pg_conn, run)
    assert row.status == "succeeded" and row.finished_at is not None
    assert row.stats == {"fetch": {"unchanged": 2}}


def test_rerun_same_night_reuses_row_and_merges_stats(pg_conn):
    first = start_run(pg_conn, date(2026, 12, 23))
    finish_run(pg_conn, first, status="failed", stats={"fetch": {"errors": 1}}, error="fetch: boom")
    again = start_run(pg_conn, date(2026, 12, 23))
    assert again == first
    row = get_run_row(pg_conn, again)
    assert row.status == "running" and row.error is None and row.finished_at is None
    finish_run(pg_conn, again, status="succeeded", stats={"reconcile": {"conflicts": 0}})
    row = get_run_row(pg_conn, again)
    assert row.stats == {"fetch": {"errors": 1}, "reconcile": {"conflicts": 0}}
    other = start_run(pg_conn, date(2026, 12, 24))
    assert other.id != first.id


def test_finish_rejects_bad_status(pg_conn):
    run = start_run(pg_conn, date(2026, 12, 23))
    with pytest.raises(ValueError):
        finish_run(pg_conn, run, status="running", stats={})  # type: ignore[arg-type]


def test_finish_partial(pg_conn):
    run = start_run(pg_conn, date(2026, 12, 23))
    finish_run(pg_conn, run, status="partial", stats={}, error="extract: 1 failed")
    row = get_run_row(pg_conn, run)
    assert row.status == "partial" and row.error == "extract: 1 failed"
