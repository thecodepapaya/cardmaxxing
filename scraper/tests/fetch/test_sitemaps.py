"""Banks' sitemaps: reading the files, the walk, and what fetch does with the pages
found (server-interfaces.md 4.4). Banks, cards and hosts are invented."""

from __future__ import annotations

import dataclasses
import gzip
from datetime import timedelta

import pytest

from scraper.core.cardpaths import SiteRules
from scraper.core.config import Settings
from scraper.fetch import sitemaps
from scraper.fetch.sitemaps import SitemapError, file_score, gunzip, parse_sitemap, walk
from tests.fetch.test_politeness import NW, Web, add_source, go, names, night, page, source  # noqa: F401

SITE = f"https://{NW}"
NS = "http://www.sitemaps.org/schemas/sitemap/0.9"
SETTINGS = Settings(database_url="postgres://unused", openrouter_api_key="test-key-not-real")


def urlset(*urls: str) -> bytes:
    body = "".join(f"<url><loc>{u}</loc></url>" for u in urls)
    return f'<?xml version="1.0"?><urlset xmlns="{NS}">{body}</urlset>'.encode()


def index(*urls: str) -> bytes:
    body = "".join(f"<sitemap><loc>{u}</loc></sitemap>" for u in urls)
    return f'<sitemapindex xmlns="{NS}">{body}</sitemapindex>'.encode()


# -- the files ---------------------------------------------------------------


def test_a_sitemap_and_an_index():
    parsed = parse_sitemap(urlset(f"{SITE}/a?x=1&amp;y=2", f" {SITE}/b "))
    assert (parsed.index, parsed.urls) == (False, (f"{SITE}/a?x=1&y=2", f"{SITE}/b"))
    assert parse_sitemap(index(f"{SITE}/s1.xml")).index
    # Without a namespace, compressed, and with an entry's image, which is no page.
    odd = (
        "<urlset xmlns:i='urn:i'><url><loc>https://a.example/1</loc>"
        "<i:image><i:loc>https://a.example/1.png</i:loc></i:image></url></urlset>"
    )
    assert parse_sitemap(gzip.compress(odd.encode())).urls == ("https://a.example/1",)


@pytest.mark.parametrize(
    "body",
    [
        b"",
        b"<html><body>Not found</body></html>",
        b"<urlset><url><loc>https://a.example/1</loc>",
        b"\x1f\x8bnot really gzip",
        gzip.compress(urlset("https://a.example/1"))[:-12],
        b"<urlset>" + b"<a>" * 50 + b"</a>" * 50 + b"</urlset>",
        b"<?xml version='1.0' encoding='no-such'?><urlset/>",
    ],
)
def test_what_is_no_sitemap_is_refused(body):
    with pytest.raises(SitemapError):
        parse_sitemap(body)


@pytest.mark.parametrize(
    "doctype",
    [
        '<!DOCTYPE urlset [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;">]>',
        '<!DOCTYPE urlset [<!ENTITY a SYSTEM "file:///etc/passwd">]>',
        '<!DOCTYPE urlset SYSTEM "http://evil.example/x.dtd">',
    ],
)
def test_hostile_xml_is_refused_at_its_document_type(doctype):
    body = f"<?xml version='1.0'?>{doctype}<urlset><url><loc>&a;</loc></url></urlset>"
    with pytest.raises(SitemapError, match="document type"):
        parse_sitemap(body.encode())


def test_a_gzip_bomb_is_never_unpacked_past_the_limit(monkeypatch):
    bomb = gzip.compress(b"<urlset>" + b" " * 5_000_000)
    with pytest.raises(SitemapError, match="unpacked"):
        gunzip(bomb, 1_000_000)
    monkeypatch.setattr(sitemaps, "MAX_URLS", 2)
    with pytest.raises(SitemapError, match="entries"):
        parse_sitemap(urlset("https://a.example/1", "https://a.example/2", "https://a.example/3"))


