from __future__ import annotations

import hashlib
from datetime import UTC, date, datetime, timedelta

import pytest

from scraper.core.models import Run
from scraper.fetch import fetch_sources
from scraper.fetch.http import FetchError
from scraper.fetch.stage import is_due

pytestmark = pytest.mark.db

NOW = datetime(2026, 12, 23, 20, 30, tzinfo=UTC)
PDF = b"%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n"
BODY = (
    "<html><nav>Menu</nav><main><h1>Example Card</h1><p>"
    + "Lounge access: eight visits a year on domestic airports for the primary holder. " * 4
    + "</p></main><footer>Last updated: {stamp}</footer></html>"
)


def new_run(conn, day: date = date(2026, 12, 24)) -> Run:
    row = conn.execute(
        "INSERT INTO pipeline_runs (run_date) VALUES (%s) ON CONFLICT (run_date) "
        "DO UPDATE SET run_date = EXCLUDED.run_date RETURNING id",
        (day,),
    ).fetchone()
    conn.commit()
    return Run(id=row["id"], run_date=day)


TYPE_TIER = {
    "issuer_document": 1,
    "issuer_page": 2,
    "network_page": 3,
    "lounge_programme_page": 3,
    "community": 4,
}


def add_source(
    conn,
    url,
    *,
    source_type="issuer_page",
    fmt="html",
    cadence="daily",
    active=True,
    last_fetched_at=None,
    last_sha256=None,
) -> int:
    row = conn.execute(
        """INSERT INTO sources (url, tier, source_type, format, cadence, active, last_fetched_at, last_sha256)
           VALUES (%s, %s, %s, %s, %s, %s, %s, %s) RETURNING id""",
        (
            url,
            TYPE_TIER[source_type],
            source_type,
            fmt,
            cadence,
            active,
            last_fetched_at,
            last_sha256,
        ),
    ).fetchone()
    conn.commit()
    return row["id"]


def fetches(conn, run: Run):
    return {
        r["source_id"]: r
        for r in conn.execute(
            "SELECT * FROM source_fetches WHERE run_id = %s", (run.id,)
        ).fetchall()
    }


def source(conn, sid):
    return conn.execute("SELECT * FROM sources WHERE id = %s", (sid,)).fetchone()


def go(conn, run, client, now=NOW, **kw):
    return fetch_sources(conn, run, http=client, now=now, delay=0, sleep=lambda s: None, **kw)


def test_html_new_then_unchanged_despite_timestamp(conn, site, client):
    site.serve("/card", BODY.format(stamp="1 Dec 2026"))
    sid = add_source(conn, site.url("/card"))
    run = new_run(conn)

    r1 = go(conn, run, client)
    assert (len(r1.changed), r1.unchanged, r1.errors, r1.skipped, r1.signals) == (1, 0, 0, 0, 0)
    ch = r1.changed[0]
    assert (ch.source_id, ch.tier) == (sid, 2)
    served1 = BODY.format(stamp="1 Dec 2026").encode()
    doc = conn.execute("SELECT * FROM raw_documents").fetchone()
    # Stored under the sha256 of the exact bytes served (server-interfaces.md 4.4).
    assert bytes(doc["content"]) == served1
    assert doc["sha256"] == ch.sha256 == hashlib.sha256(served1).hexdigest()
    assert doc["content_type"] == "text/html; charset=utf-8"
    assert fetches(conn, run)[sid]["outcome"] == "new"
    s = source(conn, sid)
    assert (
        s["last_sha256"] == ch.sha256
        and s["last_fetched_at"] == NOW
        and s["last_changed_at"] == NOW
    )
    text1 = s["last_text_sha256"]
    assert text1 is not None and text1 != ch.sha256

    # Next night: only the footer timestamp differs, so the bytes differ but the text does not.
    served2 = BODY.format(stamp="24 Dec 2026").encode()
    site.serve("/card", served2)
    run2 = new_run(conn, date(2026, 12, 25))
    later = NOW + timedelta(days=1)
    r2 = go(conn, run2, client, now=later)
    assert (len(r2.changed), r2.unchanged) == (0, 1)
    f2 = fetches(conn, run2)[sid]
    assert f2["outcome"] == "unchanged"
    # Unchanged HTML is not stored again: the fetch row points at the document
    # already stored and no bytes are written (server-interfaces.md 4.4).
    assert f2["document_sha256"] == ch.sha256
    assert conn.execute("SELECT count(*) AS n FROM raw_documents").fetchone()["n"] == 1
    # The source still names the document its facts came from.
    s = source(conn, sid)
    assert s["last_fetched_at"] == later and s["last_changed_at"] == NOW
    assert s["last_sha256"] == ch.sha256 and s["last_text_sha256"] == text1

    # Same bytes again on a third night: nothing new stored.
    r3 = go(conn, new_run(conn, date(2026, 12, 26)), client, now=later + timedelta(days=1))
    assert (len(r3.changed), r3.unchanged) == (0, 1)
    assert conn.execute("SELECT count(*) AS n FROM raw_documents").fetchone()["n"] == 1


