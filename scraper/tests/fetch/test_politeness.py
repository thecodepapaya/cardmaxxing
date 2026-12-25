"""Polite, bounded fetching (server-interfaces.md 4.4, fetch): robots.txt, request
budgets, work order and back-off. robots.txt rules are enforced only with
FETCH_OBEY_ROBOTS (decisions.md D100): the tests of the rules turn it on, the
tests at the end of each part check the default. Every bank here is invented and all HTTP is
faked with httpx's MockTransport; the stage tests add a throwaway Postgres."""

from __future__ import annotations

from collections.abc import Callable
from datetime import UTC, date, datetime, timedelta
from pathlib import Path

import httpx
import pytest

from scraper.core.config import Settings
from scraper.core.db import MB
from scraper.core.models import FetchStageResult, Run
from scraper.fetch import fetch_sources
from scraper.fetch.http import (
    CAP_HOST,
    CAP_STORE,
    CAP_TIME,
    CAP_TOTAL,
    Budget,
    BudgetReached,
    Disallowed,
    FetchError,
    HostHeld,
    PoliteFetcher,
    host_of,
    was_refusal,
)
from scraper.fetch.robots import MAX_CRAWL_DELAY_S, RobotsCache

NOW = datetime(2026, 12, 23, 20, 30, tzinfo=UTC)
DAY = timedelta(days=1)
UA = "cardmaxxing-scraper/test"
NW = "www.northwind.test"
TW = "cards.tidewater.test"
MR = "meridian.test"


def page(name: str) -> str:
    return (
        f"<html><body><main><h1>{name}</h1><p>"
        + f"The {name} gives four domestic lounge visits a quarter on quarterly spends. " * 4
        + "</p></main></body></html>"
    )


Answer = int | str | bytes | httpx.Response | Exception | Callable[[httpx.Request], httpx.Response]


class Web:
    """Invented sites. `routes` maps (host, path) to an answer; a missing
    robots.txt answers 404 and any other missing path fails the test."""

    def __init__(self, routes: dict[tuple[str, str], Answer] | None = None) -> None:
        self.routes: dict[tuple[str, str], Answer] = dict(routes or {})
        self.log: list[tuple[str, str]] = []
        self.agents: set[str] = set()
        self.sleeps: list[float] = []
        self.client = httpx.Client(
            transport=httpx.MockTransport(self._handle), headers={"User-Agent": UA}
        )

    def _handle(self, request: httpx.Request) -> httpx.Response:
        key = (request.url.host, request.url.path)
        self.log.append(key)
        self.agents.add(request.headers["user-agent"])
        answer = self.routes.get(key)
        if answer is None:
            assert key[1] == "/robots.txt", f"unexpected request {key}"
            return httpx.Response(404)
        if isinstance(answer, Exception):
            raise answer
        if isinstance(answer, httpx.Response):
            return answer
        if isinstance(answer, int):
            return httpx.Response(answer)
        if isinstance(answer, str):
            return httpx.Response(
                200, content=answer.encode(), headers={"content-type": "text/html"}
            )
        if isinstance(answer, bytes):
            return httpx.Response(200, content=answer, headers={"content-type": "application/pdf"})
        return answer(request)

    def paths(self, host: str, *, robots: bool = False) -> list[str]:
        return [p for h, p in self.log if h == host and (robots or p != "/robots.txt")]

    def fetcher(self, *, obey: bool = True, **kw) -> PoliteFetcher:
        """A fetcher behind the robots.txt check; `obey` as FETCH_OBEY_ROBOTS."""
        kw.setdefault("delay", 0.0)
        f = PoliteFetcher(self.client, sleep=self.sleeps.append, **kw)
        self.robots = RobotsCache(f, UA, obey=obey)
        f.gate = self.robots.check
        return f


def redirect(to: str) -> httpx.Response:
    return httpx.Response(302, headers={"Location": to})


@pytest.fixture(autouse=True)
def names(monkeypatch) -> dict[str, list[str]]:
    """DNS for the tests: every host has a public address unless a test says otherwise."""
    table: dict[str, list[str]] = {}
    monkeypatch.setattr(
        "scraper.fetch.http.resolve_host", lambda host: table.get(host, ["93.184.216.34"])
    )
    return table


# ---------------------------------------------------------------------------
# Budget
# ---------------------------------------------------------------------------


def test_budget_counts_per_host_and_in_all() -> None:
    b = Budget(3, 2)
    b.take(NW)
    b.take(NW)
    assert b.exhausted(NW) == CAP_HOST and b.exhausted(TW) is None
    with pytest.raises(BudgetReached) as e:
        b.take(NW)
    assert (e.value.cap, e.value.host) == (CAP_HOST, NW)
    b.take(TW)
    assert b.exhausted(TW) == CAP_TOTAL and b.exhausted(MR) == CAP_TOTAL
    assert b.requests == 3  # a refused take is not a request


def test_budget_starts_from_what_an_earlier_pass_spent() -> None:
    b = Budget(5, 2, spent_total=4, spent_per_host={NW: 2})
    assert b.exhausted(NW) == CAP_HOST
    b.take(TW)
    assert b.exhausted(TW) == CAP_TOTAL and b.requests == 1


def test_host_of() -> None:
    assert host_of("https://WWW.Northwind.test/cards?a=1") == NW
    assert host_of("http://127.0.0.1:8080/x") == "127.0.0.1:8080"
    assert host_of("not a url") == ""


# ---------------------------------------------------------------------------
# robots.txt
# ---------------------------------------------------------------------------

RULES = """
User-agent: *
Disallow: /private/
Crawl-delay: 2

User-agent: cardmaxxing-scraper
Disallow: /cards/secret
"""


def test_robots_allow_and_disallow_for_our_agent_and_for_star() -> None:
    web = Web(
        {(NW, "/robots.txt"): RULES, (NW, "/cards/a"): page("Northwind Azure Card")},
    )
    f = web.fetcher()
    assert f.get(f"https://{NW}/cards/a").status == 200
    # Named for our user agent.
    with pytest.raises(Disallowed, match=r"disallowed by robots\.txt"):
        f.get(f"https://{NW}/cards/secret")
    # Named for everyone: our own group does not lift it.
    with pytest.raises(Disallowed):
        f.get(f"https://{NW}/private/fees")
    # A disallowed URL is never requested, and robots.txt is read once.
    assert web.log == [(NW, "/robots.txt"), (NW, "/cards/a")]
    assert web.agents == {UA}  # one user agent, for robots.txt and pages alike


def test_robots_404_means_allowed_and_counts_as_a_request() -> None:
    web = Web({(NW, "/cards/a"): page("Northwind Azure Card")})
    budget = Budget(10, 10)
    f = web.fetcher(budget=budget)
    assert f.get(f"https://{NW}/cards/a").status == 200
    assert web.log == [(NW, "/robots.txt"), (NW, "/cards/a")] and budget.requests == 2


@pytest.mark.parametrize(
    "answer",
    [
        500,
        503,
        httpx.ReadTimeout("slow"),
        httpx.ConnectError("no route"),
        401,
        403,
        429,
    ],
)
def test_unreadable_robots_holds_the_host_for_the_night(answer) -> None:
    web = Web(
        {
            (NW, "/robots.txt"): answer,
            (NW, "/cards/a"): page("Northwind Azure Card"),
            (TW, "/cards/b"): page("Tidewater Coral Card"),
        }
    )
    f = web.fetcher(retries=3)
    for path in ("/cards/a", "/cards/a", "/other"):
        with pytest.raises(HostHeld, match=r"robots\.txt could not be read"):
            f.get(f"https://{NW}{path}")
    # Asked once, not retried, and no page on that host was requested.
    assert web.log == [(NW, "/robots.txt")] and web.sleeps == []
    assert NW in f.held
    assert f.get(f"https://{TW}/cards/b").status == 200  # other hosts carry on


