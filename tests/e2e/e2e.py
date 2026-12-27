# /// script
# requires-python = ">=3.15,<3.16"
# dependencies = [
#     "httpx>=0.28",
#     "cryptography>=44",
#     "psycopg[binary]>=3.2",
#     "jsonschema>=4.23",
#     "referencing>=0.35",
#     "pyyaml>=6",
# ]
# ///
"""Cross-component end-to-end test: scraper -> Postgres -> Go API.

Starts everything it needs and removes it again:

  1. a throwaway Postgres container (docker, random loopback port);
  2. a local HTTP server serving synthetic issuer documents
     (tests/e2e/fixtures/docs: two PDFs, HTML pages and a robots.txt);
  3. two fake OpenRouter servers (tools/fake-openrouter), one for the scraper
     and one for the API, with canned replies from tests/e2e/fixtures/model;
  4. the Go API (api/cmd/server), which applies db/migrations and db/seeds;

then loads synthetic entities and sources (fixtures/e2e_seed.sql), runs the
scraper's nightly command twice, and checks the catalog, ledger, template and
review behaviour end to end, including owner review of seeded lounges (a seeded lounge
is absent until confirmed on the review page, then present, cited from its seed
document, in a new data pack).

Last it proves the path for a bank nobody typed a card for (P37, P38), with
invented names only: a listing page of "Northwind Bank" (fixtures/
e2e_discovery_seed.sql) -> discover proposes its cards, on hold -> the next night
their own pages are read and the terms linked there found, without the model (P63) ->
the owner confirms the bank and the cards on /discovered (in bulk, and one by one) ->
publish lists them -> the pack's catalog carries the bank, its senders and the cards
by name with no rules -> a card's own page is extracted only once the card is listed. With
FETCH_OBEY_ROBOTS=true a URL robots.txt disallows is never requested; with the
default (decisions.md D100) the same source is switched on again and read. A
sender the server has never seen gets a template, waits on /senders, and is in
the next catalog once assigned.

Then a bank with no listing page at all (P47, fixtures/e2e_sitemap_seed.sql): its
sitemap is walked, the card pages it names are read the next night without the model,
the cards wait on /discovered marked as found in the sitemap, a further night changes
nothing, and once confirmed they are in the catalog.

Everything is read as a phone reads it: the signed manifest, then its parts, each
checked against it (docs/specs/data-pack.md).

Nothing here calls a real model or a real issuer.

Usage:  tests/e2e/run.sh [--keep] [--allow-incomplete] [--pg-image IMAGE]

Exit codes: 0 every check passed; 1 a check failed; 3 nothing failed but some
checks could not run (a component is missing); 2 the harness itself broke.
"""

from __future__ import annotations

import argparse
import base64
import contextlib
import hashlib
import http.server
import json
import os
import re
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import traceback
from collections.abc import Callable, Iterable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, ClassVar

import httpx
import psycopg
import yaml
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey
from jsonschema import Draft202012Validator
from psycopg.rows import dict_row
from referencing import Registry
from referencing.jsonschema import DRAFT202012

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
FIXTURES = HERE / "fixtures"
DOCS_DIR = FIXTURES / "docs"
API_DIR = REPO / "api"
SCRAPER_DIR = REPO / "scraper"
FAKE_DIR = REPO / "tools" / "fake-openrouter"
MIGRATIONS_DIR = REPO / "db" / "migrations"
SEEDS_DIR = REPO / "db" / "seeds"
PACK_DIR = REPO / "data" / "pack"
SPECS = REPO / "docs" / "specs"
OPENAPI = API_DIR / "openapi.yaml"
TEST_KEY = SPECS / "fixtures" / "catalog" / "test-signing-key.json"

sys.path.insert(0, str(FIXTURES))
import make_docs  # noqa: E402  (fixture module next to this script)

# api/openapi.yaml: Cache-Control of /v1/pack/parts/{sha256}.
IMMUTABLE = "public, max-age=31536000, immutable"
ISSUER_ID = "e2e-test-bank"
PRODUCT_ID = "e2e-test-bank-orbit-credit"
SENDER_ID = "E2EBNK"
FABRICATED_QUOTE = "This sentence was invented by the fake model and appears in no document."
SCRUBBED_SPEND = (
    "E2E Bank: Rs.{AMT} spent on Orbit Card XX{CARD4} at {MERCHANT} on {DATE:dd-MM-yyyy}. "
    "Avl Lmt Rs.{BAL}"
)
# The same message before scrubbing: synthetic values, but card digits present.
UNSCRUBBED_SPEND = (
    "E2E Bank: Rs.1,234.56 spent on Orbit Card XX4321 at ACME STORE on 05-11-2026. "
    "Avl Lmt Rs.98,765.43"
)
SCRUBBED_INVALID = (
    "E2E Bank: Rs.{AMT} debited from Orbit Card XX{CARD4}. FAKE-OPENROUTER-MODE:invalid-template"
)
SCRUBBED_UNAVAILABLE = (
    "E2E Bank: Rs.{AMT} refunded to Orbit Card XX{CARD4}. FAKE-OPENROUTER-MODE:unavailable"
)
LOUNGE_SERIES = f"{PRODUCT_ID}.dom-lounge"
WELCOME_SERIES = f"{PRODUCT_ID}.welcome"
GOLF_SERIES = f"{PRODUCT_ID}.golf"
LOUNGE_RULE = {
    "product_id": PRODUCT_ID, "benefit_type": "domestic_airport_lounge",
    "title": "Domestic airport lounge access", "period": "calendar_quarter", "quota": 2,
    "spend_gate": None, "earn": None, "cap": None, "eligible_categories": [],
    "eligible_merchants": [], "excluded_categories": [], "upi_spend_counts": False,
    "delivery": "swipe", "reward_description": None,
}
REVIEW_PATHS = ["/", "/conflicts", "/ledger", "/runs", "/signals", "/snapshots",
                "/templates?status=candidate", "/lounges", "/discovered", "/senders", "/banks"]
# A retired header (fixtures/e2e_seed.sql): no template request for it is accepted.
RETIRED_SENDER_ID = "E2ERTD"
# The bank nobody typed a card for (fixtures/e2e_discovery_seed.sql, make_docs.py).
NW_ISSUER = "northwind-bank"
NW_INDEX = "northwind-cards.html"
NW_SUMMIT_PAGE = "northwind-summit.html"
NW_SUMMIT_TERMS = "northwind-summit-terms.pdf"
NW_HARBOR_PAGE = "northwind-harbor.html"
NW_BREEZE_PAGE = "northwind-breeze.html"
NW_PRIVATE = "private/northwind-offers.html"
# The id code mints for the Breeze card; the canned extraction reply for its page names it
# (fixtures/model/scraper/50-northwind-breeze.json).
NW_BREEZE_ID = "northwind-bank-breeze-credit"
# Two headers the server has never seen, and a scrubbed message for each.
NW_SENDER, NW_SENDER_2 = "NWBANK", "NWCARD"
# The bank known only from its sitemap (fixtures/e2e_sitemap_seed.sql, make_docs.py).
ML_ISSUER = "meadowlark-bank"
ML_LANTERN_ID, ML_THISTLE_ID = "meadowlark-bank-lantern-credit", "meadowlark-bank-thistle-debit"
NW_SCRUBBED = ("Northwind Bank: Rs.{AMT} spent on your card XX{CARD4} at {MERCHANT} "
               "on {DATE:dd-MM-yyyy}.")
NW_SCRUBBED_2 = ("Northwind Cards: Rs.{AMT} spent using card XX{CARD4} at {MERCHANT} "
                 "on {DATE:dd-MM-yyyy}. Not you? Call the bank.")
# The API runs with review auth on (REVIEW_PASSWORD), as in production; the
# shared HTTP client sends these credentials on every request.
REVIEW_USER = "owner"
REVIEW_PASSWORD = secrets.token_urlsafe(24)


# ---------------------------------------------------------------------------
# Reporting
# ---------------------------------------------------------------------------

PASS, FAIL, SKIP = "PASS", "FAIL", "SKIP"


class Report:
    def __init__(self) -> None:
        self.results: list[tuple[str, str, str, str]] = []  # id, title, status, detail
        self._status: dict[str, str] = {}

    def ok(self, cid: str) -> bool:
        return self._status.get(cid) == PASS

    def run(self, cid: str, title: str, fn: Callable[[], Any], needs: Iterable[str] = ()) -> Any:
        missing = [n for n in needs if not self.ok(n)]
        if missing:
            self._record(cid, title, SKIP, "needs " + ", ".join(missing))
            return None
        try:
            value = fn()
        except Skip as exc:
            self._record(cid, title, SKIP, str(exc))
            return None
        except AssertionError as exc:
            self._record(cid, title, FAIL, str(exc) or "assertion failed")
            return None
        except Exception as exc:  # a broken component, not a harness bug
            self._record(cid, title, FAIL, f"{type(exc).__name__}: {exc}")
            if os.environ.get("E2E_TRACEBACK"):
                traceback.print_exc()
            return None
        self._record(cid, title, PASS, "")
        return value

    def _record(self, cid: str, title: str, status: str, detail: str) -> None:
        self._status[cid] = status
        self.results.append((cid, title, status, detail))
        line = f"[{status}] {cid} {title}"
        if detail:
            line += f"\n         {detail}"
        print(line, flush=True)

    def summary(self) -> tuple[int, int, int]:
        counts = {PASS: 0, FAIL: 0, SKIP: 0}
        for _, _, status, _ in self.results:
            counts[status] += 1
        return counts[PASS], counts[FAIL], counts[SKIP]


class Skip(Exception):
    """A check that cannot run in this environment (not a failure)."""


def check(cond: bool, msg: str) -> None:
    if not cond:
        raise AssertionError(msg)


# ---------------------------------------------------------------------------
# Processes and resources
# ---------------------------------------------------------------------------


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def clean_env(**extra: str) -> dict[str, str]:
    """os.environ without anything that could point a component at real services."""
    drop = ("OPENROUTER_", "SNAPSHOT_", "DATABASE_", "APP_TOKEN", "PUBLIC_ADDR", "VIRTUAL_ENV",
            "INTERNAL_ADDR", "MIGRATIONS_DIR", "SEEDS_DIR", "TEMPLATE_", "PG", "REVIEW_",
            "CLIENT_IP_HEADER", "STATUS_MAX_SNAPSHOT_AGE", "SHUTDOWN_TIMEOUT",
            "FETCH_", "SITEMAP_", "DISCOVER_", "EXTRACT_", "LLM_", "SCRAPER_")
    env = {k: v for k, v in os.environ.items() if not k.startswith(drop)}
    env.update(extra)
    return env


@dataclass
class Proc:
    name: str
    popen: subprocess.Popen
    log_path: Path

    def alive(self) -> bool:
        return self.popen.poll() is None

    def log_tail(self, n: int = 40) -> str:
        try:
            lines = self.log_path.read_text(errors="replace").splitlines()
        except OSError:
            return ""
        return "\n".join(lines[-n:])


@dataclass
class Stack:
    tmp: Path
    keep: bool = False
    procs: list[Proc] = field(default_factory=list)
    containers: list[str] = field(default_factory=list)
    servers: list[http.server.HTTPServer] = field(default_factory=list)

    def start(self, name: str, argv: list[str], *, env: dict[str, str], cwd: Path) -> Proc:
        log_path = self.tmp / f"{name}.log"
        fh = open(log_path, "wb")  # noqa: SIM115  (closed with the process)
        p = subprocess.Popen(argv, cwd=cwd, env=env, stdout=fh, stderr=subprocess.STDOUT,
                             stdin=subprocess.DEVNULL, start_new_session=True)
        proc = Proc(name, p, log_path)
        self.procs.append(proc)
        return proc

    def stop(self, proc: Proc, timeout: float = 10.0) -> None:
        if proc.alive():
            with contextlib.suppress(ProcessLookupError):
                os.killpg(proc.popen.pid, signal.SIGTERM)
            try:
                proc.popen.wait(timeout)
            except subprocess.TimeoutExpired:
                with contextlib.suppress(ProcessLookupError):
                    os.killpg(proc.popen.pid, signal.SIGKILL)
                proc.popen.wait(5)

    def close(self) -> None:
        for proc in reversed(self.procs):
            try:
                self.stop(proc)
            except Exception as exc:
                print(f"cleanup: could not stop {proc.name}: {exc}", file=sys.stderr)
        for srv in self.servers:
            with contextlib.suppress(Exception):
                srv.shutdown()
                srv.server_close()
        for name in self.containers:
            subprocess.run(["docker", "rm", "-f", "-v", name], capture_output=True, check=False)
        if self.keep:
            print(f"kept logs and binaries in {self.tmp}")
        else:
            shutil.rmtree(self.tmp, ignore_errors=True)


def wait_for(what: str, fn: Callable[[], bool], timeout: float, proc: Proc | None = None) -> None:
    deadline = time.monotonic() + timeout
    last: Exception | None = None
    while time.monotonic() < deadline:
        if proc is not None and not proc.alive():
            raise AssertionError(f"{what}: process exited with {proc.popen.returncode}\n"
                                 f"{proc.log_tail()}")
        try:
            if fn():
                return
        except Exception as exc:
            last = exc
        time.sleep(0.25)
    tail = f"\n{proc.log_tail()}" if proc else ""
    raise AssertionError(f"{what}: not ready after {timeout:.0f}s ({last}){tail}")


# ---------------------------------------------------------------------------
# Components
# ---------------------------------------------------------------------------


def start_postgres(stack: Stack, image: str) -> str:
    if shutil.which("docker") is None:
        raise Skip("docker is not on PATH")
    name = f"cc-e2e-pg-{secrets.token_hex(4)}"
    password = secrets.token_hex(12)
    run = subprocess.run(
        ["docker", "run", "-d", "--rm", "--name", name,
         "-e", "POSTGRES_USER=e2e", "-e", f"POSTGRES_PASSWORD={password}",
         "-e", "POSTGRES_DB=catalog", "-p", "127.0.0.1::5432", image],
        capture_output=True, text=True, check=False)
    if run.returncode != 0:
        raise AssertionError(f"docker run failed: {run.stderr.strip()}")
    stack.containers.append(name)
    port_out = subprocess.run(["docker", "port", name, "5432/tcp"], capture_output=True,
                              text=True, check=True).stdout.strip().splitlines()[0]
    port = int(port_out.rsplit(":", 1)[1])
    dsn = f"postgres://e2e:{password}@127.0.0.1:{port}/catalog?sslmode=disable"

    def ready() -> bool:
        with psycopg.connect(dsn, connect_timeout=2) as c:
            c.execute("SELECT 1")
        return True

    wait_for("postgres", ready, 90)
    # The image's init restarts the server once; make sure we see the final one.
    time.sleep(1.0)
    wait_for("postgres (after init)", ready, 30)
    return dsn


class _DocsHandler(http.server.SimpleHTTPRequestHandler):
    extensions_map: ClassVar[dict[str, str]] = {
        ".pdf": "application/pdf", ".html": "text/html; charset=utf-8", ".txt": "text/plain",
        "": "application/octet-stream"}
    hits: ClassVar[list[str]] = []

    def __init__(self, *a: Any, **kw: Any) -> None:
        super().__init__(*a, directory=str(DOCS_DIR), **kw)

    def do_GET(self) -> None:
        type(self).hits.append(self.path)
        sitemap = make_docs.meadowlark_sitemaps(f"http://{self.headers['Host']}").get(self.path)
        if sitemap is None:
            super().do_GET()
            return
        self.send_response(200)
        self.send_header("Content-Type", "application/xml")
        self.send_header("Content-Length", str(len(sitemap)))
        self.end_headers()
        self.wfile.write(sitemap)

    def log_message(self, *args: Any) -> None:  # quiet
        pass