def test_html_source_without_text_hash_falls_back_to_bytes(conn, site, client):
    """A source whose last fetch predates text hashes compares exact bytes once."""
    body = BODY.format(stamp="1 Dec 2026").encode()
    site.serve("/card", body)
    sid = add_source(
        conn,
        site.url("/card"),
        last_sha256=hashlib.sha256(body).hexdigest(),
        last_fetched_at=NOW - timedelta(days=2),
    )
    run = new_run(conn)
    r = go(conn, run, client)
    assert (len(r.changed), r.unchanged) == (0, 1)
    assert source(conn, sid)["last_text_sha256"] is not None


def test_html_real_change_is_new_and_old_document_kept(conn, site, client):
    site.serve("/card", BODY)
    add_source(conn, site.url("/card"))
    go(conn, new_run(conn), client)
    site.serve("/card", BODY.replace("eight visits", "four visits"))
    r = go(conn, new_run(conn, date(2026, 12, 25)), client, now=NOW + timedelta(days=1))
    assert len(r.changed) == 1
    assert conn.execute("SELECT count(*) AS n FROM raw_documents").fetchone()["n"] == 2


def test_pdf_is_unchanged_only_when_its_bytes_are(conn, site, client):
    site.serve("/terms.pdf", PDF, content_type="application/pdf")
    sid = add_source(conn, site.url("/terms.pdf"), source_type="issuer_document", fmt="pdf")
    first = go(conn, new_run(conn), client)
    assert len(first.changed) == 1

    same = go(conn, new_run(conn, date(2026, 12, 25)), client, now=NOW + timedelta(days=1))
    assert (len(same.changed), same.unchanged) == (0, 1)
    assert conn.execute("SELECT count(*) AS n FROM raw_documents").fetchone()["n"] == 1

    # One byte of trailing whitespace: the text is the same, the bytes are not.
    site.serve("/terms.pdf", PDF + b"\n", content_type="application/pdf")
    run3 = new_run(conn, date(2026, 12, 26))
    again = go(conn, run3, client, now=NOW + timedelta(days=2))
    assert [c.sha256 for c in again.changed] == [hashlib.sha256(PDF + b"\n").hexdigest()]
    assert fetches(conn, run3)[sid]["outcome"] == "new"
    assert conn.execute("SELECT count(*) AS n FROM raw_documents").fetchone()["n"] == 2
    assert source(conn, sid)["last_text_sha256"] is None


def test_pdf_hashed_over_bytes(conn, site, client):
    site.serve("/terms.pdf", PDF, content_type="application/pdf")
    sid = add_source(conn, site.url("/terms.pdf"), source_type="issuer_document", fmt="pdf")
    run = new_run(conn)
    r = go(conn, run, client)
    assert r.changed[0].tier == 1
    assert r.changed[0].sha256 == hashlib.sha256(PDF).hexdigest()
    doc = conn.execute("SELECT * FROM raw_documents").fetchone()
    assert bytes(doc["content"]) == PDF and doc["content_type"] == "application/pdf"
    assert fetches(conn, run)[sid]["http_status"] == 200


def test_pdf_source_serving_html_is_an_error(conn, site, client):
    site.serve("/terms.pdf", "<html>moved</html>")
    sid = add_source(conn, site.url("/terms.pdf"), source_type="issuer_document", fmt="pdf")
    run = new_run(conn)
    r = go(conn, run, client)
    assert r.errors == 1 and not r.changed
    f = fetches(conn, run)[sid]
    assert f["outcome"] == "error" and "expected a PDF" in f["error"]


