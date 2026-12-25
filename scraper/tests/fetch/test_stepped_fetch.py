"""The stepped fetch: our own request, then ScrapingBee without and with JavaScript
(server-interfaces.md 4.4, "Stepped fetch"). ScrapingBee is faked: its host answers from
a mock transport, and nothing here can reach the real one. Banks are invented."""

from __future__ import annotations

import dataclasses
import json
import logging
from datetime import timedelta

import httpx
import pytest

from scraper.core.config import Settings
from scraper.fetch import failed_sources
from scraper.fetch.challenge import challenge_in
from scraper.fetch.http import FetchError
from scraper.fetch.scrapingbee import STEPS, ScrapingBee, ServiceError
from scraper.fetch.stage import WAITING_PAID_PER_ISSUER
from tests.fetch.test_politeness import (  # noqa: F401
    MR,
    NW,
    TW,
    Web,
    fetches,
    names,
    new_run,
    night,
    page,
    redirect,
    source,
)
from tests.fetch.test_politeness import add_source as plain_source
from tests.fetch.test_politeness import go as plain_go

pytestmark = pytest.mark.db

KEY = "bee-key-NEVER-PRINT-ME"
BASE = "https://bee.test/api/v1"
SETTINGS = Settings(
    database_url="postgres://unused",
    openrouter_api_key="",
    scrapingbee_api_key=KEY,
    scrapingbee_base_url=BASE,
    sitemap_max_requests=0,
)
PLAIN, JS = (s.name for s in STEPS)
SHELL = "<html><body><div id='root'></div><script src='/app.js'></script></body></html>"
CLOUDFLARE = (
    "<html><head><title>Just a moment...</title></head><body>Checking your browser</body></html>"
)
CARD = page("Northwind Azure Card")
PDF = b"%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n"


def ok(body: str | bytes = CARD, *, cost: int | None = None, final: str | None = None, **headers):
    """A page ScrapingBee read. `cost` None: the step's own; `final` None: the URL asked."""

    def answer(url: str, js: bool) -> httpx.Response:
        content = body.encode() if isinstance(body, str) else body
        kind = "application/pdf" if content.startswith(b"%PDF") else "text/html"
        return httpx.Response(
            200,
            content=content,
            headers={
                "content-type": kind,
                "Spb-Cost": str((5 if js else 1) if cost is None else cost),
                "Spb-Resolved-Url": final or url,
                **headers,
            },
        )

    return answer


def refused(status: int = 403) -> httpx.Response:
    return httpx.Response(
        500, json={"error": "blocked"}, headers={"Spb-Initial-Status-Code": str(status)}
    )


