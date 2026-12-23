from datetime import UTC, date, datetime, timedelta, timezone

import pytest

from scraper.core.db import transaction
from scraper.core.models import ChangedDocument
from scraper.core.runs import (
    changed_documents_for_run,
    finish_run,
    get_run_row,
    night_of,
    start_run,
)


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


def test_changed_documents_for_run(pg_conn):
    run = start_run(pg_conn, date(2026, 12, 23))
    docs = {name: (name * 8).encode() for name in ("pdf1", "page", "comm", "same")}
    with transaction(pg_conn):
        pg_conn.execute(
            "INSERT INTO issuers (id, name, short_name) VALUES ('example-bank', 'Example Bank', 'EB')"
        )
        ids = {}
        for name, tier, stype, fmt in [
            ("pdf1", 1, "issuer_document", "pdf"),
            ("page", 2, "issuer_page", "html"),
            ("comm", 4, "community", "html"),
            ("same", 1, "issuer_document", "pdf"),
        ]:
            ids[name] = pg_conn.execute(
                "INSERT INTO sources (url, tier, source_type, format) VALUES (%s, %s, %s, %s)"
                " RETURNING id",
                (f"https://bank.example/{name}", tier, stype, fmt),
            ).fetchone()["id"]
            pg_conn.execute(
                "INSERT INTO raw_documents (sha256, content, content_type, byte_size)"
                " VALUES (encode(sha256(%s::bytea), 'hex'), %s, 'application/pdf', %s)",
                (docs[name], docs[name], len(docs[name])),
            )
            outcome = "unchanged" if name == "same" else "new"
            pg_conn.execute(
                "INSERT INTO source_fetches (run_id, source_id, outcome, document_sha256)"
                " VALUES (%s, %s, %s, encode(sha256(%s::bytea), 'hex'))",
                (run.id, ids[name], outcome, docs[name]),
            )
    import hashlib

    changed = changed_documents_for_run(pg_conn, run)
    assert changed == sorted(
        [
            ChangedDocument(ids["pdf1"], hashlib.sha256(docs["pdf1"]).hexdigest(), 1),
            ChangedDocument(ids["page"], hashlib.sha256(docs["page"]).hexdigest(), 2),
        ],
        key=lambda d: d.source_id,
    )
