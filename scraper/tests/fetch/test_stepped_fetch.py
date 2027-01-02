"""The stepped fetch: our own request, then ScrapingBee without and with JavaScript, then
both through its premium proxy
(server-interfaces.md 4.4, "Stepped fetch"). ScrapingBee is faked: its host answers from
a mock transport, and nothing here can reach the real one. Banks are invented."""

from __future__ import annotations

import dataclasses
import json
import logging
from datetime import date, timedelta

import httpx
import pytest

from scraper.core.config import Settings
from scraper.fetch import failed_sources
from scraper.fetch.challenge import challenge_in
from scraper.fetch.http import FetchError
from scraper.fetch.scrapingbee import STEPS, ScrapingBee, ServiceError
from scraper.fetch.stage import WAITING_PAID_PER_ISSUER, _paid_night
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
    scrapingbee_premium=False,  # on in the tests of the premium steps
    sitemap_max_requests=0,
)
PREMIUM = dataclasses.replace(SETTINGS, scrapingbee_premium=True)
PLAIN, JS, PLUS, PLUS_JS = (s.name for s in STEPS)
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
    """A ScrapingBee account. `pages` maps (path, with JavaScript?), or for the premium
    proxy (path, with JavaScript?, True), to an answer: a response, an exception, or a
    function of the URL and the flag. `log` holds the same keys."""

    def __init__(self, pages=None, *, left: int | None = 1000, usage: int = 200) -> None:
        self.pages = dict(pages or {})
        self.left, self.usage = left, usage
        self.log: list[tuple] = []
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
        premium = asked.pop("premium_proxy", None) == "true"
        assert asked.pop("country_code", None) == ("in" if premium else None)
        assert set(asked) == {"url", "render_js"} and asked["render_js"] in ("true", "false")
        js = asked["render_js"] == "true"
        path = httpx.URL(asked["url"]).path
        key = (path, js, True) if premium else (path, js)
        self.log.append(key)
        answer = self.pages[key]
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
    for n in range(14, 84, 7):
        go(conn, n, web, bee)
    assert spent(conn) == 61
    go(conn, 84, web, bee)  # after twelve weeks the cheaper paid step has another chance
    assert spent(conn) == 67 and bee.log[-2:] == [("/c", False), ("/c", True)]
    # The bank stops refusing: from then on it costs nothing and has its own cadence again.
    web.routes[(NW, "/c")] = CARD
    go(conn, 91, web, bee)
    s = source(conn, sid)
    assert (s["fetch_step"], s["cheaper_tried_at"], spent(conn)) == ("direct", None, 67)
    r, _ = go(conn, 92, web, bee)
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
    kinds = [bare(bee).get(step, f"https://{NW}/c", [NW]).content_type for step in STEPS[:2]]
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


# -- the premium steps -------------------------------------------------------


def test_the_steps_are_cheapest_first_and_never_stealth():
    assert [s.credits for s in STEPS] == [1, 5, 10, 25]
    assert not any("stealth_proxy" in s.params for s in STEPS)
    assert SETTINGS.scrapingbee_premium is False and Settings("x", "").scrapingbee_premium


def test_premium_comes_after_both_cheaper_steps_were_refused(conn):
    web = Web({(NW, "/c"): 403})
    unread = httpx.Response(500)  # ScrapingBee could not read it and does not say why
    bee = Bee({("/c", False): ok(CLOUDFLARE), ("/c", True): unread,
               ("/c", False, True): refused(), ("/c", True, True): ok(cost=25)})  # fmt: skip
    sid = add(conn, "/c")
    r, f = go(conn, 0, web, bee, settings=PREMIUM)
    assert bee.log == [("/c", False), ("/c", True), ("/c", False, True), ("/c", True, True)]
    assert r.scrapingbee["credits_by_step"] == {PLAIN: 1, PLUS_JS: 25}  # refusals are free
    assert (f[sid]["fetch_step"], r.scrapingbee["rescued"]) == (PLUS_JS, {PLUS_JS: 1})
    # Remembered: a week later the free request, then that step alone.
    go(conn, 7, web, bee, settings=PREMIUM)
    assert bee.log[4:] == [("/c", True, True)] and spent(conn) == 51
    # Every twelve weeks all of them.
    go(conn, 84, web, bee, settings=PREMIUM)
    assert len(bee.log) == 9


