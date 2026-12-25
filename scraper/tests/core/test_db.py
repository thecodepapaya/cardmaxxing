from dataclasses import fields
from datetime import date

import psycopg
import pytest
from psycopg.pq import TransactionStatus

from scraper.core.db import (
    Jsonb,
    SchemaNotReady,
    connect,
    fetch_one,
    require_schema,
    select_rows,
    transaction,
)
from scraper.core.models import ROW_MODELS, IssuerRow, PipelineRunRow, SourceRow


def test_connect_defaults(pg_conn):
    assert pg_conn.autocommit is False
    row = pg_conn.execute("SELECT 1 AS one").fetchone()
    assert row == {"one": 1}
    pg_conn.rollback()


def test_require_schema(pg_conn):
    require_schema(pg_conn)
    assert pg_conn.info.transaction_status == TransactionStatus.IDLE
    with pytest.raises(SchemaNotReady, match=r"migration 9999_future has not been applied$"):
        require_schema(pg_conn, "0001_init", "9999_future")


SEEDED_TABLES = (
    "spend_categories", "issuers", "card_products", "lounge_programmes", "sources",
    "lounges", "lounge_aliases", "senders", "sms_templates", "seed_documents",
)  # fmt: skip


def test_test_database_has_migrations_and_no_seeds(pg_conn):
    """server-interfaces.md 4.1: database tests run on db/migrations only. Tests that
    count or list rows rely on this; loading db/seeds here must be a deliberate change."""
    names = [r["name"] for r in pg_conn.execute("SELECT name FROM schema_migrations").fetchall()]
    assert "0001_init" in names
    assert [n for n in names if n.startswith("seed:")] == []
    for table in SEEDED_TABLES:
        row = pg_conn.execute(f"SELECT count(*) AS n FROM {table}").fetchone()
        assert row == {"n": 0}, f"{table} is not empty in the test database"
    pg_conn.rollback()


def test_require_schema_without_table(pg_server):
    conn = connect(pg_server)
    try:
        with pytest.raises(SchemaNotReady, match="schema_migrations is missing"):
            require_schema(conn)
    finally:
        conn.close()


@pytest.mark.parametrize("table, model", sorted(ROW_MODELS.items()))
def test_row_models_match_schema(pg_conn, table, model):
    cols = [
        r["column_name"]
        for r in pg_conn.execute(
            "SELECT column_name FROM information_schema.columns"
            " WHERE table_schema = 'public' AND table_name = %s ORDER BY ordinal_position",
            (table,),
        ).fetchall()
    ]
    pg_conn.rollback()
    assert cols, f"table {table} missing"
    assert [f.name for f in fields(model)] == cols


def test_transaction_commits_and_rolls_back(pg_conn, pg_url):
    with transaction(pg_conn):
        pg_conn.execute(
            "INSERT INTO issuers (id, name, short_name) VALUES ('example-bank', 'Example Bank', 'EB')"
        )
    with pytest.raises(psycopg.errors.CheckViolation), transaction(pg_conn):
        pg_conn.execute(
            "INSERT INTO issuers (id, name, short_name) VALUES ('other-bank', 'Other Bank', 'OB')"
        )
        pg_conn.execute("INSERT INTO issuers (id, name, short_name) VALUES ('BAD ID', 'Bad', 'B')")
    with psycopg.connect(pg_url) as other:
        ids = [
            r[0]
            for r in other.execute(
                "SELECT id FROM issuers WHERE id IN ('example-bank', 'other-bank', 'BAD ID')"
                " ORDER BY id"
            ).fetchall()
        ]
    assert ids == ["example-bank"]
    # rollback on a plain Python error too
    with pytest.raises(RuntimeError), transaction(pg_conn):
        pg_conn.execute(
            "INSERT INTO issuers (id, name, short_name) VALUES ('third-bank', 'Third Bank', 'TB')"
        )
        raise RuntimeError("stage blew up")
    mine = select_rows(
        pg_conn, IssuerRow, "issuers", "id IN ('example-bank', 'other-bank', 'third-bank')"
    )
    assert [r.id for r in mine] == ["example-bank"]


def test_transaction_refuses_open_transaction(pg_conn):
    pg_conn.execute("SELECT 1")
    with pytest.raises(RuntimeError, match="idle connection"), transaction(pg_conn):
        pass
    pg_conn.rollback()


def test_transaction_recovers_from_aborted_state(pg_conn):
    with pytest.raises(psycopg.errors.UndefinedTable):
        pg_conn.execute("SELECT * FROM no_such_table")
    with transaction(pg_conn):
        pg_conn.execute("SELECT 1")


def test_typed_rows_and_jsonb(pg_conn):
    with transaction(pg_conn):
        pg_conn.execute(
            "INSERT INTO issuers (id, name, short_name) VALUES ('example-bank', 'Example Bank', 'EB')"
        )
        pg_conn.execute(
            "INSERT INTO sources (url, tier, source_type, format, issuer_id)"
            " VALUES ('https://bank.example/terms.pdf', 1, 'issuer_document', 'pdf', 'example-bank')"
        )
        pg_conn.execute(
            "INSERT INTO pipeline_runs (run_date, stats) VALUES (%s, %s)",
            (date(2026, 12, 23), Jsonb({"fetch": {"changed": 1}})),
        )
    src = select_rows(
        pg_conn,
        SourceRow,
        "sources",
        "tier = %s AND issuer_id = %s",
        (1, "example-bank"),
        order_by="id",
    )
    assert len(src) == 1
    assert isinstance(src[0], SourceRow)
    assert src[0].cadence == "daily" and src[0].active is True and src[0].last_sha256 is None
    run = fetch_one(
        pg_conn,
        PipelineRunRow,
        "SELECT id, run_date, status, started_at, finished_at, stats, error,"
        " scrapingbee_credits FROM pipeline_runs WHERE run_date = %s",
        (date(2026, 12, 23),),
    )
    assert run is not None and run.stats == {"fetch": {"changed": 1}} and run.status == "running"
    pg_conn.rollback()