def test_robots_rules_are_per_site() -> None:
    web = Web(
        {
            (NW, "/robots.txt"): "User-agent: *\nDisallow: /\n",
            (TW, "/robots.txt"): "User-agent: *\nAllow: /\n",
            (TW, "/cards/b"): page("Tidewater Coral Card"),
        }
    )
    f = web.fetcher()
    with pytest.raises(Disallowed):
        f.get(f"https://{NW}/cards/a")
    assert f.get(f"https://{TW}/cards/b").status == 200


def test_redirect_target_is_checked_and_counted_like_any_request() -> None:
    web = Web(
        {
            (NW, "/old"): redirect("/cards/a"),
            (NW, "/cards/a"): page("Northwind Azure Card"),
            (NW, "/moved"): redirect(f"https://{TW}/private/x"),
            (TW, "/robots.txt"): "User-agent: *\nDisallow: /private/\n",
        }
    )
    budget = Budget(10, 10)
    f = web.fetcher(budget=budget)
    resp = f.get(f"https://{NW}/old")
    assert resp.status == 200 and resp.final_url == f"https://{NW}/cards/a"
    assert budget.requests == 3  # robots.txt, the redirect, the page
    with pytest.raises(Disallowed):
        f.get(f"https://{NW}/moved", hosts=[TW])
    assert web.paths(TW) == []  # the forbidden target was not requested


@pytest.mark.parametrize(
    "target",
    [
        f"https://{TW}/x",  # another site
        "http://db:5432/",  # a name on our own network
        "http://169.254.169.254/latest/meta-data",
        f"https://{NW}:8443/x",  # the same host, another port
        f"https://www.{TW}:8443/x",  # the issuer's host, another port
        f"https://{TW}.evil.test/x",
    ],
)
def test_redirect_off_the_issuers_hosts_is_refused_and_not_requested(target) -> None:
    web = Web({(NW, "/go"): redirect(target)})
    hosts = ["northwind.test"] + ([TW] if ":8443" in target else [])
    with pytest.raises(FetchError, match="redirect to another site refused"):
        web.fetcher().get(f"https://{NW}/go", hosts=hosts)
    assert web.log == [(NW, "/robots.txt"), (NW, "/go")]


@pytest.mark.parametrize(
    "addresses",
    [["10.0.0.5"], ["127.0.0.1"], ["169.254.169.254"], ["::1"], ["::ffff:10.0.0.5"],
     ["100.64.0.1"], ["93.184.216.34", "172.18.0.2"], []],
)  # fmt: skip
def test_redirect_to_a_host_with_a_private_address_is_refused(names, addresses) -> None:
    """The issuer's own host name, but it resolves inside our network."""
    names[TW] = addresses
    web = Web({(NW, "/go"): redirect(f"https://{TW}/x")})
    with pytest.raises(FetchError, match="not public"):
        web.fetcher().get(f"https://{NW}/go", hosts=[TW])
    assert web.paths(TW, robots=True) == []


def test_redirect_within_the_issuers_hosts_is_followed() -> None:
    web = Web(
        {
            ("northwind.test", "/a"): redirect(f"https://{NW}/b"),  # www. is the same site
            (NW, "/b"): redirect(f"https://{TW}/c"),
            (TW, "/c"): page("Tidewater Coral Card"),
        }
    )
    resp = web.fetcher().get("http://northwind.test/a", hosts=[TW])
    assert (resp.status, resp.final_url) == (200, f"https://{TW}/c")


def test_robots_txt_may_not_redirect_off_the_issuers_hosts() -> None:
    web = Web({(NW, "/robots.txt"): redirect("http://169.254.169.254/robots.txt")})
    with pytest.raises(HostHeld):
        web.fetcher().get(f"https://{NW}/cards/a", hosts=[NW])
    assert web.log == [(NW, "/robots.txt")]


def test_robots_with_a_byte_order_mark_is_read_from_its_first_line() -> None:
    """Without it the first User-agent line is lost, and with it the whole group."""
    rules = b"\xef\xbb\xbfUser-agent: *\nDisallow: /private/\n"
    web = Web({(NW, "/robots.txt"): lambda _r: httpx.Response(200, content=rules)})
    with pytest.raises(Disallowed):
        web.fetcher().get(f"https://{NW}/private/fees")
    assert web.log == [(NW, "/robots.txt")]


def test_redirect_loop_stops() -> None:
    web = Web({(NW, "/loop"): redirect("/loop")})
    with pytest.raises(FetchError, match="too many redirects"):
        web.fetcher().get(f"https://{NW}/loop")
    assert len(web.paths(NW)) == 6


def test_crawl_delay_longer_than_ours_is_honoured() -> None:
    web = Web(
        {
            (NW, "/robots.txt"): "User-agent: *\nCrawl-delay: 9\n",
            (TW, "/robots.txt"): "User-agent: *\nCrawl-delay: 1\n",
            (MR, "/robots.txt"): "User-agent: *\nCrawl-delay: 3600\n",
        }
    )
    f = web.fetcher(delay=5.0)
    for host in (NW, TW, MR):
        f.gate(f"https://{host}/x")
    assert f.host_delay == {NW: 9.0, MR: MAX_CRAWL_DELAY_S}


# FETCH_OBEY_ROBOTS off, the default (decisions.md D100): the rules decide nothing.


def test_not_obeying_a_forbidden_url_is_requested_and_crawl_delay_still_honoured() -> None:
    web = Web(
        {
            (NW, "/robots.txt"): RULES + "Crawl-delay: 9\n",
            (NW, "/private/fees"): page("Northwind fees"),
            (NW, "/cards/secret"): page("Northwind Secret Card"),
            (NW, "/cards/a"): page("Northwind Azure Card"),
        },
    )
    budget = Budget(10, 10)
    f = web.fetcher(obey=False, budget=budget, delay=5.0, clock=lambda: 100.0)
    assert f.get(f"https://{NW}/private/fees").status == 200
    # robots.txt is still read first, once, counted, and its Crawl-delay honoured.
    assert web.log == [(NW, "/robots.txt"), (NW, "/private/fees")]
    assert budget.requests == 2 and f.host_delay == {NW: 9.0} and web.sleeps == [9.0]
    assert f.get(f"https://{NW}/cards/secret").status == 200
    assert f.get(f"https://{NW}/cards/a").status == 200
    assert web.paths(NW, robots=True).count("/robots.txt") == 1 and web.agents == {UA}
    assert web.robots.ignored == 2  # the two the rules forbid, not the allowed one


@pytest.mark.parametrize(
    "answer",
    [
        500,
        503,
        401,
        403,
        httpx.ReadTimeout("slow"),
        redirect("/error"),
        redirect("https://x.test/"),
    ],
)
def test_not_obeying_an_unreadable_robots_holds_nothing(answer) -> None:
    web = Web(
        {
            (NW, "/robots.txt"): answer,
            (NW, "/error"): redirect("/error"),  # the loop www.axis.bank.in answers with
            (NW, "/cards/a"): page("Northwind Azure Card"),
        }
    )
    f = web.fetcher(obey=False)
    for _ in range(2):
        assert f.get(f"https://{NW}/cards/a", hosts=[NW]).status == 200
    # robots.txt was asked for once (not retried), then the page twice.
    assert web.paths(NW, robots=True).count("/robots.txt") == 1
    assert web.paths(NW)[-2:] == ["/cards/a"] * 2 and web.sleeps == []
    assert NW not in f.held and web.robots.unreadable_hosts == (NW,)
    assert web.robots.ignored == 0 and "x.test" not in {h for h, _ in web.log}


def test_not_obeying_a_429_on_robots_still_holds_the_host() -> None:
    """A refusal is a refusal: what is dropped is the rules, not the back-off."""
    web = Web({(NW, "/robots.txt"): 429, (NW, "/cards/a"): page("Northwind Azure Card")})
    f = web.fetcher(obey=False)
    for _ in range(2):
        with pytest.raises(HostHeld, match="HTTP 429"):
            f.get(f"https://{NW}/cards/a")
    assert web.log == [(NW, "/robots.txt")] and NW in f.held


