"""Banks' sitemaps: find, walk, and register the pages that look like a card's own
(server-interfaces.md 4.4, "Sitemaps"; decisions.md P47). Deterministic, no model.

Part of the fetch stage, because it makes requests: the walk uses the stage's own
fetcher, so its requests count against FETCH_MAX_REQUESTS and FETCH_MAX_PER_HOST, keep
the host delay and Crawl-delay, and stop at a refusal like any other. It runs after
the night's sources, on requests kept back for it (SITEMAP_MAX_REQUESTS), so a site
that refuses its sitemap never costs that night's reading of its pages.

What it writes is rows of ``sources`` with role ``sitemap``: the next night's fetch
reads them, a few per bank, and discover decides what each page is. The sitemap files
themselves are not stored: nothing is cited from them.
"""

from __future__ import annotations

import logging
import re
import zlib
from collections.abc import Callable
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from typing import Any
from urllib.parse import unquote, urljoin, urlsplit
from xml.parsers import expat

from scraper.core.cardpaths import SiteRules, card_pages, https, on_site, url_key

from .http import BudgetReached, FetchError, HostHeld, HttpResponse, PoliteFetcher
from .robots import RobotsCache
from .scrapingbee import PLAIN, ScrapingBee

log = logging.getLogger("scraper.fetch")

WALK_EVERY = timedelta(days=7)
# After a walk that failed (refused, unreadable) or found no sitemap at all.
RETRY_AFTER = timedelta(days=14)
# Limits of one bank's walk. A file of the sitemap protocol holds at most 50,000 URLs.
MAX_FILES = 15
MAX_DEPTH = 3
MAX_FILE_BYTES = 12 * 1024 * 1024
MAX_WALK_BYTES = 48 * 1024 * 1024
MAX_URLS = 200_000
# More new card pages than any bank has cards: a rule went wrong, or the file is junk.
MAX_CARD_PAGES = 400
# Files of one walk a refusing site may cost a credit for (never with JavaScript).
MAX_PAID_FILES = 5
USUAL_PATHS = ("/sitemap.xml", "/sitemap_index.xml", "/sitemap-index.xml")

_NAMESPACE_SEP = "\x1f"
_NEVER = re.compile(
    r"(^|[^a-z])(blogs?|news|articles?|press|pdfs?|images?|videos?|media|offers?|branch(es)?|"
    r"atms?|locations?|locator|careers?|tenders?|forms?|loans?|insurance)([^a-z]|$)"
)
_LANGUAGE = re.compile(
    r"(^|[^a-z])(hi|hin|hindi|ta|tamil|te|telugu|mr|marathi|bn|bengali|gu|gujarati|kn|kannada|"
    r"ml|malayalam|pa|punjabi|or|odia|as|assamese|ur|urdu)([^a-z]|$)"
)


class SitemapError(Exception):
    """The body is not a sitemap this code will read."""


@dataclass(frozen=True)
class Sitemap:
    index: bool  # its entries are sitemaps, not pages
    urls: tuple[str, ...]


def gunzip(body: bytes, limit: int = MAX_FILE_BYTES) -> bytes:
    """`body`, unpacked when it is gzip. Never holds more than `limit` bytes."""
    if not body.startswith(b"\x1f\x8b"):
        return body
    unpacker = zlib.decompressobj(wbits=31)
    try:
        out = unpacker.decompress(body, limit + 1)
    except zlib.error as exc:
        raise SitemapError(f"broken gzip: {exc}") from exc
    if len(out) > limit:
        raise SitemapError(f"larger than {limit} bytes unpacked")
    if not unpacker.eof:
        raise SitemapError("broken gzip: cut short")
    return out