def test_a_page_costs_41_credits_at_most(conn):
    blocked = {k: ok(CLOUDFLARE, cost=s.credits) for k, s in zip(
        [("/c", False), ("/c", True), ("/c", False, True), ("/c", True, True)], STEPS, strict=True
    )}  # fmt: skip
    sid = add(conn, "/c")
    r, f = go(conn, 0, Web({(NW, "/c"): 403}), Bee(blocked), settings=PREMIUM)
    assert (spent(conn), r.errors, f[sid]["fetch_step"]) == (41, 1, PLUS_JS)


@pytest.mark.parametrize("js", [ok(SHELL), httpx.Response(404)])
def test_premium_is_not_bought_for_what_is_no_refusal(conn, js):
    bee = Bee({("/c", False): refused(), ("/c", True): js})
    add(conn, "/c")
    go(conn, 0, Web({(NW, "/c"): 403}), bee, settings=PREMIUM)
    assert bee.log == [("/c", False), ("/c", True)]


def test_a_page_that_needs_scripts_skips_premium_without_them(conn):
    bee = Bee({("/c", True): refused(), ("/c", True, True): ok(cost=25)})
    add(conn, "/c")
    r, _ = go(conn, 0, Web({(NW, "/c"): SHELL}), bee, settings=PREMIUM)
    assert bee.log == [("/c", True), ("/c", True, True)] and len(r.changed) == 1


def test_a_pdf_gets_premium_without_scripts_only(conn):
    bee = Bee({("/a.pdf", False): refused(), ("/a.pdf", False, True): refused()})
    add(conn, "/a.pdf", tier=1, source_type="issuer_document", format="pdf")
    go(conn, 0, Web({(NW, "/a.pdf"): 403}), bee, settings=PREMIUM)
    assert bee.log == [("/a.pdf", False), ("/a.pdf", False, True)]


def test_a_remembered_premium_step_is_no_first_try(conn):
    """Premium switched off, or a site that lets us in again but wants scripts run."""
    _, now = night(conn, 0)
    cols = {"fetch_step": PLUS_JS, "cheaper_tried_at": now, "last_fetched_at": now}
    add(conn, "/off", **cols)
    bee = Bee({("/off", False): ok()})
    go(conn, 7, Web({(NW, "/off"): 403}), bee)
    assert bee.log == [("/off", False)]
    add(conn, "/shell", TW, **cols)
    bee = Bee({("/shell", True): ok()})
    go(conn, 7, Web({(TW, "/shell"): SHELL}), bee, settings=PREMIUM)
    assert bee.log == [("/shell", True)]


def test_a_climb_cut_short_after_it_cost_something_waits_a_week(conn):
    """Else each night would pay for the cheap steps again and never reach the dear one."""
    capped = dataclasses.replace(PREMIUM, scrapingbee_max_credits=20)
    bee = Bee({("/c", False): ok(CLOUDFLARE), ("/c", True): ok(CLOUDFLARE),
               ("/c", False, True): ok(CLOUDFLARE, cost=10)})  # fmt: skip
    add(conn, "/c")
    for n in range(7):
        go(conn, n, Web({(NW, "/c"): 403}), bee, settings=capped)
    assert spent(conn) == 16


# -- one paid night a month ---------------------------------------------------

# Night 0 is 2026-12-24; the paid night is the 27th: nights 3, 34, 65, 93, 124 and 154.
MONTHLY = dataclasses.replace(PREMIUM, scrapingbee_monthday=27)