def test_not_obeying_keeps_the_redirect_rule_and_the_budget() -> None:
    web = Web(
        {
            (NW, "/robots.txt"): "User-agent: *\nDisallow: /\n",
            (NW, "/go"): redirect(f"https://{NW}/members/card"),
            (NW, "/members/card"): page("Northwind Members Card"),
            (NW, "/away"): redirect(f"https://{TW}/cards/b"),
        }
    )
    f = web.fetcher(obey=False, budget=Budget(10, 4))
    # A redirect is followed whatever the rules say about its target; each hop counts.
    assert f.get(f"https://{NW}/go", hosts=[NW]).status == 200
    with pytest.raises(FetchError, match="redirect to another site refused"):
        f.get(f"https://{NW}/away", hosts=[NW])
    with pytest.raises(BudgetReached) as cap:
        f.get(f"https://{NW}/go", hosts=[NW])
    assert cap.value.cap == CAP_HOST and TW not in {h for h, _ in web.log}


def test_host_delay_applies_between_robots_and_the_page() -> None:
    web = Web({(NW, "/cards/a"): page("Northwind Azure Card")})
    f = web.fetcher(delay=5.0, clock=lambda: 100.0)
    f.get(f"https://{NW}/cards/a")
    assert web.sleeps == [5.0]


# ---------------------------------------------------------------------------
# Refusals at the HTTP layer
# ---------------------------------------------------------------------------


def test_a_429_holds_the_host_at_once() -> None:
    web = Web({(NW, "/a"): 429, (NW, "/b"): page("Northwind Azure Card")})
    f = web.fetcher(retries=3)
    with pytest.raises(FetchError, match="HTTP 429") as e:
        f.get(f"https://{NW}/a")
    assert e.value.refusal
    with pytest.raises(HostHeld, match="HTTP 429"):
        f.get(f"https://{NW}/b")
    assert web.paths(NW) == ["/a"] and web.sleeps == []


def test_three_refusals_in_a_row_hold_the_host() -> None:
    web = Web(
        {
            (NW, "/a"): 403,
            (NW, "/b"): httpx.ConnectTimeout("slow"),
            (NW, "/c"): httpx.ConnectError("reset"),
            (NW, "/d"): page("Northwind Azure Card"),
        }
    )
    f = web.fetcher()
    for path in ("/a", "/b", "/c"):
        with pytest.raises(FetchError) as e:
            f.get(f"https://{NW}{path}")
        assert e.value.refusal
    with pytest.raises(HostHeld, match="3 refused or failed requests in a row"):
        f.get(f"https://{NW}/d")
    assert web.paths(NW) == ["/a", "/b", "/c"]


def test_an_answer_between_refusals_resets_the_host_count() -> None:
    web = Web({(NW, "/a"): 403, (NW, "/ok"): page("Northwind Azure Card")})
    f = web.fetcher()
    for _ in range(4):
        with pytest.raises(FetchError):
            f.get(f"https://{NW}/a")
        with pytest.raises(FetchError):
            f.get(f"https://{NW}/a")
        f.get(f"https://{NW}/ok")
    assert f.held == {}


@pytest.mark.parametrize(
    ("status", "error", "expected"),
    [
        (403, "HTTP 403", True),
        (429, "HTTP 429", True),
        (None, "timed out: ReadTimeout: slow", True),
        (None, "connection failed: ConnectError: reset", True),
        (404, "HTTP 404", False),
        (503, "HTTP 503 after 3 attempts", False),
        (200, "expected a PDF, got text/html", False),
        (None, "RuntimeError: browser crashed", False),
        (None, None, False),
    ],
)
def test_was_refusal(status, error, expected) -> None:
    assert was_refusal(status, error) is expected


# ---------------------------------------------------------------------------
# The stage
# ---------------------------------------------------------------------------


def new_run(conn, day: date = date(2026, 12, 24)) -> Run:
    row = conn.execute(
        "INSERT INTO pipeline_runs (run_date) VALUES (%s) ON CONFLICT (run_date) "
        "DO UPDATE SET run_date = EXCLUDED.run_date RETURNING id",
        (day,),
    ).fetchone()
    conn.commit()
    return Run(id=row["id"], run_date=day)


def night(conn, n: int) -> tuple[Run, datetime]:
    """The run and the clock of the n-th night (0 is the first)."""
    return new_run(conn, date(2026, 12, 24) + n * DAY), NOW + n * DAY


def add_source(conn, url: str, **cols) -> int:
    cols = {
        "url": url,
        "tier": 2,
        "source_type": "issuer_page",
        "format": "html",
        "cadence": "daily",
        **cols,
    }
    names = ", ".join(cols)
    marks = ", ".join(["%s"] * len(cols))
    sid = conn.execute(
        f"INSERT INTO sources ({names}) VALUES ({marks}) RETURNING id", list(cols.values())
    ).fetchone()["id"]
    conn.commit()
    return sid


def source(conn, sid: int):
    row = conn.execute("SELECT * FROM sources WHERE id = %s", (sid,)).fetchone()
    conn.commit()
    return row


def fetches(conn, run: Run):
    rows = conn.execute("SELECT * FROM source_fetches WHERE run_id = %s", (run.id,)).fetchall()
    conn.commit()
    return {r["source_id"]: r for r in rows}


def go(conn, run: Run, web: Web, now: datetime = NOW, **kw) -> FetchStageResult:
    kw.setdefault("delay", 0)
    return fetch_sources(conn, run, http=web.client, now=now, sleep=web.sleeps.append, **kw)


def go_night(conn, n: int, web: Web, **kw) -> FetchStageResult:
    run, now = night(conn, n)
    return go(conn, run, web, now, **kw)


pytestmark_db = pytest.mark.db


@pytestmark_db
def test_stage_obeying_a_disallowed_source_is_not_requested_and_goes_inactive(conn):
    web = Web(
        {
            (NW, "/robots.txt"): "User-agent: *\nDisallow: /offers/\n",
            (NW, "/cards/a"): page("Northwind Azure Card"),
        }
    )
    ok = add_source(conn, f"https://{NW}/cards/a")
    no = add_source(conn, f"https://{NW}/offers/a")
    run, now = night(conn, 0)
    r = go(conn, run, web, now, obey_robots=True)
    assert isinstance(r, FetchStageResult)
    assert ([c.source_id for c in r.changed], r.skipped, r.disallowed, r.errors) == ([ok], 1, 1, 0)
    assert r.requests == 2  # robots.txt and the allowed page
    assert web.paths(NW) == ["/cards/a"]
    f = fetches(conn, run)
    assert (f[no]["outcome"], f[no]["http_status"], f[no]["error"]) == ("skipped", None, None)
    s = source(conn, no)
    assert (s["fetch_state"], s["active"], s["last_fetched_at"]) == ("disallowed", False, None)
    assert source(conn, ok)["fetch_state"] == "ok"

    # Later nights leave it alone: fetch never turns a source back on.
    web.routes[(NW, "/robots.txt")] = "User-agent: *\nAllow: /\n"
    run2, now2 = night(conn, 1)
    r2 = go(conn, run2, web, now2, obey_robots=True)
    assert (r2.skipped, r2.disallowed) == (1, 0)
    assert web.paths(NW) == ["/cards/a", "/cards/a"]
    assert source(conn, no)["fetch_state"] == "disallowed"


@pytestmark_db
def test_stage_robots_404_allows_everything(conn):
    web = Web({(NW, "/cards/a"): page("Northwind Azure Card")})
    sid = add_source(conn, f"https://{NW}/cards/a")
    r = go(conn, new_run(conn), web)
    assert [c.source_id for c in r.changed] == [sid]
    assert (r.disallowed, r.requests, r.budget_reached) == (0, 2, None)