def start_docs_server(stack: Stack) -> str:
    current = make_docs.build_all()
    for name, data in current.items():
        on_disk = (DOCS_DIR / name).read_bytes()
        check(on_disk == data, f"{name} is stale; run python3 tests/e2e/fixtures/make_docs.py")
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _DocsHandler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    stack.servers.append(srv)
    return f"http://127.0.0.1:{srv.server_address[1]}"


def go_build(stack: Stack, src: Path, pkg: str, out_name: str) -> Path:
    if shutil.which("go") is None:
        raise Skip("go is not on PATH")
    out = stack.tmp / out_name
    run = subprocess.run(["go", "build", "-o", str(out), pkg], cwd=src, capture_output=True,
                         text=True, check=False, env=clean_env())
    if run.returncode != 0:
        raise AssertionError(f"go build {pkg} in {src.relative_to(REPO)} failed:\n"
                             + "\n".join(run.stderr.strip().splitlines()[:25]))
    return out


def start_fake(stack: Stack, binary: Path, name: str, responses: Path) -> str:
    addr_file = stack.tmp / f"{name}.addr"
    proc = stack.start(name, [str(binary), "-addr", "127.0.0.1:0", "-addr-file", str(addr_file),
                              "-responses", str(responses)], env=clean_env(), cwd=stack.tmp)
    wait_for(name, addr_file.exists, 15, proc)
    base = addr_file.read_text().strip()
    wait_for(name, lambda: httpx.get(base + "/healthz", trust_env=False).status_code == 200, 15, proc)
    return base


def fake_requests(base: str) -> list[dict]:
    r = httpx.get(base + "/_admin/requests", trust_env=False, timeout=10)
    r.raise_for_status()
    return r.json()["requests"]


# ---------------------------------------------------------------------------
# Schema validation against api/openapi.yaml and the specs
# ---------------------------------------------------------------------------


class Schemas:
    def __init__(self) -> None:
        self.openapi = yaml.safe_load(OPENAPI.read_text())
        catalog = json.loads((SPECS / "catalog.schema.json").read_text())
        template = json.loads((SPECS / "template.schema.json").read_text())
        self.pack_uri = (SPECS / "data-pack" / "manifest.schema.json").as_uri()
        pack = json.loads((SPECS / "data-pack" / "manifest.schema.json").read_text())
        resources = [(OPENAPI.as_uri(), DRAFT202012.create_resource(self.openapi))]
        lounges = SPECS / "data-pack" / "lounges.schema.json"
        for path, doc in ((SPECS / "catalog.schema.json", catalog),
                          (lounges, json.loads(lounges.read_text())),
                          (SPECS / "template.schema.json", template),
                          (SPECS / "data-pack" / "manifest.schema.json", pack)):
            res = DRAFT202012.create_resource(doc)
            resources.append((path.as_uri(), res))
            if "$id" in doc:
                resources.append((doc["$id"], res))
        self.registry = Registry().with_resources(resources)
        self.catalog_uri = (SPECS / "catalog.schema.json").as_uri()
        self.own_schema = {"lounges": lounges.as_uri()}  # the other parts are $defs of the manifest's

    def _validate(self, ref: str, instance: Any, what: str) -> None:
        v = Draft202012Validator({"$ref": ref}, registry=self.registry)
        errors = sorted(v.iter_errors(instance), key=lambda e: list(e.absolute_path))
        if errors:
            e = errors[0]
            path = "/".join(str(p) for p in e.absolute_path) or "(root)"
            raise AssertionError(f"{what} does not match {ref.rsplit('/', 1)[-1]} at {path}: "
                                 f"{e.message[:300]} ({len(errors)} error(s))")

    def component(self, name: str, instance: Any) -> None:
        self._validate(f"{OPENAPI.as_uri()}#/components/schemas/{name}", instance, name)

    def catalog(self, instance: Any) -> None:
        self._validate(self.catalog_uri, instance, "catalog part")

    def manifest(self, instance: Any) -> None:
        self._validate(self.pack_uri, instance, "manifest")

    def part(self, name: str, instance: Any) -> None:
        self._validate(self.own_schema.get(name, f"{self.pack_uri}#/$defs/{name}"), instance, f"part {name}")

    def error(self, resp: httpx.Response, status: int, code: str) -> None:
        check(resp.status_code == status,
              f"{resp.request.method} {resp.request.url.path}: want {status}, got "
              f"{resp.status_code} {resp.text[:200]}")
        check(resp.headers.get("content-type", "").startswith("application/json"),
              f"error content-type {resp.headers.get('content-type')}")
        body = resp.json()
        self.component("Error", body)
        check(body["error"]["code"] == code, f"want error code {code}, got {body['error']['code']}")


# ---------------------------------------------------------------------------
# Database helpers
# ---------------------------------------------------------------------------


def db(dsn: str) -> psycopg.Connection:
    return psycopg.connect(dsn, autocommit=True, row_factory=dict_row)


def q(dsn: str, sql: str, params: tuple = ()) -> list[dict]:
    with db(dsn) as c:
        return c.execute(sql, params).fetchall()


def q1(dsn: str, sql: str, params: tuple = ()) -> dict | None:
    rows = q(dsn, sql, params)
    return rows[0] if rows else None


def flatten_seeds(stack: Stack) -> Path:
    """The API applies SEEDS_DIR/*.sql only (server-interfaces.md 3.2), and the
    seed SQL is generated at the top level of db/seeds (subdirectories hold only
    inputs). Export the seed files the API image bakes in (deploy/api.Dockerfile,
    seeds-export stage, the same command as `make seeds`) and check they are
    exactly the top-level db/seeds/*.sql, byte for byte, with no SQL left below."""
    if shutil.which("docker") is None:
        raise Skip("docker is not on PATH")
    out = stack.tmp / "seeds"
    run = subprocess.run(
        ["docker", "build", "-q", "-f", str(REPO / "deploy" / "api.Dockerfile"),
         "--target", "seeds-export", "--output", f"type=local,dest={out}", str(REPO)],
        capture_output=True, text=True, check=False, timeout=600)
    if run.returncode != 0:
        raise AssertionError(f"docker build --target seeds-export failed: {run.stderr.strip()[-800:]}")
    want = sorted(SEEDS_DIR.glob("*.sql"))
    below = sorted(p for p in SEEDS_DIR.rglob("*.sql") if p.parent != SEEDS_DIR)
    check(not below, f"seed SQL below the top level of db/seeds is never applied: "
          f"{[str(p.relative_to(REPO)) for p in below]}")
    got = sorted(p for p in out.rglob("*") if p.is_file())
    check(want and [g.name for g in got] == [w.name for w in want] and all(g.parent == out for g in got),
          f"image seeds {[str(g.relative_to(out)) for g in got]}, db/seeds holds {[w.name for w in want]}")
    for src in want:
        check((out / src.name).read_bytes() == src.read_bytes(),
              f"{src.relative_to(REPO)} differs from the image's copy")
    return out


def apply_migrations_like_api(dsn: str, seeds_dir: Path) -> None:
    """Fallback used only when the API cannot run: applies db/migrations and
    the seed files exactly as server-interfaces.md 3.2 describes the API's
    runner, so the scraper half of the test can still run."""
    with psycopg.connect(dsn, autocommit=True) as c:
        c.execute("SELECT pg_advisory_lock(hashtext('schema_migrations'))")
        c.execute("CREATE TABLE IF NOT EXISTS schema_migrations "
                  "(name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())")
        done = {r[0] for r in c.execute("SELECT name FROM schema_migrations")}
        batches = [(p, p.stem) for p in sorted(MIGRATIONS_DIR.glob("*.sql"))]
        batches += [(p, f"seed:{p.stem}") for p in sorted(seeds_dir.glob("*.sql"))]
        for path, name in batches:
            if name in done:
                continue
            with c.transaction():
                c.execute(path.read_text())
                c.execute("INSERT INTO schema_migrations (name) VALUES (%s)", (name,))


def table_counts(dsn: str) -> dict[str, int]:
    tables = ["catalog_snapshots", "change_ledger", "extracted_facts", "conflicts",
              "raw_documents", "raw_document_pages", "lounges", "card_programmes",
              "programme_lounges", "packs", "pack_parts"]
    with db(dsn) as c:
        return {t: c.execute(f"SELECT count(*) AS n FROM {t}").fetchone()["n"] for t in tables}


# ---------------------------------------------------------------------------
# The test
# ---------------------------------------------------------------------------


@dataclass
class Ctx:
    stack: Stack
    pg_image: str
    report: Report = field(default_factory=Report)
    schemas: Schemas | None = None
    dsn: str = ""
    docs_base: str = ""
    seeds_dir: Path | None = None
    fake_bin: Path | None = None
    api_bin: Path | None = None
    fake_scraper: str = ""
    fake_api: str = ""
    api: Proc | None = None
    public: str = ""
    internal: str = ""
    app_token: str = ""
    api_env: dict[str, str] = field(default_factory=dict)
    key: dict = field(default_factory=dict)
    night: Any = None
    sources: dict[str, dict] = field(default_factory=dict)  # file name -> sources row
    doc_sha: dict[str, str] = field(default_factory=dict)  # sha256 of the served bytes
    stored_sha: dict[str, str] = field(default_factory=dict)  # what fetch stored in run #1
    run1: dict = field(default_factory=dict)
    latest_version: int = 0
    generated: dict = field(default_factory=dict)
    northwind: dict = field(default_factory=dict)  # state of the discovery phase


def http_client(auth: bool = True) -> httpx.Client:
    return httpx.Client(timeout=30, trust_env=False, follow_redirects=False,
                        auth=(REVIEW_USER, REVIEW_PASSWORD) if auth else None)


def run_scraper(ctx: Ctx, label: str, want_exit: int = 0, command: str = "run", **more_env: str) -> dict:
    uv = shutil.which("uv")
    if uv is None:
        raise Skip("uv is not on PATH")
    env = clean_env(
        DATABASE_URL=ctx.dsn,
        OPENROUTER_API_KEY="fake-key-for-e2e-only",
        OPENROUTER_BASE_URL=ctx.fake_scraper,
        SNAPSHOT_SIGNING_KEY=ctx.key["private_seed_base64"],
        SNAPSHOT_KEY_ID=ctx.key["key_id"],
        PACK_DIR=str(PACK_DIR),
        LOG_LEVEL="debug",
        # One local document server: no need to wait between two requests to it.
        FETCH_HOST_DELAY_S="0",
        FX_RATES_URL=f"{ctx.docs_base}/fx-rates.xml",
        **more_env,
    )
    log_path = ctx.stack.tmp / f"scraper-{label}.log"
    with open(log_path, "wb") as fh:
        p = subprocess.run([uv, "run", "--project", str(SCRAPER_DIR), "--python", "3.15",
                            "scraper", command], cwd=SCRAPER_DIR, env=env, stdout=fh,
                           stderr=subprocess.STDOUT, timeout=900, check=False)
    tail = "\n".join(log_path.read_text(errors="replace").splitlines()[-30:])
    check(p.returncode == want_exit, f"scraper {command} exited {p.returncode}, want {want_exit}:\n{tail}")
    return {"returncode": p.returncode, "log": log_path}


def make_pack(ctx: Ctx, label: str) -> int | None:
    """`scraper pack`, as after a deploy or `make pack`: the new version, or None."""
    log = run_scraper(ctx, label, command="pack")["log"].read_text(errors="replace")
    out = re.findall(r'^\{"new_version": (\d+|null)\}$', log, re.M)
    check(len(out) == 1, f"scraper pack printed {out}")
    return None if out[0] == "null" else int(out[0])


def verified_manifest(ctx: Ctx, signed: bytes) -> dict:
    """The manifest of a signed file, once its signature holds (data-pack.md section 3)."""
    doc = json.loads(signed)
    check((doc["format"], doc["algorithm"], doc["key_id"]) == (1, "ed25519-sha256", ctx.key["key_id"]),
          f"format/algorithm/key_id of {({k: v for k, v in doc.items() if k != 'manifest'})}")
    pk = Ed25519PublicKey.from_public_bytes(base64.b64decode(ctx.key["public_key_base64"]))
    pk.verify(base64.b64decode(doc["signature"]), hashlib.sha256(doc["manifest"].encode()).digest())
    return json.loads(doc["manifest"])


def served_pack(ctx: Ctx, c: httpx.Client) -> tuple[dict, dict[str, bytes]]:
    """The newest pack as a phone gets it: signature, then every part's size and hash."""
    manifest = verified_manifest(ctx, c.get(ctx.public + "/v1/pack/manifest").content)
    parts = {}
    for e in manifest["parts"]:
        body = c.get(ctx.public + f"/v1/pack/parts/{e['sha256']}").content
        check((len(body), hashlib.sha256(body).hexdigest()) == (e["size"], e["sha256"]),
              f"part {e['name']}: size or sha256 differs from the manifest")
        parts[e["name"]] = body
    return manifest, parts


def served_catalog(ctx: Ctx, c: httpx.Client) -> dict:
    """The catalog part of the newest pack, valid against catalog.schema.json."""
    doc = json.loads(served_pack(ctx, c)[1]["catalog"])
    assert ctx.schemas is not None
    ctx.schemas.catalog(doc)
    return doc


def served_templates(ctx: Ctx, c: httpx.Client) -> dict:
    doc = json.loads(served_pack(ctx, c)[1]["templates"])
    assert ctx.schemas is not None
    ctx.schemas.part("templates", doc)
    return doc


