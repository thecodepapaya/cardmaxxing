"""Shared pytest fixtures for every scraper test area.

Database fixtures
-----------------
``pg_conn``  an open connection (scraper.core.db.connect: autocommit off, dict
             rows) to a fresh database with db/migrations applied exactly as the
             Go API's runner applies them, including the ``schema_migrations``
             table. No seeds (server-interfaces.md 4.1): every table starts
             empty and each test inserts the synthetic rows it needs. A test
             that wants the real seed data applies db/seeds/*.sql itself.
``pg_url``   the conninfo string of that database (for code that connects itself).
``settings`` a Settings pointing at it, with a fake OpenRouter key and the
             published TEST signing key from docs/specs/fixtures/catalog.

Each test gets its own database, cloned from a migrated template database, so
stages may commit freely. The server is a throwaway Docker container
(``postgres:18`` by default, ``SCRAPER_TEST_PG_IMAGE`` to override) started once
per session and removed at the end. Set ``SCRAPER_TEST_DATABASE_URL`` to an
existing server instead (e.g. a CI service container); the URL needs rights to
create databases. Without Docker or that variable, database tests are skipped.

Other fixtures: ``fake_llm`` (scraper.core.fakes.FakeLLMClient), ``repo_root``,
``specs_dir``.
"""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import time
import uuid
from collections.abc import Iterator
from pathlib import Path

import psycopg
import pytest
from psycopg import sql
from psycopg.conninfo import make_conninfo

from scraper.core.config import Settings
from scraper.core.db import connect
from scraper.core.fakes import FakeLLMClient

REPO_ROOT = Path(__file__).resolve().parents[2]
MIGRATIONS_DIR = REPO_ROOT / "db" / "migrations"
SPECS_DIR = REPO_ROOT / "docs" / "specs"
PG_IMAGE = os.environ.get("SCRAPER_TEST_PG_IMAGE", "postgres:18")
PG_PASSWORD = "scraper-test"  # throwaway container only


@pytest.fixture(scope="session")
def repo_root() -> Path:
    return REPO_ROOT


@pytest.fixture(scope="session")
def specs_dir() -> Path:
    return SPECS_DIR


@pytest.fixture
def fake_llm() -> FakeLLMClient:
    return FakeLLMClient()


# ---------------------------------------------------------------------------
# Migration runner (mirror of api/internal/platform Migrate, spec 3.2)
# ---------------------------------------------------------------------------


def apply_migrations(
    conninfo: str, migrations_dir: Path = MIGRATIONS_DIR, seeds_dir: Path | None = None
) -> list[str]:
    """Apply every not-yet-recorded migration, then every seed of seeds_dir if one is
    given, each in its own transaction together with its schema_migrations row.
    Returns the names applied."""
    applied: list[str] = []
    with psycopg.connect(conninfo, autocommit=True) as conn:
        conn.execute(
            "CREATE TABLE IF NOT EXISTS schema_migrations ("
            " name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())"
        )
        done = {r[0] for r in conn.execute("SELECT name FROM schema_migrations").fetchall()}
        batches = [(p.stem, p) for p in sorted(migrations_dir.glob("*.sql"))]
        if seeds_dir is not None:
            batches += [(f"seed:{p.stem}", p) for p in sorted(seeds_dir.glob("*.sql"))]
        for name, path in batches:
            if name in done:
                continue
            with conn.transaction():
                conn.execute(path.read_text(encoding="utf-8"))  # type: ignore[arg-type]
                conn.execute("INSERT INTO schema_migrations (name) VALUES (%s)", (name,))
            applied.append(name)
    return applied


# ---------------------------------------------------------------------------
# Throwaway Postgres server
# ---------------------------------------------------------------------------


def _wait_for(conninfo: str, timeout: float = 60.0) -> None:
    deadline = time.monotonic() + timeout
    last: Exception | None = None
    while time.monotonic() < deadline:
        try:
            with psycopg.connect(conninfo, connect_timeout=2) as conn:
                conn.execute("SELECT 1")
                return
        except psycopg.OperationalError as exc:
            last = exc
            time.sleep(0.3)
    raise RuntimeError(f"Postgres did not become ready in {timeout}s: {last}")