@pytestmark_db
@pytest.mark.parametrize("answer", [503, httpx.ReadTimeout("slow")])
def test_stage_obeying_unreadable_robots_holds_the_host_and_the_sources_stay_due(conn, answer):
    web = Web(
        {
            (NW, "/robots.txt"): answer,
            (NW, "/cards/a"): page("Northwind Azure Card"),
            (NW, "/cards/b"): page("Northwind Basalt Card"),
            (TW, "/cards/c"): page("Tidewater Coral Card"),
        }
    )
    a = add_source(conn, f"https://{NW}/cards/a")
    b = add_source(conn, f"https://{NW}/cards/b")
    c = add_source(conn, f"https://{TW}/cards/c")
    run, now = night(conn, 0)
    r = go(conn, run, web, now, obey_robots=True)
    assert ([x.source_id for x in r.changed], r.skipped, r.errors) == ([c], 2, 0)
    assert web.paths(NW, robots=True) == ["/robots.txt"]  # one request to the host, no page
    assert r.requests == 3
    f = fetches(conn, run)
    assert f[a]["outcome"] == f[b]["outcome"] == "skipped"
    for sid in (a, b):
        s = source(conn, sid)
        # Held, not punished: still active, never fetched, no error counted.
        assert (s["active"], s["last_fetched_at"], s["consecutive_errors"]) == (True, None, 0)
        assert s["fetch_state"] == "ok" and s["next_fetch_after"] is None

    assert r.robots_unreadable == NW  # and the run stats name the host

    # A second pass the same night does not ask the host again.
    again = go(conn, run, web, now, obey_robots=True)
    assert web.paths(NW, robots=True) == ["/robots.txt"] and again.skipped == 2

    # The next night robots.txt answers and both are fetched.
    web.routes[(NW, "/robots.txt")] = "User-agent: *\nAllow: /\n"
    run2, now2 = night(conn, 1)
    r2 = go(conn, run2, web, now2, obey_robots=True)
    assert sorted(x.source_id for x in r2.changed) == [a, b]


@pytestmark_db
def test_stage_per_host_cap_leaves_sources_due_and_other_hosts_untouched(conn):
    web = Web(
        {(NW, f"/cards/{i}"): page(f"Northwind Card {i}") for i in range(4)}
        | {(TW, f"/cards/{i}"): page(f"Tidewater Card {i}") for i in range(2)}
    )
    nw = [add_source(conn, f"https://{NW}/cards/{i}") for i in range(4)]
    tw = [add_source(conn, f"https://{TW}/cards/{i}") for i in range(2)]
    run, now = night(conn, 0)
    r = go(conn, run, web, now, max_per_host=3, max_requests=100)
    # Three requests to the first host: robots.txt and two pages.
    assert web.paths(NW, robots=True) == ["/robots.txt", "/cards/0", "/cards/1"]
    assert sorted(c.source_id for c in r.changed) == nw[:2] + tw
    assert (r.budget_reached, r.requests, r.skipped, r.errors) == (CAP_HOST, 6, 0, 0)
    f = fetches(conn, run)
    assert set(f) == set(nw[:2] + tw)  # no row for what did not fit
    for sid in nw[2:]:
        assert source(conn, sid)["last_fetched_at"] is None  # still due

    # A second pass the same night has no request left for that host either.
    again = go(conn, run, web, now, max_per_host=3, max_requests=100)
    assert (again.requests, again.budget_reached) == (0, CAP_HOST)
    assert len(again.changed) == 4

    # The next night starts a fresh budget, and what never ran goes first.
    run2, now2 = night(conn, 1)
    r2 = go(conn, run2, web, now2, max_per_host=3, max_requests=100)
    assert web.paths(NW, robots=True)[3:] == ["/robots.txt", "/cards/2", "/cards/3"]
    assert sorted(c.source_id for c in r2.changed) == nw[2:]
    assert r2.unchanged == 2 and r2.budget_reached == CAP_HOST


@pytestmark_db
def test_stage_nightly_cap_leaves_the_rest_for_the_next_night(conn):
    hosts = [f"bank{i}.test" for i in range(5)]
    web = Web({(h, "/cards"): page(f"Card of {h}") for h in hosts})
    ids = [add_source(conn, f"https://{h}/cards") for h in hosts]
    run, now = night(conn, 0)
    r = go(conn, run, web, now, max_requests=5, max_per_host=60)
    # Five requests: robots.txt and the page for two hosts, robots.txt for the third.
    assert r.requests == 5 and len(web.log) == 5
    assert (r.budget_reached, [c.source_id for c in r.changed]) == (CAP_TOTAL, ids[:2])
    assert set(fetches(conn, run)) == set(ids[:2])
    assert all(source(conn, sid)["last_fetched_at"] is None for sid in ids[2:])
    assert all(source(conn, sid)["consecutive_errors"] == 0 for sid in ids)

    run2, now2 = night(conn, 1)
    r2 = go(conn, run2, web, now2, max_requests=5, max_per_host=60)
    assert [c.source_id for c in r2.changed] == ids[2:4]  # never-fetched sources first
    assert r2.requests == 5 and r2.budget_reached == CAP_TOTAL


@pytestmark_db
def test_stage_caps_come_from_settings(conn):
    web = Web({(NW, f"/cards/{i}"): page(f"Northwind Card {i}") for i in range(3)})
    for i in range(3):
        add_source(conn, f"https://{NW}/cards/{i}")
    settings = Settings(
        database_url="postgres://unused",
        openrouter_api_key="",
        fetch_max_requests=50,
        fetch_max_per_host=2,
        fetch_host_delay_s=7.5,
    )
    clock = [0.0]
    r = fetch_sources(
        conn,
        new_run(conn),
        http=web.client,
        now=NOW,
        settings=settings,
        sleep=web.sleeps.append,
        clock=lambda: clock[0],
    )
    assert (r.requests, len(r.changed), r.budget_reached) == (2, 1, CAP_HOST)
    assert web.sleeps == [7.5]  # FETCH_HOST_DELAY_S between robots.txt and the page


@pytestmark_db
def test_stage_order_is_priority_then_oldest_then_id(conn):
    names = ["low-new", "high-old", "high-never", "high-recent", "low-never", "mid"]
    web = Web({(f"{n}.test", "/"): page(f"Card {n}") for n in names})

    def add(name: str, priority: int, age_days: int | None) -> int:
        last = None if age_days is None else NOW - timedelta(days=age_days)
        return add_source(conn, f"https://{name}.test/", priority=priority, last_fetched_at=last)

    add("low-new", 0, 2)
    add("high-old", 50, 9)
    add("high-never", 50, None)
    add("high-recent", 50, 3)
    add("low-never", 0, None)
    add("mid", 10, 400)
    r = go(conn, new_run(conn), web, max_requests=8)
    order = [h.removesuffix(".test") for h, p in web.log if p == "/"]
    assert order == ["high-never", "high-old", "high-recent", "mid"]
    assert r.budget_reached == CAP_TOTAL

    # Same priority and age: the lower id goes first.
    web2 = Web({(f"tie{i}.test", "/"): page(f"Tie {i}") for i in range(3)})
    conn.execute("UPDATE sources SET active = false")
    for i in (2, 0, 1):
        add_source(conn, f"https://tie{i}.test/", priority=5)
    go(conn, new_run(conn, date(2026, 12, 25)), web2)
    assert [h for h, p in web2.log if p == "/"] == ["tie2.test", "tie0.test", "tie1.test"]