def phase_infrastructure(ctx: Ctx) -> None:
    r = ctx.report
    ctx.key = json.loads(TEST_KEY.read_text())
    ctx.app_token = secrets.token_urlsafe(36)

    def schemas() -> None:
        ctx.schemas = Schemas()
    r.run("I0", "openapi.yaml and spec schemas load", schemas)

    def pg() -> None:
        ctx.dsn = start_postgres(ctx.stack, ctx.pg_image)
    r.run("I1", f"throwaway Postgres ({ctx.pg_image}) starts", pg)

    def docs() -> None:
        ctx.docs_base = start_docs_server(ctx.stack)
        for name in make_docs.build_all():
            ctx.doc_sha[name] = hashlib.sha256((DOCS_DIR / name).read_bytes()).hexdigest()
    r.run("I2", "local issuer-document server serves the synthetic documents and robots.txt", docs)

    def seeds() -> None:
        ctx.seeds_dir = flatten_seeds(ctx.stack)
    r.run("I2b", "db/seeds/*.sql exported as the API image bakes them in (deploy/api.Dockerfile seeds-export)",
          seeds)

    def fake() -> None:
        ctx.fake_bin = go_build(ctx.stack, FAKE_DIR, ".", "fake-openrouter")
        ctx.fake_scraper = start_fake(ctx.stack, ctx.fake_bin, "fake-openrouter-scraper",
                                      FIXTURES / "model" / "scraper")
        ctx.fake_api = start_fake(ctx.stack, ctx.fake_bin, "fake-openrouter-api",
                                  FIXTURES / "model" / "api")
    r.run("I3", "fake OpenRouter builds and starts (two instances)", fake)

    def build_api() -> None:
        ctx.api_bin = go_build(ctx.stack, API_DIR, "./cmd/server", "api-server")
    r.run("I4", "Go API builds (api/cmd/server)", build_api)

    def start_api() -> None:
        pub, internal = free_port(), free_port()
        env = clean_env(
            DATABASE_URL=ctx.dsn,
            PUBLIC_ADDR=f"127.0.0.1:{pub}",
            INTERNAL_ADDR=f"127.0.0.1:{internal}",
            APP_TOKEN=ctx.app_token,
            OPENROUTER_API_KEY="fake-key-for-e2e-only",
            OPENROUTER_BASE_URL=ctx.fake_api,
            SNAPSHOT_PUBLIC_KEY=ctx.key["public_key_base64"],
            SNAPSHOT_KEY_ID=ctx.key["key_id"],
            MIGRATIONS_DIR=str(MIGRATIONS_DIR),
            SEEDS_DIR=str(ctx.seeds_dir),
            TEMPLATE_RATE_PER_MINUTE="600",
            TEMPLATE_RATE_BURST="100",
            TEMPLATE_DAILY_CAP="50",
            LOG_LEVEL="debug",
            REVIEW_PASSWORD=REVIEW_PASSWORD,
            REVIEW_PUBLIC_PATH="/review",
        )
        ctx.api_env = env
        ctx.api = ctx.stack.start("api", [str(ctx.api_bin)], env=env, cwd=REPO)
        ctx.public = f"http://127.0.0.1:{pub}"
        ctx.internal = f"http://127.0.0.1:{internal}"
        wait_for("api public /healthz",
                 lambda: httpx.get(ctx.public + "/healthz", trust_env=False).status_code == 200,
                 60, ctx.api)
    r.run("I5", "Go API starts, applies migrations and seeds, /healthz answers", start_api,
          needs=["I1", "I2b", "I3", "I4"])

    def migrations() -> None:
        assert ctx.seeds_dir is not None
        if not r.ok("I5"):
            apply_migrations_like_api(ctx.dsn, ctx.seeds_dir)
            print("         (API not running: applied db/migrations and db/seeds with the "
                  "harness's copy of the runner)")
        names = {row["name"] for row in q(ctx.dsn, "SELECT name FROM schema_migrations")}
        want = {p.stem for p in MIGRATIONS_DIR.glob("*.sql")}
        want |= {f"seed:{p.stem}" for p in ctx.seeds_dir.glob("*.sql")}
        check(want <= names, f"schema_migrations lacks {sorted(want - names)}")
        # The seeds really loaded: every seeded table has rows.
        for table, extra in (("spend_categories", ""), ("issuers", ""), ("card_products", ""),
                             ("lounge_programmes", ""), ("sources", ""), ("senders", ""),
                             ("lounges", ""), ("sms_templates", " WHERE origin = 'curated'")):
            n = q1(ctx.dsn, f"SELECT count(*) AS n FROM {table}{extra}")["n"]
            check(n > 0, f"no {table} rows after seeding")
    r.run("I6", "db/migrations and db/seeds are recorded in schema_migrations and the seeded "
          "tables are populated", migrations, needs=["I1", "I2b"])

    def seed() -> None:
        sql = (FIXTURES / "e2e_seed.sql").read_text().replace("{{DOCS_BASE_URL}}", ctx.docs_base)
        with db(ctx.dsn) as c:
            c.execute(sql)
        for row in q(ctx.dsn, "SELECT * FROM sources WHERE url LIKE %s", (ctx.docs_base + "/%",)):
            ctx.sources[row["url"].rsplit("/", 1)[1]] = row
        check(len(ctx.sources) == 3, f"want 3 e2e sources, got {len(ctx.sources)}")
        active = q(ctx.dsn, "SELECT url FROM sources WHERE active")
        check(all(a["url"].startswith(ctx.docs_base) for a in active),
              "a non-test source is still active")
    r.run("I7", "synthetic issuer, product, sender and local sources loaded", seed,
          needs=["I2", "I6"])


def phase_nightly(ctx: Ctx) -> None:
    r = ctx.report
    terms, fees, product = "orbit-terms.pdf", "orbit-fees.pdf", "orbit-product.html"

    def latest_run() -> dict | None:
        return q1(ctx.dsn, "SELECT * FROM pipeline_runs ORDER BY id DESC LIMIT 1")

    def outage_run() -> None:
        # The model answers 503, except for orbit-fees.pdf, whose text carries its
        # own mode marker. One document is extracted, two are left over.
        def mode(value: str) -> None:
            httpx.put(ctx.fake_scraper + "/_admin/mode", json={"mode": value},
                      trust_env=False, timeout=10).raise_for_status()
        mode("unavailable")
        try:
            run_scraper(ctx, "run0-outage", want_exit=3)
        finally:
            mode("normal")
        run = latest_run()
        check(run["status"] == "partial" and "2 failed" in (run["error"] or ""),
              f"pipeline_runs {run['status']} ({run['error']}), want partial with 2 failed")
        check("snapshot" in run["stats"], f"later stages did not run: {sorted(run['stats'])}")
        states = {row["url"].rsplit("/", 1)[1]: (row["status"], row["attempts"]) for row in q(
            ctx.dsn, "SELECT s.url, e.status, e.attempts FROM document_extractions e "
            "JOIN sources s ON s.id = e.source_id")}
        check(states == {terms: ("failed", 0), fees: ("succeeded", 0), product: ("failed", 0)},
              f"document_extractions {states}")
        ctx.run1["hits_before"] = len(_DocsHandler.hits)
    r.run("N0", "a model outage mid-run ends partial (exit 3): the extracted document is kept, "
          "later stages run, the others stay pending", outage_run, needs=["I3", "I7"])

    def run1() -> None:
        hits_before = ctx.run1.get("hits_before")
        try:
            ctx.run1 = run_scraper(ctx, "run1")
        finally:
            # The scraper picks its own night (night_of(now), Asia/Kolkata); take it
            # from the row it wrote so a run that crosses midnight cannot confuse us.
            run = latest_run()
            if run is not None:
                ctx.night = run["run_date"]
                ctx.run1["run"] = run
        check(ctx.run1["run"]["status"] == "succeeded",
              f"pipeline_runs status {ctx.run1['run']['status']} ({ctx.run1['run']['error']})")
        if hits_before is not None:
            # The night's rates are asked for once in every run; they are no document.
            hits = [path for path in _DocsHandler.hits[hits_before:] if path != "/fx-rates.xml"]
            check(not hits, f"documents left by the partial run were fetched again: {hits}")
    r.run("N1", "scraper nightly run #1 extracts the leftover documents without fetching them "
          "again, and succeeds against the fake model", run1, needs=["I3", "I7"])
    # Later checks look at what the stages that did run left behind, even when
    # a later stage of run #1 failed.

    def fetched() -> None:
        run = ctx.run1.get("run")
        if run is None:
            raise Skip("run #1 did not start (no pipeline_runs row)")
        for name, src in ctx.sources.items():
            f = q1(ctx.dsn, "SELECT * FROM source_fetches WHERE run_id = %s AND source_id = %s",
                   (run["id"], src["id"]))
            check(f is not None, f"no source_fetches row for {name}")
            check(f["outcome"] == "new", f"{name}: outcome {f['outcome']} {f.get('error')}")
            raw = q1(ctx.dsn, "SELECT content FROM raw_documents WHERE sha256 = %s",
                     (f["document_sha256"],))
            check(raw is not None, f"{name}: no raw_documents row for {f['document_sha256']}")
            content = bytes(raw["content"])
            check(hashlib.sha256(content).hexdigest() == f["document_sha256"],
                  f"{name}: stored bytes do not hash to their key")
            ctx.stored_sha[name] = f["document_sha256"]
    r.run("N2", "fetch stored each document under the sha256 of its stored bytes (outcome new)",
          fetched, needs=["I7"])

    def stored_as_served() -> None:
        # server-interfaces.md 4.4 (fetch): "Store bytes under sha256(bytes)";
        # catalog-schema.md 3: document_sha256 is the hash of the raw document.
        # This holds for HTML as much as for PDFs.
        for name in ctx.sources:
            got = ctx.stored_sha.get(name)
            check(got is not None, f"{name}: no stored document")
            raw = q1(ctx.dsn, "SELECT content FROM raw_documents WHERE sha256 = %s", (got,))
            check(bytes(raw["content"]) == (DOCS_DIR / name).read_bytes(),
                  f"{name}: stored bytes are not the bytes served (stored sha256 {got}, "
                  f"served {ctx.doc_sha[name]}; spec 4.4 says store the raw bytes)")
            check(got == ctx.doc_sha[name], f"{name}: stored sha256 {got} != served")
    r.run("N2b", "raw documents (PDF and HTML) are stored exactly as served, keyed by "
          "sha256 of the served bytes", stored_as_served, needs=["N2"])

    def facts_for(name: str) -> list[dict]:
        return q(ctx.dsn, "SELECT * FROM extracted_facts WHERE source_id = %s ORDER BY id",
                 (ctx.sources[name]["id"],))

    def published() -> None:
        facts = facts_for(terms)
        by_field = {(f["entity_type"], f["entity_id"]): f for f in facts}
        want = {("issuer", ISSUER_ID): 20, ("benefit_rule", LOUNGE_SERIES): LOUNGE_RULE}
        for key, value in want.items():
            f = by_field.get(key)
            check(f is not None, f"no fact {key} from {terms}; facts: "
                  f"{[(x['entity_type'], x['field'], x['status']) for x in facts]}")
            check(f["value"] == value, f"{key}: value {f['value']!r} != {value!r}")
            check(f["citation_verified"], f"{key}: citation not verified")
            check(f["tier"] == 1, f"{key}: tier {f['tier']}")
            check(f["status"] == "published",
                  f"{key}: status {f['status']} ({f['status_reason']}), want published")
            check(f["published_at"] is not None, f"{key}: published_at not set")
        grace = by_field[("issuer", ISSUER_ID)]
        check(grace["field"] == "typical_grace_days" and grace["citation_page"] == 2,
              f"grace fact field/page {grace['field']}/{grace['citation_page']}")
        ctx.run1["published"] = [by_field[k] for k in want]
    r.run("N3", "tier-1 facts with literal citations are auto-published", published, needs=["N2"])

    def ledger() -> None:
        latest = q1(ctx.dsn, "SELECT max(version) AS v FROM catalog_snapshots")["v"]
        for f in ctx.run1["published"]:
            rows = q(ctx.dsn, "SELECT * FROM change_ledger WHERE fact_id = %s", (f["id"],))
            check(len(rows) == 1, f"fact {f['id']} ({f['field']}): {len(rows)} ledger rows")
            row = rows[0]
            check(row["night"] == ctx.night, f"ledger night {row['night']} != {ctx.night}")
            check(row["run_id"] == ctx.run1["run"]["id"], "ledger run_id is not run #1")
            check(row["change_kind"] == "added", f"change_kind {row['change_kind']}")
            check(row["reason"] == "auto_publish_tier1", f"reason {row['reason']}")
            check((row["entity_type"], row["entity_id"], row["field"]) ==
                  (f["entity_type"], f["entity_id"], f["field"]), "ledger names the wrong field")
            check(row["old_value"] is None and row["new_value"] == f["value"],
                  f"old/new value {row['old_value']!r}/{row['new_value']!r}")
            check(row["source_id"] == ctx.sources[terms]["id"] and row["tier"] == 1,
                  "ledger source/tier wrong")
            check(row["citation_document_sha256"] == ctx.doc_sha[terms],
                  "ledger citation document is not the terms PDF")
            page = q1(ctx.dsn, "SELECT text FROM raw_document_pages WHERE document_sha256 = %s "
                      "AND page_no = %s", (ctx.doc_sha[terms], row["citation_page"]))
            check(page is not None, "cited page text not stored")
            norm = lambda s: " ".join(s.split())  # noqa: E731
            check(norm(row["citation_quote"]) in norm(page["text"]),
                  "ledger quote is not literally on the cited page")
            check(row["snapshot_version"] == latest,
                  f"ledger snapshot_version {row['snapshot_version']} != latest {latest}")
    r.run("N4", "change ledger records what changed, which night and why (source, tier, "
          "citation), stamped with the snapshot", ledger, needs=["N3"])

    def fabricated() -> None:
        facts = facts_for(fees)
        check(len(facts) == 1, f"want 1 fact from {fees}, got {len(facts)}")
        f = facts[0]
        check(f["citation_quote"] == FABRICATED_QUOTE,
              f"quote {f['citation_quote']!r} is not the fake's fabricated one")
        check(not f["citation_verified"], "fabricated citation was marked verified")
        check(f["status"] == "conflict", f"status {f['status']}, want conflict")
        conf = q(ctx.dsn, "SELECT * FROM conflicts WHERE fact_id = %s", (f["id"],))
        check(len(conf) == 1 and conf[0]["kind"] == "citation_not_found" and
              conf[0]["status"] == "open", f"conflicts {[(c['kind'], c['status']) for c in conf]}")
        check(not q(ctx.dsn, "SELECT id FROM change_ledger WHERE fact_id = %s", (f["id"],)),
              "fabricated fact reached the ledger")
        reqs = [x for x in fake_requests(ctx.fake_scraper) if x["canned"] == "orbit-fees"]
        check(reqs and all(x["mode"] == "fabricated-citation" for x in reqs),
              "fake did not answer the fees document in fabricated-citation mode")
    r.run("N5", "a fabricated citation is rejected (citation_not_found conflict, never "
          "published)", fabricated, needs=["N2"])

    def tier2() -> None:
        facts = facts_for(product)
        check(len(facts) == 1, f"want 1 fact from {product}, got {len(facts)}")
        f = facts[0]
        check(f["tier"] == 2 and f["citation_verified"], "tier/citation of product-page fact")
        check(f["entity_id"] == WELCOME_SERIES, f"product-page fact is about {f['entity_id']}")
        check(f["status"] == "conflict", f"tier-2 fact status {f['status']}, want conflict")
        conf = q(ctx.dsn, "SELECT kind FROM conflicts WHERE fact_id = %s AND status = 'open'",
                 (f["id"],))
        check(len(conf) == 1 and conf[0]["kind"] == "needs_review", f"conflicts {conf}")
        check(not q(ctx.dsn, "SELECT id FROM change_ledger WHERE fact_id = %s", (f["id"],)),
              "tier-2 fact reached the ledger without review")
    r.run("N6", "a tier-2 fact waits for review (needs_review) instead of publishing", tier2,
          needs=["N2"])

    def snapshot_row() -> None:
        rows = q(ctx.dsn, "SELECT * FROM catalog_snapshots ORDER BY version")
        check(len(rows) >= 1, "no catalog snapshot was published")
        s = rows[-1]
        ctx.latest_version = s["version"]
        content = bytes(s["content"])
        check(s["run_id"] == ctx.run1["run"]["id"], "latest snapshot is not from run #1")
        check(s["sha256"] == hashlib.sha256(content).hexdigest() and s["size_bytes"] == len(content),
              "sha256/size")
        body = json.loads(content)
        check(body["snapshot_version"] == s["version"], "body snapshot_version != row version")
        packs = q(ctx.dsn, "SELECT * FROM packs ORDER BY version")
        check(len(packs) == 2, f"{len(packs)} packs, want the outage night's and this run's")
        check(packs[-1]["run_id"] == ctx.run1["run"]["id"], "the newest pack is not from run #1")
        manifest = verified_manifest(ctx, bytes(packs[-1]["signed"]))
        check(manifest["version"] == packs[-1]["version"], "manifest version != row version")
        stored = q(ctx.dsn, "SELECT c.name, c.format, c.sha256, length(p.content) AS size, p.content "
                   "FROM pack_contents c JOIN pack_parts p USING (sha256) WHERE version = %s "
                   "ORDER BY c.name", (manifest["version"],))
        check(manifest["parts"] == [{k: x[k] for k in ("name", "format", "sha256", "size")} for x in stored],
              "the manifest's parts are not the stored ones")
        check(json.loads(bytes(next(x["content"] for x in stored if x["name"] == "catalog"))) == body,
              "the pack's catalog is not the latest snapshot")
    r.run("N7", "a snapshot row exists, and a pack that carries it: ed25519 over the manifest's sha256 "
          "verifies with the test key", snapshot_row, needs=["N2"])

    def model_calls() -> None:
        reqs = fake_requests(ctx.fake_scraper)
        check(reqs, "the scraper made no model calls")
        for x in reqs:
            check(x["auth_header"], "a model call had no bearer token")
            check(x["kind"] == "extraction" and x["schema_name"], f"unexpected call {x['kind']}")
        names = {x["canned"] for x in reqs}
        check({"orbit-terms", "orbit-fees", "orbit-product"} <= names,
              f"documents sent to the model: {sorted(names)}")
        ctx.run1["model_calls"] = len(reqs)
        usage = ctx.run1["run"]["stats"]["extract"]["model_usage"]
        check(usage["calls"] == 2 and all(usage[k] > 0 for k in (
            "prompt_tokens", "completion_tokens", "reasoning_tokens", "cost_usd")),
              f"run #1 model usage {usage}, want 2 calls with tokens and cost")
    r.run("N8", "each changed document went to the (fake) model with a bearer token, and the "
          "run stats hold the usage",
          model_calls, needs=["N2"])

    def rerun_changes_nothing(label: str) -> tuple[dict, list[str]]:
        """Run the scraper again; assert it added no rows and made no model calls
        and finished as succeeded. Returns its pipeline_runs row and the document
        server paths it requested."""
        before = table_counts(ctx.dsn)
        calls_before = len(fake_requests(ctx.fake_scraper))
        hits_before = len(_DocsHandler.hits)
        run_scraper(ctx, label)
        hits = _DocsHandler.hits[hits_before:]
        after = table_counts(ctx.dsn)
        diff = {k: (before[k], after[k]) for k in after if after[k] != before[k]}
        check(not diff, f"{label} changed row counts: {diff}")
        check(len(fake_requests(ctx.fake_scraper)) == calls_before, f"{label} called the model")
        unstamped = q1(ctx.dsn, "SELECT count(*) AS n FROM change_ledger "
                       "WHERE snapshot_version IS NULL")["n"]
        check(unstamped == 0, f"{unstamped} ledger rows without a snapshot version")
        run = latest_run()
        check(run["status"] == "succeeded", f"{label}: pipeline_runs status {run['status']} "
              f"({run['error']})")
        print(f"         ({label}: night {run['run_date']}, run id {run['id']}, "
              f"document server requests {len(hits)})")
        return run, hits

    def fetches_for(run_id: int) -> dict[str, dict]:
        out = {}
        for name, src in ctx.sources.items():
            f = q1(ctx.dsn, "SELECT * FROM source_fetches WHERE run_id = %s AND source_id = %s",
                   (run_id, src["id"]))
            check(f is not None, f"run {run_id}: no source_fetches row for {name}")
            out[name] = f
        return out

    def same_night() -> None:
        # Same Asia/Kolkata night: the scraper reopens tonight's pipeline_runs row,
        # and every source was fetched minutes ago, so nothing is due.
        run, _ = rerun_changes_nothing("run2-same-night")
        for name, f in fetches_for(run["id"]).items():
            check(f["outcome"] != "error", f"{name}: run #2 recorded an error: {f['error']}")
    r.run("N9", "a same-night re-run changes nothing (no new snapshot, pack, ledger rows, facts "
          "or model calls; run succeeded, no fetch errors)", same_night, needs=["N1", "N7"])

    def next_night() -> None:
        # The scraper has no clock override, so simulate a night passing: move the
        # existing run records a week back and make every e2e source due again.
        # Tonight's run then gets a fresh pipeline_runs row and re-fetches the
        # unchanged documents (server-interfaces.md 4.4, fetch: same hash ->
        # 'unchanged', nothing downstream runs for it).
        with db(ctx.dsn) as c:
            c.execute("UPDATE pipeline_runs SET run_date = run_date - 7, "
                      "started_at = started_at - interval '7 days', "
                      "finished_at = finished_at - interval '7 days'")
            c.execute("UPDATE sources SET last_fetched_at = last_fetched_at - interval '40 days' "
                      "WHERE url LIKE %s", (ctx.docs_base + "/%",))
        prior = q1(ctx.dsn, "SELECT max(id) AS id FROM pipeline_runs")["id"]
        run, hits = rerun_changes_nothing("run3-next-night")
        check(run["id"] > prior, "the next-night run reused an old pipeline_runs row")
        for name in ctx.sources:
            n = sum(1 for h in hits if h.split("?", 1)[0] == "/" + name)
            check(n >= 1, f"{name} was not fetched on the next night (paths: {hits})")
        for name, f in fetches_for(run["id"]).items():
            check(f["outcome"] == "unchanged",
                  f"{name}: outcome {f['outcome']} {f.get('error') or ''}, want unchanged")
            check(f["document_sha256"] == ctx.stored_sha.get(name, f["document_sha256"]),
                  f"{name}: hash {f['document_sha256']} differs from run #1's")
    r.run("N10", "next night, unchanged documents are re-fetched, hashed as 'unchanged', and "
          "nothing downstream runs (no facts, ledger rows, snapshot or model calls)",
          next_night, needs=["N1", "N7"])