def test_on_the_other_nights_a_refused_page_waits_and_has_not_failed(conn):
    web = Web({(NW, "/c"): 403, (TW, "/s"): SHELL, (MR, "/fine"): CARD})
    bee = Bee({("/c", False): ok(), ("/s", True): ok()})
    c, s, fine = add(conn, "/c"), add(conn, "/s", TW), add(conn, "/fine", MR)
    r, f = go(conn, 0, web, bee, settings=MONTHLY)
    assert bee.requests == [] and r.scrapingbee is None
    assert [x.source_id for x in r.changed] == [fine]
    assert (r.errors, r.needs_render, r.paid_pages_left, r.partial_reason) == (0, 0, 2, None)
    for sid in (c, s):
        assert (f[sid]["outcome"], f[sid]["fetch_step"]) == ("skipped", "waits_paid")
        row = source(conn, sid)
        assert (row["consecutive_errors"], row["fetch_state"], row["last_fetched_at"]) == (
            0, "ok", None,
        )  # fmt: skip
    asked = len(web.log)
    r, _ = go(conn, 0, web, bee, settings=MONTHLY)  # a second pass of the night asks nothing
    assert len(web.log) == asked and r.paid_pages_left == 2
    r, _ = go(conn, 3, web, bee, settings=MONTHLY)
    assert {x.source_id for x in r.changed} >= {c, s} and r.paid_pages_left == 0


def test_a_month_of_direct_nights_blocks_nothing_and_asks_little(conn):
    web, bee = Web({(NW, "/c"): 403}), Bee()
    sid = add(conn, "/c")
    late = dataclasses.replace(MONTHLY, scrapingbee_monthday=23)  # night 30
    for n in range(30):
        r, _ = go(conn, n, web, bee, settings=late)
        assert r.paid_pages_left == 1
    row = source(conn, sid)
    assert (row["active"], row["fetch_state"], row["consecutive_errors"]) == (True, "ok", 0)
    assert len(web.paths(NW)) == 14 and bee.requests == []  # three nights of every seven
    bee.pages[("/c", False)] = ok()
    r, _ = go(conn, 30, web, bee, settings=late)
    assert len(r.changed) == 1


def test_a_page_our_own_request_reads_recovers_without_the_paid_night(conn):
    """Three bad nights of a site must not cost a month."""
    web, bee = Web({(NW, "/c"): CARD}), Bee()
    first = dataclasses.replace(MONTHLY, scrapingbee_monthday=23)  # night 30
    sid = add(conn, "/c")
    go(conn, 0, web, bee, settings=first)
    web.routes[(NW, "/c")] = 503
    for n in (1, 2, 3):
        go(conn, n, web, bee, settings=first)
    web.routes[(NW, "/c")] = CARD
    read = [n for n in range(4, 12) if go(conn, n, web, bee, settings=first)[0].unchanged]
    assert read == [8, 9, 10, 11] and source(conn, sid)["fetch_step"] == "direct"


def test_a_dead_link_still_fails_on_a_direct_night(conn):
    sid = add(conn, "/c")
    r, _ = go(conn, 0, Web({(NW, "/c"): 404}), Bee(), settings=MONTHLY)
    assert r.errors == 1 and source(conn, sid)["consecutive_errors"] == 1


@pytest.mark.parametrize("cadence", ["daily", "weekly", "monthly"])
def test_a_page_read_by_a_paid_step_is_bought_every_paid_night(conn, cadence):
    web, bee = Web({(NW, "/c"): 403}), Bee({("/c", False): ok()})
    sid = add(conn, "/c", cadence=cadence)
    run, now = night(conn, 3)
    late = now + timedelta(hours=9)  # the VM was off; the next one is on time again
    plain_go(conn, run, web, late, scrapingbee=bee.client, settings=MONTHLY)
    for n in range(4, 94):
        go(conn, n, web, bee, settings=MONTHLY)
    assert spent(conn) == 4 and len(web.paths(NW)) == 4  # nights 3, 34, 65 and 93
    assert source(conn, sid)["consecutive_errors"] == 0


def all_blocked(path: str = "/c") -> Bee:
    """Every step brings a block page, and every one is billed."""
    keys = [(path, False), (path, True), (path, False, True), (path, True, True)]
    return Bee(
        {k: ok(CLOUDFLARE, cost=s.credits) for k, s in zip(keys, STEPS, strict=True)}, left=9999
    )