@pytestmark_db
@pytest.mark.parametrize(
    "refusal",
    [403, 429, httpx.ReadTimeout("slow"), httpx.ConnectError("reset")],
    ids=["403", "429", "timeout", "connection"],
)
def test_stage_backoff_three_errors_hold_seven_days_six_block(conn, refusal):
    web = Web({(NW, "/cards/a"): refusal, (TW, "/cards/b"): page("Tidewater Coral Card")})
    bad = add_source(conn, f"https://{NW}/cards/a")
    add_source(conn, f"https://{TW}/cards/b")

    def asked() -> int:
        return len(web.paths(NW))

    # Nights 0 and 1: counted, tried again the next night, never within the night.
    for n in (0, 1):
        run, now = night(conn, n)
        r = go(conn, run, web, now)
        assert (r.errors, r.backed_off, r.blocked) == (1, 0, 0)
        assert asked() == n + 1
        s = source(conn, bad)
        assert (s["consecutive_errors"], s["next_fetch_after"], s["active"]) == (n + 1, None, True)
        # A second pass the same night does not ask a refused source again.
        again = go(conn, run, web, now)
        assert asked() == n + 1 and again.errors == 1
        assert source(conn, bad)["consecutive_errors"] == n + 1

    # Night 2, the third in a row: held for seven days.
    run, now = night(conn, 2)
    r = go(conn, run, web, now)
    assert (r.errors, r.backed_off, r.blocked) == (1, 1, 0)
    s = source(conn, bad)
    assert (s["consecutive_errors"], s["next_fetch_after"]) == (3, now + timedelta(days=7))
    assert (s["active"], s["fetch_state"]) == (True, "ok")
    assert fetches(conn, run)[bad]["outcome"] == "error"

    # Nights 3 to 8: due by cadence, but skipped and not requested.
    for n in range(3, 9):
        run, now = night(conn, n)
        r = go(conn, run, web, now)
        assert (r.errors, r.skipped, r.backed_off) == (0, 1, 1), n
        assert fetches(conn, run)[bad]["outcome"] == "skipped"
    assert asked() == 3

    # Night 9, seven days on: tried once more; the fourth refusal holds it again.
    run, now = night(conn, 9)
    r = go(conn, run, web, now)
    assert asked() == 4 and (r.errors, r.backed_off) == (1, 1)
    s = source(conn, bad)
    assert (s["consecutive_errors"], s["next_fetch_after"]) == (4, now + timedelta(days=7))

    # The fifth, and then the sixth: blocked and inactive.
    run, now = night(conn, 16)
    assert go(conn, run, web, now).backed_off == 1
    assert source(conn, bad)["consecutive_errors"] == 5
    run, now = night(conn, 23)
    r = go(conn, run, web, now)
    assert (r.errors, r.blocked, r.backed_off) == (1, 1, 0)
    s = source(conn, bad)
    assert (s["consecutive_errors"], s["fetch_state"], s["active"]) == (6, "blocked", False)
    assert asked() == 6

    # Blocked stays blocked, even when the site would answer again.
    web.routes[(NW, "/cards/a")] = page("Northwind Azure Card")
    run, now = night(conn, 40)
    r = go(conn, run, web, now)
    assert asked() == 6 and r.blocked == 0
    assert source(conn, bad)["fetch_state"] == "blocked"
    assert web.agents == {UA}  # the same user agent throughout


@pytestmark_db
def test_stage_success_resets_the_error_count(conn):
    web = Web({(NW, "/cards/a"): 403})
    sid = add_source(conn, f"https://{NW}/cards/a")
    for n in (0, 1):
        go_night(conn, n, web)
    assert source(conn, sid)["consecutive_errors"] == 2

    web.routes[(NW, "/cards/a")] = page("Northwind Azure Card")
    r = go_night(conn, 2, web)
    assert len(r.changed) == 1
    s = source(conn, sid)
    assert (s["consecutive_errors"], s["next_fetch_after"], s["fetch_state"]) == (0, None, "ok")

    # Two more refusals start from zero: no hold.
    web.routes[(NW, "/cards/a")] = 403
    for n in (3, 4):
        assert go_night(conn, n, web).backed_off == 0
    assert source(conn, sid)["consecutive_errors"] == 2

    # An unchanged page is a success too, and so is a held source answering again.
    conn.execute(
        "UPDATE sources SET consecutive_errors = 5, next_fetch_after = %s WHERE id = %s",
        (NOW, sid),
    )
    conn.commit()
    web.routes[(NW, "/cards/a")] = page("Northwind Azure Card")
    r = go_night(conn, 5, web)
    assert r.unchanged == 1
    s = source(conn, sid)
    assert (s["consecutive_errors"], s["next_fetch_after"], s["active"]) == (0, None, True)


@pytestmark_db
@pytest.mark.parametrize("answer", [404, 410, 500, "<html>not the pdf</html>"])
def test_stage_a_dead_link_backs_off_like_a_refusal(conn, answer):
    web = Web({(NW, "/terms.pdf"): answer})
    sid = add_source(
        conn, f"https://{NW}/terms.pdf", tier=1, source_type="issuer_document", format="pdf"
    )
    for n in range(3):
        run, now = night(conn, n)
        r = go(conn, run, web, now)
        assert (r.errors, r.backed_off, r.blocked) == (1, int(n == 2), 0)
        # Unlike a refusal it may be asked again the same night, but a night counts once.
        go(conn, run, web, now)
        assert source(conn, sid)["consecutive_errors"] == n + 1
    asked = len(web.paths(NW))
    for n in range(3, 9):
        assert go_night(conn, n, web).backed_off == 1
    assert len(web.paths(NW)) == asked  # nothing is spent on it for a week
    for n in (9, 16, 23):
        go_night(conn, n, web)
    s = source(conn, sid)
    assert (s["consecutive_errors"], s["fetch_state"], s["active"]) == (6, "blocked", False)


@pytestmark_db
def test_stage_a_blocked_source_turned_on_again_starts_from_zero(conn):
    web = Web({(NW, "/cards/a"): 404})
    sid = add_source(conn, f"https://{NW}/cards/a")
    conn.execute(
        "UPDATE sources SET fetch_state = 'blocked', consecutive_errors = 6, active = true"
        " WHERE id = %s",
        (sid,),
    )
    conn.commit()
    r = go_night(conn, 0, web)
    assert (r.errors, r.blocked) == (1, 0)
    s = source(conn, sid)
    assert (s["consecutive_errors"], s["fetch_state"], s["active"]) == (1, "ok", True)


# Storage and time (H2, M4)


@pytestmark_db
def test_stage_store_budget_leaves_the_rest_due(conn, monkeypatch):
    monkeypatch.setattr("scraper.fetch.stage.MB", 1000)
    web = Web({(NW, f"/cards/{i}"): page(f"Northwind Card {i}") for i in range(4)})
    ids = [add_source(conn, f"https://{NW}/cards/{i}") for i in range(4)]
    run, now = night(conn, 0)
    size = len(page("Northwind Card 0"))
    assert 334 < size < 500  # three pages pass 1,000 bytes, two do not
    r = go(conn, run, web, now, max_store_mb=1, database_max_mb=10**6)
    assert [c.source_id for c in r.changed] == ids[:3] and r.stored_bytes == 3 * size
    assert r.budget_reached == CAP_STORE and r.partial_reason is None
    assert source(conn, ids[3])["last_fetched_at"] is None
    # The night has one allowance, however often the stage runs.
    again = go(conn, run, web, now, max_store_mb=1, database_max_mb=10**6)
    assert again.requests == 0 and again.budget_reached == CAP_STORE
    # An unchanged page stores nothing, so the next night reaches the last source.
    r2 = go_night(conn, 1, web, max_store_mb=1, database_max_mb=10**6)
    assert [c.source_id for c in r2.changed] == ids[3:]
    assert r2.unchanged == 3 and r2.stored_bytes == size


@pytestmark_db
def test_stage_every_due_listing_page_is_read_before_documents_use_up_the_store(conn, monkeypatch):
    """Production, 2026-12-25: heavy high-priority pages used up FETCH_MAX_STORE_MB two
    runs in a row, and 29 banks' listing pages were never asked for."""
    monkeypatch.setattr("scraper.fetch.stage.MB", 1000)
    paths = [f"/doc/{i}" for i in range(4)] + [f"/list/{i}" for i in range(2)] + ["/map/0"]
    web = Web({(NW, p): page(f"Northwind {p}") for p in paths})
    issuer = "INSERT INTO issuers (id, name, short_name) VALUES ('nw', 'Northwind', 'NW')"
    conn.execute(issuer)
    add_source(
        conn, f"https://{NW}/map/0", issuer_id="nw", role="sitemap", priority=100,
        cadence="monthly", origin="discovered", sitemap_url=f"https://{NW}/sitemap.xml",
    )  # fmt: skip
    for i in range(4):
        role = ("product", "document")[i % 2]
        add_source(conn, f"https://{NW}/doc/{i}", role=role, priority=90, cadence="monthly")
    for i in range(2):
        add_source(conn, f"https://{NW}/list/{i}", role="index", issuer_id="nw", cadence="weekly")

    def asked(n: int) -> list[str]:
        web.log.clear()
        go_night(conn, n, web, max_store_mb=1, database_max_mb=10**6)
        return [p for p in web.paths(NW) if p != "/robots.txt"]

    # The cap ends the first night after three pages, both listing pages among them.
    assert asked(0) == ["/list/0", "/list/1", "/doc/0"]
    # They are due again in a week, so the following nights belong to the rest.
    assert asked(1) == ["/doc/1", "/doc/2", "/doc/3"]
    assert asked(2) == ["/map/0"]
    assert asked(7) == ["/list/0", "/list/1"]