def phase_api(ctx: Ctx) -> None:
    r = ctx.report
    s = ctx.schemas
    api_needs = ["I0", "I5"]

    def health() -> None:
        with http_client() as c:
            for base in (ctx.public, ctx.internal):
                resp = c.get(base + "/healthz")
                check(resp.status_code == 200, f"{base}/healthz -> {resp.status_code}")
                s.component("Health", resp.json())
                check(resp.json() == {"status": "ok", "database": "ok"}, resp.text)
    r.run("A1", "/healthz on both listeners matches Health", health, needs=api_needs)

    def manifest() -> None:
        with http_client() as c:
            resp = c.get(ctx.public + "/v1/pack/manifest")
            check(resp.status_code == 200, f"manifest -> {resp.status_code} {resp.text[:200]}")
            h = resp.headers
            check(h.get("content-type", "").startswith("application/json"), f"content-type {h.get('content-type')}")
            check(h.get("cache-control") == "no-cache", f"Cache-Control {h.get('cache-control')!r}, want 'no-cache'")
            s.component("SignedPack", resp.json())
            row = q1(ctx.dsn, "SELECT version, signed FROM packs ORDER BY version DESC LIMIT 1")
            check(resp.content == bytes(row["signed"]), "served bytes differ from the stored ones")
            m = verified_manifest(ctx, resp.content)
            s.manifest(m)
            check(m["version"] == row["version"], "not the highest version")
            check(h.get("etag") == f'"{m["version"]}"', f"ETag {h.get('etag')}")
            for tag in (h["etag"], "W/" + h["etag"]):
                again = c.get(ctx.public + "/v1/pack/manifest", headers={"If-None-Match": tag})
                check(again.status_code == 304 and not again.content, f"If-None-Match {tag} -> {again.status_code}")
        tampered = {**resp.json(), "manifest": resp.json()["manifest"].replace('"size":', '"size":1', 1)}
        try:
            verified_manifest(ctx, json.dumps(tampered).encode())
            raise AssertionError("signature also verified over a tampered manifest")
        except InvalidSignature:
            pass
        ctx.run1["manifest"] = m
    r.run("A2", "GET /v1/pack/manifest matches SignedPack, is the stored file, and its signature verifies; "
          "ETag/304", manifest, needs=[*api_needs, "N7"])

    def parts() -> None:
        with http_client() as c:
            m, bodies = served_pack(ctx, c)
            check(m == ctx.run1["manifest"], "the manifest changed between two requests")
            for e in m["parts"]:
                url = ctx.public + f"/v1/pack/parts/{e['sha256']}"
                resp = c.get(url)
                h = resp.headers
                want = "application/octet-stream" if e["name"] == "sender_headers" else "application/json"
                check(resp.status_code == 200 and h.get("content-type", "").startswith(want),
                      f"{e['name']} -> {resp.status_code} {h.get('content-type')}")
                check(h.get("etag") == f'"{e["sha256"]}"', f"{e['name']} ETag {h.get('etag')}")
                check(h.get("cache-control") == IMMUTABLE,
                      f"{e['name']} Cache-Control {h.get('cache-control')!r}, want {IMMUTABLE!r}")
                again = c.get(url, headers={"If-None-Match": h["etag"]})
                check(again.status_code == 304, f"If-None-Match -> {again.status_code}")
        ctx.run1["parts"] = bodies
        ctx.run1["snapshot"] = json.loads(bodies["catalog"])
        s.catalog(ctx.run1["snapshot"])
    r.run("A3", "GET /v1/pack/parts/{sha256}: every part matches its size and sha256, headers, ETag/304, and "
          "the catalog matches catalog.schema.json", parts, needs=["A2"])

    def snapshot_content() -> None:
        doc = ctx.run1["snapshot"]
        raw = json.dumps(doc)
        issuer = next((i for i in doc.get("issuers", []) if i["id"] == ISSUER_ID), None)
        check(issuer is not None, f"issuer {ISSUER_ID} missing from the snapshot")
        check(issuer["typical_grace_days"] == 20, f"typical_grace_days {issuer['typical_grace_days']}")
        cites = [c for c in issuer["citations"] if c["quote"] == make_docs.TERMS_GRACE_QUOTE]
        check(cites, f"grace-days citation missing: {issuer['citations']}")
        c0 = cites[0]
        check(c0["document_sha256"] == ctx.doc_sha["orbit-terms.pdf"] and c0["tier"] == 1 and
              c0.get("page") == 2 and c0["url"].endswith("/orbit-terms.pdf"),
              f"citation {c0}")
        check(FABRICATED_QUOTE not in raw, "the fabricated quote reached the snapshot")
        product = next((p for p in doc.get("products", []) if p["id"] == PRODUCT_ID), None)
        check(product is not None, f"product {PRODUCT_ID} missing")
        check("fees" not in product, "fees with a fabricated citation reached the snapshot")
        rules = [b for b in doc.get("benefit_rules", []) if b["series"] == LOUNGE_SERIES]
        check(len(rules) == 1, f"want 1 rule of {LOUNGE_SERIES}, got {len(rules)}")
        rule = rules[0]
        for k, v in LOUNGE_RULE.items():
            check(rule[k] == v, f"rule {k}: {rule[k]!r} != {v!r}")
        check(any(c["quote"] == make_docs.TERMS_LOUNGE_QUOTE for c in rule["citations"]),
              "lounge rule lacks its citation")
        golf = next((b for b in doc["benefit_rules"] if b["series"] == GOLF_SERIES), None)
        check(golf is not None and golf["benefit_type"] == "golf_round", f"golf rule {golf}")
        check((golf["quota"], golf["quota_limit"], golf["spend_gate"]) ==
              (4, {"quota": 1, "period": "calendar_month"},
               {"threshold_paise": 5000000, "measured_over": "previous_months", "months": 3}),
              f"golf rule {golf}")
        check([c["quote"] for c in golf["citations"]] == make_docs.TERMS_GOLF_QUOTES,
              f"golf citations {golf['citations']}")
        check(not [b for b in doc.get("benefit_rules", []) if b["series"] == WELCOME_SERIES],
              "an unreviewed tier-2 rule reached the snapshot")
        log = doc.get("changelog", [])
        for entity, eid in (("issuer", ISSUER_ID), ("benefit_rule", rule["id"])):
            entries = [e for e in log if e["entity"] == entity and e["id"] == eid]
            # server-interfaces.md 4.4 (snapshot): a source's first document maps
            # auto_publish_tier1 to new_source.
            check(entries and entries[0]["reason"] == "new_source",
                  f"snapshot changelog for {entity} {eid}: {entries}, want reason new_source")
    r.run("A4", "snapshot content: published facts with citations in, fabricated and "
          "unreviewed facts out, changelog explains why", snapshot_content, needs=["A3", "N3"])

    def committed_parts() -> None:
        for name in ("bank_senders", "mcc", "merchant_rules", "parse_rules", "scrub_rules", "sender_headers", "wallets"):
            file = PACK_DIR / (name + (".bin" if name == "sender_headers" else ".json"))
            check(ctx.run1["parts"][name] == file.read_bytes(), f"{name} is not {file.name} of data/pack")
        mcc = json.loads(ctx.run1["parts"]["mcc"])
        check(len(mcc["codes"]) > 100 and "education" in mcc["core"], "the merchant code table is a stub")
        rates = json.loads(ctx.run1["parts"]["fx_rates"])
        file = json.loads((PACK_DIR / "fx_rates.json").read_bytes())
        day = {d["date"]: dict(zip(rates["currencies"], d["rates"], strict=True)) for d in rates["days"]}
        got = day.get(make_docs.FX_RATES_DAY, {})
        check((got.get("USD"), got.get("EUR"), got.get("AED")) == (80_000_000, 100_000_000, 21_783_526),
              f"tonight's rates: {got}")
        check(len(day) == len(file["days"]) + 1, f"{len(day)} days, the committed table has {len(file['days'])}")
    r.run("A5", "the committed parts are the files of data/pack, byte for byte, the merchant code table "
          "included; fx_rates is its file and the rates fetched tonight", committed_parts, needs=["A3"])

    def part_shapes() -> None:
        for name in ("bank_senders", "fx_rates", "lounges", "mcc", "merchant_rules", "parse_rules", "templates", "wallets"):
            s.part(name, json.loads(ctx.run1["parts"][name]))
    r.run("A6", "the JSON parts match their schemas", part_shapes, needs=["A3"])

    def pack_errors() -> None:
        with http_client() as c:
            for path, status, code in (("0" * 64, 404, "not_found"), ("abc", 400, "bad_request"),
                                       ("A" * 64, 400, "bad_request")):
                resp = c.get(ctx.public + "/v1/pack/parts/" + path)
                s.error(resp, status, code)
                check(resp.headers.get("cache-control") == "no-store", f"{status} is cacheable")
            for old in ("/v1/catalog/latest", "/v1/catalog/changelog", "/v1/catalog/1", "/v1/templates"):
                check(c.get(ctx.public + old).status_code == 404, f"{old} still answers")
    r.run("A7", "an unknown or malformed part answers 404/400 with the Error schema, never cacheable; the "
          "catalog and template routes are gone", pack_errors, needs=api_needs)

    def template_part() -> None:
        doc = json.loads(ctx.run1["parts"]["templates"])
        for key, status in (("active", "active"), ("withdrawn", "withdrawn")):
            got = [t["id"] for t in doc["active"]] if key == "active" else doc["withdrawn"]
            want = sorted(x["id"] for x in q(ctx.dsn, "SELECT id FROM sms_templates WHERE status = %s", (status,)))
            check(got == want, f"{key}: {len(got)} templates, the database has {len(want)}")
        check(doc["active"], "no active template")
    r.run("A8", "the templates part holds every active template and the ids of the withdrawn ones, no "
          "candidate", template_part, needs=["A3"])

    # The rules the phone checked with: the scrub_rules part of the pack it holds.
    scrub_rules = next((e["sha256"] for e in ctx.run1.get("manifest", {}).get("parts", ())
                        if e["name"] == "scrub_rules"), None)
    gen_url = ctx.public + "/v1/templates/generate"

    def gen(c: httpx.Client, text: str, *, token: str | None = None, sender: str = SENDER_ID,
            extra: dict | None = None, raw: bytes | None = None) -> httpx.Response:
        headers = {"Content-Type": "application/json"}
        if token is not None:
            headers["X-App-Token"] = token
        body = raw if raw is not None else json.dumps(
            {"sender_id": sender, "scrubbed_text": text, "event_type_hint": "spend",
             "scrub_rules": scrub_rules, **(extra or {})}
        ).encode()
        return c.post(gen_url, content=body, headers=headers)

    def gen_auth() -> None:
        before = len(fake_requests(ctx.fake_api))
        with http_client() as c:
            s.error(gen(c, SCRUBBED_SPEND), 401, "unauthorized")
            s.error(gen(c, SCRUBBED_SPEND, token="x" * 40), 401, "unauthorized")
        check(len(fake_requests(ctx.fake_api)) == before, "the model was called without a token")
    r.run("A9", "generate rejects a missing or wrong app token (401) without calling the model",
          gen_auth, needs=api_needs)

    def gen_unscrubbed() -> None:
        before = len(fake_requests(ctx.fake_api))
        n_rows = q1(ctx.dsn, "SELECT count(*) AS n FROM template_generation_requests")["n"]
        with http_client() as c:
            s.error(gen(c, UNSCRUBBED_SPEND, token=ctx.app_token), 422, "unscrubbed_text")
            s.error(gen(c, "Card XX{CARD4} ref 12345", token=ctx.app_token), 422,
                    "unscrubbed_text")
            # Checked with other rules: the phone gets the newer pack and tries again.
            s.error(gen(c, UNSCRUBBED_SPEND, token=ctx.app_token, extra={"scrub_rules": "0" * 64}),
                    409, "scrub_rules_outdated")
            s.error(c.post(gen_url, headers={"X-App-Token": ctx.app_token},
                           json={"sender_id": SENDER_ID, "scrubbed_text": UNSCRUBBED_SPEND}),
                    409, "scrub_rules_outdated")
        reqs = fake_requests(ctx.fake_api)
        check(len(reqs) == before, "unscrubbed text produced a model call")
        check(all("4321" not in x["body"] for x in reqs), "unscrubbed digits reached the model")
        n_after = q1(ctx.dsn, "SELECT count(*) AS n FROM template_generation_requests")["n"]
        check(n_after == n_rows, "unscrubbed request was stored")
    r.run("A10", "generate rejects unscrubbed text, 422 when it was checked with the pack's own scrub rules "
          "and 409 otherwise, and never forwards or stores it", gen_unscrubbed, needs=[*api_needs, "A2"])

    def gen_validation() -> None:
        with http_client() as c:
            # A sender id that is no header at all, and a retired one. A well-formed id
            # the server has never seen is accepted (P38): see A12b.
            before = len(fake_requests(ctx.fake_api))
            for bad in ("no such bank!", "nosuchbank", "12345678", "A", RETIRED_SENDER_ID):
                s.error(gen(c, SCRUBBED_SPEND, token=ctx.app_token, sender=bad), 422,
                        "unknown_sender")
            check(len(fake_requests(ctx.fake_api)) == before,
                  "a refused sender id produced a model call")
            check(not q(ctx.dsn, "SELECT id FROM senders WHERE status = 'unverified'"),
                  "a refused sender id was recorded as a sender")
            s.error(gen(c, "a" * 2001, token=ctx.app_token), 422, "text_too_long")
            s.error(gen(c, "a" * 2001, token=ctx.app_token, extra={"scrub_rules": "0" * 64}), 409,
                    "scrub_rules_outdated")
            s.error(gen(c, SCRUBBED_SPEND, token=ctx.app_token, extra={"scrub_rules": "abc"}), 400,
                    "bad_request")
            s.error(gen(c, SCRUBBED_SPEND, token=ctx.app_token, extra={"device_id": "x"}), 400,
                    "bad_request")
            s.error(gen(c, "", token=ctx.app_token, raw=b"{not json"), 400, "bad_request")
            s.error(gen(c, "a" * 9000, token=ctx.app_token), 413, "body_too_large")
    r.run("A11", "generate validates sender, length, rules hash, unknown fields, JSON and body size",
          gen_validation, needs=[*api_needs, "A2"])

    def gen_ok() -> None:
        before = len(fake_requests(ctx.fake_api))
        with http_client() as c:
            resp = gen(c, SCRUBBED_SPEND, token=ctx.app_token)
        check(resp.status_code == 200, f"generate -> {resp.status_code} {resp.text[:300]}")
        out = resp.json()
        s.component("GenerateTemplateResponse", out)
        t = out["template"]
        check(out["cached"] is False, "first request answered from cache")
        check(t["status"] == "candidate" and t["origin"] == "generated", f"{t['status']}/{t['origin']}")
        want_id = "gen-" + hashlib.sha256(f"{t['event_type']}\n{t['pattern']}".encode()).hexdigest()[:16]
        check(t["id"] == want_id, f"id {t['id']} != {want_id}")
        check(t["senders"] == [SENDER_ID] and t["priority"] == 90 and t["format_version"] == 1,
              f"senders/priority {t['senders']}/{t['priority']}")
        check(t["scrubbed_sample"] == SCRUBBED_SPEND, "scrubbed_sample is not the request text")
        # The template must parse the original (unscrubbed) message, as the phone will test it.
        m = re.search(t["pattern"].replace("(?<", "(?P<"), UNSCRUBBED_SPEND)
        check(m is not None and m.group(t["fields"]["card_last4"]["group"]) == "4321",
              "returned template does not match the original message")
        row = q1(ctx.dsn, "SELECT * FROM sms_templates WHERE id = %s", (t["id"],))
        check(row is not None and row["status"] == "candidate" and row["origin"] == "generated",
              f"stored row {row and (row['status'], row['origin'])}")
        check(row["version"] == t["version"] and row["pattern"] == t["pattern"], "row != response")
        req = q(ctx.dsn, "SELECT * FROM template_generation_requests WHERE template_id = %s",
                (t["id"],))
        check(len(req) == 1 and req[0]["status"] == "succeeded" and not req[0]["served_from_cache"],
              f"request rows {[(x['status'], x['served_from_cache']) for x in req]}")
        calls = fake_requests(ctx.fake_api)[before:]
        check(len(calls) == 1 and calls[0]["auth_header"] and calls[0]["canned"] == "orbit-spend",
              f"model calls {[(x['canned'], x['status']) for x in calls]}")
        check(calls[0]["kind"] == "template", f"model call kind {calls[0]['kind']}")
        ctx.generated["template"] = t
    r.run("A12", "generate with scrubbed text returns a valid template, stored as a candidate",
          gen_ok, needs=[*api_needs, "A2"])

    def gen_unknown_sender() -> None:
        before = len(fake_requests(ctx.fake_api))
        ids = []
        with http_client() as c:
            for sender, text in ((NW_SENDER, NW_SCRUBBED), (NW_SENDER_2, NW_SCRUBBED_2)):
                check(q1(ctx.dsn, "SELECT id FROM senders WHERE id = %s", (sender,)) is None,
                      f"{sender} is already a sender; the check needs one the server never saw")
                resp = gen(c, text, token=ctx.app_token, sender=sender)
                check(resp.status_code == 200, f"generate for {sender} -> {resp.status_code} "
                      f"{resp.text[:300]}")
                out = resp.json()
                s.component("GenerateTemplateResponse", out)
                t = out["template"]
                check(t["senders"] == [sender] and t["status"] == "candidate" and
                      t["origin"] == "generated", f"{sender}: {t['senders']}/{t['status']}")
                ids.append(t["id"])
                row = q1(ctx.dsn, "SELECT * FROM senders WHERE id = %s", (sender,))
                check(row is not None, f"no senders row for {sender}")
                check((row["status"], row["issuer_id"], row["kind"], row["display_name"]) ==
                      ("unverified", None, "transactional", sender), f"senders row {row}")
            page = c.get(ctx.internal + "/senders")
            home = c.get(ctx.internal + "/")
        check(len(fake_requests(ctx.fake_api)) == before + 2, "want one model call per sender")
        check(make_pack(ctx, "pack-unverified") is None,
              "a template or sender nobody confirmed made a new pack")
        check(page.status_code == 200 and NW_SENDER in page.text and NW_SENDER_2 in page.text,
              f"/senders -> {page.status_code}, the unverified senders are not listed")
        check(home.status_code == 200, f"review home -> {home.status_code}")
    r.run("A12b", "a sender the server has never seen gets a template, is recorded as "
          "unverified with no issuer, and waits on /senders; no pack carries it", gen_unknown_sender, needs=[*api_needs, "A2"])

    def gen_cached() -> None:
        t = ctx.generated["template"]
        before = len(fake_requests(ctx.fake_api))
        with http_client() as c:
            resp = gen(c, SCRUBBED_SPEND, token=ctx.app_token)
            check(resp.status_code == 200, f"generate -> {resp.status_code}")
            out = resp.json()
            s.component("GenerateTemplateResponse", out)
            check(out["cached"] is True and out["template"]["id"] == t["id"], f"cached {out['cached']}")
        check(len(fake_requests(ctx.fake_api)) == before, "cached answer called the model")
        rows = q(ctx.dsn, "SELECT served_from_cache FROM template_generation_requests "
                 "WHERE template_id = %s ORDER BY id", (t["id"],))
        check([r_["served_from_cache"] for r_ in rows] == [False, True], f"rows {rows}")
    r.run("A13", "an identical request is answered from the database (cached)", gen_cached, needs=["A12"])

    def gen_invalid() -> None:
        with http_client() as c:
            s.error(gen(c, SCRUBBED_INVALID, token=ctx.app_token), 502, "invalid_model_output")
        row = q1(ctx.dsn, "SELECT status, error, template_id FROM template_generation_requests "
                 "WHERE scrubbed_text = %s ORDER BY id DESC LIMIT 1", (SCRUBBED_INVALID,))
        check(row is not None and row["status"] == "failed" and row["template_id"] is None,
              f"request row {row}")
        check(row["error"] and re.search(r"T\d\d", row["error"]), f"error {row['error']!r} names no rule")
        bad = q(ctx.dsn, "SELECT id FROM sms_templates WHERE pattern LIKE %s", ("%(?=%",))
        check(not bad, "invalid template was stored")
    r.run("A14", "an invalid model template is rejected (502 invalid_model_output) and not stored",
          gen_invalid, needs=[*api_needs, "A2"])

    def gen_unavailable() -> None:
        with http_client() as c:
            s.error(gen(c, SCRUBBED_UNAVAILABLE, token=ctx.app_token), 503, "llm_unavailable")
    r.run("A15", "a provider outage maps to 503 llm_unavailable", gen_unavailable, needs=[*api_needs, "A2"])

    def internal_only() -> None:
        with http_client() as c:
            for path in REVIEW_PATHS[1:]:
                resp = c.get(ctx.public + path)
                check(resp.status_code == 404, f"public {path} -> {resp.status_code}")
                check("text/html" not in resp.headers.get("content-type", ""),
                      f"public {path} served HTML")
            root = c.get(ctx.public + "/")
            check(root.status_code == 200 and root.json() == {"status": "ok"},
                  f"public / -> {root.status_code} {root.text[:200]}")
            policy = c.get(ctx.public + "/privacy-policy.html")
            check(policy.status_code == 200 and policy.headers.get("content-type") == "text/html; charset=utf-8",
                  f"public /privacy-policy.html -> {policy.status_code}")
            t = ctx.generated.get("template")
            if t:
                resp = c.post(ctx.public + f"/templates/{t['id']}/activate", data={"note": "x"})
                check(resp.status_code in (404, 405), f"public activate -> {resp.status_code}")
            home = c.get(ctx.internal + "/")
            check(home.status_code == 200 and "text/html" in home.headers.get("content-type", ""),
                  f"internal / -> {home.status_code}")
            for path in REVIEW_PATHS[1:]:
                resp = c.get(ctx.internal + path)
                check(resp.status_code == 200, f"internal {path} -> {resp.status_code}")
            for path in ("/v1/pack/manifest", "/v1/templates/generate"):
                resp = c.get(ctx.internal + path)
                check(resp.status_code == 404, f"internal listener serves public {path}")
    r.run("A16", "the review page is on the internal listener, and nowhere on the public one outside its path", internal_only,
          needs=api_needs)

    def review_auth() -> None:
        with http_client(auth=False) as c:
            for path in ("/", "/status", "/templates?status=candidate"):
                resp = c.get(ctx.internal + path)
                check(resp.status_code == 401, f"no credentials {path} -> {resp.status_code}")
                check(resp.headers.get("www-authenticate", "").startswith('Basic realm="review"'),
                      f"{path} WWW-Authenticate {resp.headers.get('www-authenticate')!r}")
                check(resp.headers.get("cache-control") == "no-store", f"{path} 401 not no-store")
            resp = c.get(ctx.internal + "/", auth=(REVIEW_USER, REVIEW_PASSWORD + "x"))
            check(resp.status_code == 401, f"wrong password -> {resp.status_code}")
            check(REVIEW_PASSWORD not in resp.text, "401 body echoes the password")
            resp = c.get(ctx.internal + "/healthz")
            check(resp.status_code == 200, f"internal /healthz without credentials -> {resp.status_code}")
        with http_client() as c:
            resp = c.get(ctx.internal + "/status")
            check(resp.status_code == 200 and resp.headers.get("cache-control") == "no-store",
                  f"/status -> {resp.status_code} {resp.headers.get('cache-control')}")
            st = resp.json()
            check(st["status"] in ("ok", "stale", "failed", "empty"), f"/status body {st}")
            check(set(st) >= {"status", "now", "snapshot", "pack", "last_run", "max_snapshot_age_seconds"},
                  f"/status keys {sorted(st)}")
        assert ctx.api_bin is not None
        hc = subprocess.run([str(ctx.api_bin), "healthcheck"], capture_output=True, text=True, timeout=30,
                            env=clean_env(PUBLIC_ADDR=ctx.api_env["PUBLIC_ADDR"]))
        check(hc.returncode == 0, f"server healthcheck exit {hc.returncode}: {hc.stderr}")
        sc = subprocess.run([str(ctx.api_bin), "status"], capture_output=True, text=True, timeout=30,
                            env=ctx.api_env)
        body = json.loads(sc.stdout)
        check(body["status"] == st["status"], f"server status printed {body}")
        check(sc.returncode == (0 if body["status"] == "ok" else 1),
              f"server status exit {sc.returncode} for {body['status']}")
        check(REVIEW_PASSWORD not in sc.stdout + sc.stderr, "server status printed the password")
    r.run("A16b", "review listener needs Basic auth except /healthz; /status, `server healthcheck` "
          "and `server status` work", review_auth, needs=["I4", "I5"])

    def review_public_path() -> None:
        base = ctx.public + "/review"
        with http_client(auth=False) as c:
            for path in ("", "/", "/status", "/healthz", "/templates"):
                resp = c.get(base + path)
                check(resp.status_code == 401, f"no credentials /review{path} -> {resp.status_code}")
                check(resp.headers.get("cache-control") == "no-store" and "noindex" in resp.headers.get("x-robots-tag", ""),
                      f"/review{path} 401 headers {dict(resp.headers)}")
            resp = c.get(base + "/", auth=(REVIEW_USER, REVIEW_PASSWORD + "x"))
            check(resp.status_code == 401, f"wrong password -> {resp.status_code}")
        with http_client() as c:
            for path in REVIEW_PATHS:
                resp = c.get(base + path)
                check(resp.status_code == 200, f"/review{path} -> {resp.status_code}")
                check("frame-ancestors 'none'" in resp.headers.get("content-security-policy", "") or path == "/status",
                      f"/review{path} CSP")
                outside = re.findall(r'\b(?:href|action|formaction)="(/(?!review/)[^"]*)"', resp.text)
                check(not outside, f"/review{path} links outside the path: {outside[:3]}")
            for headers in ({}, {"Origin": "http://evil.example"}, {"Sec-Fetch-Site": "cross-site"}):
                resp = c.post(base + "/templates/none/activate", data={"note": "x"}, headers=headers)
                check(resp.status_code == 403, f"forged POST {headers} -> {resp.status_code}")
            # The review login opens nothing else, and the app token does not open the review page.
            resp = c.post(ctx.public + "/v1/templates/generate", json={})
            check(resp.status_code == 401 and resp.json()["error"]["code"] == "unauthorized",
                  f"generate with the review login -> {resp.status_code}")
        with http_client(auth=False) as c:
            resp = c.get(base + "/", headers={"X-App-Token": ctx.app_token})
            check(resp.status_code == 401, f"app token on /review/ -> {resp.status_code}")
    r.run("A16c", "REVIEW_PUBLIC_PATH: the review page under /review/ of the public listener needs its login, "
          "keeps its links there, and refuses forged POSTs", review_public_path, needs=["I5"])

    def review_flow() -> None:
        t = ctx.generated["template"]
        with http_client() as c:
            page = c.get(ctx.internal + "/templates", params={"status": "candidate"})
            check(t["id"] in page.text, "candidate not listed on the review page")
            resp = c.post(ctx.internal + f"/templates/{t['id']}/activate",
                          data={"note": "e2e review"})
            check(resp.status_code < 400, f"activate -> {resp.status_code} {resp.text[:200]}")
            check(make_pack(ctx, "pack-activated") is not None, "an activation made no new pack")
            got = [x for x in served_templates(ctx, c)["active"] if x["id"] == t["id"]]
            check(len(got) == 1 and got[0]["version"] > t["version"], f"activated template in the pack: {got}")
            forged = c.post(ctx.internal + f"/templates/{t['id']}/withdraw", data={"note": "x"},
                            headers={"Origin": "http://evil.example"})
            check(forged.status_code == 403, f"cross-origin POST -> {forged.status_code}")
            row = q1(ctx.dsn, "SELECT status FROM sms_templates WHERE id = %s", (t["id"],))
            check(row["status"] == "active", "a cross-origin POST changed the template")
    r.run("A17", "review activation puts the candidate in the next pack with a new version; "
          "cross-origin POST refused", review_flow, needs=["A2", "A12", "A16"])

    def privacy() -> None:
        assert ctx.api is not None
        log = ctx.api.log_path.read_text(errors="replace")
        check(ctx.app_token not in log, "the app token appears in the API log")
        check(REVIEW_PASSWORD not in log, "the review password appears in the API log")
        check(SCRUBBED_SPEND not in log and "Orbit Card XX" not in log,
              "scrubbed text appears in the API log")
        check(UNSCRUBBED_SPEND not in log, "request body appears in the API log")
    r.run("A18", "the API log holds no app token, scrubbed text or request body", privacy,
          needs=["I5"])