def test_which_files_of_an_index_are_worth_a_request():
    order = ["credit-cards-sitemap.xml", "product-sitemap.xml", "page-sitemap.xml", "s-1.xml"]
    assert [file_score(f"{SITE}/{n}") for n in order] == [3, 2, 1, 0]
    for never in ("post-blog.xml", "image-sitemap.xml", "branch.xml", "home-loans.xml", "hi.xml"):
        assert file_score(f"{SITE}/{never}") is None
    assert file_score(f"{SITE}/hi/cards.xml") is None


# -- the walk ----------------------------------------------------------------


def run_walk(web: Web, rules: dict | None = None, *, hosts=(NW,), requests: int = 50):
    fetcher = web.fetcher(obey=False)
    left = [requests]

    def may_ask() -> bool:
        left[0] -= 1
        return left[0] >= 0

    return walk(
        fetcher,
        web.robots,
        website=f"{SITE}/",
        hosts=list(hosts),
        rules=SiteRules.of(rules),
        may_ask=may_ask,
    )


def test_robots_names_an_index_whose_card_files_are_read():
    web = Web(
        {
            (NW, "/robots.txt"): f"User-agent: *\nDisallow:\nSitemap: {SITE}/maps/index.xml\n",
            (NW, "/maps/index.xml"): index(
                f"{SITE}/maps/blog.xml",  # never asked for: an unexpected request fails the test
                f"{SITE}/maps/cards.xml.gz",
                "https://elsewhere.example/cards.xml",
                f"{SITE}/maps/index.xml",  # itself
            ),
            (NW, "/maps/cards.xml.gz"): gzip.compress(
                urlset(
                    f"http://{NW}/credit-cards/aurora-credit-card",
                    f"{SITE}/nri/personal/credit-cards/aurora-credit-card",
                    f"{SITE}/hi/credit-cards/aurora-credit-card",
                    f"{SITE}/credit-cards",
                    f"{SITE}/credit-cards/fees-and-charges",
                    f"{SITE}/debit-cards/skyline-debit-card",
                    "https://elsewhere.example/credit-cards/foreign-credit-card",
                    "javascript:alert(1)",
                )
            ),
        }
    )
    found = run_walk(web)
    assert (found.result, found.files, found.urls) == ("ok", 2, 8)
    assert found.pages == [
        (f"{SITE}/credit-cards/aurora-credit-card", f"{SITE}/maps/cards.xml.gz"),
        (f"{SITE}/debit-cards/skyline-debit-card", f"{SITE}/maps/cards.xml.gz"),
    ]


def test_one_malformed_address_does_not_cost_the_bank_its_sitemap():
    good = f"{SITE}/credit-cards/aurora-credit-card"
    odd = [
        "https://[bad/credit-cards/x-credit-card",
        f"http://{NW}:abc/credit-cards/x-credit-card",
        f"{SITE}/credit-cards/x y-credit-card",
        f"https://{NW}./credit-cards/x-credit-card",
        f"https://elsewhere.example\\@{NW}/credit-cards/x-credit-card",
        f"//{NW}/credit-cards/x-credit-card",
        "https://10.0.0.1/credit-cards/x-credit-card",
    ]
    web = Web(
        {
            (NW, "/sitemap.xml"): index("https://[bad/s.xml", "/cards.xml"),
            (NW, "/cards.xml"): urlset(*odd, good),
        }
    )
    found = run_walk(web)
    assert (found.result, [p for p, _ in found.pages]) == ("ok", [good])


def test_without_robots_the_usual_addresses_are_tried_until_one_is_a_sitemap():
    web = Web(
        {
            (NW, "/sitemap.xml"): "<html><body>Welcome</body></html>",
            (NW, "/sitemap_index.xml"): urlset(f"{SITE}/cards/aurora-credit-card"),
        }
    )
    found = run_walk(web)
    assert (found.result, len(found.pages)) == ("ok", 1)
    gone = Web({(NW, p): 404 for p in sitemaps.USUAL_PATHS})
    assert run_walk(gone).result == "none"
    assert run_walk(Web({**gone.routes, (NW, "/sitemap.xml"): 500})).result.startswith("failed: ")