class Bee:
    """A ScrapingBee account. `pages` maps (path, with JavaScript?) to an answer: a
    response, an exception, or a function of the URL and the flag."""

    def __init__(self, pages=None, *, left: int | None = 1000, usage: int = 200) -> None:
        self.pages = dict(pages or {})
        self.left, self.usage = left, usage
        self.log: list[tuple[str, bool]] = []
        self.usage_calls = 0
        self.requests: list[httpx.Request] = []
        self.client = httpx.Client(transport=httpx.MockTransport(self._handle))

    def _handle(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        assert request.url.host == "bee.test"
        assert request.headers["authorization"] == f"Bearer {KEY}"
        if request.url.path.endswith("/usage"):
            self.usage_calls += 1
            if self.usage != 200:
                return httpx.Response(self.usage, text="no")
            return httpx.Response(200, json={"max_api_credit": self.left, "used_api_credit": 0})
        asked = dict(request.url.params)
        assert set(asked) == {"url", "render_js"} and asked["render_js"] in ("true", "false")
        js = asked["render_js"] == "true"
        path = httpx.URL(asked["url"]).path
        self.log.append((path, js))
        answer = self.pages[(path, js)]
        if isinstance(answer, list):
            answer = answer.pop(0)
        if isinstance(answer, Exception):
            raise answer
        return answer if isinstance(answer, httpx.Response) else answer(asked["url"], js)


def issuer(conn, iid: str, host: str) -> None:
    conn.execute(
        "INSERT INTO issuers (id, name, short_name, domains) VALUES (%s, %s, %s, %s)"
        " ON CONFLICT DO NOTHING",
        (iid, iid.title(), iid.title(), [host]),
    )


def add(conn, path: str, host: str = NW, **cols) -> int:
    iid = host.split(".")[0]
    issuer(conn, iid, host)
    return plain_source(conn, f"https://{host}{path}", issuer_id=iid, **cols)


def go(conn, n: int, web: Web, bee: Bee | None, **kw):
    run, now = night(conn, n)
    kw.setdefault("settings", SETTINGS)
    client = bee.client if bee is not None else None
    result = plain_go(conn, run, web, now, scrapingbee=client, **kw)
    return result, fetches(conn, run)


def spent(conn) -> int:
    n = conn.execute("SELECT sum(scrapingbee_credits) AS n FROM pipeline_runs").fetchone()["n"]
    conn.commit()
    return n


# -- what escalates ----------------------------------------------------------


@pytest.mark.parametrize(
    "answer",
    [
        401, 403, 407, 429, 500, 503,
        httpx.ConnectError("tls: handshake failure"),
        httpx.ReadTimeout("slow"),
        CLOUDFLARE,
        "",
        redirect("https://elsewhere.test/captcha"),
    ],
)  # fmt: skip
def test_a_page_that_is_kept_from_us_goes_to_the_plain_step(conn, answer):
    web, bee = Web({(NW, "/c"): answer}), Bee({("/c", False): ok()})
    sid = add(conn, "/c")
    r, f = go(conn, 0, web, bee)
    assert ([c.source_id for c in r.changed], r.errors) == ([sid], 0)
    assert bee.log == [("/c", False)]
    assert (f[sid]["outcome"], f[sid]["http_status"], f[sid]["fetch_step"]) == ("new", 200, PLAIN)
    s = source(conn, sid)
    assert (s["fetch_step"], s["fetch_state"], s["consecutive_errors"]) == (PLAIN, "ok", 0)
    body = conn.execute("SELECT content FROM raw_documents").fetchone()["content"]
    conn.commit()
    assert bytes(body) == CARD.encode()  # stored as any fetch is
    assert r.scrapingbee == {
        "requests": 1, "credits": 1, "credits_by_step": {PLAIN: 1}, "rescued": {PLAIN: 1},
        "unserved": 0, "night_credits": 1, "credits_left": 999, "stopped": None,
    }  # fmt: skip
    assert spent(conn) == 1


@pytest.mark.parametrize("answer", [404, 410, 400, 406])
def test_a_page_that_is_gone_costs_nothing(conn, answer):
    web, bee = Web({(NW, "/c"): answer}), Bee()
    sid = add(conn, "/c")
    r, f = go(conn, 0, web, bee)
    assert bee.requests == [] and r.errors == 1  # not even the account is asked about
    assert (f[sid]["error"], f[sid]["fetch_step"]) == (f"HTTP {answer}", "direct")


def test_a_page_that_answers_us_costs_nothing(conn):
    web, bee = Web({(NW, "/c"): CARD}), Bee()
    sid = add(conn, "/c")
    r, f = go(conn, 0, web, bee)
    assert bee.requests == [] and len(r.changed) == 1 and f[sid]["fetch_step"] == "direct"
    r, _ = go(conn, 1, web, bee)
    assert bee.requests == [] and r.unchanged == 1


def test_a_script_shell_skips_the_plain_step(conn):
    web, bee = Web({(NW, "/c"): SHELL}), Bee({("/c", True): ok()})
    sid = add(conn, "/c")
    r, f = go(conn, 0, web, bee)
    assert bee.log == [("/c", True)] and len(r.changed) == 1 and r.needs_render == 0
    assert (f[sid]["fetch_step"], r.scrapingbee["credits_by_step"]) == (JS, {JS: 5})


@pytest.mark.parametrize("plain", [refused(), ok(CLOUDFLARE), ok(SHELL), httpx.ReadTimeout("")])
def test_the_script_step_comes_after_a_plain_one_that_failed(conn, plain):
    web, bee = Web({(NW, "/c"): 403}), Bee({("/c", False): plain, ("/c", True): ok()})
    sid = add(conn, "/c")
    r, f = go(conn, 0, web, bee)
    assert bee.log == [("/c", False), ("/c", True)]
    assert f[sid]["fetch_step"] == JS and r.scrapingbee["rescued"] == {JS: 1}


def test_only_when_every_step_fails_is_it_a_failed_fetch(conn):
    web = Web({(NW, "/c"): 403})
    bee = Bee({("/c", False): refused(), ("/c", True): refused(429)})
    sid = add(conn, "/c")
    r, f = go(conn, 0, web, bee)
    assert (r.errors, r.scrapingbee["credits"], spent(conn)) == (1, 0, 0)
    assert f[sid]["error"] == f"HTTP 403; {PLAIN}: HTTP 403; {JS}: HTTP 429"
    assert (f[sid]["http_status"], f[sid]["fetch_step"]) == (403, JS)
    s = source(conn, sid)
    # Refusals cost nothing, so it is tried again tomorrow, as today.
    assert (s["consecutive_errors"], s["next_fetch_after"], s["fetch_step"]) == (1, None, "direct")
    go(conn, 0, web, bee)  # but not twice in one night
    assert len(bee.log) == 2


def test_a_failure_that_was_paid_for_waits_a_week(conn):
    web = Web({(NW, "/c"): 403})
    bee = Bee({("/c", False): ok(CLOUDFLARE), ("/c", True): ok(CLOUDFLARE)})
    sid = add(conn, "/c")
    r, _ = go(conn, 0, web, bee)
    assert (r.errors, spent(conn)) == (1, 6)
    _, now = night(conn, 0)
    assert source(conn, sid)["next_fetch_after"] == now + timedelta(days=7, hours=-1)
    go(conn, 6, web, bee)
    assert spent(conn) == 6
    go(conn, 7, web, bee)
    assert spent(conn) == 12


def test_a_shell_even_with_scripts_needs_render(conn):
    web, bee = Web({(NW, "/c"): 403}), Bee({("/c", False): ok(SHELL), ("/c", True): ok(SHELL)})
    sid = add(conn, "/c")
    r, f = go(conn, 0, web, bee)
    assert (r.needs_render, r.errors, f[sid]["outcome"]) == (1, 0, "skipped")
    s = source(conn, sid)
    assert s["fetch_state"] == "needs_render" and s["next_fetch_after"] is not None


def test_gone_according_to_scrapingbee_ends_the_climb(conn):
    gone = httpx.Response(404, headers={"Spb-Cost": "1"})
    web, bee = Web({(NW, "/c"): 403}), Bee({("/c", False): gone})
    sid = add(conn, "/c")
    r, f = go(conn, 0, web, bee)
    assert bee.log == [("/c", False)] and r.scrapingbee["credits"] == 1
    assert (f[sid]["http_status"], f[sid]["error"]) == (404, f"HTTP 403; {PLAIN}: HTTP 404")


def test_a_pdf_is_never_rendered(conn):
    web = Web({(NW, "/a.pdf"): 403, (TW, "/b.pdf"): 403})
    bee = Bee({("/a.pdf", False): ok(PDF), ("/b.pdf", False): refused()})
    cols = {"tier": 1, "source_type": "issuer_document", "format": "pdf"}
    a, b = add(conn, "/a.pdf", **cols), add(conn, "/b.pdf", TW, **cols)
    r, f = go(conn, 0, web, bee)
    assert [c.source_id for c in r.changed] == [a] and f[b]["outcome"] == "error"
    assert all(not js for _, js in bee.log)


@pytest.mark.parametrize(
    "answer", [ok(final="https://evil.test/c"), ok(final="http://127.0.0.1/c"), ok(final="nope")]
)
def test_a_page_from_another_site_is_refused(conn, answer):
    web, bee = Web({(NW, "/c"): 403}), Bee({("/c", False): answer, ("/c", True): answer})
    add(conn, "/c")
    r, _ = go(conn, 0, web, bee)
    assert (r.changed, r.errors) == ([], 1)
    assert conn.execute("SELECT count(*) AS n FROM raw_documents").fetchone()["n"] == 0
    conn.commit()


def test_only_banks_pages_are_sent(conn):
    web, bee = Web({(NW, "/lounges"): 403}), Bee()
    plain_source(conn, f"https://{NW}/lounges", tier=3, source_type="lounge_programme_page")
    r, _ = go(conn, 0, web, bee)
    assert r.errors == 1 and bee.requests == []


def test_a_host_that_stops_us_does_not_stop_the_rest_of_its_pages(conn):
    paths = [f"/c{i}" for i in range(5)]
    web = Web({(NW, p): 403 for p in paths})
    bee = Bee({(p, False): ok(page(f"Card {p}")) for p in paths})
    for p in paths:
        add(conn, p)
    r, _ = go(conn, 0, web, bee)
    assert len(r.changed) == 5 and len(web.paths(NW)) == 3  # held after three refusals


# -- robots.txt --------------------------------------------------------------


def test_obeying_robots_no_step_runs_for_a_forbidden_page(conn):
    web = Web({(NW, "/robots.txt"): "User-agent: *\nDisallow: /no\n", (NW, "/yes"): 403})
    bee = Bee({("/yes", False): ok(final=f"https://{NW}/no/moved")})
    no, yes = add(conn, "/no"), add(conn, "/yes")
    r, _ = go(conn, 0, web, bee, obey_robots=True)
    assert bee.log == [("/yes", False)] and r.changed == [] and r.disallowed == 2
    assert {source(conn, s)["fetch_state"] for s in (no, yes)} == {"disallowed"}


def test_obeying_robots_an_unreadable_one_holds_every_step(conn):
    web, bee = Web({(NW, "/robots.txt"): 503}), Bee()
    add(conn, "/c")
    r, _ = go(conn, 0, web, bee, obey_robots=True)
    assert r.skipped == 1 and bee.requests == []


# -- credits -----------------------------------------------------------------


def refusing(n: int) -> tuple[Web, Bee, list[tuple[str, str]]]:
    """n banks' pages that refuse us and that the plain step reads."""
    where = [(f"bank{i}.test", f"/c{i}") for i in range(n)]
    web = Web({(h, p): 403 for h, p in where})
    return web, Bee({(p, False): ok(page(f"Card {p}")) for _, p in where}), where


def test_no_cap_by_default_every_failing_page_gets_its_climb(conn):
    web, bee, where = refusing(70)
    for h, p in where:
        add(conn, p, h)
    r, _ = go(conn, 0, web, bee)
    assert len(r.changed) == 70 and r.scrapingbee["credits_left"] == 930
    assert bee.usage_calls == 1


def test_a_nightly_cap_is_kept_over_two_passes_and_fails_nothing(conn):
    web, bee, where = refusing(5)
    ids = [add(conn, p, h) for h, p in where]
    capped = dataclasses.replace(SETTINGS, scrapingbee_max_credits=3)
    r, f = go(conn, 0, web, bee, settings=capped)
    assert (len(r.changed), r.errors, r.partial_reason) == (3, 2, None)
    assert r.scrapingbee["unserved"] == 2 and "MAX_CREDITS" in r.scrapingbee["stopped"]
    left = [i for i in ids if f[i]["outcome"] == "error"]
    assert {f[i]["error"] for i in left} == {"HTTP 403"}  # as without ScrapingBee
    late = add(conn, "/late", MR)
    web.routes[(MR, "/late")] = 403
    r, _ = go(conn, 0, web, bee, settings=capped)
    assert spent(conn) == 3 and source(conn, late)["consecutive_errors"] == 1
    # The next night starts from nothing spent.
    r, _ = go(conn, 1, web, bee, settings=capped)
    assert r.scrapingbee["credits"] == 2


def waiting_cards(conn, n: int, lifecycle: str = "candidate") -> tuple[Web, Bee, list[int]]:
    """n cards of one refusing bank with a page each, which the plain step reads."""
    issuer(conn, "northwind", NW)
    ids = []
    for i in range(n):
        conn.execute(
            "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network,"
            " lifecycle) VALUES (%(c)s, 'northwind', %(c)s, %(c)s, 'credit', 'visa', %(l)s)",
            {"c": f"w{i}", "l": lifecycle},
        )
        ids.append(add(conn, f"/w{i}", role="product", card_product_id=f"w{i}", priority=900))
    paths = [f"/w{i}" for i in range(n)]
    web = Web({(NW, p): 403 for p in paths})
    return web, Bee({(p, False): ok(page(f"Card {p}")) for p in paths}), ids


def test_pages_of_unconfirmed_cards_are_bought_last_and_a_few_a_night(conn):
    """P63: credits go to every other page first; what is left out has not failed."""
    n = WAITING_PAID_PER_ISSUER + 2
    web, bee, ids = waiting_cards(conn, n)
    for path, role in (("/list", "index"), ("/other", "document"), ("/map", "sitemap")):
        web.routes[(NW, path)] = 403
        bee.pages[(path, False)] = ok(page(f"Page {path}"))
        extra = (
            {"sitemap_url": f"https://{NW}/s.xml", "origin": "discovered"}
            if role == "sitemap"
            else {}
        )
        add(conn, path, role=role, **extra)
    r, f = go(conn, 0, web, bee)
    assert [p for p, _ in bee.log[:3]] == ["/list", "/other", "/map"]
    assert len(bee.log) == 3 + WAITING_PAID_PER_ISSUER
    assert (r.waiting_pages_left, r.errors, r.partial_reason, r.budget_reached) == (
        2,
        0,
        None,
        None,
    )
    left = [i for i in ids if i not in f]
    assert len(left) == 2 and all(source(conn, i)["consecutive_errors"] == 0 for i in left)
    # A second pass of the night buys no more of them; the next night takes the rest.
    go(conn, 0, web, bee)
    assert len(bee.log) == 3 + WAITING_PAID_PER_ISSUER
    go(conn, 1, web, bee)
    assert len(bee.log) == 3 + n


def test_the_page_of_an_unconfirmed_card_is_bought_once(conn):
    web, bee, (src,) = waiting_cards(conn, 1)
    go(conn, 0, web, bee)
    go(conn, 40, web, bee)
    assert spent(conn) == 1
    conn.execute("UPDATE card_products SET lifecycle = 'listed'")
    conn.commit()
    go(conn, 80, web, bee)
    assert spent(conn) == 2 and source(conn, src)["consecutive_errors"] == 0


def test_without_credits_the_page_of_an_unconfirmed_card_has_not_failed(conn):
    web, bee, (src,) = waiting_cards(conn, 1)
    bee.left = 0
    for n in range(7):
        r, f = go(conn, n, web, bee)
        assert (r.waiting_pages_left, r.errors) == (1, 0) and src not in f
    assert source(conn, src)["fetch_state"] == "ok"


def test_retry_failed_takes_unconfirmed_cards_too_whatever_their_number(conn):
    n = WAITING_PAID_PER_ISSUER + 3
    web, bee, _ = waiting_cards(conn, n)
    conn.execute(
        "UPDATE sources SET consecutive_errors = 6, fetch_state = 'blocked', active = false"
    )
    conn.commit()
    r, _ = go(conn, 0, web, bee, retry_failed=True)
    assert len(r.changed) == n and r.waiting_pages_left == 0


def test_an_account_with_too_little_left_buys_only_what_it_can(conn):
    web = Web({(NW, "/shell"): SHELL, (TW, "/c"): 403})
    bee = Bee({("/c", False): ok()}, left=3)
    shell = add(conn, "/shell", priority=9)
    add(conn, "/c", TW)
    r, f = go(conn, 0, web, bee)
    assert f[shell]["http_status"] == 200 and r.needs_render == 1 and len(r.changed) == 1
    assert "no credits left" in r.scrapingbee["stopped"] and r.scrapingbee["unserved"] == 1


def test_running_out_mid_run_stops_scrapingbee_and_nothing_else(conn):
    """The account could not be read, so ScrapingBee's own 401 says it is empty."""
    web, bee, where = refusing(4)
    bee.usage = 500
    bee.pages[(where[1][1], False)] = httpx.Response(401, json={"error": "no more credit"})
    for h, p in where:
        add(conn, p, h)
    web.routes[(MR, "/fine")] = page("Meridian Card")
    add(conn, "/fine", MR)
    r, _ = go(conn, 0, web, bee)
    assert (len(bee.log), len(r.changed), r.errors) == (2, 2, 3)
    assert r.scrapingbee["credits_left"] is None and r.scrapingbee["unserved"] == 3
    assert "no credits" in r.scrapingbee["stopped"] and r.partial_reason is None


def test_a_wrong_key_is_noticed_before_any_page(conn):
    web, bee, where = refusing(2)
    bee.usage = 401
    for h, p in where:
        add(conn, p, h)
    r, _ = go(conn, 0, web, bee)
    assert bee.log == [] and bee.usage_calls == 1 and r.errors == 2
    assert r.scrapingbee["stopped"] == "the key was refused"


def test_without_a_key_nothing_changes(conn):
    web, bee = Web({(NW, "/c"): 403, (TW, "/s"): SHELL}), Bee()
    c, s = add(conn, "/c"), add(conn, "/s", TW)
    r, f = go(conn, 0, web, bee, settings=dataclasses.replace(SETTINGS, scrapingbee_api_key=""))
    assert bee.requests == [] and r.scrapingbee is None
    assert f[c]["error"] == "HTTP 403" and source(conn, s)["fetch_state"] == "needs_render"


# -- ScrapingBee's own trouble -----------------------------------------------


def bare(bee: Bee, **kw) -> ScrapingBee:
    return ScrapingBee(bee.client, key=KEY, base_url=BASE, sleep=lambda s: None, **kw)


@pytest.mark.parametrize(
    ("answer", "cost", "error"),
    [
        (httpx.Response(400), 0, ServiceError),
        (httpx.Response(403), 0, ServiceError),
        (httpx.Response(500), 0, FetchError),
        (httpx.Response(413), 1, FetchError),
        (httpx.Response(404), 1, FetchError),  # billed though it states no cost
        (httpx.Response(404, headers={"Spb-Cost": "0"}), 0, FetchError),
        (httpx.ConnectError("x"), 0, ServiceError),
        (httpx.ReadTimeout("x"), 1, FetchError),  # may have been read, so it counts
        (httpx.ReadError("x"), 1, ServiceError),
    ],
)
def test_what_each_answer_costs(answer, cost, error):
    b = bare(Bee({("/c", False): answer}))
    with pytest.raises(error):
        b.get(STEPS[0], f"https://{NW}/c", [NW])
    assert b.stats.credits == cost


def test_too_many_at_once_is_asked_again_once():
    busy = httpx.Response(429, headers={"Retry-After": "7"})
    bee, naps = Bee({("/c", False): [busy, ok()]}), []
    b = bare(bee)
    b._sleep = naps.append
    assert b.get(STEPS[0], f"https://{NW}/c", [NW]).status == 200
    assert naps == [7.0] and b.stats.credits == 1
    bee.pages[("/c", False)] = [busy, busy]
    with pytest.raises(ServiceError):
        b.get(STEPS[0], f"https://{NW}/c", [NW])


def test_three_troubles_in_a_row_leave_it_alone_for_the_night(conn):
    web, bee, where = refusing(6)
    for _, p in where:
        bee.pages[(p, False)] = httpx.ConnectError("down")
    for h, p in where:
        add(conn, p, h)
    r, f = go(conn, 0, web, bee)
    assert len(bee.log) == 3 and r.errors == 6 and r.scrapingbee["credits"] == 0
    assert {row["http_status"] for row in f.values()} == {403}  # the bank's answer stands


def test_the_key_is_nowhere_but_in_the_header(conn, caplog):
    caplog.set_level(logging.DEBUG)
    web = Web({(NW, "/a"): 403, (TW, "/b"): 403, (MR, "/c"): 403})
    leak = httpx.Response(500, text=f"bad key {KEY}")
    bee = Bee({("/a", False): leak, ("/a", True): httpx.ReadTimeout(f"Bearer {KEY}"),
               ("/b", False): httpx.Response(401, text=KEY), ("/c", False): ok()})  # fmt: skip
    for p, h in (("/a", NW), ("/b", TW), ("/c", MR)):
        add(conn, p, h)
    r, f = go(conn, 0, web, bee)
    assert KEY not in caplog.text and KEY not in json.dumps(r.scrapingbee)
    assert all(KEY not in (row["error"] or "") for row in f.values())
    assert all(KEY not in str(q.url) for q in bee.requests)
    assert KEY not in repr(SETTINGS)
    for q in bee.requests:
        assert "cookie" not in q.headers and not any(h.startswith("spb-") for h in q.headers)


# -- the step that worked ----------------------------------------------------


def test_the_step_that_worked_is_where_the_next_climb_starts(conn):
    web = Web({(NW, "/c"): 403})
    bee = Bee({("/c", False): ok(CLOUDFLARE), ("/c", True): ok()})
    sid = add(conn, "/c")  # cadence daily
    go(conn, 0, web, bee)
    assert spent(conn) == 6
    for n in range(1, 7):
        go(conn, n, web, bee)  # a page that costs credits is bought once a week
    assert spent(conn) == 6 and len(web.paths(NW)) == 1
    r, _ = go(conn, 7, web, bee)  # the free request first, then straight to the step
    assert r.unchanged == 1 and len(web.paths(NW)) == 2 and spent(conn) == 11
    go(conn, 14, web, bee)
    go(conn, 21, web, bee)
    assert spent(conn) == 21
    go(conn, 28, web, bee)  # after four weeks the cheaper paid step has another chance
    assert spent(conn) == 27 and bee.log[-2:] == [("/c", False), ("/c", True)]
    # The bank stops refusing: from then on it costs nothing and has its own cadence again.
    web.routes[(NW, "/c")] = CARD
    go(conn, 35, web, bee)
    s = source(conn, sid)
    assert (s["fetch_step"], s["cheaper_tried_at"], spent(conn)) == ("direct", None, 27)
    r, _ = go(conn, 36, web, bee)
    assert r.unchanged == 1


def test_a_block_page_once_taken_for_a_shell_gets_the_plain_step(conn):
    web, bee = Web({(NW, "/c"): CLOUDFLARE}), Bee({("/c", False): ok()})
    sid = add(conn, "/c", fetch_state="needs_render")
    go(conn, 0, web, bee)
    assert bee.log == [("/c", False)] and source(conn, sid)["fetch_step"] == PLAIN


def test_a_source_switched_off_during_the_run_stays_off(conn):
    sid = add(conn, "/c")

    def answer(url, js):
        conn.execute("UPDATE sources SET active = false WHERE id = %s", (sid,))
        conn.commit()
        return ok()(url, js)

    r, _ = go(conn, 0, Web({(NW, "/c"): 403}), Bee({("/c", False): answer}))
    assert len(r.changed) == 1 and not source(conn, sid)["active"]


def test_a_rendered_page_is_read_as_utf8_whatever_its_meta_tag_says():
    body = '<html><head><meta charset="windows-1252"></head><body>₹499 a year</body></html>'
    bee = Bee({("/c", False): ok(body), ("/c", True): ok(body)})
    kinds = [bare(bee).get(step, f"https://{NW}/c", [NW]).content_type for step in STEPS]
    assert kinds == ["text/html", "text/html; charset=utf-8"]


# -- retry-failed ------------------------------------------------------------


def test_retry_failed_asks_once_for_every_page_that_failed(conn):
    web = Web({(NW, "/blocked"): 403, (TW, "/shell"): SHELL, (MR, "/held"): 403,
               ("gone.test", "/gone"): 404})  # fmt: skip
    bee = Bee({("/blocked", False): ok(page("A")), ("/shell", True): ok(page("B")),
               ("/held", False): refused(), ("/held", True): refused()})  # fmt: skip
    _, now = night(conn, 0)
    blocked = add(conn, "/blocked", active=False, fetch_state="blocked", consecutive_errors=6)
    shell = add(conn, "/shell", TW, fetch_state="needs_render", last_fetched_at=now)
    later = now + timedelta(days=5)
    held = add(conn, "/held", MR, consecutive_errors=3, next_fetch_after=later)
    gone = add(conn, "/gone", "gone.test", active=False, fetch_state="blocked",
               consecutive_errors=6)  # fmt: skip
    off = add(conn, "/off", active=False)
    fine = add(conn, "/fine", last_fetched_at=now)
    assert {s["id"] for s in failed_sources(conn)} == {blocked, shell, held, gone}

    go(conn, 0, Web(), None)  # the night has passed them all over already
    r, f = go(conn, 0, web, bee, retry_failed=True)
    assert sorted(c.source_id for c in r.changed) == [blocked, shell] and r.errors == 2
    for sid in (blocked, shell):
        s = source(conn, sid)
        assert (s["active"], s["fetch_state"], s["consecutive_errors"]) == (True, "ok", 0)
    s = source(conn, held)  # as it was: a try by hand is no step towards 'blocked'
    assert (s["consecutive_errors"], s["next_fetch_after"], s["active"]) == (3, later, True)
    s = source(conn, gone)
    assert (s["active"], s["fetch_state"], s["consecutive_errors"]) == (False, "blocked", 6)
    assert f[gone]["error"] == "HTTP 404"
    assert not source(conn, off)["active"] and f[fine]["outcome"] == "skipped"
    # What failed again is all that is left to retry.
    assert {s["id"] for s in failed_sources(conn)} == {held, gone}


def test_retry_failed_is_not_kept_from_a_page_by_a_cap(conn):
    paths = [f"/c{i}" for i in range(6)]
    web = Web({(NW, p): SHELL for p in paths})
    bee = Bee({(p, True): ok(page(p)) for p in paths})
    for p in paths:
        add(conn, p, fetch_state="needs_render")
    r, _ = go(conn, 0, web, bee, retry_failed=True, max_per_host=3)
    assert len(r.changed) == 6 and r.budget_reached is None
    assert len(web.log) == 3 and all(js for _, js in bee.log)


def test_a_page_switched_on_during_the_day_does_not_wait_for_the_night(conn):
    web = Web({(NW, "/c"): CARD})
    sid = add(conn, "/c", active=False)
    _, f = go(conn, 0, web, None)
    assert f[sid]["outcome"] == "skipped" and web.log == []
    conn.execute("UPDATE sources SET active = true WHERE id = %s", (sid,))
    conn.commit()
    r, f = go(conn, 0, web, None)
    assert [c.source_id for c in r.changed] == [sid] and f[sid]["outcome"] == "new"


# -- sitemaps ----------------------------------------------------------------


def test_a_refused_sitemap_is_read_without_javascript(conn):
    listed = f"https://{NW}/credit-cards/azure"
    xml = (
        '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">'
        f"<url><loc>{listed}</loc></url></urlset>"
    )
    issuer(conn, "northwind", NW)
    conn.execute(
        "UPDATE issuers SET website = %s, issuer_type = 'private' WHERE id = 'northwind'",
        (f"https://{NW}/",),
    )
    conn.commit()
    refusals = {(NW, p): 403 for p in ("/robots.txt", "/sitemap.xml", "/sitemap_index.xml")}
    settings = dataclasses.replace(SETTINGS, sitemap_max_requests=20)
    bee = Bee({("/sitemap.xml", False): ok(xml)})
    r, _ = go(conn, 0, Web(refusals), bee, settings=settings)
    assert (r.sitemaps_walked, r.sitemaps_failed, r.sitemap_pages_added) == (1, 0, 1)
    assert bee.log == [("/sitemap.xml", False)] and spent(conn) == 1


# -- block pages -------------------------------------------------------------


@pytest.mark.parametrize(
    ("html", "whose"),
    [
        (CLOUDFLARE, "Cloudflare"),
        ("<title>Access Denied</title><h1>Access Denied</h1>Reference #18.1", "access denied"),
        ("<title>Radware Captcha Page</title>", "Radware"),
        ("<html>Request unsuccessful. Incapsula incident ID: 1</html>", "Imperva"),
        ("<title>Request Rejected</title>The requested URL was rejected.", "F5"),
        ("<title>Cards</title><script src='https://cdn.perfdrive.com/a.js'></script>", None),
        ("<title>Access Denied cards explained</title>", None),
        ("<script>location='https://validate.perfdrive.com/abc?ssa=1'</script>", "Radware"),
        # Radware's script as an ordinary page of a protected site carries it.
        ("<title>Cards</title><script>ssConf('cu', 'validate.perfdrive.com, ssc')</script>", None),
    ],
)
def test_block_pages_are_known_by_their_marks(html, whose):
    assert challenge_in(html, "short") == whose
    assert challenge_in(html, "x" * 2000) is None  # a page that says much is a page