def phase_owner_review(ctx: Ctx) -> None:
    """Seeded lounges reach the data pack only after the owner confirms them (D70)."""
    r = ctx.report
    pick: dict[str, Any] = {}

    def absent() -> None:
        row = q1(ctx.dsn, """
            SELECT programme_id, count(*) AS n FROM programme_lounges
             GROUP BY programme_id
            HAVING bool_and(fact_id IS NULL AND owner_decision IS NULL)
             ORDER BY count(*), programme_id LIMIT 1""")
        check(row is not None, "no seeded programme without facts or decisions")
        pick["programme"], pick["n"] = row["programme_id"], row["n"]
        pick["lounges"] = {x["lounge_id"] for x in q(
            ctx.dsn, "SELECT lounge_id FROM programme_lounges WHERE programme_id = %s",
            (row["programme_id"],))}
        with http_client() as c:
            m, bodies = served_pack(ctx, c)
            page = c.get(ctx.internal + "/lounges")
        doc = json.loads(bodies["lounges"])
        pick["version"], pick["catalog"] = m["version"], bodies["catalog"]
        check(not pick["lounges"] & {x["id"] for x in doc["lounges"]},
              "a seeded, unconfirmed lounge is in the pack")
        check(pick["programme"] not in {g["id"] for g in doc["programmes"]},
              "a programme backed only by unconfirmed seed rows is in the pack")
        check(page.status_code == 200 and pick["programme"] in page.text,
              f"/lounges -> {page.status_code}, programme not listed")
    r.run("O1", "seeded lounges are absent from the pack before owner confirmation",
          absent, needs=["A2"])

    def confirm() -> None:
        with http_client() as c:
            forged = c.post(ctx.internal + f"/lounges/lists/{pick['programme']}/confirm",
                            headers={"Origin": "http://evil.example"})
            check(forged.status_code == 403, f"cross-origin bulk confirm -> {forged.status_code}")
            form = {"note": "e2e owner review"}
            if pick["n"] > 5:  # the page asks before it decides more than a handful
                ask = c.post(ctx.internal + f"/lounges/lists/{pick['programme']}/confirm",
                             data=form)
                sure = re.search(rf'name="sure" value="({pick["n"]}-[0-9a-f]+)"', ask.text)
                check(ask.status_code == 200 and sure,
                      f"bulk confirm of {pick['n']} did not ask first: {ask.status_code}")
                form["sure"] = sure[1]
            resp = c.post(ctx.internal + f"/lounges/lists/{pick['programme']}/confirm",
                          data=form)
        check(resp.status_code == 303, f"bulk confirm -> {resp.status_code} {resp.text[:200]}")
        rows = q(ctx.dsn, "SELECT change_kind, entity_id, snapshot_version FROM change_ledger "
                 "WHERE reason = 'owner_review' ORDER BY id")
        check(len(rows) == pick["n"] and all(x["change_kind"] == "owner_confirmed" and
                                             x["snapshot_version"] is None for x in rows),
              f"owner review ledger rows: {rows}")
    r.run("O2", "bulk confirm on the review page writes one owner_review ledger row per row; "
          "cross-origin POST refused", confirm, needs=["O1"])

    def published() -> None:
        run_scraper(ctx, "run-owner-review")
        with http_client() as c:
            m, bodies = served_pack(ctx, c)
        doc = json.loads(bodies["lounges"])
        assert ctx.schemas is not None
        ctx.schemas.part("lounges", doc)
        check(m["version"] > pick["version"], f"no new pack after confirmation ({m['version']})")
        # Lounges are the pack's own part: confirming one is no change of the catalog.
        check(bodies["catalog"] == pick["catalog"], "confirming lounges made a new snapshot")
        got = {x["id"]: x for x in doc["lounges"] if x["id"] in pick["lounges"]}
        check(set(got) == pick["lounges"], f"confirmed lounges missing: {pick['lounges'] - set(got)}")
        seed = {x["document_sha256"] for x in q(ctx.dsn, "SELECT document_sha256 FROM seed_documents")}
        documents = {d["id"]: d["sha256"] for d in doc["documents"]}
        for x in got.values():
            cited = {documents[a["document"]] for a in x["access"] if a["programme"] == pick["programme"]}
            check(cited and cited <= seed, f"{x['id']} not cited from its seed document: {x['access']}")
        unstamped = q1(ctx.dsn, "SELECT count(*) AS n FROM change_ledger "
                       "WHERE snapshot_version IS NULL")["n"]
        check(unstamped == 0, f"{unstamped} ledger rows left without a snapshot version")
    r.run("O3", "after confirmation the next scraper run publishes a new pack with the lounges, cited from "
          "their seed document, and the same catalog", published, needs=["O2"])