def test_failed_source_recorded_and_does_not_stop_others(conn, site, client):
    site.serve("/ok", BODY)
    bad = add_source(conn, site.url("/gone"))
    good = add_source(conn, site.url("/ok"))
    run = new_run(conn)
    r = go(conn, run, client)
    assert (r.errors, len(r.changed)) == (1, 1)
    f = fetches(conn, run)
    assert f[bad]["outcome"] == "error" and f[bad]["http_status"] == 404
    assert f[good]["outcome"] == "new"
    # A failure must not mark the source fetched, so tomorrow retries it.
    assert source(conn, bad)["last_fetched_at"] is None


def test_server_error_retried_within_a_fetch(conn, site, client):
    route = site.serve("/flaky", BODY, fail_first=[503])
    add_source(conn, site.url("/flaky"))
    r = go(conn, new_run(conn), client)
    assert len(r.changed) == 1 and route.hits == 2


def test_tier4_is_a_signal_only(conn, site, client):
    site.serve("/forum", BODY)
    sid = add_source(conn, site.url("/forum"), source_type="community")
    run = new_run(conn)
    r = go(conn, run, client)
    assert (r.signals, r.changed) == (1, [])
    stored = bytes(conn.execute("SELECT content FROM raw_documents").fetchone()["content"]).decode()
    assert "Lounge access" not in stored and site.url("/forum") in stored
    assert fetches(conn, run)[sid]["outcome"] == "new"
    assert source(conn, sid)["last_changed_at"] == NOW
    # same content again: no signal
    r2 = go(conn, new_run(conn, date(2026, 12, 25)), client, now=NOW + timedelta(days=1))
    assert (r2.signals, r2.unchanged) == (0, 1)


def test_cadence_and_inactive(conn, site, client):
    for p in ("/d", "/w", "/m", "/off", "/never"):
        site.serve(p, BODY)
    recent = NOW - timedelta(hours=20)
    d = add_source(
        conn, site.url("/d"), cadence="daily", last_fetched_at=NOW - timedelta(days=1, minutes=-5)
    )
    w = add_source(conn, site.url("/w"), cadence="weekly", last_fetched_at=NOW - timedelta(days=3))
    m = add_source(
        conn, site.url("/m"), cadence="monthly", last_fetched_at=NOW - timedelta(days=31)
    )
    off = add_source(conn, site.url("/off"), active=False)
    never = add_source(conn, site.url("/never"), cadence="monthly")
    recent_d = add_source(conn, site.url("/d") + "?x=1", cadence="daily", last_fetched_at=recent)
    run = new_run(conn)
    r = go(conn, run, client)
    f = fetches(conn, run)
    assert f[d]["outcome"] == "new"  # a few minutes inside the grace window still counts as due
    assert f[w]["outcome"] == "skipped" and f[recent_d]["outcome"] == "skipped"
    assert f[m]["outcome"] == "new" and f[never]["outcome"] == "new"
    assert f[off]["outcome"] == "skipped"
    assert (r.skipped, len(r.changed)) == (3, 3)
    # skipped sources are not requested at all
    assert [p for p, _ in site.requests if p == "/w"] == []


def test_is_due_boundaries():
    assert is_due(None, "monthly", NOW)
    assert is_due(NOW - timedelta(days=7), "weekly", NOW)
    assert not is_due(NOW - timedelta(days=6, hours=20), "weekly", NOW)


def test_rerun_same_night_is_idempotent(conn, site, client):
    site.serve("/a", BODY)
    site.serve("/b", BODY.replace("Example", "Other"))
    ok_a = add_source(conn, site.url("/a"))
    bad = add_source(conn, site.url("/zzz"))
    run = new_run(conn)
    r1 = go(conn, run, client)
    assert (len(r1.changed), r1.errors) == (1, 1)
    # the broken source gets fixed; the second pass retries only it
    site.serve("/zzz", BODY.replace("Example", "Third"))
    hits_a = len([p for p, _ in site.requests if p == "/a"])
    r2 = go(conn, run, client)
    assert len([p for p, _ in site.requests if p == "/a"]) == hits_a
    assert sorted(c.source_id for c in r2.changed) == sorted([ok_a, bad])
    assert r2.errors == 0
    assert conn.execute("SELECT count(*) AS n FROM source_fetches").fetchone()["n"] == 2