def parse_sitemap(body: bytes) -> Sitemap:
    """The ``<loc>`` entries of a sitemap or a sitemap index.

    A document type declaration is refused before anything after it is read, so no
    entity can be declared, expanded or fetched. Only the root's own ``<url>`` or
    ``<sitemap>`` entries count, not the images and videos an entry may list."""
    body = gunzip(body)
    if len(body) > MAX_FILE_BYTES:
        raise SitemapError(f"larger than {MAX_FILE_BYTES} bytes")
    parser = expat.ParserCreate(namespace_separator=_NAMESPACE_SEP)
    parser.buffer_text = True
    path: list[str] = []
    urls: list[str] = []
    text: list[str] = []

    def refuse(*_: Any) -> None:
        raise SitemapError("has a document type declaration")

    def start(name: str, _attrs: Any) -> None:
        path.append(name.rsplit(_NAMESPACE_SEP, 1)[-1].lower())
        if len(path) == 1 and path[0] not in ("urlset", "sitemapindex"):
            raise SitemapError(f"root element is {path[0][:40]!r}")
        if len(path) > 20:
            raise SitemapError("nested too deeply")
        text.clear()

    def end(_name: str) -> None:
        if path in (["urlset", "url", "loc"], ["sitemapindex", "sitemap", "loc"]):
            if len(urls) >= MAX_URLS:
                raise SitemapError(f"more than {MAX_URLS} entries")
            if url := "".join(text).strip():
                urls.append(url)
        path.pop()

    def data(chunk: str) -> None:
        if path and path[-1] == "loc":
            text.append(chunk)

    index = False

    def root(name: str, attrs: Any) -> None:
        nonlocal index
        start(name, attrs)
        index = path[0] == "sitemapindex"
        parser.StartElementHandler = start

    parser.StartDoctypeDeclHandler = refuse
    parser.EntityDeclHandler = refuse
    parser.StartElementHandler = root
    parser.EndElementHandler = end
    parser.CharacterDataHandler = data
    try:
        parser.Parse(body.lstrip(), True)
    except expat.ExpatError as exc:
        raise SitemapError(f"broken XML: {exc}") from exc
    except (LookupError, ValueError) as exc:  # an encoding expat does not know
        raise SitemapError(f"unreadable XML: {exc}") from exc
    return Sitemap(index, tuple(urls))


def file_score(url: str) -> int | None:
    """How likely a child sitemap is to list card pages, from its name; None for one
    not worth a request (blogs, images, branches, another language)."""
    name = unquote(urlsplit(url).path).lower()
    if "card" in name:
        return None if _LANGUAGE.search(name) else 3
    if _NEVER.search(name) or _LANGUAGE.search(name):
        return None
    if "product" in name:
        return 2
    return 1 if re.search(r"personal|retail|page|main", name) else 0


@dataclass
class Walk:
    """One bank's sitemap, read as far as the limits allow."""

    result: str = "ok"
    files: int = 0
    urls: int = 0
    pages: list[tuple[str, str]] = field(default_factory=list)  # (page, sitemap file)


class _CutShort(Exception):
    """Tonight's requests or time ran out; the walk starts again on a later night."""