def phase_discovery(ctx: Ctx) -> None:
    """A bank nobody typed a card for: listing page -> candidates -> owner review on
    /discovered -> listed -> snapshot (P37); robots.txt; unverified senders (P38)."""
    r = ctx.report
    nw = ctx.northwind
    index_sha = ctx.doc_sha.get(NW_INDEX, "")

    def latest_run() -> dict:
        return q1(ctx.dsn, "SELECT * FROM pipeline_runs ORDER BY id DESC LIMIT 1")

    def version() -> int:
        return q1(ctx.dsn, "SELECT coalesce(max(version), 0) AS v FROM catalog_snapshots")["v"]

    def night(label: str, obey_robots: bool = True) -> tuple[dict, list[str], list[dict]]:
        """One more scraper run. Returns its pipeline_runs row, the document server
        paths it requested and the model calls it made. It must end `succeeded`.
        These runs enforce robots.txt (FETCH_OBEY_ROBOTS=true) until the last one,
        D15, which runs with the default."""
        hits_before = len(_DocsHandler.hits)
        calls_before = len(fake_requests(ctx.fake_scraper))
        run_scraper(ctx, label, **({"FETCH_OBEY_ROBOTS": "true"} if obey_robots else {}))
        run = latest_run()
        check(run["status"] == "succeeded",
              f"{label}: pipeline_runs {run['status']} ({run['error']})")
        hits = [h.split("?", 1)[0] for h in _DocsHandler.hits[hits_before:]]
        nw["hits"] = nw.get("hits", []) + hits
        return run, hits, fake_requests(ctx.fake_scraper)[calls_before:]

    def cards() -> dict[str, dict]:
        return {c["name"]: c for c in q(
            ctx.dsn, "SELECT * FROM card_products WHERE issuer_id = %s ORDER BY id", (NW_ISSUER,))}

    def source(name: str) -> dict | None:
        return q1(ctx.dsn, "SELECT * FROM sources WHERE url = %s", (f"{ctx.docs_base}/{name}",))

    def identity_facts(entity_type: str, entity_id: str) -> list[dict]:
        return q(ctx.dsn, "SELECT * FROM extracted_facts WHERE entity_type = %s AND entity_id = %s "
                 "AND field = 'identity' ORDER BY id", (entity_type, entity_id))

    def extraction(name: str) -> dict | None:
        return q1(ctx.dsn, "SELECT e.* FROM document_extractions e JOIN sources s "
                  "ON s.id = e.source_id WHERE s.url = %s", (f"{ctx.docs_base}/{name}",))

    def post(c: httpx.Client, path: str, data: dict | None = None, **kw: Any) -> httpx.Response:
        return c.post(ctx.internal + path, data=data or {}, **kw)

    def seed() -> None:
        sql = (FIXTURES / "e2e_discovery_seed.sql").read_text()
        with db(ctx.dsn) as c:
            c.execute(sql.replace("{{DOCS_BASE_URL}}", ctx.docs_base))
        idx, private = source(NW_INDEX), source(NW_PRIVATE)
        check(idx is not None and idx["role"] == "index" and idx["active"], f"index source {idx}")
        check(private is not None and private["active"] and private["fetch_state"] == "ok",
              f"disallowed-page source {private}")
        check(not cards(), "the seed must not type a card: discover proposes them")
        check(not q(ctx.dsn, "SELECT id FROM senders WHERE issuer_id = %s", (NW_ISSUER,)),
              "the seed must not type a sender")
        active = q(ctx.dsn, "SELECT url FROM sources WHERE active")
        check(all(a["url"].startswith(ctx.docs_base) for a in active),
              "a non-test source is active")
        nw["version"] = version()
    r.run("D1", "an invented bank with a listing page and no cards or senders is loaded "
          "(fixtures/e2e_discovery_seed.sql)", seed, needs=["I2", "I7"])

    def first_night() -> None:
        run, hits, calls = night("run-discover-a")
        nw["run_a"], nw["hits_a"], nw["calls_a"] = run, hits, calls
        check("/" + NW_INDEX in hits, f"the listing page was not fetched (paths: {hits})")
    r.run("D2", "the next scraper run fetches the listing page and succeeds", first_night,
          needs=["D1", "I3"])

    def robots() -> None:
        hits = nw["hits_a"]
        check("/robots.txt" in hits, f"robots.txt was not requested (paths: {hits})")
        check(hits.index("/robots.txt") < hits.index("/" + NW_INDEX),
              f"a page was requested before robots.txt (paths: {hits})")
        check(not [h for h in _DocsHandler.hits if h.startswith("/private/")],
              "a URL robots.txt disallows was requested")
        src = source(NW_PRIVATE)
        check((src["fetch_state"], src["active"], src["last_sha256"]) == ("disallowed", False, None),
              f"disallowed source: fetch_state {src['fetch_state']}, active {src['active']}, "
              f"last_sha256 {src['last_sha256']}")
        f = q1(ctx.dsn, "SELECT * FROM source_fetches WHERE run_id = %s AND source_id = %s",
               (nw["run_a"]["id"], src["id"]))
        check(f is not None and f["outcome"] == "skipped" and f["document_sha256"] is None,
              f"source_fetches row of the disallowed source: {f}")
        check(q1(ctx.dsn, "SELECT 1 AS x FROM raw_documents WHERE sha256 = %s",
                 (ctx.doc_sha[NW_PRIVATE],)) is None, "the disallowed page was stored")
        with http_client() as c:
            page = c.get(ctx.internal + "/runs")
        check(page.status_code == 200 and "disallowed" in page.text,
              f"/runs -> {page.status_code}, does not show the disallowed source")
    r.run("D3", "with FETCH_OBEY_ROBOTS=true robots.txt is read first and obeyed: the disallowed "
          "URL is never requested, its source is set disallowed and inactive, and /runs shows it",
          robots, needs=["D2"])

    def candidates() -> None:
        stats = nw["run_a"]["stats"]["discover"]
        want = {"pages": 1, "calls": 1, "candidates": 3, "issuer_identities": 1, "dropped_items": 1}
        got = {k: stats.get(k) for k in want}
        check(got == want, f"stats.discover {got}, want {want}")
        check(stats.get("partial_reason") is None, f"discover partial: {stats.get('partial_reason')}")
        by_name = cards()
        check(set(by_name) == {make_docs.SUMMIT_NAME, make_docs.HARBOR_NAME, make_docs.BREEZE_NAME},
              f"cards of {NW_ISSUER}: {sorted(by_name)} (a card the page does not name must be "
              "dropped)")
        summit, harbor, breeze = (by_name[n] for n in (
            make_docs.SUMMIT_NAME, make_docs.HARBOR_NAME, make_docs.BREEZE_NAME))
        for c_ in by_name.values():
            check(c_["lifecycle"] == "candidate", f"{c_['id']}: lifecycle {c_['lifecycle']}")
            check(c_["id"].startswith(NW_ISSUER + "-") and c_["id"].endswith("-" + c_["card_kind"]),
                  f"minted id {c_['id']}")
        check((summit["card_kind"], summit["network"]) == ("credit", "visa"), f"Summit {summit}")
        check((harbor["card_kind"], harbor["network"]) == ("debit", "rupay"), f"Harbor {harbor}")
        check((breeze["card_kind"], breeze["network"]) == ("credit", None),
              f"Breeze network {breeze['network']}: the listing states none")
        check(breeze["id"] == NW_BREEZE_ID, f"Breeze id {breeze['id']}, want {NW_BREEZE_ID}")
        check(summit["product_url"] == f"{ctx.docs_base}/{NW_SUMMIT_PAGE}" and
              breeze["product_url"] == f"{ctx.docs_base}/{NW_BREEZE_PAGE}" and
              harbor["product_url"] == f"{ctx.docs_base}/{NW_HARBOR_PAGE}",
              f"product urls {[c_['product_url'] for c_ in (summit, harbor, breeze)]}")
        nw["ids"] = {"summit": summit["id"], "harbor": harbor["id"], "breeze": breeze["id"]}
        # Every proposal is a cited fact waiting for the owner, never published by itself.
        for etype, eid, quote in [("issuer", NW_ISSUER, make_docs.NORTHWIND_NAME)] + [
                ("card_product", c_["id"], name) for name, c_ in by_name.items()]:
            facts = identity_facts(etype, eid)
            check(len(facts) == 1, f"{eid}: {len(facts)} identity facts")
            f = facts[0]
            check(f["tier"] == 2 and f["citation_verified"] and
                  f["citation_document_sha256"] == index_sha and quote in f["citation_quote"],
                  f"{eid}: identity fact tier {f['tier']}, quote {f['citation_quote']!r}")
            check(f["status"] == "conflict" and f["review_decision"] is None,
                  f"{eid}: identity fact {f['status']}/{f['review_decision']}, want it waiting")
            conf = q(ctx.dsn, "SELECT kind FROM conflicts WHERE fact_id = %s AND status = 'open'",
                     (f["id"],))
            check([x["kind"] for x in conf] == ["needs_review"], f"{eid}: conflicts {conf}")
        calls = nw["calls_a"]
        check(len(calls) == 1 and calls[0]["kind"] == "discovery" and
              calls[0]["schema_name"] == "listed_cards" and calls[0]["canned"] == "northwind-cards",
              f"model calls {[(x['kind'], x['schema_name'], x['canned']) for x in calls]}")
        check("E2E Test Bank" not in calls[0]["body"] and "Orbit" not in calls[0]["body"],
              "the discovery message names another issuer's data")
        # Each candidate's own page is a source from the night the card is found (P63).
        for name, card in ((NW_SUMMIT_PAGE, summit), (NW_HARBOR_PAGE, harbor),
                           (NW_BREEZE_PAGE, breeze)):
            page = source(name)
            check(page is not None and (page["role"], page["origin"], page["card_product_id"],
                                        page["last_sha256"]) ==
                  ("product", "discovered", card["id"], None), f"{name} source {page}")
        # Candidates alone build no snapshot and reach no phone.
        check(version() == nw["version"], "a night that only found candidates built a snapshot")
        with http_client() as c:
            doc = served_catalog(ctx, c)
        check(NW_ISSUER not in {i["id"] for i in doc["issuers"]} and
              not [p_ for p_ in doc["products"] if p_["issuer_id"] == NW_ISSUER],
              "an unreviewed bank or card is in the snapshot")
    r.run("D4", "discover proposes the bank and its three cards from the listing page as cited "
          "identity facts waiting for review; code mints the ids; nothing reaches a snapshot",
          candidates, needs=["D2", "A2"])

    def discovered_page() -> None:
        with http_client() as c:
            page = c.get(ctx.internal + "/discovered", params={"open": NW_ISSUER})
            home = c.get(ctx.internal + "/")
            conflicts = c.get(ctx.internal + "/conflicts")
        check(page.status_code == 200, f"/discovered -> {page.status_code}")
        for text in (make_docs.NORTHWIND_NAME, make_docs.SUMMIT_NAME, make_docs.HARBOR_NAME,
                     make_docs.BREEZE_NAME, NW_INDEX):
            check(text in page.text, f"/discovered does not show {text!r}")
        check(home.status_code == 200 and conflicts.status_code == 200, "review pages")
        check(make_docs.SUMMIT_NAME not in conflicts.text,
              "an identity fact is listed on /conflicts; it belongs on /discovered only")
    r.run("D5", "/discovered shows the bank, its cards and the listing page they were found on",
          discovered_page, needs=["D4"])

    def on_hold() -> None:
        ids = nw["ids"]
        hold = "no page with its terms or benefits was read yet"
        with http_client() as c:
            page = c.get(ctx.internal + "/discovered", params={"open": NW_ISSUER}).text
            check(page.count(f"Cannot confirm yet: {hold}.") == 3, "not every card is on hold")
            check("On hold: no terms page (3)" in page and "Ready to confirm (0)" in page,
                  "the filters do not count the cards on hold")
            form = page.split(f'action="/discovered/issuers/{NW_ISSUER}/confirm-all">', 1)[1]
            shown = re.findall(r'name="fact" value="(\d+)"', form.split("</form>", 1)[0])
            check(len(shown) == 1, f"the bulk form names {len(shown)} facts, want only the bank")
            for key in ids:
                resp = post(c, f"/discovered/products/{ids[key]}/confirm")
                check(resp.status_code == 409 and hold in resp.text,
                      f"confirming {key} on hold -> {resp.status_code}")
                check(("network unknown" in resp.text) == (key == "breeze"), f"{key}: {resp.text}")
        run, hits, calls = night("run-discover-a2")
        nw["hits_a2"] = hits
        for name in (NW_SUMMIT_PAGE, NW_HARBOR_PAGE, NW_BREEZE_PAGE):
            check("/" + name in hits, f"{name} not fetched: {hits}")
            check(source(name)["last_sha256"] == ctx.doc_sha[name], f"{name} not stored")
        check(not calls, f"the model was called: {[(x['kind'], x['canned']) for x in calls]}")
        check(all(c_["lifecycle"] == "candidate" for c_ in cards().values()), "a card was listed")
        terms = source(NW_SUMMIT_TERMS)
        check(terms is not None and (terms["role"], terms["card_product_id"]) ==
              ("document", ids["summit"]), f"the terms linked on Summit's page: {terms}")
        check(version() == nw["version"], "reading candidates' pages built a snapshot")
        with http_client() as c:
            page = c.get(ctx.internal + "/discovered", params={"open": NW_ISSUER}).text
        check(hold not in page and "Ready to confirm (3)" in page, "a card is still on hold")
        for name in (NW_SUMMIT_PAGE, NW_HARBOR_PAGE, NW_BREEZE_PAGE, NW_SUMMIT_TERMS):
            check(f'href="{ctx.docs_base}/{name}"' in page, f"/discovered has no link to {name}")
    r.run("D5b", "a card found tonight is on hold and refused (409) until the next night has read "
          "its own page, without the model; its row then links the page and the terms", on_hold,
          needs=["D5"])

    def bulk_confirm() -> None:
        ids = nw["ids"]
        with http_client() as c:
            forged = post(c, f"/discovered/issuers/{NW_ISSUER}/confirm-all",
                          headers={"Origin": "http://evil.example"})
            check(forged.status_code == 403, f"cross-origin confirm-all -> {forged.status_code}")
            check(all(f["review_decision"] is None for f in identity_facts("issuer", NW_ISSUER)),
                  "a refused request changed a decision")
            blind = post(c, f"/discovered/issuers/{NW_ISSUER}/confirm-all", {"note": "e2e"})
            check(blind.status_code == 400,
                  f"confirm-all that names no fact -> {blind.status_code}, want 400")
            # As a browser does: the form posts the ids of the facts the page showed.
            page = c.get(ctx.internal + "/discovered").text
            form = page.split(f'action="/discovered/issuers/{NW_ISSUER}/confirm-all">', 1)[1]
            shown = re.findall(r'name="fact" value="(\d+)"', form.split("</form>", 1)[0])
            check(len(shown) == 4, f"the bulk form names {len(shown)} facts, want the bank and 3 cards")
            # A page loaded before Breeze was ready does not name it, so it is left alone.
            breeze = str(identity_facts("card_product", ids["breeze"])[0]["id"])
            check(breeze in shown, "the bulk form does not name Breeze")
            shown.remove(breeze)
            resp = post(c, f"/discovered/issuers/{NW_ISSUER}/confirm-all",
                        {"note": "e2e", "fact": shown})
        check(resp.status_code == 303, f"confirm-all -> {resp.status_code} {resp.text[:200]}")
        loc = resp.headers.get("location", "")
        check("confirmed=2" in loc and "skipped=1" in loc, f"confirm-all redirect {loc}")
        decided = {key: [f["review_decision"] for f in identity_facts("card_product", ids[key])]
                   for key in ids}
        check(decided == {"summit": ["approved"], "harbor": ["approved"], "breeze": [None]},
              f"decisions {decided}")
        check([f["review_decision"] for f in identity_facts("issuer", NW_ISSUER)] == ["approved"],
              "the bank's identity fact was not approved")
        check(all(c_["lifecycle"] == "candidate" for c_ in cards().values()),
              "the review page listed a card itself; only publish does")
    r.run("D6", "bulk confirm on /discovered approves the bank and the cards the form names, and "
          "skips one it does not; cross-origin POST refused", bulk_confirm, needs=["D5b"])

    def assign(sender: str) -> None:
        with http_client() as c:
            bad = post(c, f"/senders/{sender}/assign", {"issuer_id": "no-such-issuer"})
            check(bad.status_code == 400, f"assign to an unknown issuer -> {bad.status_code}")
            resp = post(c, f"/senders/{sender}/assign",
                        {"issuer_id": NW_ISSUER, "kind": "transactional"})
        check(resp.status_code == 303, f"assign {sender} -> {resp.status_code} {resp.text[:200]}")
        row = q1(ctx.dsn, "SELECT * FROM senders WHERE id = %s", (sender,))
        check((row["status"], row["issuer_id"]) == ("active", NW_ISSUER), f"senders row {row}")
        led = q(ctx.dsn, "SELECT change_kind FROM change_ledger WHERE reason = 'owner_review'"
                " AND entity_type = 'sender' AND entity_id = %s", (sender,))
        check([x["change_kind"] for x in led] == ["owner_confirmed"], f"{sender}: ledger rows {led}")

    r.run("D7", "the owner assigns an unverified sender to the bank on /senders",
          lambda: assign(NW_SENDER), needs=["D1", "A12b"])

    def snapshot_of(doc: dict) -> tuple[dict | None, dict[str, dict], set[str]]:
        issuer = next((i for i in doc["issuers"] if i["id"] == NW_ISSUER), None)
        products = {p_["id"]: p_ for p_ in doc["products"] if p_["issuer_id"] == NW_ISSUER}
        senders = {x["key"] for x in doc["senders"] if x["issuer_id"] == NW_ISSUER}
        return issuer, products, senders

    def check_known_by_name(doc: dict, product: dict, name: str, kind: str, network: str) -> None:
        check((product["name"], product["kind"], product["network"], product["status"]) ==
              (name, kind, network, "active"), f"product {product}")
        cites = product["citations"]
        check(len(cites) == 1 and cites[0]["document_sha256"] == index_sha and
              cites[0]["url"].endswith("/" + NW_INDEX) and name in cites[0]["quote"],
              f"{product['id']}: citations {cites}, want only its identity on the listing page")
        check("fees" not in product, f"{product['id']} has fees nobody reviewed")
        rules = [b for b in doc["benefit_rules"] if b["product_id"] == product["id"]]
        check(not rules, f"{product['id']} is known by name only but has rules: {rules}")
        check(not [x for x in doc["card_programmes"] if x["product_id"] == product["id"]],
              f"{product['id']} has card programmes")

    def listed() -> None:
        ids = nw["ids"]
        run, hits, calls = night("run-discover-b")
        with http_client() as c:
            doc = served_catalog(ctx, c)
        check(doc["snapshot_version"] == nw["version"] + 1,
              f"snapshot version {doc['snapshot_version']}, want {nw['version'] + 1}")
        nw["version"] = doc["snapshot_version"]
        row = q1(ctx.dsn, "SELECT run_id FROM catalog_snapshots WHERE version = %s",
                 (doc["snapshot_version"],))
        check(row["run_id"] == run["id"], "the new snapshot is not from this run")
        issuer, products, senders = snapshot_of(doc)
        check(issuer is not None, f"issuer {NW_ISSUER} is not in the snapshot")
        check((issuer["name"], issuer["short_name"]) == (make_docs.NORTHWIND_NAME, "Northwind"),
              f"issuer {issuer}")
        check(any(x["document_sha256"] == index_sha and x["url"].endswith("/" + NW_INDEX) and
                  make_docs.NORTHWIND_NAME in x["quote"] for x in issuer["citations"]),
              f"issuer citations {issuer['citations']}")
        check(set(products) == {ids["summit"], ids["harbor"]},
              f"products of {NW_ISSUER} in the snapshot: {sorted(products)}")
        check_known_by_name(doc, products[ids["summit"]], make_docs.SUMMIT_NAME, "credit", "visa")
        check_known_by_name(doc, products[ids["harbor"]], make_docs.HARBOR_NAME, "debit", "rupay")
        by_name = cards()
        check({n: c_["lifecycle"] for n, c_ in by_name.items()} == {
            make_docs.SUMMIT_NAME: "listed", make_docs.HARBOR_NAME: "listed",
            make_docs.BREEZE_NAME: "candidate"}, "lifecycles after publish")
        for key in ("summit", "harbor"):
            f = identity_facts("card_product", ids[key])[0]
            check(f["status"] == "published", f"{ids[key]}: identity fact {f['status']}")
            led = q(ctx.dsn, "SELECT snapshot_version FROM change_ledger WHERE fact_id = %s",
                    (f["id"],))
            check([x["snapshot_version"] for x in led] == [doc["snapshot_version"]],
                  f"{ids[key]}: ledger rows {led}")
        entries = {e["id"]: e for e in doc["changelog"] if e["entity"] == "product"}
        check(ids["summit"] in entries and ids["harbor"] in entries,
              f"changelog has no entry for the new cards: {sorted(entries)}")
        nw["senders_b"] = senders
        nw["hits_b"], nw["calls_b"] = hits, calls
    r.run("D8", "after the next run the served catalog lists the bank and the confirmed cards "
          "by name, cited from the listing page, with no fees, rules or programmes; it validates "
          "against catalog.schema.json", listed, needs=["D6"])

    def sender_in_snapshot() -> None:
        check(nw["senders_b"] == {NW_SENDER},
              f"senders of {NW_ISSUER} in the snapshot: {sorted(nw['senders_b'])}, want only the "
              f"assigned {NW_SENDER} ({NW_SENDER_2} is still unverified)")
    r.run("D9", "the snapshot carries the bank's assigned sender and not the unverified one",
          sender_in_snapshot, needs=["D7", "D8"])

    def candidate_page_waits() -> None:
        breeze = cards()[make_docs.BREEZE_NAME]
        check((breeze["lifecycle"], breeze["network"]) == ("candidate", "mastercard"),
              f"Breeze {breeze['lifecycle']}/{breeze['network']}, want candidate/mastercard")
        src = source(NW_BREEZE_PAGE)
        check(source(NW_SUMMIT_TERMS)["last_sha256"] == ctx.doc_sha[NW_SUMMIT_TERMS],
              "the terms linked on Summit's page were not fetched the night after they were found")
        check(extraction(NW_BREEZE_PAGE) is None,
              f"the page of a card that is not listed was extracted: {extraction(NW_BREEZE_PAGE)}")
        check(not nw["calls_b"], "run B called the model: "
              f"{[(x['kind'], x['canned']) for x in nw['calls_b']]}")
        check(not q(ctx.dsn, "SELECT id FROM extracted_facts WHERE source_id = %s", (src["id"],)),
              "facts were staged from a candidate's page")
    r.run("D10", "a candidate's own page gives its network without a model and is not extracted "
          "while the card is not listed (no model call, no attempt used, run not partial)",
          candidate_page_waits, needs=["D8"])

    def confirm_one() -> None:
        ids = nw["ids"]
        with http_client() as c:
            resp = post(c, f"/discovered/products/{ids['breeze']}/confirm", {"note": "e2e"})
        check(resp.status_code == 303, f"confirm -> {resp.status_code} {resp.text[:200]}")
        check([f["review_decision"] for f in identity_facts("card_product", ids["breeze"])] ==
              ["approved"], "Breeze identity fact not approved")
        _run, _hits, calls = night("run-discover-c")
        check(not [x for x in calls if x["canned"] == "northwind-breeze"],
              "the page was extracted in the run that listed the card, before publish")
        with http_client() as c:
            doc = served_catalog(ctx, c)
        check(doc["snapshot_version"] == nw["version"] + 1,
              f"snapshot version {doc['snapshot_version']}, want {nw['version'] + 1}")
        nw["version"] = doc["snapshot_version"]
        _issuer, products, _senders = snapshot_of(doc)
        check(set(products) == set(ids.values()), f"products in the snapshot: {sorted(products)}")
        check_known_by_name(doc, products[ids["breeze"]], make_docs.BREEZE_NAME, "credit",
                            "mastercard")
        check(cards()[make_docs.BREEZE_NAME]["lifecycle"] == "listed", "Breeze is not listed")
    r.run("D11", "a card confirmed one by one is listed and in the next snapshot", confirm_one,
          needs=["D10"])

    def page_extracted() -> None:
        ids = nw["ids"]
        _run, _hits, calls = night("run-discover-d")
        ext = extraction(NW_BREEZE_PAGE)
        check(ext is not None and ext["status"] == "succeeded",
              f"Breeze page extraction after the card was listed: {ext}")
        check([x["canned"] for x in calls if x["kind"] == "extraction" and x["canned"]] ==
              ["northwind-breeze"], f"model calls {[(x['kind'], x['canned']) for x in calls]}")
        facts = q(ctx.dsn, "SELECT * FROM extracted_facts WHERE source_id = %s",
                  (source(NW_BREEZE_PAGE)["id"],))
        check(len(facts) == 1, f"{len(facts)} facts from the Breeze page")
        f = facts[0]
        check((f["entity_type"], f["entity_id"], f["field"]) == ("card_product", ids["breeze"], "fees")
              and f["value"] == {"joining_paise": 0, "annual_paise": 75000} and
              f["citation_verified"] and f["citation_quote"] == make_docs.BREEZE_FEES_QUOTE,
              f"fact {f['entity_id']}/{f['field']} {f['value']}")
        check(f["tier"] == 2 and f["status"] == "conflict",
              f"tier-2 fact {f['tier']}/{f['status']}, want it waiting for review")
        # The listed Summit card's own page and terms were read too; they state nothing.
        for name in (NW_SUMMIT_PAGE, NW_SUMMIT_TERMS):
            ext = extraction(name)
            check(ext is not None and ext["status"] == "succeeded", f"{name} extraction {ext}")
        check(version() == nw["version"], "an unreviewed tier-2 fact built a snapshot")
    r.run("D12", "the candidate's own page is extracted once the card is listed, and its facts "
          "wait for review", page_extracted, needs=["D11"])

    def second_sender() -> None:
        assign(NW_SENDER_2)
        night("run-discover-e")
        with http_client() as c:
            doc = served_catalog(ctx, c)
        check(doc["snapshot_version"] == nw["version"] + 1,
              f"assigning a sender built no new snapshot (version {doc['snapshot_version']})")
        nw["version"] = doc["snapshot_version"]
        _issuer, _products, senders = snapshot_of(doc)
        check(senders == {NW_SENDER, NW_SENDER_2}, f"senders in the snapshot: {sorted(senders)}")
        entry = next(x for x in doc["senders"] if x["key"] == NW_SENDER_2)
        check(entry == {"key": NW_SENDER_2, "issuer_id": NW_ISSUER, "kind": "transactional"},
              f"sender entry {entry}")
    r.run("D13", "assigning the second sender, with nothing else changed, puts it in the next "
          "snapshot", second_sender, needs=["D9", "D12"])

    def never_requested() -> None:
        check(not [h for h in _DocsHandler.hits if h.startswith("/private/")],
              "a URL robots.txt disallows was requested during the test")
        src = source(NW_PRIVATE)
        check(not src["active"] and src["fetch_state"] == "disallowed", f"source {src}")
        check(not [x for x in fake_requests(ctx.fake_scraper) if x["canned"] == "northwind-private"],
              "the disallowed page reached the model")
        check(nw["hits"].count("/robots.txt") >= 1, "robots.txt was not requested")
    r.run("D14", "in six more runs with FETCH_OBEY_ROBOTS=true the disallowed URL was never "
          "requested and its source stayed off", never_requested, needs=["D3", "D12"])

    def default_ignores_robots() -> None:
        # A later night (moved as the nightly phase does: the scraper has no clock override), so the source's
        # 'skipped' row of the obeying night does not stand for this run.
        with db(ctx.dsn) as c:
            c.execute("UPDATE pipeline_runs SET run_date = run_date - 30, "
                      "started_at = started_at - interval '30 days', "
                      "finished_at = finished_at - interval '30 days'")
        prior = q1(ctx.dsn, "SELECT max(id) AS id FROM pipeline_runs")["id"]
        run, hits, calls = night("run-discover-default", obey_robots=False)
        check(run["id"] > prior, "the run reused an old pipeline_runs row")
        check("/robots.txt" in hits and "/" + NW_PRIVATE in hits,
              f"the page robots.txt disallows was not requested (paths: {hits})")
        check(hits.index("/robots.txt") < hits.index("/" + NW_PRIVATE),
              f"the page was requested before robots.txt (paths: {hits})")
        src = source(NW_PRIVATE)
        check((src["fetch_state"], src["active"], src["last_sha256"]) ==
              ("ok", True, ctx.doc_sha[NW_PRIVATE]),
              f"source: fetch_state {src['fetch_state']}, active {src['active']}, "
              f"last_sha256 {src['last_sha256']}")
        f = q1(ctx.dsn, "SELECT * FROM source_fetches WHERE run_id = %s AND source_id = %s",
               (run["id"], src["id"]))
        check(f is not None and f["outcome"] == "new" and
              f["document_sha256"] == ctx.doc_sha[NW_PRIVATE], f"source_fetches row: {f}")
        check(q1(ctx.dsn, "SELECT 1 AS x FROM raw_documents WHERE sha256 = %s",
                 (ctx.doc_sha[NW_PRIVATE],)) is not None, "the page was not stored")
        check([x for x in calls if x["canned"] == "northwind-private"],
              "the page did not reach the model")
        stats = run["stats"]["fetch"]
        check(stats["robots_ignored"] == 1 and stats["disallowed"] == 0, f"stats.fetch {stats}")
        check(not q(ctx.dsn, "SELECT id FROM sources WHERE fetch_state = 'disallowed'"),
              "a source is still disallowed")
        with http_client() as c:
            page = c.get(ctx.internal + "/runs")
        check(page.status_code == 200 and "robots_ignored" in page.text,
              f"/runs -> {page.status_code}, does not show robots_ignored")
    r.run("D15", "with the default (FETCH_OBEY_ROBOTS unset) the same source is switched on again "
          "and the page robots.txt disallows is requested, stored and read; /runs counts it",
          default_ignores_robots, needs=["D14"])