def test_a_sitemap_the_rules_name_is_read_instead_and_the_paths_they_add():
    web = Web(
        {
            (NW, "/in.xml"): urlset(f"{SITE}/plastic/aurora/show"),
            (NW, "/robots.txt"): f"Sitemap: {SITE}/world.xml\n",
        }
    )
    rules = {
        "sitemaps": [f"{SITE}/in.xml"],
        "include": [{"path": "/plastic/*/show", "kind": "credit"}],
    }
    assert run_walk(web, rules).pages == [(f"{SITE}/plastic/aurora/show", f"{SITE}/in.xml")]


def test_a_walk_has_limits_and_says_when_it_hit_them(monkeypatch):
    children = [f"{SITE}/page-{n}.xml" for n in range(30)]
    web = Web({(NW, "/sitemap.xml"): index(*children)})
    for n, child in enumerate(children):
        web.routes[(NW, child.removeprefix(SITE))] = urlset(f"{SITE}/cards/a{n}-credit-card")
    found = run_walk(web)
    assert (found.result, found.files) == ("truncated", sitemaps.MAX_FILES)
    monkeypatch.setattr(sitemaps, "MAX_CARD_PAGES", 5)
    assert len(run_walk(web).pages) == 5
    with pytest.raises(sitemaps._CutShort):
        run_walk(web, requests=3)


def test_an_index_that_leads_on_for_ever_ends():
    web = Web()
    for n in range(10):
        path = "/sitemap.xml" if n == 0 else f"/s{n}.xml"
        web.routes[(NW, path)] = index(f"{SITE}/s{n + 1}.xml")
    assert run_walk(web).files == sitemaps.MAX_DEPTH + 1


# -- the fetch stage ---------------------------------------------------------


def add_issuer(conn, issuer_id="northwind", host=NW, rules: str | None = None) -> None:
    conn.execute(
        "INSERT INTO issuers (id, name, short_name, issuer_type, website, domains, size_rank)"
        " VALUES (%s, %s, %s, 'private', %s, %s, 5)",
        (issuer_id, f"{issuer_id} Bank", issuer_id, f"https://{host}/", [host]),
    )
    if rules:
        conn.execute(
            "INSERT INTO issuer_sitemaps (issuer_id, rules) VALUES (%s, %s)", (issuer_id, rules)
        )
    conn.commit()


def site(host: str, *cards: str) -> dict:
    pages = {(host, f"/credit-cards/{c}-credit-card"): page(f"{c} Credit Card") for c in cards}
    return {(host, "/sitemap.xml"): urlset(*(f"https://{h}{p}" for h, p in pages)), **pages}


def stage(conn, web, n, **settings):
    run, now = night(conn, n)
    return go(conn, run, web, now, settings=dataclasses.replace(SETTINGS, **settings))


def sitemap_sources(conn):
    rows = conn.execute(
        "SELECT * FROM sources WHERE sitemap_url IS NOT NULL ORDER BY id"
    ).fetchall()
    conn.commit()
    return rows


@pytest.mark.db
def test_pages_are_registered_one_night_and_fetched_from_the_next(conn):
    add_issuer(conn)
    add_source(conn, f"{SITE}/credit-cards", issuer_id="northwind", role="index", cadence="monthly")
    web = Web({(NW, "/credit-cards"): page("Cards"), **site(NW, "aurora", "skyline", "zephyr")})

    r = stage(conn, web, 0)
    assert (r.sitemaps_walked, r.sitemaps_failed, r.sitemap_pages_added) == (1, 0, 3)
    assert web.paths(NW) == ["/credit-cards", "/sitemap.xml"]  # the sources first
    for s in sitemap_sources(conn):
        assert (s["role"], s["origin"], s["cadence"], s["tier"]) == (
            "sitemap",
            "discovered",
            "monthly",
            2,
        )
        assert (s["sitemap_url"], s["last_sha256"]) == (f"{SITE}/sitemap.xml", None)

    web.log.clear()
    r = stage(conn, web, 1, sitemap_max_pages_per_issuer=2)
    assert (len(r.changed), r.sitemap_pages_left, r.sitemaps_walked) == (2, 1, 0)
    r = stage(conn, web, 2, sitemap_max_pages_per_issuer=2)
    assert (len(r.changed), r.sitemap_pages_left) == (1, 0)
    assert len(web.paths(NW)) == 3  # each page once, the sitemap not again

    # Another week, another walk: nothing new, nothing added.
    r = stage(conn, web, 7)
    assert (r.sitemaps_walked, r.sitemap_pages_added) == (1, 0)
    assert len(sitemap_sources(conn)) == 3