def _docker(*args: str) -> str:
    return subprocess.run(
        ["docker", *args], check=True, capture_output=True, text=True, timeout=180
    ).stdout.strip()


@pytest.fixture(scope="session")
def pg_server() -> Iterator[str]:
    """Admin conninfo for a Postgres server where tests may create databases."""
    external = os.environ.get("SCRAPER_TEST_DATABASE_URL")
    if external:
        _wait_for(external)
        yield external
        return
    if shutil.which("docker") is None:
        pytest.skip("Docker not available and SCRAPER_TEST_DATABASE_URL not set")
    try:
        _docker("info", "--format", "{{.ServerVersion}}")
    except (subprocess.SubprocessError, OSError):
        pytest.skip("Docker daemon not reachable and SCRAPER_TEST_DATABASE_URL not set")
    name = f"scraper-test-pg-{uuid.uuid4().hex[:10]}"
    _docker(
        "run", "-d", "--rm", "--name", name,
        "-e", f"POSTGRES_PASSWORD={PG_PASSWORD}",
        "-p", "127.0.0.1::5432",
        PG_IMAGE,
        "-c", "fsync=off", "-c", "synchronous_commit=off", "-c", "full_page_writes=off",
    )  # fmt: skip
    try:
        port = _docker("port", name, "5432/tcp").splitlines()[0].rsplit(":", 1)[1]
        conninfo = make_conninfo(
            host="127.0.0.1", port=port, user="postgres", password=PG_PASSWORD, dbname="postgres"
        )
        _wait_for(conninfo)
        yield conninfo
    finally:
        subprocess.run(["docker", "rm", "-f", "-v", name], capture_output=True, timeout=60)


def _admin_exec(server: str, statement: sql.Composable) -> None:
    with psycopg.connect(server, autocommit=True) as conn:
        conn.execute(statement)


@pytest.fixture(scope="session")
def pg_template(pg_server: str) -> Iterator[str]:
    """Name of a migrated template database, created once per session.

    db/migrations only, no seeds (server-interfaces.md 4.1): tests insert the
    synthetic rows they need, so none can pass by accident of seed data."""
    name = f"scraper_tmpl_{uuid.uuid4().hex[:10]}"
    _admin_exec(pg_server, sql.SQL("CREATE DATABASE {}").format(sql.Identifier(name)))
    try:
        apply_migrations(make_conninfo(pg_server, dbname=name))
        yield name
    finally:
        _admin_exec(
            pg_server,
            sql.SQL("DROP DATABASE IF EXISTS {} WITH (FORCE)").format(sql.Identifier(name)),
        )


@pytest.fixture
def pg_url(pg_server: str, pg_template: str) -> Iterator[str]:
    """Conninfo of a fresh, migrated database for this test only."""
    name = f"scraper_t_{uuid.uuid4().hex[:12]}"
    _admin_exec(
        pg_server,
        sql.SQL("CREATE DATABASE {} TEMPLATE {}").format(
            sql.Identifier(name), sql.Identifier(pg_template)
        ),
    )
    try:
        yield make_conninfo(pg_server, dbname=name)
    finally:
        _admin_exec(
            pg_server,
            sql.SQL("DROP DATABASE IF EXISTS {} WITH (FORCE)").format(sql.Identifier(name)),
        )


@pytest.fixture
def pg_conn(pg_url: str) -> Iterator[psycopg.Connection]:
    conn = connect(pg_url)
    try:
        yield conn
    finally:
        conn.close()


@pytest.fixture(scope="session")
def test_signing_key() -> dict[str, str]:
    """The published TEST key pair (docs/specs/fixtures/catalog/test-signing-key.json)."""
    return json.loads((SPECS_DIR / "fixtures" / "catalog" / "test-signing-key.json").read_text())


@pytest.fixture
def settings(pg_url: str, test_signing_key: dict[str, str]) -> Settings:
    return Settings(
        database_url=pg_url,
        openrouter_api_key="test-key-not-real",
        openrouter_base_url="http://openrouter.invalid/api/v1",
        snapshot_signing_key=test_signing_key["private_seed_base64"],
        snapshot_key_id=test_signing_key["key_id"],
    )