def test_a_page_no_step_reads_is_tried_on_three_paid_nights(conn):
    web, bee = Web({(NW, "/c"): 403}), all_blocked()
    sid = add(conn, "/c")
    paid_on = []
    for n in range(3, 130):
        before = spent(conn) or 0
        go(conn, n, web, bee, settings=MONTHLY)
        if spent(conn) > before:
            paid_on.append(n)
    assert paid_on == [3, 34, 65] and spent(conn) == 3 * 41
    s = source(conn, sid)
    assert (s["active"], s["fetch_state"], s["consecutive_errors"]) == (False, "blocked", 6)
    go(conn, 130, web, bee, settings=MONTHLY, retry_failed=True)  # only the owner's word
    assert spent(conn) == 4 * 41 and not source(conn, sid)["active"]


def test_pages_that_fail_without_premium_count_once_a_month(conn):
    web, bee = Web({(NW, "/c"): 403}), all_blocked()
    cheap = dataclasses.replace(MONTHLY, scrapingbee_premium=False)
    sid = add(conn, "/c")
    for n in range(3, 160):
        go(conn, n, web, bee, settings=cheap)
    assert spent(conn) == 6 * 6 and not source(conn, sid)["active"]


def test_a_shell_that_was_paid_for_is_not_bought_for_ever(conn):
    web, bee = Web({(NW, "/c"): SHELL}), Bee({("/c", True): ok(SHELL)})
    sid = add(conn, "/c")
    for n in range(3, 160):
        go(conn, n, web, bee, settings=MONTHLY)
    assert spent(conn) == 6 * 5 and source(conn, sid)["fetch_state"] == "blocked"
    go(conn, 170, web, bee, settings=MONTHLY, retry_failed=True)
    go(conn, 185, web, bee, settings=MONTHLY)
    assert spent(conn) == 7 * 5 and not source(conn, sid)["active"]


def test_a_plain_no_through_premium_is_not_asked_again_with_scripts(conn):
    no = "<title>Access Denied</title>Reference #18"
    bee = Bee({("/c", False): ok(no), ("/c", True): ok(no), ("/c", False, True): ok(no, cost=10)})
    add(conn, "/c")
    go(conn, 0, Web({(NW, "/c"): 403}), bee, settings=PREMIUM)
    # Premium only once all three cheaper ways have failed, whatever they said.
    assert bee.log == [("/c", False), ("/c", True), ("/c", False, True)] and spent(conn) == 16


@pytest.mark.parametrize("status", [500, 502, 504])
def test_a_broken_site_gets_no_premium(conn, status):
    bee = Bee({("/c", False): refused(status), ("/c", True): refused(status)})
    add(conn, "/c")
    go(conn, 0, Web({(NW, "/c"): httpx.ConnectError("certificate")}), bee, settings=PREMIUM)
    assert bee.log == [("/c", False), ("/c", True)]


@pytest.mark.parametrize(
    "answer",
    [
        httpx.Response(401, text="no"),
        httpx.Response(403, json={"error": "premium_proxy is not part of your plan"}),
    ],
)
def test_an_account_without_premium_loses_only_premium(conn, answer):
    web = Web({(NW, "/a"): 403, (TW, "/b"): 403, (MR, "/c"): 403})
    bee = Bee({("/a", False): refused(), ("/a", True): refused(), ("/a", False, True): answer,
               ("/b", False): refused(), ("/b", True): refused(), ("/c", False): ok()})  # fmt: skip
    a, b, c = add(conn, "/a", priority=9), add(conn, "/b", TW), add(conn, "/c", MR)
    r, f = go(conn, 0, web, bee, settings=PREMIUM)
    assert [x.source_id for x in r.changed] == [c] and r.errors == 0
    assert sum(len(k) == 3 for k in bee.log) == 1  # asked once for the whole run
    assert "may not use the premium proxy" in r.scrapingbee["stopped"]
    for sid in (a, b):
        assert f[sid]["fetch_step"] == "waits_paid" and source(conn, sid)["consecutive_errors"] == 0


