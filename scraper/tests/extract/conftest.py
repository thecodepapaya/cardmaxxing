"""Fixtures for the extract tests: a throwaway Postgres with the real schema,
and a small synthetic catalog (invented issuer, product and programmes).

Set EXTRACT_TEST_DATABASE_URL to use an existing server instead of Docker; the
fixture then creates and drops its own databases on it.
"""

from __future__ import annotations

import hashlib
import os
import shutil
import subprocess
import time
import uuid
from collections.abc import Callable, Iterator
from dataclasses import dataclass, field
from datetime import date
from pathlib import Path

import psycopg
import pytest

from scraper.core.db import connect
from scraper.core.models import ChangedDocument, Run

ROOT = Path(__file__).resolve().parents[3]
MIGRATIONS = ROOT / "db" / "migrations"


def _wait_ready(url: str, timeout: float = 60) -> None:
    deadline = time.time() + timeout
    while True:
        try:
            with psycopg.connect(url, connect_timeout=2) as c:
                c.execute("SELECT 1")
            time.sleep(1)  # the image's init server restarts once; make sure we see the final one
            with psycopg.connect(url, connect_timeout=2) as c:
                c.execute("SELECT 1")
            return
        except psycopg.Error:
            if time.time() > deadline:
                raise
            time.sleep(0.5)


@pytest.fixture(scope="session")
def pg_server_url() -> Iterator[str]:
    existing = os.environ.get("EXTRACT_TEST_DATABASE_URL")
    if existing:
        yield existing
        return
    if shutil.which("docker") is None:
        pytest.skip("docker is not available")
    name = f"extracttest-{uuid.uuid4().hex[:8]}"
    started = subprocess.run(
        [
            "docker",
            "run",
            "-d",
            "--rm",
            "--name",
            name,
            "-e",
            "POSTGRES_PASSWORD=pw",
            "-e",
            "POSTGRES_DB=t",
            "-p",
            "127.0.0.1::5432",
            "postgres:19-alpine",
        ],
        capture_output=True,
        text=True,
    )
    if started.returncode != 0:
        pytest.skip(f"cannot start postgres: {started.stderr.strip()}")
    try:
        port = (
            subprocess.run(
                ["docker", "port", name, "5432/tcp"], capture_output=True, text=True, check=True
            )
            .stdout.strip()
            .splitlines()[0]
            .rsplit(":", 1)[1]
        )
        url = f"postgresql://postgres:pw@127.0.0.1:{port}/t"
        _wait_ready(url)
        yield url
    finally:
        subprocess.run(["docker", "rm", "-f", "-v", name], capture_output=True)


def _db_url(server_url: str, db: str) -> str:
    return server_url.rsplit("/", 1)[0] + "/" + db


@pytest.fixture(scope="session")
def template_db(pg_server_url: str) -> Iterator[str]:
    """A database with every migration applied, used as a template per test."""
    name = f"extract_tpl_{uuid.uuid4().hex[:8]}"
    with psycopg.connect(pg_server_url, autocommit=True) as admin:
        admin.execute(f"CREATE DATABASE {name}")
    with psycopg.connect(_db_url(pg_server_url, name)) as c:
        for f in sorted(MIGRATIONS.glob("*.sql")):
            c.execute(f.read_text())
    yield name
    with psycopg.connect(pg_server_url, autocommit=True) as admin:
        admin.execute(f"DROP DATABASE IF EXISTS {name} WITH (FORCE)")


@pytest.fixture
def conn(pg_server_url: str, template_db: str) -> Iterator[psycopg.Connection]:
    name = f"extract_{uuid.uuid4().hex[:10]}"
    with psycopg.connect(pg_server_url, autocommit=True) as admin:
        admin.execute(f"CREATE DATABASE {name} TEMPLATE {template_db}")
    c = connect(_db_url(pg_server_url, name))
    try:
        yield c
    finally:
        c.close()
        with psycopg.connect(pg_server_url, autocommit=True) as admin:
            admin.execute(f"DROP DATABASE IF EXISTS {name} WITH (FORCE)")


# ---------------------------------------------------------------------------
# A tiny PDF writer: text lines, ruled tables and image-only ("scanned") pages,
# built by hand so the tests need no extra dependency.
# ---------------------------------------------------------------------------


@dataclass
class PdfPage:
    lines: list[str] = field(default_factory=list)
    table: list[list[str]] | None = None  # rows of cells, drawn with ruled borders
    image_only: bool = False  # a "scanned" page: one grey image, no text


def _esc(s: str) -> str:
    return s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def _content(page: PdfPage) -> bytes:
    ops: list[str] = []
    if page.image_only:
        ops.append("q 400 0 0 500 100 200 cm /Im1 Do Q")
        return "\n".join(ops).encode("latin-1")
    y = 760
    if page.lines:
        ops.append(f"BT /F1 11 Tf 14 TL 72 {y} Td")
        for line in page.lines:
            ops.append(f"({_esc(line)}) Tj T*")
        ops.append("ET")
        y -= 14 * len(page.lines) + 30
    if page.table:
        col_w, row_h, x0 = 150, 20, 72
        ncols = max(len(r) for r in page.table)
        for r, row in enumerate(page.table):
            top = y - r * row_h
            for c in range(ncols):
                x = x0 + c * col_w
                ops.append(f"{x} {top - row_h} {col_w} {row_h} re S")
                text = row[c] if c < len(row) else ""
                ops.append(f"BT /F1 10 Tf {x + 4} {top - row_h + 6} Td ({_esc(text)}) Tj ET")
    return "\n".join(ops).encode("latin-1")