def walk(
    fetcher: PoliteFetcher,
    robots: RobotsCache,
    *,
    website: str,
    hosts: list[str],
    rules: SiteRules,
    may_ask: Callable[[], bool],
    bee: ScrapingBee | None = None,
    paid_later: bool = False,
) -> Walk:
    """Read `website`'s sitemap: the files `rules` name, or those robots.txt names, else
    the usual addresses; an index leads to its children, the likeliest first.

    Raises _CutShort when `may_ask` says no before the walk is done, BudgetReached, and
    HostHeld when the host was left alone before the walk began. Everything the site
    itself gets wrong is in ``Walk.result``. With `bee`, up to MAX_PAID_FILES files the
    site refuses us are read through ScrapingBee; with `paid_later` (another night has it)
    a walk whose first files are refused is cut short, to be done that night."""
    out = Walk()
    site = "{0.scheme}://{0.netloc}".format(urlsplit(website))
    secure = site.startswith("https:")

    def ours(url: str, base: str = "") -> str | None:
        try:
            url = urljoin(base, url)
        except ValueError:  # one malformed address must not cost the others
            return None
        if not on_site(url, hosts, website):
            return None
        return https(url) if secure else url

    paid = parsed = 0

    def ask(url: str) -> HttpResponse:
        nonlocal paid
        try:
            return fetcher.get(url, hosts=hosts, retry=False, cut_at=MAX_FILE_BYTES + 1)
        except (HostHeld, FetchError) as exc:
            if isinstance(exc, FetchError) and not exc.escalate:
                raise
            if paid_later and not parsed:
                raise _CutShort from exc
            if bee is None or paid >= MAX_PAID_FILES or not bee.affords(PLAIN):
                raise
            paid += 1
            return bee.get(PLAIN, url, hosts)

    try:
        named = rules.sitemaps or robots.sitemaps(site)
    except HostHeld:
        if bee is None or not bee.affords(PLAIN):
            raise
        named = []
    start = [u for n in named if (u := ours(n.strip(), site + "/"))]
    queue: list[tuple[int, int, int, str]] = []  # (-score, order, depth, url)
    seen: set[str] = set()
    errors: list[str] = []
    skipped = 0

    def add(url: str, depth: int, *, chosen: bool = False) -> None:
        if url in seen:
            return
        seen.add(url)
        # A file named for this bank is read whatever it is called.
        score = 9 if chosen else file_score(url)
        if score is not None:
            queue.append((-score, len(seen), depth, url))

    for url in start:
        add(url, 0, chosen=bool(rules.sitemaps))
    usual = [f"{site}{p}" for p in USUAL_PATHS]
    found: list[tuple[str, str]] = []
    size = 0
    while True:
        if not queue:
            if parsed or not usual:
                break
            nxt = usual.pop(0)
            if nxt in seen:
                continue
            seen.add(nxt)
            queue.append((0, len(seen), 0, nxt))
        queue.sort()
        if out.files >= MAX_FILES or size >= MAX_WALK_BYTES or len(found) >= MAX_URLS:
            skipped = len(queue)
            break
        _score, _order, depth, url = queue.pop(0)
        if not may_ask():
            raise _CutShort
        out.files += 1
        try:
            resp = ask(url)
            size += len(resp.body)
            sitemap = parse_sitemap(resp.body)
        except (FetchError, SitemapError) as exc:
            errors.append(f"{exc}"[:200])
            continue
        except HostHeld as exc:  # refused three times, or told to slow down
            if out.files == 1:
                raise
            errors.append(exc.reason[:200])
            queue, usual, skipped = [], [], len(queue) + 1
            break
        parsed += 1
        if sitemap.index:
            if depth < MAX_DEPTH:
                for child in sitemap.urls:
                    if (child_url := ours(child, url)) is not None:
                        add(child_url, depth + 1)
            continue
        out.urls += len(sitemap.urls)
        found += [(u, url) for raw in sitemap.urls if (u := ours(raw))]
    listed_in: dict[str, str] = {}
    for page, file in found:
        listed_in.setdefault(page, file)
    kept = card_pages(listed_in, rules)
    out.pages = [(p.url, listed_in[p.url]) for p in kept[:MAX_CARD_PAGES]]
    if not parsed:
        gone = all(e.startswith(("HTTP 404", "HTTP 410")) for e in errors)
        out.result = "none" if gone else f"failed: {errors[0]}"
    elif skipped or len(kept) > MAX_CARD_PAGES:
        out.result = "truncated"
    return out


@dataclass
class SitemapCounts:
    walked: int = 0
    failed: int = 0
    pages_added: int = 0
    left: int = 0


def due_issuers(conn: Any, now: datetime) -> list[dict[str, Any]]:
    """Issuers whose sitemap is to be walked: those never walked first, then the
    longest ago, larger issuers first."""
    return conn.execute(
        """
        SELECT i.id, i.website, i.domains, coalesce(m.rules, '{}'::jsonb) AS rules
          FROM issuers i LEFT JOIN issuer_sitemaps m ON m.issuer_id = i.id
         WHERE i.issuer_type IS NOT NULL AND i.website IS NOT NULL AND cardinality(i.domains) > 0
           AND NOT coalesce(m.rules, '{}'::jsonb) ? 'off'
           AND (m.next_walk_after IS NULL OR m.next_walk_after <= %s)
         ORDER BY m.walked_at ASC NULLS FIRST, i.size_rank DESC, i.id
        """,
        (now,),
    ).fetchall()