def premium_site(paths: list[str]) -> tuple[Web, Bee]:
    """Pages of one site that only premium reads, and whose block pages are billed."""
    web, bee = Web({(NW, p): 403 for p in paths}), Bee(left=9999)
    for p in paths:
        bee.pages |= {(p, False): ok(CLOUDFLARE), (p, True): ok(CLOUDFLARE),
                      (p, False, True): ok(page(p), cost=10)}  # fmt: skip
    return web, bee


def climb_of(path: str) -> list[tuple]:
    return [(path, False), (path, True), (path, False, True)]


def test_two_pages_that_agree_save_their_step_for_the_site(conn):
    paths = ["/c0", "/c1", "/c2"]
    web, bee = premium_site(paths)
    ids = [add(conn, p) for p in paths]
    go(conn, 3, web, bee, settings=MONTHLY)
    # One page is no proof for a site, two are. Our own request is made for each.
    assert bee.log == [*climb_of("/c0"), *climb_of("/c1"), ("/c2", False, True)]
    assert web.paths(NW) == paths and spent(conn) == 16 + 16 + 10
    assert {source(conn, i)["fetch_step"] for i in ids} == {PLUS}
    # From then on the free request, then the saved step.
    before = len(bee.log)
    go(conn, 34, web, bee, settings=MONTHLY)
    assert sorted(bee.log[before:]) == [(p, False, True) for p in paths]
    assert web.paths(NW) == paths * 2
    # On the third paid night after, every page looks again whether a cheap step will do.
    before = len(bee.log)
    go(conn, 65, web, bee, settings=MONTHLY)
    assert sorted(bee.log[before:]) == [(p, False, True) for p in paths]
    before = len(bee.log)
    go(conn, 93, web, bee, settings=MONTHLY)
    assert sum(len(k) == 2 for k in bee.log[before:]) == 6


@pytest.mark.parametrize("other", ["one page", "a cheaper step", "our own request"])
def test_a_site_whose_pages_do_not_agree_saves_nothing_for_new_ones(conn, other):
    web, bee = premium_site(["/c0", "/c1", "/new"])
    if other != "one page":
        add(conn, "/easy")  # read before the site has two that agree
        add(conn, "/c1")
        web.routes[(NW, "/easy")] = CARD if other == "our own request" else 403
        bee.pages[("/easy", False)] = ok()
    add(conn, "/c0")
    go(conn, 3, web, bee, settings=MONTHLY)
    add(conn, "/new")
    before = len(bee.log)
    go(conn, 4, web, bee, settings=MONTHLY, paid=True)
    assert bee.log[before:] == climb_of("/new")


def test_the_step_saved_for_a_site_is_any_paid_one_and_fits_the_page(conn):
    paths = ["/c0", "/c1", "/c2"]
    web = Web({(NW, p): 403 for p in [*paths, "/d.pdf"]})
    bee = Bee({(p, False): refused() for p in paths} | {(p, True): ok(page(p)) for p in paths})
    bee.pages[("/d.pdf", False)] = ok(PDF)
    for p in paths:
        add(conn, p)
    add(conn, "/d.pdf", tier=1, source_type="issuer_document", format="pdf")
    go(conn, 0, web, bee, settings=PREMIUM)
    assert bee.log[4:] == [("/c2", True), ("/d.pdf", False)]  # no scripts for a PDF


def test_a_page_the_saved_step_of_its_site_fails_climbs_from_the_start_next(conn):
    web, bee = premium_site(["/c0", "/c1", "/new"])
    bee.pages[("/new", False)] = ok()
    bee.pages |= {("/new", False, True): refused(), ("/new", True, True): refused()}
    add(conn, "/c0"), add(conn, "/c1")
    go(conn, 3, web, bee, settings=MONTHLY)
    new = add(conn, "/new")
    before = len(bee.log)
    go(conn, 34, web, bee, settings=MONTHLY)
    assert [k for k in bee.log[before:] if k[0] == "/new"] == [
        ("/new", False, True), ("/new", True, True)]  # fmt: skip
    go(conn, 65, web, bee, settings=MONTHLY)
    assert source(conn, new)["fetch_step"] == PLAIN


