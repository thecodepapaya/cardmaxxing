"""Fetch error paths and malformed responses, without the real network: httpx's
MockTransport for the HTTP layer, a stub fetcher for fetch_document, and the local
test site plus a throwaway Postgres for the stage."""

from __future__ import annotations

from datetime import UTC, date, datetime, timedelta

import httpx
import pytest

from scraper.core.models import Run
from scraper.fetch import fetch_sources
from scraper.fetch.http import FetchError, HttpResponse, PoliteFetcher
from scraper.fetch.normalise import decode_html, sha256_hex
from scraper.fetch.stage import DUE_GRACE, NeedsRender, fetch_document, is_due

NOW = datetime(2026, 12, 23, 20, 30, tzinfo=UTC)
PDF = b"%PDF-1.7\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n"
RICH = (
    "<html><body><main><h1>Zephyr Nimbus Card</h1><p>"
    + "Annual fee Rs. 1,499 plus GST, waived on annual spends of Rs. 1,50,000. " * 4
    + "</p></main></body></html>"
)


def mock_fetcher(handler, **kw) -> tuple[PoliteFetcher, list[float], list[httpx.Request]]:
    seen: list[httpx.Request] = []

    def wrapped(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        return handler(request)

    sleeps: list[float] = []
    client = httpx.Client(transport=httpx.MockTransport(wrapped))
    f = PoliteFetcher(client, delay=0.0, sleep=sleeps.append, **kw)
    return f, sleeps, seen


# ---------------------------------------------------------------------------
# HTTP layer
# ---------------------------------------------------------------------------


@pytest.mark.parametrize("status", [500, 502, 503, 504])
def test_server_faults_are_retried(status) -> None:
    answers = [status, 200]
    f, sleeps, seen = mock_fetcher(lambda r: httpx.Response(answers.pop(0), content=b"ok"))
    assert f.get("http://bank.test/p").body == b"ok"
    assert len(seen) == 2 and len(sleeps) == 1


@pytest.mark.parametrize("status", [400, 401, 403, 404, 408, 410, 425, 429, 451, 501])
def test_other_statuses_fail_at_once(status) -> None:
    f, sleeps, seen = mock_fetcher(lambda r: httpx.Response(status), retries=3)
    with pytest.raises(FetchError, match=f"HTTP {status}") as e:
        f.get("http://bank.test/p")
    assert e.value.http_status == status
    assert e.value.refusal == (status in (403, 429))  # what back-off counts
    assert len(seen) == 1 and sleeps == []


def test_backoff_doubles_each_attempt() -> None:
    f, sleeps, seen = mock_fetcher(lambda r: httpx.Response(503), retries=3, backoff=1.5)
    with pytest.raises(FetchError, match="HTTP 503 after 4 attempts") as e:
        f.get("http://bank.test/p")
    assert sleeps == [1.5, 3.0, 6.0]  # no sleep after the last attempt
    assert len(seen) == 4 and e.value.http_status == 503


@pytest.mark.parametrize(
    ("retry_after", "expected"),
    [
        ("7", 7.0),
        ("0.5", 0.5),
        ("3600", 60.0),  # capped at a minute
        ("-5", 1.5),  # nonsense: clamped to 0, then the normal backoff applies
        ("soon", 1.5),  # unparseable: normal backoff
        ("", 1.5),
        ("Thu, 01 Jan 2099 00:00:00 GMT", 60.0),  # far-future date: capped
        ("Mon, 01 Jan 2001 00:00:00 GMT", 1.5),  # past date: normal backoff
    ],
)
def test_retry_after_header(retry_after, expected) -> None:
    answers = [httpx.Response(503, headers={"Retry-After": retry_after}), httpx.Response(200)]
    f, sleeps, _ = mock_fetcher(lambda r: answers.pop(0), backoff=1.5)
    f.get("http://bank.test/p")
    assert sleeps == [pytest.approx(expected)]


def test_redirect_loop_is_a_fetch_error_without_retries() -> None:
    f, sleeps, seen = mock_fetcher(
        lambda r: httpx.Response(302, headers={"Location": "http://bank.test/loop"})
    )
    with pytest.raises(FetchError, match="too many redirects"):
        f.get("http://bank.test/loop")
    assert sleeps == []  # not retried
    assert len(seen) > 1


def test_connection_error_status_is_not_carried_over() -> None:
    # a 503 followed by a connection failure: the final error has no HTTP status
    answers: list = [httpx.Response(503)]

    def handler(request):
        if answers:
            return answers.pop(0)
        raise httpx.ConnectError("refused", request=request)

    f, _, _ = mock_fetcher(handler, retries=1)
    with pytest.raises(FetchError, match="connection failed: ConnectError") as e:
        f.get("http://bank.test/p")
    assert e.value.http_status is None and e.value.refusal


def test_politeness_is_per_host_and_case_insensitive() -> None:
    now = [0.0]
    sleeps: list[float] = []
    client = httpx.Client(transport=httpx.MockTransport(lambda r: httpx.Response(200)))
    f = PoliteFetcher(client, delay=2.0, sleep=sleeps.append, clock=lambda: now[0])
    f.get("http://bank.test/a")
    f.get("http://other.test/a")  # a different host does not wait
    assert sleeps == []
    f.get("http://BANK.test/b")  # same host, different case: waits the full gap
    assert sleeps == [pytest.approx(2.0)]


# ---------------------------------------------------------------------------
# fetch_document: what counts as a usable document
# ---------------------------------------------------------------------------


class StubFetcher:
    def __init__(self, body: bytes, content_type: str, status: int = 200) -> None:
        self.resp = HttpResponse(status, body, content_type, "http://bank.test/x")

    def get(self, url: str, *, hosts=()) -> HttpResponse:
        return self.resp

    def charge(self, url: str) -> None:
        pass


@pytest.mark.parametrize(
    ("body", "content_type", "fmt", "error"),
    [
        (b"", "text/html", "html", "empty response"),
        (b"", "application/pdf", "pdf", "empty response"),
        (b"<html>not a pdf</html>", "application/pdf", "pdf", "not a PDF"),
        (b"<html>not a pdf</html>", "application/PDF; charset=binary", "html", "not a PDF"),
        (RICH.encode(), "text/html", "pdf", "expected a PDF"),
        (b"plain words", "", "pdf", "unknown content type"),
    ],
)
def test_unusable_responses_are_fetch_errors(body, content_type, fmt, error) -> None:
    with pytest.raises(FetchError, match=error):
        fetch_document(StubFetcher(body, content_type), "http://bank.test/x", fmt, None)


@pytest.mark.parametrize(
    "body",
    [
        b"<html><body><script>x()</script></body></html>",
        b"<html><body>   </body></html>",
        b"<html><body><p>Closed for maintenance.</p></body></html>",
    ],
)
def test_a_page_with_almost_no_text_needs_render(body) -> None:
    with pytest.raises(NeedsRender) as e:
        fetch_document(StubFetcher(body, "text/html"), "http://bank.test/x", "html", None)
    assert e.value.http_status == 200 and e.value.chars < 200


@pytest.mark.parametrize(
    ("body", "content_type"),
    [
        (PDF, "application/pdf"),
        (PDF, "application/octet-stream"),  # sniffed from the bytes
        (b"  \n" + PDF, "text/html"),  # leading whitespace, wrong header
    ],
)
def test_pdf_bytes_are_stored_exactly(body, content_type) -> None:
    for fmt in ("pdf", "html"):
        doc = fetch_document(StubFetcher(body, content_type), "http://bank.test/x", fmt, None)
        assert doc.content == body and doc.sha256 == sha256_hex(body)
        assert doc.content_type == "application/pdf" and doc.text_sha256 is None


def test_html_bytes_are_stored_exactly_and_text_hash_ignores_encoding() -> None:
    utf8 = RICH.replace("Card", "Card \u2013 Caf\u00e9").encode("utf-8")
    latin = RICH.replace("Card", "Card \u2013 Caf\u00e9").encode("cp1252")
    a = fetch_document(StubFetcher(utf8, "text/html; charset=utf-8"), "u", "html", None)
    b = fetch_document(StubFetcher(latin, "text/html; charset=windows-1252"), "u", "html", None)
    assert a.content == utf8 and b.content == latin  # bytes as served
    assert a.sha256 != b.sha256
    assert a.text_sha256 == b.text_sha256  # same text either way


@pytest.mark.parametrize(
    ("body", "content_type", "text"),
    [
        ("Caf\u00e9".encode(), "text/html; charset=utf-8", "Caf\u00e9"),
        ("Caf\u00e9".encode("cp1252"), "text/html", "Caf\u00e9"),  # bad utf-8 -> cp1252
        ("Caf\u00e9".encode("cp1252"), "text/html; charset=bogus-charset", "Caf\u00e9"),
        (b'<meta charset="windows-1252">Caf\xe9', None, '<meta charset="windows-1252">Caf\u00e9'),
        (b"\x81\x8d\x8f\x90\x9d", "text/html", "\x81\x8d\x8f\x90\x9d"),  # undefined in cp1252
    ],
)
def test_decode_html_never_fails(body, content_type, text) -> None:
    assert decode_html(body, content_type) == text


# ---------------------------------------------------------------------------
# is_due: cadence boundaries, including the grace hour and month ends
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("cadence", "age", "due"),
    [
        ("daily", timedelta(days=1), True),
        ("daily", timedelta(days=1) - DUE_GRACE, True),  # exactly at the grace edge
        ("daily", timedelta(days=1) - DUE_GRACE - timedelta(seconds=1), False),
        ("weekly", timedelta(days=7) - DUE_GRACE, True),
        ("weekly", timedelta(days=6), False),
        ("monthly", timedelta(days=30), True),  # monthly means 30 days, not a calendar month
        ("monthly", timedelta(days=29), False),
        ("daily", timedelta(0), False),
        ("daily", -timedelta(days=1), False),  # clock skew: fetched "in the future"
    ],
)
def test_is_due_table(cadence, age, due) -> None:
    assert is_due(NOW - age, cadence, NOW) is due


