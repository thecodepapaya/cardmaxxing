"""Polite, bounded fetching (server-interfaces.md 4.4, fetch): robots.txt, request
budgets, work order and back-off. Every bank here is invented and all HTTP is
faked with httpx's MockTransport; the stage tests add a throwaway Postgres."""

from __future__ import annotations

from collections.abc import Callable
from datetime import UTC, date, datetime, timedelta

import httpx
import pytest

from scraper.core.config import Settings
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

    def fetcher(self, **kw) -> PoliteFetcher:
        kw.setdefault("delay", 0.0)
        f = PoliteFetcher(self.client, sleep=self.sleeps.append, **kw)
        f.gate = RobotsCache(f, UA).check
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
def test_stage_disallowed_source_is_not_requested_and_goes_inactive(conn):
    web = Web(
        {
            (NW, "/robots.txt"): "User-agent: *\nDisallow: /offers/\n",
            (NW, "/cards/a"): page("Northwind Azure Card"),
        }
    )
    ok = add_source(conn, f"https://{NW}/cards/a")
    no = add_source(conn, f"https://{NW}/offers/a")
    run, now = night(conn, 0)
    r = go(conn, run, web, now)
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
    r2 = go(conn, run2, web, now2)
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
def test_stage_unreadable_robots_holds_the_host_and_the_sources_stay_due(conn, answer):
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
    r = go(conn, run, web, now)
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
    again = go(conn, run, web, now)
    assert web.paths(NW, robots=True) == ["/robots.txt"] and again.skipped == 2

    # The next night robots.txt answers and both are fetched.
    web.routes[(NW, "/robots.txt")] = "User-agent: *\nAllow: /\n"
    run2, now2 = night(conn, 1)
    r2 = go(conn, run2, web, now2)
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
def test_stage_redirect_to_a_disallowed_url_sets_the_source_inactive(conn):
    web = Web(
        {
            (NW, "/go"): redirect(f"https://{NW}/members/card"),
            (NW, "/robots.txt"): f"User-agent: {UA.split('/')[0]}\nDisallow: /members/\n",
        }
    )
    sid = add_source(conn, f"https://{NW}/go")
    r = go(conn, new_run(conn), web)
    assert (r.disallowed, r.errors, r.requests) == (1, 0, 2)
    assert web.paths(NW) == ["/go"]
    assert source(conn, sid)["fetch_state"] == "disallowed"
