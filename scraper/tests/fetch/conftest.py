from __future__ import annotations

import shutil
import subprocess
import threading
import time
import uuid
from collections.abc import Iterator
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import httpx
import psycopg
import pytest
from psycopg.rows import dict_row

MIGRATIONS = Path(__file__).resolve().parents[3] / "db" / "migrations"


@dataclass
class Route:
    body: bytes = b""
    content_type: str = "text/html; charset=utf-8"
    status: int = 200
    headers: dict[str, str] = field(default_factory=dict)
    # Statuses served first, one per request, before the real answer.
    fail_first: list[int] = field(default_factory=list)
    hits: int = 0


class LocalSite:
    """A throwaway HTTP server whose routes the tests rewrite as they go."""

    def __init__(self) -> None:
        self.routes: dict[str, Route] = {}
        self.requests: list[tuple[str, dict[str, str]]] = []
        site = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self) -> None:
                site.requests.append((self.path, {k.lower(): v for k, v in self.headers.items()}))
                route = site.routes.get(self.path)
                if route is None:
                    self.send_response(404)
                    self.end_headers()
                    return
                route.hits += 1
                if route.fail_first:
                    status = route.fail_first.pop(0)
                    self.send_response(status)
                    for k, v in route.headers.items():
                        self.send_header(k, v)
                    self.end_headers()
                    return
                self.send_response(route.status)
                self.send_header("Content-Type", route.content_type)
                self.send_header("Content-Length", str(len(route.body)))
                for k, v in route.headers.items():
                    self.send_header(k, v)
                self.end_headers()
                self.wfile.write(route.body)

            def log_message(self, *args: object) -> None:
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    @property
    def base(self) -> str:
        return f"http://127.0.0.1:{self.server.server_address[1]}"

    def url(self, path: str) -> str:
        return self.base + path

    def serve(self, path: str, body: bytes | str, **kw: object) -> Route:
        data = body.encode() if isinstance(body, str) else body
        route = Route(body=data, **kw)  # type: ignore[arg-type]
        self.routes[path] = route
        return route


@pytest.fixture
def site() -> Iterator[LocalSite]:
    s = LocalSite()
    s.thread.start()
    yield s
    s.server.shutdown()
    s.server.server_close()


@pytest.fixture
def client() -> Iterator[httpx.Client]:
    with httpx.Client(headers={"User-Agent": "cardmaxxing-scraper/test"}) as c:
        yield c


@pytest.fixture(scope="session")
def fetch_pg_url() -> Iterator[str]:
    if shutil.which("docker") is None:
        pytest.skip("docker is not available")
    name = f"fetchtest-{uuid.uuid4().hex[:8]}"
    run = subprocess.run(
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
    if run.returncode != 0:
        pytest.skip(f"cannot start postgres: {run.stderr.strip()}")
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
        deadline = time.time() + 60
        while True:
            try:
                with psycopg.connect(url, connect_timeout=2) as c:
                    c.execute("SELECT 1")
                    time.sleep(1)  # the init server restarts once; wait for the final one
                    c.execute("SELECT 1")
                break
            except psycopg.Error:
                if time.time() > deadline:
                    raise
                time.sleep(0.5)
        yield url
    finally:
        subprocess.run(["docker", "rm", "-f", "-v", name], capture_output=True)


@pytest.fixture
def conn(fetch_pg_url: str) -> Iterator[psycopg.Connection]:
    """A fresh database per test: migrations applied, dict rows, autocommit off."""
    admin = psycopg.connect(fetch_pg_url, autocommit=True)
    db = f"t_{uuid.uuid4().hex[:10]}"
    admin.execute(f"CREATE DATABASE {db}")
    url = fetch_pg_url.rsplit("/", 1)[0] + "/" + db
    c = psycopg.connect(url, row_factory=dict_row)
    for f in sorted(MIGRATIONS.glob("*.sql")):
        c.execute(f.read_text())
    c.commit()
    yield c
    c.close()
    admin.execute(f"DROP DATABASE {db} WITH (FORCE)")
    admin.close()