def test_monthly_cadence_across_february_in_a_leap_year() -> None:
    last = datetime(2028, 1, 31, 20, 30, tzinfo=UTC)
    assert not is_due(last, "monthly", datetime(2028, 2, 29, 18, 0, tzinfo=UTC))
    assert is_due(last, "monthly", datetime(2028, 3, 1, 20, 30, tzinfo=UTC))


def test_is_due_compares_instants_not_wall_clocks() -> None:
    from zoneinfo import ZoneInfo

    last = datetime(2026, 12, 23, 2, 0, tzinfo=ZoneInfo("Asia/Kolkata"))  # 20:30 UTC on the 22nd
    assert is_due(last, "daily", NOW)  # exactly one day later in UTC
    assert not is_due(last, "daily", NOW - timedelta(hours=2))


def test_unknown_cadence_is_an_error() -> None:
    with pytest.raises(KeyError):
        is_due(NOW - timedelta(days=400), "yearly", NOW)


# ---------------------------------------------------------------------------
# The stage
# ---------------------------------------------------------------------------


def _run(conn, day: date = date(2026, 12, 24)) -> Run:
    row = conn.execute(
        "INSERT INTO pipeline_runs (run_date) VALUES (%s) ON CONFLICT (run_date)"
        " DO UPDATE SET run_date = EXCLUDED.run_date RETURNING id",
        (day,),
    ).fetchone()
    conn.commit()
    return Run(id=row["id"], run_date=day)