class FakeRenderer:
    def __init__(self, html: str | None = None, error: str | None = None):
        self.html, self.error, self.calls = html, error, []

    def render(self, url):
        self.calls.append(url)
        if self.error:
            raise FetchError(self.error)
        return self.html


SHELL = "<html><body><div id='app'></div><script>boot()</script></body></html>"


def test_js_shell_falls_back_to_renderer(conn, site, client):
    site.serve("/spa", SHELL)
    add_source(conn, site.url("/spa"))
    rend = FakeRenderer(BODY)
    r = go(conn, new_run(conn), client, renderer=rend)
    assert len(r.changed) == 1 and rend.calls == [site.url("/spa")]
    doc = conn.execute("SELECT * FROM raw_documents").fetchone()
    # the rendered HTML is what is stored, under the hash of those bytes
    assert bytes(doc["content"]) == BODY.encode() and doc["sha256"] == r.changed[0].sha256
    assert doc["sha256"] == hashlib.sha256(BODY.encode()).hexdigest()


def test_renderer_not_used_for_rich_pages_and_failure_leaves_a_shell(conn, site, client):
    site.serve("/rich", BODY)
    site.serve("/spa", "<html><body><p>Offer closed for now.</p></body></html>")
    add_source(conn, site.url("/rich"))
    spa = add_source(conn, site.url("/spa"))
    rend = FakeRenderer(error="browser crashed")
    run = new_run(conn)
    r = go(conn, run, client, renderer=rend)
    assert rend.calls == [site.url("/spa")]
    assert (len(r.changed), r.errors, r.needs_render) == (1, 0, 1)
    assert fetches(conn, run)[spa]["outcome"] == "skipped"
    assert source(conn, spa)["fetch_state"] == "needs_render"


def test_rendered_page_that_is_still_thin_needs_render(conn, site, client):
    site.serve("/spa", SHELL)
    sid = add_source(conn, site.url("/spa"))
    r = go(conn, new_run(conn), client, renderer=FakeRenderer("<html><body>Loading</body></html>"))
    assert (r.needs_render, r.changed) == (1, [])
    assert source(conn, sid)["fetch_state"] == "needs_render"


@pytest.mark.parametrize(
    "page",
    [
        SHELL,
        "<html><body><script>x()</script></body></html>",
        "<html><body><p>Closed for maintenance.</p></body></html>",
    ],
)
def test_script_shell_needs_render_and_is_not_sent_on(conn, site, client, monkeypatch, page):
    """Under 200 characters of text: fetch_state 'needs_render', nothing stored,
    nothing for the model (server-interfaces.md 4.4)."""
    monkeypatch.delenv("SCRAPER_ENABLE_PLAYWRIGHT", raising=False)
    site.serve("/spa", page)
    sid = add_source(conn, site.url("/spa"))
    run = new_run(conn)
    r = go(conn, run, client)
    assert (r.changed, r.signals, r.errors, r.skipped, r.needs_render) == ([], 0, 0, 1, 1)
    assert conn.execute("SELECT count(*) AS n FROM raw_documents").fetchone()["n"] == 0
    f = fetches(conn, run)[sid]
    assert (f["outcome"], f["http_status"], f["document_sha256"]) == ("skipped", 200, None)
    s = source(conn, sid)
    assert s["fetch_state"] == "needs_render" and s["active"] and s["last_sha256"] is None
    assert s["last_fetched_at"] == NOW  # it follows its cadence like any fetched page

    # A second pass the same night asks for nothing and reports the same.
    hits = len(site.requests)
    again = go(conn, run, client)
    assert len(site.requests) == hits and (again.skipped, again.needs_render) == (1, 1)

    # The site starts serving real text: the state clears and the page goes on.
    site.serve("/spa", BODY)
    later = go(conn, new_run(conn, date(2026, 12, 25)), client, now=NOW + timedelta(days=1))
    assert [c.source_id for c in later.changed] == [sid] and later.needs_render == 0
    assert source(conn, sid)["fetch_state"] == "ok"