@pytestmark_db
def test_stage_pages_of_unconfirmed_cards_come_last_and_never_fill_the_database(conn):
    """P63: a candidate's own page comes after everything else, whatever its priority, and
    the documents linked from it after that, each only while the database has room."""
    paths = ["/terms/new", "/map/0", "/cards/new", "/terms/old"]
    web = Web({(NW, p): page(f"Northwind {p}") for p in paths})
    conn.execute("INSERT INTO issuers (id, name, short_name) VALUES ('nw', 'Northwind', 'NW')")
    for card, lifecycle in (("nw-new", "candidate"), ("nw-old", "listed")):
        conn.execute(
            "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network,"
            " lifecycle) VALUES (%s, 'nw', %s, %s, 'credit', 'visa', %s)",
            (card, card, card, lifecycle),
        )
    waiting = add_source(
        conn, f"https://{NW}/terms/new", role="document", card_product_id="nw-new", priority=900
    )
    add_source(
        conn, f"https://{NW}/map/0", issuer_id="nw", role="sitemap", origin="discovered",
        sitemap_url=f"https://{NW}/sitemap.xml",
    )  # fmt: skip
    add_source(
        conn, f"https://{NW}/cards/new", role="product", card_product_id="nw-new", priority=900
    )
    add_source(conn, f"https://{NW}/terms/old", role="document", card_product_id="nw-old")
    size_mb = conn.execute("SELECT pg_database_size(current_database()) AS n").fetchone()["n"] / MB
    conn.commit()
    r = go_night(conn, 0, web, database_max_mb=int(size_mb * 1.5))
    assert web.paths(NW) == ["/terms/old", "/map/0", "/cards/new"]
    assert (r.waiting_pages_left, r.partial_reason, r.errors) == (1, None, 0)
    assert source(conn, waiting)["last_fetched_at"] is None
    web.log.clear()
    r = go_night(conn, 1, web, database_max_mb=int(size_mb * 4))
    assert web.paths(NW)[-1] == "/terms/new" and r.waiting_pages_left == 0


@pytestmark_db
@pytest.mark.parametrize("cap", ["max_requests", "max_per_host"])
def test_stage_many_unconfirmed_cards_starve_no_listing_page_and_no_listed_card(conn, cap):
    first = ["/list", "/terms/old", "/cards/old", "/map/0"]
    many = [f"/cards/new{i}" for i in range(30)]
    web = Web({(NW, p): page(f"Northwind {p}") for p in [*first, *many]})
    conn.execute("INSERT INTO issuers (id, name, short_name) VALUES ('nw', 'Northwind', 'NW')")
    for card, lifecycle in (("nw-new", "candidate"), ("nw-old", "listed")):
        conn.execute(
            "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network,"
            " lifecycle) VALUES (%s, 'nw', %s, %s, 'credit', 'visa', %s)",
            (card, card, card, lifecycle),
        )
    for p in many:  # added first, and wanted most
        add_source(conn, f"https://{NW}{p}", role="product", card_product_id="nw-new", priority=900)
    add_source(
        conn, f"https://{NW}/map/0", issuer_id="nw", role="sitemap", origin="discovered",
        sitemap_url=f"https://{NW}/sitemap.xml",
    )  # fmt: skip
    add_source(conn, f"https://{NW}/cards/old", role="product", card_product_id="nw-old")
    add_source(conn, f"https://{NW}/terms/old", role="document", card_product_id="nw-old")
    add_source(conn, f"https://{NW}/list", role="index", issuer_id="nw")
    r = go_night(conn, 0, web, **{cap: 7})  # robots.txt is one of them
    asked = web.paths(NW)
    assert asked[0] == "/list" and set(asked[:4]) == set(first) and len(asked) == 6
    assert r.budget_reached is not None and r.errors == 0


@pytestmark_db
def test_stage_at_the_database_ceiling_asks_for_nothing_and_is_partial(conn):
    web = Web({(NW, "/cards/a"): page("Northwind Azure Card")})
    sid = add_source(conn, f"https://{NW}/cards/a")
    r = go(conn, new_run(conn), web, database_max_mb=1)  # an empty database is larger
    assert web.log == [] and r.requests == 0 and r.changed == []
    assert "DATABASE_MAX_MB" in r.partial_reason and "1 due sources left" in r.partial_reason
    assert source(conn, sid)["last_fetched_at"] is None
    assert go(conn, new_run(conn), web).partial_reason is None


@pytestmark_db
def test_stage_stops_at_its_deadline_and_keeps_what_it_has(conn):
    web = Web({(NW, f"/cards/{i}"): page(f"Northwind Card {i}") for i in range(3)})
    ids = [add_source(conn, f"https://{NW}/cards/{i}") for i in range(3)]
    done = len(ids) - 1
    r = go(
        conn, new_run(conn), web,
        clock=lambda: 100.0 if len(web.paths(NW)) >= done else 0.0, deadline=50.0,
    )  # fmt: skip
    assert [c.source_id for c in r.changed] == ids[:done]
    assert r.budget_reached == CAP_TIME and r.partial_reason is None
    assert source(conn, ids[done])["last_fetched_at"] is None


@pytestmark_db
def test_stage_a_low_priority_source_is_reached_under_a_full_budget(conn):
    """Ten sources due every night at a high priority, budget for four pages: the one
    with no issuer and priority 0 takes the fourth place once it has waited longest."""
    web = Web({(f"b{i}.test", "/"): page(f"Card {i}") for i in range(10)})
    web.routes[(TW, "/lounges")] = page("Tidewater Lounges")
    for i in range(10):
        add_source(conn, f"https://b{i}.test/", priority=1000)
    low = add_source(conn, f"https://{TW}/lounges", priority=0, created_at=NOW - timedelta(days=30))
    r = go_night(conn, 0, web, max_requests=8)
    assert low in [c.source_id for c in r.changed]


@pytestmark_db
def test_stage_uses_the_issuers_hosts_for_redirects(conn):
    conn.execute(
        "INSERT INTO issuers (id, name, short_name, domains)"
        " VALUES ('nw', 'Northwind Bank', 'Northwind', ARRAY['tidewater.test'])"
    )
    web = Web(
        {
            (NW, "/ok"): redirect("https://www.tidewater.test/card"),
            ("www.tidewater.test", "/card"): page("Northwind Azure Card"),
            (NW, "/bad"): redirect(f"https://{MR}/card"),
        }
    )
    ok = add_source(conn, f"https://{NW}/ok", issuer_id="nw")
    bad = add_source(conn, f"https://{NW}/bad", issuer_id="nw")
    run = new_run(conn)
    r = go(conn, run, web)
    assert [c.source_id for c in r.changed] == [ok] and r.errors == 1
    assert "another site refused" in fetches(conn, run)[bad]["error"]


