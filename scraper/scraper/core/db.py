"""Postgres access (psycopg 3).

Connections are opened with autocommit off and dict rows. Every stage does its
work inside ``with transaction(conn):`` so a failed stage leaves the database
as it was (server-interfaces.md 4.3).

The Go API owns migrations; the scraper only checks they were applied
(``require_schema``).
"""

from __future__ import annotations

from collections.abc import Iterator, Mapping, Sequence
from contextlib import contextmanager
from dataclasses import fields
from typing import Any, TypeVar

import psycopg
from psycopg import sql
from psycopg.pq import TransactionStatus
from psycopg.rows import class_row, dict_row
from psycopg.types.json import Jsonb

from scraper.core.config import Settings

__all__ = [
    "REQUIRED_MIGRATIONS",
    "Jsonb",
    "SchemaNotReady",
    "connect",
    "database_full",
    "end_read",
    "fetch_all",
    "fetch_one",
    "require_schema",
    "select_rows",
    "transaction",
]

# The newest migrations the scraper relies on (server-interfaces.md section 6). The CLI
# passes them to require_schema before any stage runs. Migrations may land out of order
# (production applied 0010 before 0009 existed), so every one that is needed is named
# here: add a new one to this line and nowhere else.
REQUIRED_MIGRATIONS = (
    "0009_pack",
    "0010_stepped_fetch",
    "0011_reset_confirmed_cards",
    "0012_header_list",
    "0013_lounge_lists",
    "0014_same_lounge",
)

MB = 1024 * 1024

T = TypeVar("T")
Params = Sequence[Any] | Mapping[str, Any] | None


class SchemaNotReady(RuntimeError):
    """The database has not been migrated by the API yet."""


def connect(settings: Settings | str, **kwargs: Any) -> psycopg.Connection[dict[str, Any]]:
    """Open a connection: autocommit off, dict rows, session time zone UTC."""
    url = settings if isinstance(settings, str) else settings.database_url
    conn = psycopg.connect(
        url, autocommit=False, row_factory=dict_row, application_name="scraper", **kwargs
    )
    # Timestamps are stored as timestamptz; a fixed session zone keeps
    # date_trunc/::date casts predictable. "Night" is computed in Python.
    conn.execute("SET TIME ZONE 'UTC'")
    conn.commit()
    return conn


def require_schema(conn: psycopg.Connection, *migrations: str) -> None:
    """Raise SchemaNotReady unless schema_migrations holds every one of `migrations`
    (0001_init when none is named)."""
    wanted = migrations or ("0001_init",)
    with conn.cursor(row_factory=dict_row) as cur:
        cur.execute("SELECT to_regclass('schema_migrations') IS NOT NULL AS present")
        row = cur.fetchone()
        if not row or not row["present"]:
            end_read(conn)
            raise SchemaNotReady("schema_migrations is missing: start the API to apply migrations")
        cur.execute("SELECT name FROM schema_migrations WHERE name = ANY(%s)", (list(wanted),))
        applied = {r["name"] for r in cur.fetchall()}
    end_read(conn)
    if missing := [m for m in wanted if m not in applied]:
        raise SchemaNotReady(f"migration {', '.join(missing)} has not been applied")


def database_full(conn: psycopg.Connection, max_mb: int) -> str | None:
    """Why no more may be stored, when the database has reached DATABASE_MAX_MB, else
    None. Stored documents can never be deleted, and a full disk stops Postgres and the
    API with it. Ends its own read."""
    size = database_size(conn)
    if size < max_mb * MB:
        return None
    return f"database size {size / MB:.0f} MB has reached DATABASE_MAX_MB ({max_mb}); nothing more is stored"


def database_size(conn: psycopg.Connection) -> int:
    with conn.cursor(row_factory=dict_row) as cur:
        size = cur.execute("SELECT pg_database_size(current_database()) AS n").fetchone()["n"]
    end_read(conn)
    return size


def end_read(conn: psycopg.Connection) -> None:
    """Close the implicit transaction a read opened, so the connection is idle again."""
    if not conn.autocommit and conn.info.transaction_status == TransactionStatus.INTRANS:
        conn.rollback()


@contextmanager
def transaction(conn: psycopg.Connection) -> Iterator[psycopg.Connection]:
    """One committed unit of work. Commits on success, rolls back on any error.

    The connection must be idle on entry: a stage's transaction must not silently
    become a savepoint inside someone else's open transaction. A connection left
    in an aborted state (INERROR) is rolled back first.
    """
    status = conn.info.transaction_status
    if status == TransactionStatus.INERROR:
        conn.rollback()
    elif status == TransactionStatus.INTRANS:
        raise RuntimeError(
            "transaction() needs an idle connection; commit or roll back the open transaction first"
        )
    with conn.transaction():
        yield conn


def fetch_all[T](
    conn: psycopg.Connection, model: type[T], query: Any, params: Params = None
) -> list[T]:
    """Run `query` and build one `model` per row (column names must match fields).

    Name the columns, or use ``select_rows``: a ``SELECT *`` breaks this image on the
    day a later migration adds a column (a rolled-back scraper meets a newer schema)."""
    with conn.cursor(row_factory=class_row(model)) as cur:
        cur.execute(query, params)
        return cur.fetchall()


def fetch_one[T](
    conn: psycopg.Connection, model: type[T], query: Any, params: Params = None
) -> T | None:
    with conn.cursor(row_factory=class_row(model)) as cur:
        cur.execute(query, params)
        return cur.fetchone()


def select_rows[T](
    conn: psycopg.Connection,
    model: type[T],
    table: str,
    where: str | None = None,
    params: Params = None,
    order_by: str | None = None,
) -> list[T]:
    """SELECT every column of `model` from `table`.

    `where` and `order_by` are trusted SQL fragments written by the caller
    (never user input); values go in `params`.
    """
    columns = sql.SQL(", ").join(sql.Identifier(f.name) for f in fields(model))  # type: ignore[arg-type]
    query = sql.SQL("SELECT {} FROM {}").format(columns, sql.Identifier(table))
    if where:
        query = sql.SQL("{} WHERE {}").format(query, sql.SQL(where))  # type: ignore[arg-type]
    if order_by:
        query = sql.SQL("{} ORDER BY {}").format(query, sql.SQL(order_by))  # type: ignore[arg-type]
    return fetch_all(conn, model, query, params)
