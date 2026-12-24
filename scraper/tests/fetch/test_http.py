import httpx
import pytest

from scraper.fetch.http import FetchError, PoliteFetcher


def fetcher(client, **kw):
    sleeps: list[float] = []
    f = PoliteFetcher(client, delay=kw.pop("delay", 0.0), sleep=sleeps.append, **kw)
    return f, sleeps


def test_sends_headers_and_user_agent(site, client):
    site.serve("/p", "<p>hi</p>")
    f, _ = fetcher(client)
    resp = f.get(site.url("/p"))
    assert resp.status == 200 and resp.body == b"<p>hi</p>"
    headers = site.requests[0][1]
    assert headers["user-agent"] == "cardmaxxing-scraper/test"
    assert "text/html" in headers["accept"] and headers["accept-language"].startswith("en")


def test_retries_server_errors_then_succeeds(site, client):
    route = site.serve("/p", "ok", fail_first=[503, 502])
    f, sleeps = fetcher(client)
    assert f.get(site.url("/p")).body == b"ok"
    assert route.hits == 3
    assert len(sleeps) == 2 and sleeps[1] > sleeps[0]  # exponential backoff


def test_honours_retry_after(site, client):
    site.serve("/p", "ok", fail_first=[503], headers={"Retry-After": "7"})
    f, sleeps = fetcher(client)
    f.get(site.url("/p"))
    assert sleeps == [7.0]


def test_gives_up_after_retries(site, client):
    route = site.serve("/p", "x", fail_first=[500, 500, 500, 500, 500])
    f, _ = fetcher(client, retries=2)
    with pytest.raises(FetchError, match="HTTP 500 after 3 attempts") as e:
        f.get(site.url("/p"))
    assert e.value.http_status == 500 and route.hits == 3


def test_client_errors_are_not_retried(site, client):
    f, _ = fetcher(client)
    with pytest.raises(FetchError, match="HTTP 404") as e:
        f.get(site.url("/missing"))
    assert e.value.http_status == 404
    assert len(site.requests) == 1


def test_connection_failure_is_a_refusal_and_not_retried(client):
    f, sleeps = fetcher(client, retries=3)
    with pytest.raises(FetchError, match="connection failed: ") as e:
        f.get("http://127.0.0.1:1/")
    assert e.value.refusal and e.value.http_status is None and sleeps == []


def test_follows_redirects(site, client):
    site.serve("/old", "", status=301, headers={"Location": "/new"})
    site.serve("/new", "moved")
    f, _ = fetcher(client)
    resp = f.get(site.url("/old"))
    assert resp.body == b"moved" and resp.final_url.endswith("/new")


def test_politeness_gap_per_host(site, client):
    site.serve("/a", "a")
    site.serve("/b", "b")
    now = [100.0]
    sleeps: list[float] = []
    f = PoliteFetcher(client, delay=2.0, sleep=sleeps.append, clock=lambda: now[0])
    f.get(site.url("/a"))
    now[0] += 0.5
    f.get(site.url("/b"))
    assert sleeps == [pytest.approx(1.5)]
    now[0] += 10
    f.get(site.url("/a"))
    assert sleeps == [pytest.approx(1.5)]


def test_oversized_body_rejected(site, client, monkeypatch):
    monkeypatch.setattr("scraper.fetch.http.MAX_BYTES", 10)
    site.serve("/big", b"x" * 100)
    f, _ = fetcher(client)
    with pytest.raises(FetchError, match="larger than"):
        f.get(site.url("/big"))


def test_timeout_is_a_refusal_and_not_retried():
    calls = []

    def handler(request):
        calls.append(1)
        raise httpx.ReadTimeout("slow", request=request)

    with httpx.Client(transport=httpx.MockTransport(handler)) as c:
        f, sleeps = fetcher(c, retries=3)
        with pytest.raises(FetchError, match="timed out: ReadTimeout") as e:
            f.get("http://example.test/")
        assert e.value.refusal and len(calls) == 1 and sleeps == []