def test_a_run_killed_after_it_paid_does_not_buy_the_page_again(conn, monkeypatch):
    from scraper.fetch import stage

    web, bee = Web({(NW, "/c"): 403}), Bee({("/c", False): ok()})
    sid = add(conn, "/c")

    def killed(*args):
        raise KeyboardInterrupt

    with monkeypatch.context() as m:
        m.setattr(stage, "_record_steps", killed)
        with pytest.raises(KeyboardInterrupt):
            go(conn, 0, web, bee)
    assert spent(conn) == 1 and source(conn, sid)["last_fetched_at"] is None
    go(conn, 0, web, bee)
    go(conn, 6, web, bee)
    assert spent(conn) == 1
    go(conn, 7, web, bee)
    assert spent(conn) == 2 and source(conn, sid)["next_fetch_after"] is None


def test_no_page_is_begun_that_the_cap_could_cut_short(conn):
    """300 credits are 7 whole climbs of 41, not 7 and a page left without its last step."""
    web = Web({(f"bank{i}.test", f"/c{i}"): 403 for i in range(9)})
    bee = Bee(left=9999)
    for i in range(9):
        bee.pages |= all_blocked(f"/c{i}").pages
        add(conn, f"/c{i}", f"bank{i}.test")
    capped = dataclasses.replace(MONTHLY, scrapingbee_max_credits=300)
    r, _ = go(conn, 3, web, bee, settings=capped)
    assert (spent(conn), r.errors, r.paid_pages_left) == (7 * 41, 7, 2)
    # The two that waited, and no other: the seven rest until the next month's night.
    r, _ = go(conn, 10, web, bee, settings=capped, paid=True)
    assert (r.scrapingbee["credits"], r.errors) == (2 * 41, 2)


def test_out_of_time_is_no_failure_of_the_page(conn):
    web, bee = Web({(NW, "/c"): 403}), Bee()
    sid = add(conn, "/c")
    ticks = iter([0.0] * 3)
    run, now = night(conn, 3)
    r = plain_go(conn, run, web, now, scrapingbee=bee.client, settings=MONTHLY,
                 deadline=5.0, clock=lambda: 9.0 if web.log else next(ticks, 0.0))  # fmt: skip
    assert bee.log == [] and r.paid_pages_left == 1 and r.errors == 0
    assert source(conn, sid)["consecutive_errors"] == 0


def test_a_missed_paid_night_is_made_up_by_the_next_one(conn):
    web, bee = Web({(NW, "/c"): 403}), Bee({("/c", False): ok()})
    add(conn, "/c")
    for n in (0, 1):
        go(conn, n, web, bee, settings=MONTHLY)
    r, _ = go(conn, 4, web, bee, settings=MONTHLY)  # no run on Saturday or Sunday
    assert len(r.changed) == 1 and spent(conn) == 1
    add(conn, "/late", TW)
    web.routes[(TW, "/late")] = 403
    bee.pages[("/late", False)] = ok()
    for n in range(5, 10):
        assert go(conn, n, web, bee, settings=MONTHLY)[0].scrapingbee is None  # made up once
    go(conn, 34, web, bee, settings=MONTHLY)
    assert spent(conn) == 3


def paid_dates(conn, day: int, first: date, last: date, off=(), no_fetch=()) -> list[date]:
    """The paid nights of a nightly run from `first` to `last`. No run from off[0] to off[1];
    on the dates of `no_fetch` it died before it fetched."""
    sid, paid, d = add(conn, "/c"), [], first
    while d <= last:
        if not (off and off[0] <= d <= off[1]):
            run = new_run(conn, d)
            if _paid_night(conn, run, day) and d not in no_fetch:
                paid.append(d)
            if d not in no_fetch:
                conn.execute(
                    "INSERT INTO source_fetches (run_id, source_id, outcome) VALUES (%s, %s, 'skipped')",
                    (run.id, sid),
                )
                conn.commit()
        d += timedelta(days=1)
    return paid