def _source(conn, url, *, fmt="html", source_type="issuer_page", tier=2, active=True) -> int:
    sid = conn.execute(
        "INSERT INTO sources (url, tier, source_type, format, cadence, active)"
        " VALUES (%s, %s, %s, %s, 'daily', %s) RETURNING id",
        (url, tier, source_type, fmt, active),
    ).fetchone()["id"]
    conn.commit()
    return sid


def _fetches(conn, run):
    rows = conn.execute("SELECT * FROM source_fetches WHERE run_id = %s", (run.id,)).fetchall()
    conn.commit()
    return {r["source_id"]: r for r in rows}


class ExplodingRenderer:
    def render(self, url: str) -> str:
        raise RuntimeError("browser crashed")


@pytest.mark.db
def test_unexpected_exception_is_recorded_as_error_and_night_continues(conn, site, client):
    site.serve("/shell", "<html><body><div id=app></div></body></html>")
    site.serve("/ok", RICH)
    shell = _source(conn, site.url("/shell"))
    ok = _source(conn, site.url("/ok"))
    run = _run(conn)
    r = fetch_sources(
        conn, run, http=client, now=NOW, delay=0, sleep=lambda s: None, renderer=ExplodingRenderer()
    )
    assert r.errors == 1 and [c.source_id for c in r.changed] == [ok]
    f = _fetches(conn, run)
    assert f[shell]["outcome"] == "error" and "RuntimeError: browser crashed" in f[shell]["error"]
    assert f[shell]["document_sha256"] is None


@pytest.mark.db
def test_error_then_inactive_source_keeps_its_error_row(conn, site, client):
    sid = _source(conn, site.url("/gone"))
    run = _run(conn)
    go = dict(http=client, now=NOW, delay=0, sleep=lambda s: None, renderer=None)
    first = fetch_sources(conn, run, **go)
    assert first.errors == 1
    conn.execute("UPDATE sources SET active = false WHERE id = %s", (sid,))
    conn.commit()
    hits = len(site.requests)
    again = fetch_sources(conn, run, **go)
    assert len(site.requests) == hits  # not fetched again
    assert (again.errors, again.skipped) == (0, 1)
    assert _fetches(conn, run)[sid]["outcome"] == "error"


@pytest.mark.db
def test_a_long_error_message_is_truncated(conn, site, client):
    class Wordy:
        def render(self, url: str) -> str:
            raise ValueError("x" * 5000)

    site.serve("/shell", "<html><body></body></html>")
    sid = _source(conn, site.url("/shell"))
    run = _run(conn)
    fetch_sources(conn, run, http=client, now=NOW, delay=0, sleep=lambda s: None, renderer=Wordy())
    assert len(_fetches(conn, run)[sid]["error"]) == 1000


@pytest.mark.db
def test_same_bytes_from_two_sources_are_stored_once(conn, site, client):
    site.serve("/a.pdf", PDF, content_type="application/pdf")
    site.serve("/b.pdf", PDF, content_type="application/pdf")
    a = _source(conn, site.url("/a.pdf"), fmt="pdf", source_type="issuer_document", tier=1)
    b = _source(conn, site.url("/b.pdf"), fmt="pdf", source_type="issuer_document", tier=1)
    run = _run(conn)
    r = fetch_sources(conn, run, http=client, now=NOW, delay=0, sleep=lambda s: None, renderer=None)
    assert sorted(c.source_id for c in r.changed) == [a, b]
    assert {c.sha256 for c in r.changed} == {sha256_hex(PDF)}
    n = conn.execute("SELECT count(*) AS n FROM raw_documents").fetchone()["n"]
    conn.commit()
    assert n == 1