@pytestmark_db
def test_stage_a_429_stops_the_host_for_the_night(conn):
    web = Web(
        {
            (NW, "/cards/a"): httpx.Response(429, headers={"Retry-After": "1"}),
            (NW, "/cards/b"): page("Northwind Basalt Card"),
            (TW, "/cards/c"): page("Tidewater Coral Card"),
        }
    )
    a = add_source(conn, f"https://{NW}/cards/a", priority=9)
    b = add_source(conn, f"https://{NW}/cards/b")
    c = add_source(conn, f"https://{TW}/cards/c")
    run, now = night(conn, 0)
    r = go(conn, run, web, now)
    assert web.paths(NW) == ["/cards/a"] and web.sleeps == []  # no retry, no second page
    assert ([x.source_id for x in r.changed], r.errors, r.skipped) == ([c], 1, 1)
    assert source(conn, a)["consecutive_errors"] == 1
    sb = source(conn, b)
    assert (sb["consecutive_errors"], sb["last_fetched_at"]) == (0, None)
    assert fetches(conn, run)[b]["outcome"] == "skipped"


@pytestmark_db
def test_stage_obeying_redirect_to_a_disallowed_url_sets_the_source_inactive(conn):
    web = Web(
        {
            (NW, "/go"): redirect(f"https://{NW}/members/card"),
            (NW, "/robots.txt"): f"User-agent: {UA.split('/')[0]}\nDisallow: /members/\n",
        }
    )
    sid = add_source(conn, f"https://{NW}/go")
    r = go(conn, new_run(conn), web, obey_robots=True)
    assert (r.disallowed, r.errors, r.requests) == (1, 0, 2)
    assert web.paths(NW) == ["/go"]
    assert source(conn, sid)["fetch_state"] == "disallowed"


# ---------------------------------------------------------------------------
# FETCH_OBEY_ROBOTS off, the default: every source is asked for (D100)
# ---------------------------------------------------------------------------


@pytestmark_db
def test_stage_by_default_fetches_what_robots_forbids_seeded_or_found(conn):
    web = Web(
        {
            (NW, "/robots.txt"): "User-agent: *\nDisallow: *.pdf\nDisallow: /offers/\n",
            (NW, "/docs/terms.pdf"): b"%PDF-1.7 Northwind terms, all invented",
            (NW, "/offers/a"): page("Northwind Offers"),
            (NW, "/cards/a"): page("Northwind Azure Card"),
        }
    )
    seeded = add_source(
        conn, f"https://{NW}/docs/terms.pdf", format="pdf", tier=1, source_type="issuer_document"
    )
    found = add_source(conn, f"https://{NW}/offers/a", origin="discovered")
    plain = add_source(conn, f"https://{NW}/cards/a")
    run, now = night(conn, 0)
    r = go(conn, run, web, now)  # no setting given: the default
    assert sorted(c.source_id for c in r.changed) == [seeded, found, plain]
    assert (r.disallowed, r.skipped, r.errors, r.robots_ignored) == (0, 0, 0, 2)
    assert r.requests == 4 and web.paths(NW, robots=True)[0] == "/robots.txt"
    for sid in (seeded, found):
        s = source(conn, sid)
        assert (s["fetch_state"], s["active"], s["last_fetched_at"]) == ("ok", True, now)
        assert s["last_sha256"] is not None and fetches(conn, run)[sid]["outcome"] == "new"
    r2 = go_night(conn, 1, web)
    assert (r2.unchanged, r2.disallowed, r2.robots_ignored) == (3, 0, 2)


@pytestmark_db
def test_stage_setting_decides_and_turning_it_off_puts_disallowed_sources_back(conn):
    web = Web(
        {
            (NW, "/robots.txt"): "User-agent: *\nDisallow: /offers/\n",
            (NW, "/offers/a"): page("Northwind Offers"),
            (NW, "/offers/b"): page("Northwind More Offers"),
            (TW, "/cards/c"): 403,
        }
    )
    a = add_source(conn, f"https://{NW}/offers/a")
    b = add_source(conn, f"https://{NW}/offers/b", origin="discovered")
    c = add_source(conn, f"https://{TW}/cards/c")
    conn.execute(
        "UPDATE sources SET fetch_state = 'blocked', active = false, consecutive_errors = 6"
        " WHERE id = %s",
        (c,),
    )
    conn.commit()
    obey = Settings(
        database_url="postgres://unused",
        openrouter_api_key="",
        fetch_host_delay_s=0,
        fetch_obey_robots=True,
    )

    # A night that obeys (as every night before D100 did) switches both off.
    run, now = night(conn, 0)
    r = go(conn, run, web, now, settings=obey, delay=None)
    assert (r.disallowed, r.robots_ignored, web.paths(NW)) == (2, 0, [])
    for sid in (a, b):
        s = source(conn, sid)
        assert (s["fetch_state"], s["active"]) == ("disallowed", False)
    # While it obeys they stay off.
    assert go_night(conn, 1, web, settings=obey, delay=None).disallowed == 0
    assert web.paths(NW) == []

    # The default again: both are on, due and fetched that same night.
    run, now = night(conn, 2)
    r = go(conn, run, web, now)
    assert sorted(x.source_id for x in r.changed) == [a, b] and r.robots_ignored == 2
    for sid in (a, b):
        s = source(conn, sid)
        assert (s["fetch_state"], s["active"], s["last_fetched_at"]) == ("ok", True, now)
    # A source blocked for refusals is not robots.txt's doing: it stays off.
    s = source(conn, c)
    assert (s["fetch_state"], s["active"], s["consecutive_errors"]) == ("blocked", False, 6)
    assert web.paths(TW) == []


@pytestmark_db
@pytest.mark.parametrize("answer", [503, redirect("/error")], ids=["503", "redirect loop"])
def test_stage_by_default_an_unreadable_robots_holds_no_host(conn, answer):
    web = Web(
        {
            (NW, "/robots.txt"): answer,
            (NW, "/error"): redirect("/error"),
            (NW, "/cards/a"): page("Northwind Azure Card"),
            (NW, "/cards/b"): page("Northwind Basalt Card"),
        }
    )
    a = add_source(conn, f"https://{NW}/cards/a")
    b = add_source(conn, f"https://{NW}/cards/b", origin="discovered")
    run, now = night(conn, 0)
    r = go(conn, run, web, now)
    assert (sorted(c.source_id for c in r.changed), r.skipped, r.errors) == ([a, b], 0, 0)
    assert (r.robots_unreadable, r.robots_ignored, r.disallowed) == (NW, 0, 0)  # still named
    assert web.paths(NW, robots=True).count("/robots.txt") == 1
    assert web.paths(NW)[-2:] == ["/cards/a", "/cards/b"]
    assert r.requests == (3 if answer == 503 else 8)  # the loop's hops count as requests


@pytestmark_db
def test_stage_by_default_budgets_still_apply(conn):
    web = Web(
        {(NW, "/robots.txt"): "User-agent: *\nDisallow: /\n"}
        | {(NW, f"/cards/{i}"): page(f"Northwind Card {i}") for i in range(4)}
    )
    nw = [add_source(conn, f"https://{NW}/cards/{i}") for i in range(4)]
    run, now = night(conn, 0)
    r = go(conn, run, web, now, max_per_host=3, max_requests=100)
    # Three requests to the host: robots.txt and two pages. The rest stay due.
    assert web.paths(NW, robots=True) == ["/robots.txt", "/cards/0", "/cards/1"]
    assert sorted(c.source_id for c in r.changed) == nw[:2]
    assert (r.budget_reached, r.requests, r.robots_ignored) == (CAP_HOST, 3, 2)
    assert set(fetches(conn, run)) == set(nw[:2])
    r2 = go_night(conn, 1, web, max_requests=2)
    assert (r2.budget_reached, r2.requests, r2.robots_ignored) == (CAP_TOTAL, 2, 1)