@pytest.mark.db
def test_the_same_night_run_again_keeps_the_caps(conn):
    add_issuer(conn)
    web = Web(site(NW, "aurora", "skyline", "zephyr"))
    stage(conn, web, 0)
    web.log.clear()
    for _ in range(2):
        r = stage(conn, web, 1, sitemap_max_pages_per_issuer=1)
        assert r.sitemap_pages_left == 2
    assert len(web.paths(NW)) == 1


@pytest.mark.db
def test_a_known_page_or_cards_page_is_not_registered_again(conn):
    add_issuer(conn)
    add_source(conn, f"http://{NW.removeprefix('www.')}/credit-cards/Aurora-credit-card.html", issuer_id="northwind",
               active=False)  # fmt: skip
    conn.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, lifecycle, product_url)"
        " VALUES ('northwind-skyline', 'northwind', 'Skyline', 'Skyline', 'credit', 'rejected', %s)",
        (f"{SITE}/credit-cards/skyline-credit-card/",),
    )
    conn.commit()
    r = stage(conn, Web(site(NW, "aurora", "skyline", "zephyr")), 0)
    assert r.sitemap_pages_added == 1
    assert [s["url"] for s in sitemap_sources(conn)] == [f"{SITE}/credit-cards/zephyr-credit-card"]


@pytest.mark.db
def test_the_request_cap_leaves_banks_for_a_later_night(conn):
    hosts = [f"bank{n}.example" for n in range(3)]
    web = Web()
    for n, host in enumerate(hosts):
        add_issuer(conn, f"bank{n}", host)
        web.routes |= site(host, f"card{n}")
    # robots.txt and the sitemap of one bank; then the cap.
    r = stage(conn, web, 0, sitemap_max_requests=2)
    assert (r.sitemaps_walked, r.sitemaps_left, r.requests) == (1, 2, 2)
    r = stage(conn, web, 1, sitemap_max_requests=2, sitemap_max_pages=0)
    assert (r.sitemaps_walked, r.sitemaps_left, r.sitemap_pages_left) == (1, 1, 1)
    # Off: nothing is asked for.
    web.log.clear()
    r = stage(conn, web, 2, sitemap_max_requests=0, sitemap_max_pages=0)
    assert (r.sitemaps_walked, r.sitemaps_left, web.log) == (0, 0, [])


@pytest.mark.db
def test_a_refusal_costs_the_sources_nothing_and_waits_two_weeks(conn):
    add_issuer(conn)
    add_issuer(conn, "quiet", "quiet.example", rules='{"off": "too many files"}')
    sid = add_source(conn, f"{SITE}/credit-cards", issuer_id="northwind", role="index")
    web = Web(
        {(NW, "/credit-cards"): page("Cards"), **{(NW, p): 403 for p in sitemaps.USUAL_PATHS}}
    )
    r = stage(conn, web, 0)
    assert (len(r.changed), r.errors, r.sitemaps_walked, r.sitemaps_failed) == (1, 0, 1, 1)
    assert source(conn, sid)["consecutive_errors"] == 0
    row = conn.execute("SELECT * FROM issuer_sitemaps WHERE issuer_id = 'northwind'").fetchone()
    conn.commit()
    assert row["result"].startswith("failed: ")
    assert row["next_walk_after"] - row["walked_at"] == timedelta(days=14, hours=-1)
    assert not [h for h, _ in web.log if h == "quiet.example"]