@pytest.mark.parametrize("day", [1, 28])
def test_every_month_has_exactly_one_paid_night(conn, day):
    """Over two Februaries, the second of a leap year."""
    paid = paid_dates(conn, day, date(2027, 1, 1), date(2028, 3, 31))
    assert paid == [date(2027 + m // 12, m % 12 + 1, day) for m in range(15)]


@pytest.mark.parametrize(
    "day, off, paid",
    [
        (1, ((1, 30), (2, 3)), [(2, 4), (3, 1), (4, 1), (5, 1)]),
        (1, ((2, 1), (2, 28)), [(3, 1), (4, 1), (5, 1)]),  # February's went by, March's is here
        (28, ((2, 28), (3, 2)), [(1, 28), (3, 3), (3, 28), (4, 28)]),
        (28, ((2, 20), (4, 29)), [(1, 28), (4, 30)]),  # three missed are made up once
        (28, ((3, 1), (3, 27)), [(1, 28), (2, 28), (3, 28), (4, 28)]),  # none was missed
    ],
)
def test_a_missed_paid_night_is_made_up_once_around_month_ends(conn, day, off, paid):
    away = tuple(date(2027, *d) for d in off)
    got = paid_dates(conn, day, date(2027, 1, 5), date(2027, 5, 5), off=away)
    assert got == [date(2027, *d) for d in paid]  # and none in January for day 1: a new database


def test_a_paid_night_that_died_before_it_fetched_is_made_up(conn):
    died = [date(2027, 2, 1), date(2027, 2, 2)]
    got = paid_dates(conn, 1, date(2027, 1, 5), date(2027, 3, 2), no_fetch=died)
    assert got == [date(2027, 2, 3), date(2027, 3, 1)]


def test_a_paid_night_missed_at_the_end_of_a_month_is_made_up_in_the_next(conn):
    web, bee = Web({(NW, "/c"): 403}), Bee({("/c", False): ok()})
    add(conn, "/c")
    settings = dataclasses.replace(MONTHLY, scrapingbee_monthday=28)  # night 4
    go(conn, 1, web, bee, settings=settings)
    assert spent(conn) is None or spent(conn) == 0
    r, _ = go(conn, 9, web, bee, settings=settings)  # 2 January
    assert len(r.changed) == 1 and spent(conn) == 1


def test_a_paid_night_three_days_late_costs_not_the_next(conn):
    web, bee = Web({(NW, "/c"): 403}), Bee({("/c", False): ok()})
    add(conn, "/c", cadence="monthly")
    for n in (3, 34):
        go(conn, n, web, bee, settings=MONTHLY)
    go(conn, 68, web, bee, settings=MONTHLY)  # 2 March, for 27 February
    go(conn, 93, web, bee, settings=MONTHLY)  # 25 days later
    assert spent(conn) == 4


def test_a_site_that_answers_again_is_read_nightly_again(conn):
    web, bee = Web({(NW, "/c"): 403}), Bee({("/c", False): refused()})
    add(conn, "/c")
    first = dataclasses.replace(MONTHLY, scrapingbee_monthday=1)  # night 8
    for n in (4, 5, 6):  # asked three times
        go(conn, n, web, bee, settings=first)
    web.routes[(NW, "/c")] = CARD
    assert len(go(conn, 8, web, bee, settings=first)[0].changed) == 1
    assert go(conn, 9, web, bee, settings=first)[0].unchanged == 1


def test_retry_failed_of_one_bank_asks_nobody_else(conn):
    web, bee, where = refusing(3)
    for h, p in where:
        add(conn, p, h, consecutive_errors=1)
    r, _ = go(conn, 0, web, bee, retry_failed=True, issuers=["bank1"])
    assert len(r.changed) == 1 and bee.log == [("/c1", False)]
    assert [s["issuer_id"] for s in failed_sources(conn, ["bank0"])] == ["bank0"]


@pytest.mark.parametrize("how", [{"paid": True}, {"retry_failed": True}])
def test_asked_for_by_hand_the_paid_steps_run_on_any_night(conn, how):
    """Also after that night's own run left the page, or its held host, waiting."""
    paths = [f"/c{i}" for i in range(5)]
    web = Web({(NW, p): 403 for p in paths})
    bee = Bee({(p, False): ok(page(p)) for p in paths})
    ids = [add(conn, p) for p in paths]
    _, f = go(conn, 0, web, bee, settings=MONTHLY)
    steps = [f[i]["fetch_step"] for i in ids]
    assert set(steps) == {"waits_paid", "held"}
    r, _ = go(conn, 0, web, bee, settings=MONTHLY, **how)
    # --retry-failed takes what was refused; a page nobody asked for has not failed.
    expected = 5 if "paid" in how else steps.count("waits_paid")
    assert len(r.changed) == expected == spent(conn)


def test_cards_nobody_confirmed_keep_their_limit_and_come_on_the_paid_night(conn):
    n = WAITING_PAID_PER_ISSUER + 2
    web, bee, ids = waiting_cards(conn, n)
    for night_ in range(3):
        r, _ = go(conn, night_, web, bee, settings=MONTHLY)
        assert r.errors == 0 and bee.requests == []
    assert failed_sources(conn) == []  # so --retry-failed does not buy them all
    r, _ = go(conn, 3, web, bee, settings=MONTHLY)
    assert len(bee.log) == WAITING_PAID_PER_ISSUER and r.waiting_pages_left == 2
    assert all(source(conn, i)["consecutive_errors"] == 0 for i in ids)
    go(conn, 34, web, bee, settings=MONTHLY)
    assert len(bee.log) == n


def test_a_refused_sitemap_waits_for_the_paid_night(conn):
    issuer(conn, "northwind", NW)
    conn.execute(
        "UPDATE issuers SET website = %s, issuer_type = 'private' WHERE id = 'northwind'",
        (f"https://{NW}/",),
    )
    conn.commit()
    web = Web({(NW, p): 403 for p in ("/robots.txt", "/sitemap.xml", "/sitemap_index.xml")})
    settings = dataclasses.replace(MONTHLY, sitemap_max_requests=20)
    xml = (
        '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">'
        f"<url><loc>https://{NW}/credit-cards/azure</loc></url></urlset>"
    )
    bee = Bee({("/sitemap.xml", False): ok(xml)})
    r, _ = go(conn, 0, web, bee, settings=settings)
    assert (r.sitemaps_walked, r.sitemaps_failed, r.sitemaps_left) == (0, 0, 1)
    assert web.paths(NW) == ["/sitemap.xml"]
    r, _ = go(conn, 3, web, bee, settings=settings)
    assert (r.sitemaps_walked, r.sitemap_pages_added, spent(conn)) == (1, 1, 1)


def test_without_a_key_the_paid_day_means_nothing(conn):
    sid = add(conn, "/c")
    keyless = dataclasses.replace(MONTHLY, scrapingbee_api_key="")
    r, _ = go(conn, 0, Web({(NW, "/c"): 403}), Bee(), settings=keyless)
    assert r.errors == 1 and source(conn, sid)["consecutive_errors"] == 1


def test_a_page_over_the_cap_of_the_paid_night_waits_for_the_next(conn):
    web, bee, where = refusing(5)
    ids = [add(conn, p, h) for h, p in where]
    capped = dataclasses.replace(MONTHLY, scrapingbee_max_credits=3)
    r, _ = go(conn, 3, web, bee, settings=capped)
    assert (len(r.changed), r.errors, r.paid_pages_left) == (3, 0, 2)
    r, _ = go(conn, 34, web, bee, settings=capped)  # those left out come first
    assert (len(r.changed), r.errors) == (2, 0) and r.paid_pages_left == 2
    assert all(source(conn, i)["consecutive_errors"] == 0 for i in ids)