@pytestmark_db
def test_stage_by_default_backoff_and_block_still_apply(conn):
    web = Web({(NW, "/robots.txt"): "User-agent: *\nDisallow: /\n", (NW, "/cards/a"): 403})
    bad = add_source(conn, f"https://{NW}/cards/a")
    for n in (0, 1):
        r = go_night(conn, n, web)
        assert (r.errors, r.backed_off, r.robots_ignored) == (1, 0, 1)
    run, now = night(conn, 2)
    r = go(conn, run, web, now)
    assert (r.errors, r.backed_off) == (1, 1) and web.sleeps == []  # a 403 is never retried
    s = source(conn, bad)
    assert (s["consecutive_errors"], s["next_fetch_after"]) == (3, now + timedelta(days=7))
    r = go_night(conn, 3, web)  # on hold: not requested
    assert (r.skipped, r.backed_off, r.robots_ignored) == (1, 1, 0)
    for n in (9, 16):
        go_night(conn, n, web)
    r = go_night(conn, 23, web)
    assert r.blocked == 1 and len(web.paths(NW)) == 6
    s = source(conn, bad)
    assert (s["consecutive_errors"], s["fetch_state"], s["active"]) == (6, "blocked", False)
    # Blocked is not 'disallowed': the next night does not switch it on again.
    assert go_night(conn, 24, web).skipped == 1 and len(web.paths(NW)) == 6


@pytestmark_db
def test_stage_by_default_a_429_still_stops_the_host(conn):
    web = Web(
        {
            (NW, "/robots.txt"): "User-agent: *\nDisallow: /\n",
            (NW, "/cards/a"): httpx.Response(429, headers={"Retry-After": "1"}),
            (NW, "/cards/b"): page("Northwind Basalt Card"),
        }
    )
    a = add_source(conn, f"https://{NW}/cards/a", priority=9)
    b = add_source(conn, f"https://{NW}/cards/b")
    run, now = night(conn, 0)
    r = go(conn, run, web, now)
    assert web.paths(NW) == ["/cards/a"] and web.sleeps == []
    assert (r.errors, r.skipped) == (1, 1)
    assert source(conn, a)["consecutive_errors"] == 1
    assert fetches(conn, run)[b]["outcome"] == "skipped"


@pytestmark_db
def test_stage_by_default_follows_a_redirect_robots_forbids_but_not_off_its_hosts(conn):
    conn.execute(
        "INSERT INTO issuers (id, name, short_name, domains) VALUES"
        " ('northwind', 'Northwind Bank', 'Northwind', %s)",
        ([NW],),
    )
    web = Web(
        {
            (NW, "/robots.txt"): "User-agent: *\nDisallow: /members/\n",
            (NW, "/go"): redirect(f"https://{NW}/members/card"),
            (NW, "/members/card"): page("Northwind Members Card"),
            (NW, "/away"): redirect(f"https://{TW}/cards/b"),
        }
    )
    ok = add_source(conn, f"https://{NW}/go", issuer_id="northwind")
    away = add_source(conn, f"https://{NW}/away", issuer_id="northwind")
    run, now = night(conn, 0)
    r = go(conn, run, web, now)
    assert ([c.source_id for c in r.changed], r.errors, r.disallowed) == ([ok], 1, 0)
    assert "another site refused" in fetches(conn, run)[away]["error"]
    assert TW not in {h for h, _ in web.log}


# ---------------------------------------------------------------------------
# The production database as D100 found it: only the 13 sources left on that
# robots.txt kept us from (db/seeds/GAPS.md), all HTTP faked
# ---------------------------------------------------------------------------

SEEDS = Path(__file__).resolve().parents[3] / "db" / "seeds"
ICICI, HSBC, AXIS = "www.icici.bank.in", "www.hsbc.bank.in", "www.axis.bank.in"


def production_shaped(conn) -> tuple[Web, list[int], list[int]]:
    """Seeds applied; only the 13 sources left on. Returns the faked sites, the 8
    PDFs the banks' robots.txt disallows and the 5 Axis sources behind a robots.txt
    that is a redirect loop."""
    seeds = sorted(SEEDS.glob("[0-9]*.sql"))
    known = [f for f in seeds if f.name < "0316"]  # 0316 adds an Axis source D100 did not know
    for f in known:
        conn.execute(f.read_text(encoding="utf-8"))
    rows = conn.execute(
        "SELECT id, url, format FROM sources WHERE active AND (url LIKE %s OR url LIKE %s"
        " OR url LIKE %s) ORDER BY id",
        (f"https://{ICICI}/%.pdf", f"https://{HSBC}/%.pdf", f"https://{AXIS}/%"),
    ).fetchall()
    for f in seeds[len(known) :]:
        conn.execute(f.read_text(encoding="utf-8"))
    conn.execute(
        "UPDATE sources SET active = false WHERE id <> ALL(%s)", ([r["id"] for r in rows],)
    )
    conn.commit()
    web = Web(
        {
            (ICICI, "/robots.txt"): "User-agent: *\nDisallow: *.pdf\n",
            (HSBC, "/robots.txt"): "User-agent: *\nDisallow: /*.pdf$\n",
            (AXIS, "/robots.txt"): redirect("/error"),
            (AXIS, "/error"): redirect("/error"),
        }
    )
    for r in rows:
        url = httpx.URL(r["url"])
        body = f"{r['url']} " * 20
        web.routes[(url.host, url.path)] = (
            f"%PDF-1.7 {body}".encode() if r["format"] == "pdf" else page(body)
        )
    pdfs = [r["id"] for r in rows if AXIS not in r["url"]]
    axis = [r["id"] for r in rows if AXIS in r["url"]]
    assert (len(pdfs), len(axis)) == (8, 5)
    return web, pdfs, axis


@pytestmark_db
def test_production_upgrade_the_thirteen_sources_are_due_and_fetched(conn, monkeypatch):
    # The seeded banks' sitemaps have tests of their own (test_sitemaps.py).
    monkeypatch.setattr("scraper.fetch.stage.due_issuers", lambda *_: [])
    web, pdfs, axis = production_shaped(conn)

    # Before D100 (the same as FETCH_OBEY_ROBOTS=true): 8 switched off, Axis never asked.
    run, now = night(conn, 0)
    r = go(conn, run, web, now, obey_robots=True)
    assert (len(r.changed), r.disallowed, r.errors, r.robots_unreadable) == (0, 8, 0, AXIS)
    states = conn.execute(
        "SELECT fetch_state, active, count(*) AS n FROM sources WHERE id = ANY(%s) GROUP BY 1, 2",
        (pdfs + axis,),
    ).fetchall()
    assert sorted((s["fetch_state"], s["active"], s["n"]) for s in states) == [
        ("disallowed", False, 8),
        ("ok", True, 5),
    ]
    off = conn.execute("SELECT count(*) AS n FROM sources WHERE NOT active").fetchone()["n"]
    blocked = conn.execute(
        "SELECT count(*) AS n FROM sources WHERE fetch_state = 'blocked'"
    ).fetchone()["n"]
    assert blocked > 0
    assert {p for h, p in web.log if p not in ("/robots.txt", "/error")} == set()

    # The first night of this version, nothing run by hand: all 13 are due and fetched.
    run, now = night(conn, 1)
    r = go(conn, run, web, now)
    assert sorted(c.source_id for c in r.changed) == sorted(pdfs + axis)
    assert (r.disallowed, r.errors, r.robots_ignored) == (0, 0, 8)
    assert r.robots_unreadable == AXIS
    rows = conn.execute(
        "SELECT DISTINCT fetch_state, active, last_fetched_at, last_sha256 IS NOT NULL AS stored"
        " FROM sources WHERE id = ANY(%s)",
        (pdfs + axis,),
    ).fetchall()
    assert [tuple(x.values()) for x in rows] == [("ok", True, now, True)]
    # Nothing else was switched on: the sources 0311 blocked stay blocked.
    after = conn.execute(
        "SELECT count(*) FILTER (WHERE NOT active) AS off,"
        " count(*) FILTER (WHERE fetch_state = 'blocked') AS blocked,"
        " count(*) FILTER (WHERE fetch_state = 'disallowed') AS disallowed FROM sources"
    ).fetchone()
    assert (after["off"], after["blocked"], after["disallowed"]) == (off - 8, blocked, 0)

    # The night after changes no state: nothing is left to switch on.
    r = go_night(conn, 2, web)
    assert (r.disallowed, r.errors, len(r.changed)) == (0, 0, 0)
    assert r.unchanged >= 1 and r.robots_ignored >= 1  # the sources due daily, read again