def walk_sitemaps(
    conn: Any,
    issuers: list[dict[str, Any]],
    *,
    fetcher: PoliteFetcher,
    robots: RobotsCache,
    now: datetime,
    max_requests: int,
    out_of_time: Callable[[], bool],
    bee: ScrapingBee | None = None,
    paid_later: bool = False,
) -> SitemapCounts:
    """Walk the sitemaps of `issuers` with at most `max_requests` requests in all, one
    transaction per issuer and none open while the network works. What does not fit
    stays due."""
    counts = SitemapCounts()
    budget = fetcher.budget
    assert budget is not None
    before = budget.requests

    def may_ask() -> bool:
        return budget.requests - before < max_requests and not out_of_time()

    for n, issuer in enumerate(issuers):
        if not may_ask():
            counts.left += len(issuers) - n
            break
        try:
            found = walk(
                fetcher,
                robots,
                website=issuer["website"],
                hosts=issuer["domains"],
                rules=SiteRules.of(issuer["rules"]),
                may_ask=may_ask,
                bee=bee,
                paid_later=paid_later,
            )
        except _CutShort, BudgetReached, HostHeld:
            counts.left += 1  # a held host was not asked, or needs a paid step: another night
            continue
        except FetchError as exc:
            found = Walk(result=f"failed: {exc}"[:200])
        except Exception as exc:  # one odd sitemap must not cost the others
            log.exception("sitemap of %s failed", issuer["id"])
            found = Walk(result=f"failed: {type(exc).__name__}")
        counts.walked += 1
        counts.failed += found.result.startswith("failed")
        added = _register(conn, issuer["id"], found, now)
        counts.pages_added += added
        log.info(
            "sitemap of %s: %s, %d files, %d urls, %d card pages, %d new",
            issuer["id"], found.result, found.files, found.urls, len(found.pages), added,
        )  # fmt: skip
    return counts


def _register(conn: Any, issuer_id: str, found: Walk, now: datetime) -> int:
    """Record the walk, and add the pages that are no source and no card's page yet."""
    try:
        known = {
            url_key(r["url"])
            for r in conn.execute(
                "SELECT url FROM sources WHERE issuer_id = %s"
                " UNION SELECT product_url FROM card_products"
                "        WHERE issuer_id = %s AND product_url IS NOT NULL",
                (issuer_id, issuer_id),
            ).fetchall()
        }
        added = 0
        for url, file in found.pages:
            if url_key(url) in known:
                continue
            known.add(url_key(url))
            added += conn.execute(
                """
                INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id,
                                     description, role, origin, sitemap_url)
                VALUES (%s, 2, 'issuer_page', 'html', 'monthly', %s,
                        'A page of the bank''s sitemap that may be a card''s own', 'sitemap',
                        'discovered', %s)
                ON CONFLICT (url) DO NOTHING
                """,
                (url, issuer_id, file),
            ).rowcount
        good = found.result in ("ok", "truncated")
        conn.execute(
            """
            INSERT INTO issuer_sitemaps (issuer_id, walked_at, next_walk_after, result, files,
                                         urls, card_pages)
            VALUES (%(id)s, %(now)s, %(next)s, %(result)s, %(files)s, %(urls)s, %(pages)s)
            ON CONFLICT (issuer_id) DO UPDATE
               SET walked_at = excluded.walked_at, next_walk_after = excluded.next_walk_after,
                   result = excluded.result, files = excluded.files, urls = excluded.urls,
                   card_pages = excluded.card_pages
            """,
            {
                "id": issuer_id,
                "now": now,
                # An hour early, as sources are due: the nightly run does not start to the second.
                "next": now + (WALK_EVERY if good else RETRY_AFTER) - timedelta(hours=1),
                "result": found.result,
                "files": found.files,
                "urls": found.urls,
                "pages": len(found.pages),
            },
        )
        conn.commit()
    except BaseException:
        conn.rollback()
        raise
    return added