def _make_pdf(pages: list[PdfPage]) -> bytes:
    objects: list[bytes] = []  # object n is objects[n-1]

    def add(body: bytes) -> int:
        objects.append(body)
        return len(objects)

    catalog = add(b"")  # filled in later
    pages_obj = add(b"")
    font = add(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
    pixels = bytes([128, 200, 64, 255])
    image = add(
        b"<< /Type /XObject /Subtype /Image /Width 2 /Height 2 /ColorSpace /DeviceGray "
        b"/BitsPerComponent 8 /Length "
        + str(len(pixels)).encode()
        + b" >>\nstream\n"
        + pixels
        + b"\nendstream"
    )
    kids = []
    for page in pages:
        data = _content(page)
        stream = add(
            b"<< /Length " + str(len(data)).encode() + b" >>\nstream\n" + data + b"\nendstream"
        )
        kids.append(
            add(
                f"<< /Type /Page /Parent {pages_obj} 0 R /MediaBox [0 0 612 792] "
                f"/Resources << /Font << /F1 {font} 0 R >> /XObject << /Im1 {image} 0 R >> >> "
                f"/Contents {stream} 0 R >>".encode()
            )
        )
    objects[catalog - 1] = f"<< /Type /Catalog /Pages {pages_obj} 0 R >>".encode()
    objects[pages_obj - 1] = (
        f"<< /Type /Pages /Kids [{' '.join(f'{k} 0 R' for k in kids)}] /Count {len(kids)} >>".encode()
    )

    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for n, body in enumerate(objects, start=1):
        offsets.append(len(out))
        out += f"{n} 0 obj\n".encode() + body + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objects) + 1}\n0000000000 65535 f \n".encode()
    for off in offsets:
        out += f"{off:010d} 00000 n \n".encode()
    out += (
        f"trailer\n<< /Size {len(objects) + 1} /Root {catalog} 0 R >>\nstartxref\n{xref}\n%%EOF\n"
    ).encode()
    return bytes(out)


@pytest.fixture
def make_pdf() -> Callable[..., bytes]:
    """make_pdf(PdfPage(...), ...) or make_pdf(["line", ...], ...) -> PDF bytes."""

    def build(*pages: PdfPage | list[str]) -> bytes:
        return _make_pdf([p if isinstance(p, PdfPage) else PdfPage(lines=list(p)) for p in pages])

    return build


@pytest.fixture
def pdf_page() -> type[PdfPage]:
    return PdfPage


# ---------------------------------------------------------------------------
# Synthetic catalog
# ---------------------------------------------------------------------------

ISSUER = "nwb"
PRODUCT = "nwb-aurora-credit"
PROGRAMME = "visa-domestic-lounges"
RAIL_PROGRAMME = "railrest"


@dataclass
class Catalog:
    conn: psycopg.Connection
    run: Run

    def add_document(
        self,
        content: bytes,
        *,
        source_type: str = "issuer_document",
        fmt: str = "pdf",
        content_type: str = "application/pdf",
        url: str | None = None,
        programme_id: str | None = None,
    ) -> ChangedDocument:
        tier = {
            "issuer_document": 1,
            "issuer_page": 2,
            "network_page": 3,
            "lounge_programme_page": 3,
            "community": 4,
        }[source_type]
        sha = hashlib.sha256(content).hexdigest()
        url = url or f"https://example.com/docs/{uuid.uuid4().hex[:8]}.{fmt}"
        source_id = self.conn.execute(
            "INSERT INTO sources (url, tier, source_type, format, issuer_id, card_product_id,"
            " programme_id, description) VALUES (%s, %s, %s, %s, %s, %s, %s, 'synthetic test source')"
            " RETURNING id",
            (
                url,
                tier,
                source_type,
                fmt,
                ISSUER,
                PRODUCT if programme_id is None else None,
                programme_id,
            ),
        ).fetchone()["id"]
        self.conn.execute(
            "INSERT INTO raw_documents (sha256, content, content_type, byte_size)"
            " VALUES (%s, %s, %s, %s) ON CONFLICT DO NOTHING",
            (sha, content, content_type, len(content)),
        )
        self.conn.execute(
            "UPDATE sources SET last_sha256 = %s, last_fetched_at = now() WHERE id = %s",
            (sha, source_id),
        )
        self.conn.commit()
        return ChangedDocument(source_id=source_id, sha256=sha, tier=tier)


@pytest.fixture
def catalog(conn: psycopg.Connection) -> Catalog:
    conn.execute(
        "INSERT INTO issuers (id, name, short_name) VALUES (%s, 'Northwind Bank', 'Northwind')",
        (ISSUER,),
    )
    conn.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network)"
        " VALUES (%s, %s, 'Northwind Aurora Credit Card', 'Northwind Aurora Credit', 'credit', 'visa')",
        (PRODUCT, ISSUER),
    )
    conn.execute(
        "INSERT INTO lounge_programmes (id, name, operator) VALUES"
        " (%s, 'Visa Domestic Lounges', 'visa'), (%s, 'RailRest', 'aggregator')",
        (PROGRAMME, RAIL_PROGRAMME),
    )
    conn.execute(
        "INSERT INTO spend_categories (id, name) VALUES ('fuel', 'Fuel'), ('rent', 'Rent'),"
        " ('dining', 'Dining')"
    )
    run_id = conn.execute(
        "INSERT INTO pipeline_runs (run_date) VALUES (%s) RETURNING id", (date(2026, 12, 23),)
    ).fetchone()["id"]
    conn.commit()
    return Catalog(conn=conn, run=Run(id=run_id, run_date=date(2026, 12, 23)))