def phase_sitemap(ctx: Ctx) -> None:
    """A bank with a sitemap and no listing page (P47)."""
    r = ctx.report
    ml: dict[str, Any] = {}

    def night(label: str) -> tuple[dict, list[str]]:
        before, calls = len(_DocsHandler.hits), len(fake_requests(ctx.fake_scraper))
        run_scraper(ctx, label)
        run = q1(ctx.dsn, "SELECT * FROM pipeline_runs ORDER BY id DESC LIMIT 1")
        check(run["status"] == "succeeded", f"{label}: {run['status']} ({run['error']})")
        ml["calls"] = fake_requests(ctx.fake_scraper)[calls:]
        return run, [h.split("?", 1)[0] for h in _DocsHandler.hits[before:]]

    def rows(table: str) -> list[dict]:
        where = "entity_id LIKE 'meadowlark%%'" if table == "extracted_facts" else "issuer_id = %s"
        return q(ctx.dsn, f"SELECT * FROM {table} WHERE {where} ORDER BY id",
                 () if table == "extracted_facts" else (ML_ISSUER,))

    def walked() -> None:
        with db(ctx.dsn) as c:
            c.execute((FIXTURES / "e2e_sitemap_seed.sql").read_text()
                      .replace("{{DOCS_BASE_URL}}", ctx.docs_base))
        ml["version"] = q1(ctx.dsn, "SELECT max(version) AS v FROM catalog_snapshots")["v"]
        run, hits = night("run-sitemap-a")
        check("/sitemap.xml" in hits and "/maps/cards.xml.gz" in hits, f"paths requested: {hits}")
        check("/maps/blog.xml" not in hits, "a blog's sitemap was asked for")
        got = sorted(s["url"].removeprefix(ctx.docs_base + "/") for s in rows("sources"))
        check(got == sorted(make_docs.MEADOWLARK_PAGES), f"pages registered: {got}")
        for s in rows("sources"):
            check((s["role"], s["origin"], s["sitemap_url"], s["last_sha256"]) ==
                  ("sitemap", "discovered", f"{ctx.docs_base}/maps/cards.xml.gz", None), f"{s}")
        walk = q1(ctx.dsn, "SELECT * FROM issuer_sitemaps WHERE issuer_id = %s", (ML_ISSUER,))
        check((walk["result"], walk["files"], walk["card_pages"]) == ("ok", 2, 3), f"{walk}")
        stats = run["stats"]["fetch"]
        check((stats["sitemaps_walked"], stats["sitemap_pages_added"]) == (1, 3), f"stats {stats}")
        check(not rows("card_products"), "a card was proposed before its page was read")
    r.run("M1", "a bank's sitemap (an index, a gzip file) is walked: its card pages are registered, "
          "and junk, a blog's file and other sites are not", walked, needs=["D1"])

    def proposed() -> None:
        run, hits = night("run-sitemap-b")
        check("/sitemap.xml" not in hits, "the sitemap was read again within the week")
        check(all("/" + p in hits for p in make_docs.MEADOWLARK_PAGES), f"paths requested: {hits}")
        cards = {c["id"]: c for c in rows("card_products")}
        check({i: (c["name"], c["card_kind"], c["network"], c["lifecycle"]) for i, c in cards.items()}
              == {ML_LANTERN_ID: (make_docs.LANTERN_NAME, "credit", "rupay", "candidate"),
                  ML_THISTLE_ID: (make_docs.THISTLE_NAME, "debit", "visa", "candidate")}, f"{cards}")
        for f in rows("extracted_facts"):
            name = cards[f["entity_id"]]["name"]
            check(f["value"]["sitemap_url"] == f"{ctx.docs_base}/maps/cards.xml.gz" and
                  "name_check" not in f["value"] and name in f["citation_quote"], f"{f}")
        check(not ml["calls"], f"the model was called: {[c['kind'] for c in ml['calls']]}")
        stats = run["stats"]["discover"]
        check((stats["sitemap_pages"], stats["sitemap_candidates"], stats["sitemap_not_cards"])
              == (3, 2, 1), f"stats {stats}")
        check(q1(ctx.dsn, "SELECT max(version) AS v FROM catalog_snapshots")["v"] == ml["version"],
              "an unconfirmed card built a snapshot")
    r.run("M2", "the next run reads those pages without the model: each card's own page names it, "
          "code mints the ids, and a page about several cards proposes nothing", proposed, needs=["M1"])

    def stable() -> None:
        keep = ("card_products", "extracted_facts")
        before = {t: rows(t) for t in keep}
        urls = [s["url"] for s in rows("sources")]
        with db(ctx.dsn) as c:  # a week later: the sitemap is due again
            c.execute("UPDATE pipeline_runs SET run_date = run_date - 60")
            c.execute("UPDATE issuer_sitemaps SET next_walk_after = NULL WHERE issuer_id = %s",
                      (ML_ISSUER,))
        run, hits = night("run-sitemap-c")
        check("/sitemap.xml" in hits, "the sitemap was not read again")
        check({t: rows(t) for t in keep} == before, "a second walk changed a card or a fact")
        check([s["url"] for s in rows("sources")] == urls, "a second walk added a source")
        check(run["stats"]["fetch"]["sitemap_pages_added"] == 0, f"{run['stats']['fetch']}")
    r.run("M3", "a second walk of the same sitemap changes nothing", stable, needs=["M2"])

    def confirmed() -> None:
        with http_client() as c:
            page = c.get(ctx.public + "/review/discovered", params={"open": ML_ISSUER}).text
            check(page.count("found in the bank's sitemap") == 2, "the cards are not marked")
            for text in (make_docs.LANTERN_NAME, make_docs.THISTLE_NAME, "/maps/cards.xml.gz",
                         "/credit-cards/lantern-credit-card.html"):
                check(text in page, f"/review/discovered does not show {text!r}")
            # Known only from the sitemap: never by the bank's button, only one by one.
            facts = [f["id"] for f in rows("extracted_facts")]
            resp = c.post(ctx.internal + f"/discovered/issuers/{ML_ISSUER}/confirm-all",
                          data={"fact": facts})
            check(resp.status_code == 303 and "confirmed=0" in resp.headers["location"],
                  f"confirm-all -> {resp.status_code} {resp.headers.get('location')}")
            for card in (ML_LANTERN_ID, ML_THISTLE_ID):
                resp = c.post(ctx.internal + f"/discovered/products/{card}/confirm")
                check(resp.status_code == 303, f"confirm {card} -> {resp.status_code}")
        night("run-sitemap-d")
        with http_client() as c:
            doc = served_catalog(ctx, c)
        products = {p["id"]: p for p in doc["products"] if p["issuer_id"] == ML_ISSUER}
        check(set(products) == {ML_LANTERN_ID, ML_THISTLE_ID}, f"in the snapshot: {sorted(products)}")
        cites = products[ML_LANTERN_ID]["citations"]
        check(cites[0]["url"] == f"{ctx.docs_base}/credit-cards/lantern-credit-card.html",
              f"citations {cites}")
    r.run("M4", "/review/discovered marks them as found in the bank's sitemap, the bank's button "
          "leaves them alone; confirmed one by one, they are in "
          "the next snapshot, cited from their own pages", confirmed, needs=["M3"])


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--keep", action="store_true", help="keep logs and binaries (not containers)")
    ap.add_argument("--allow-incomplete", action="store_true",
                    help="exit 0 when nothing failed even if some checks could not run")
    ap.add_argument("--pg-image", default=os.environ.get("E2E_PG_IMAGE", "postgres:19"))
    args = ap.parse_args(argv)

    def on_signal(signum: int, _frame: Any) -> None:
        raise KeyboardInterrupt(f"signal {signum}")
    signal.signal(signal.SIGTERM, on_signal)

    stack = Stack(tmp=Path(tempfile.mkdtemp(prefix="cc-e2e-")), keep=args.keep)
    ctx = Ctx(stack=stack, pg_image=args.pg_image)
    try:
        phase_infrastructure(ctx)
        phase_nightly(ctx)
        phase_api(ctx)
        phase_owner_review(ctx)
        phase_discovery(ctx)
        phase_sitemap(ctx)
    except KeyboardInterrupt:
        print("interrupted; cleaning up", file=sys.stderr)
        stack.close()
        return 2
    except Exception:
        traceback.print_exc()
        stack.close()
        return 2
    if ctx.api is not None and ctx.report.summary()[1]:
        print("---- API log tail ----")
        print(ctx.api.log_tail(30))
    stack.close()

    passed, failed, skipped = ctx.report.summary()
    print(f"\n{passed} passed, {failed} failed, {skipped} could not run")
    if failed:
        return 1
    if skipped and not args.allow_incomplete:
        return 3
    return 0


if __name__ == "__main__":
    sys.exit(main())
