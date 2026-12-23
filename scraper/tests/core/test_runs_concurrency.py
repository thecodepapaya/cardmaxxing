"""pipeline_runs is shared by every stage command. Concurrent starts on one night must
converge on one row, and concurrent stage results must all be merged into its stats."""

from __future__ import annotations

import threading
from collections.abc import Callable
from datetime import date
from typing import Any

import pytest

from scraper.core.db import connect
from scraper.core.runs import finish_run, get_run_row, start_run

pytestmark = pytest.mark.db

NIGHT = date(2028, 2, 29)
WORKERS = 8


def _in_parallel(pg_url: str, work: Callable[[Any, int], Any]) -> list[Any]:
    """Run work(conn, i) in WORKERS threads, each with its own connection, released
    together by a barrier. Re-raises the first error."""
    barrier = threading.Barrier(WORKERS)
    results: list[Any] = [None] * WORKERS
    errors: list[BaseException] = []

    def target(i: int) -> None:
        conn = connect(pg_url)
        try:
            barrier.wait(timeout=30)
            results[i] = work(conn, i)
        except BaseException as exc:
            errors.append(exc)
        finally:
            conn.close()

    threads = [threading.Thread(target=target, args=(i,)) for i in range(WORKERS)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(timeout=60)
    assert not any(t.is_alive() for t in threads)
    if errors:
        raise errors[0]
    return results


def test_concurrent_starts_share_one_row(pg_url, pg_conn) -> None:
    runs = _in_parallel(pg_url, lambda conn, i: start_run(conn, NIGHT))
    assert len({r.id for r in runs}) == 1
    assert {r.run_date for r in runs} == {NIGHT}
    n = pg_conn.execute(
        "SELECT count(*) AS n FROM pipeline_runs WHERE run_date = %s", (NIGHT,)
    ).fetchone()["n"]
    pg_conn.rollback()
    assert n == 1


def test_concurrent_finishes_merge_every_stage_stats(pg_url, pg_conn) -> None:
    run = start_run(pg_conn, NIGHT)

    def finish(conn, i):
        finish_run(conn, run, status="succeeded", stats={f"stage{i}": {"count": i}})

    _in_parallel(pg_url, finish)
    row = get_run_row(pg_conn, run)
    assert row.status == "succeeded"
    assert row.stats == {f"stage{i}": {"count": i} for i in range(WORKERS)}


def test_finish_of_a_missing_run_is_an_error(pg_conn) -> None:
    run = start_run(pg_conn, NIGHT)
    pg_conn.execute("DELETE FROM pipeline_runs WHERE id = %s", (run.id,))
    pg_conn.commit()
    with pytest.raises(LookupError):
        finish_run(pg_conn, run, status="failed", stats={}, error="boom")
