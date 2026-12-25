"""The fetch stage: load due sources, fetch politely, hash, store, record."""

from __future__ import annotations

import logging
import time
from collections import Counter
from collections.abc import Callable, Collection
from dataclasses import dataclass
from datetime import datetime, timedelta
from typing import Any

import httpx

from scraper.core.config import ConfigError, Settings, load_settings
from scraper.core.db import MB, database_full, database_size
from scraper.core.models import ChangedDocument, FetchStageResult, Run
from scraper.core.order import with_share_for_oldest

from .http import (
    CAP_HOST,
    CAP_STORE,
    CAP_TIME,
    Budget,
    BudgetReached,
    Disallowed,
    FetchError,
    HostHeld,
    PoliteFetcher,
    host_of,
    was_refusal,
)
from .normalise import decode_html, html_main_text, sha256_hex
from .render import Renderer, default_renderer
from .robots import RobotsCache
from .sitemaps import SitemapCounts, due_issuers, walk_sitemaps

log = logging.getLogger("scraper.fetch")

CADENCE_DAYS = {"daily": 1, "weekly": 7, "monthly": 30}
# A nightly cron fires a few seconds earlier or later than the night before; without
# a grace period a daily source would be skipped every other night.
DUE_GRACE = timedelta(hours=1)
# HTML with less main text than this is only a script shell (fetch_state 'needs_render').
THIN_TEXT_CHARS = 200
# sources.consecutive_errors, one a night at most, whatever the failure (a dead link
# is as useless to ask for every night as one that refuses): at HOLD_AFTER the source
# waits HOLD_FOR before the next try (and again after each further failure); at
# BLOCK_AFTER it is set inactive.
HOLD_AFTER = 3
BLOCK_AFTER = 6
HOLD_FOR = timedelta(days=7)

TEXT_CONTENT_TYPE = "text/plain; charset=utf-8"
HTML_CONTENT_TYPE = "text/html; charset=utf-8"
PDF_CONTENT_TYPE = "application/pdf"


@dataclass(frozen=True)
class FetchedDocument:
    content: bytes
    content_type: str
    sha256: str  # sha256 of `content`, the exact stored bytes
    http_status: int
    # HTML only: sha256 of the normalised main text. Decides new vs unchanged so
    # navigation or timestamp noise does not trigger re-extraction. None for PDFs.
    text_sha256: str | None = None


def is_due(last_fetched_at: datetime | None, cadence: str, now: datetime) -> bool:
    if last_fetched_at is None:
        return True
    return last_fetched_at <= now - timedelta(days=CADENCE_DAYS[cadence]) + DUE_GRACE


def _looks_like_pdf(body: bytes, content_type: str) -> bool:
    return body[:1024].lstrip().startswith(b"%PDF-") or "application/pdf" in content_type.lower()


class NeedsRender(Exception):
    """The page is only a script shell: under THIN_TEXT_CHARS characters of text,
    and no browser made more of it. Not stored and not sent to the model."""

    def __init__(self, http_status: int, chars: int) -> None:
        super().__init__(f"only {chars} characters of text")
        self.http_status = http_status
        self.chars = chars


def fetch_document(
    fetcher: PoliteFetcher,
    url: str,
    fmt: str,
    renderer: Renderer | None,
    hosts: Collection[str] = (),
) -> FetchedDocument:
    """Fetch one URL. The bytes as served are what is stored and hashed.

    PDF: the bytes as served, hashed as they are.
    HTML: the bytes as served (or, for a JavaScript shell, the browser-rendered
    HTML), stored under the sha256 of those exact bytes so citations point at
    exact bytes. Alongside, the sha256 of the normalised main text, which the
    stage uses only to decide whether the page meaningfully changed.

    `hosts` are the issuer's own hosts, the only ones besides the URL's a redirect
    may lead to.

    Raises NeedsRender for an HTML page with almost no text, FetchError for a
    failed fetch, and whatever the fetcher raises for a request it did not make
    (Disallowed, BudgetReached, HostHeld).
    """
    resp = fetcher.get(url, hosts=hosts)
    if not resp.body:
        raise FetchError("empty response", resp.status)
    if _looks_like_pdf(resp.body, resp.content_type):
        if not resp.body.lstrip().startswith(b"%PDF-"):
            raise FetchError("served as application/pdf but is not a PDF", resp.status)
        return FetchedDocument(resp.body, PDF_CONTENT_TYPE, sha256_hex(resp.body), resp.status)
    if fmt == "pdf":
        raise FetchError(
            f"expected a PDF, got {resp.content_type or 'unknown content type'}", resp.status
        )

    body = resp.body
    content_type = resp.content_type or HTML_CONTENT_TYPE
    text = html_main_text(decode_html(body, resp.content_type))
    if len(text) < THIN_TEXT_CHARS and renderer is not None:
        log.info("thin html from %s (%d chars); rendering with a browser", url, len(text))
        fetcher.charge(url)  # the browser's request counts and waits its turn too
        try:
            rendered_html = renderer.render(url)
            rendered = html_main_text(rendered_html)
        except FetchError as exc:
            log.warning("render failed for %s (%s)", url, exc)
        else:
            if len(rendered) > len(text):
                text = rendered
                body = rendered_html.encode("utf-8")
                content_type = HTML_CONTENT_TYPE
    if len(text) < THIN_TEXT_CHARS:
        raise NeedsRender(resp.status, len(text))
    return FetchedDocument(
        body,
        content_type,
        sha256_hex(body),
        resp.status,
        text_sha256=sha256_hex(text.encode("utf-8")),
    )


def _store_document(conn: Any, doc: FetchedDocument) -> None:
    conn.execute(
        """INSERT INTO raw_documents (sha256, content, content_type, byte_size)
           VALUES (%s, %s, %s, %s) ON CONFLICT (sha256) DO NOTHING""",
        (doc.sha256, doc.content, doc.content_type, len(doc.content)),
    )


def _tier4_stub(url: str, text_sha256: str) -> FetchedDocument:
    """Community pages are only a "changed, go look" signal, so their text is never stored.

    The stored stub is the URL plus the hash of the normalised page text; it changes
    exactly when the page text does, and holds no usernames or posts.
    """
    data = f"community page; go look: {url}\ncontent-sha256: {text_sha256}\n".encode()
    return FetchedDocument(data, TEXT_CONTENT_TYPE, sha256_hex(data), 200)


def _limits(settings: Settings | None) -> Settings | type[Settings]:
    """`settings`, else the environment (section 2), else the defaults."""
    if settings is not None:
        return settings
    try:
        return load_settings(require_llm=False)
    except ConfigError:
        return Settings  # its class attributes are the defaults


def _waiting_since(src: Any) -> datetime:
    """When the source became due: its creation if it was never fetched."""
    last = src["last_fetched_at"]
    return (
        src["created_at"] if last is None else last + timedelta(days=CADENCE_DAYS[src["cadence"]])
    )


def _work_order(sources: list[Any], now: datetime) -> list[Any]:
    """`sources` (in priority order) with those that may be asked tonight first: banks'
    listing pages, then documents and cards' pages, then pages known only from a
    sitemap, so no cap is used up on a later group while an earlier one waits. Listing
    pages are few and due weekly, so they leave most nights to the rest. In the first
    two groups every fourth place goes to the source that has been due longest."""

    def due(src: Any) -> bool:
        held = src["next_fetch_after"] is not None and src["next_fetch_after"] > now
        return src["active"] and not held and is_due(src["last_fetched_at"], src["cadence"], now)

    waiting = [s for s in sources if due(s)]
    return [
        *with_share_for_oldest([s for s in waiting if s["role"] == "index"], _waiting_since),
        *with_share_for_oldest(
            [s for s in waiting if s["role"] not in ("index", "sitemap")], _waiting_since
        ),
        *(s for s in waiting if s["role"] == "sitemap"),
        *(s for s in sources if not due(s)),
    ]


def _settled(row: Any) -> bool:
    """Whether an earlier row of this night stands: everything but an error that
    was not a refusal. A refused source is not asked twice in one night."""
    return row["outcome"] != "error" or was_refusal(row["http_status"], row["error"])


def fetch_sources(
    conn: Any,
    run: Run,
    *,
    http: httpx.Client,
    now: datetime,
    settings: Settings | None = None,
    renderer: Renderer | None = None,
    delay: float | None = None,
    max_requests: int | None = None,
    max_per_host: int | None = None,
    max_store_mb: int | None = None,
    database_max_mb: int | None = None,
    obey_robots: bool | None = None,
    deadline: float | None = None,
    sleep: Callable[[float], None] = time.sleep,
    clock: Callable[[], float] = time.monotonic,
) -> FetchStageResult:
    """Fetch the due sources politely, then write everything in one short transaction.

    Network work happens first with no transaction held open; re-running a night
    reuses its earlier rows and retries only the errors that were not refusals.

    Order: priority, highest first; then the fewest failures in a row; then the
    longest unfetched (never fetched first); then id; but every fourth place goes to
    the source due longest. robots.txt is read once per site for its Crawl-delay; its
    rules are enforced only with FETCH_OBEY_ROBOTS (`obey_robots`). Without it, the
    default, sources an earlier night set 'disallowed' are switched on again. Requests are
    capped per host and in all (robots.txt, redirects and retries count), and so are
    the bytes of new documents stored (FETCH_MAX_STORE_MB, checked before each
    source) and the time (`deadline`, a value of `clock`); a due source the caps
    leave out gets no row and stays due. At DATABASE_MAX_MB nothing more is asked
    for and the result is partial. A 403, a 429, a time-out or a connection error is
    never retried. Every failed night raises sources.consecutive_errors, which holds
    the source for 7 days at 3 and blocks it at 6.

    Banks' listing pages (role 'index') come first (_work_order). Pages known from a
    bank's sitemap (role 'sitemap') come last and have caps of their own; the sitemaps themselves are walked at the end (sitemaps.py).

    Every source ends in exactly one of changed, signals, unchanged, errors or
    skipped, except those a cap left out. disallowed, needs_render and a source
    passed over for its back-off are also in skipped; a source put on hold or
    blocked tonight is also in errors.
    """
    if renderer is None:
        renderer = default_renderer(
            user_agent=http.headers.get("User-Agent", "cardmaxxing-scraper/1.0")
        )
    limits = _limits(settings)
    if delay is None:
        delay = limits.fetch_host_delay_s
    if max_requests is None:
        max_requests = limits.fetch_max_requests
    if max_per_host is None:
        max_per_host = limits.fetch_max_per_host
    if max_store_mb is None:
        max_store_mb = limits.fetch_max_store_mb
    if database_max_mb is None:
        database_max_mb = limits.database_max_mb
    if obey_robots is None:
        obey_robots = limits.fetch_obey_robots

    try:
        if not obey_robots:
            # robots.txt is the only thing that sets 'disallowed', and it no longer
            # decides: those sources are on again and due (never fetched since).
            again = conn.execute(
                """UPDATE sources SET fetch_state = 'ok', active = true
                   WHERE fetch_state = 'disallowed' RETURNING id"""
            ).fetchall()
            if again:
                log.warning(
                    "FETCH_OBEY_ROBOTS is off: %d sources robots.txt had switched off are on again",
                    len(again),
                )
        sources = conn.execute(
            """SELECT s.id, s.url, s.tier, s.format, s.cadence, s.active, s.last_fetched_at,
                      s.last_sha256, s.last_text_sha256, s.next_fetch_after, s.created_at,
                      s.role, s.issuer_id, s.sitemap_url,
                      coalesce(i.domains, '{}') AS hosts
               FROM sources s LEFT JOIN issuers i ON i.id = s.issuer_id
               ORDER BY s.priority DESC, s.consecutive_errors ASC,
                        s.last_fetched_at ASC NULLS FIRST, s.id"""
        ).fetchall()
        earlier = {
            r["source_id"]: r
            for r in conn.execute(
                """SELECT source_id, outcome, document_sha256, http_status, error
                   FROM source_fetches WHERE run_id = %s""",
                (run.id,),
            ).fetchall()
        }
        stored = conn.execute(
            """SELECT coalesce(sum(byte_size), 0)::bigint AS n FROM raw_documents
               WHERE sha256 IN (SELECT document_sha256 FROM source_fetches
                                WHERE run_id = %s AND outcome = 'new')""",
            (run.id,),
        ).fetchone()["n"]
        conn.commit()  # end the read transaction before any network work
    except BaseException:
        conn.rollback()
        raise
    sources = _work_order(sources, now)
    sitemaps_due = due_issuers(conn, now) if limits.sitemap_max_requests > 0 else []
    conn.commit()
    # The database may grow by this much tonight; what an earlier pass stored is in its size.
    room = database_max_mb * MB - database_size(conn)
    stored_before = stored
    storage_full = database_full(conn, database_max_mb)

    # A second pass on the same night starts from what the first one spent: one
    # request for every source it asked for, and one for that host's robots.txt
    # (redirects and retries are not known).
    spent: dict[str, int] = {}
    for src in sources:
        row = earlier.get(src["id"])
        if row is not None and (row["outcome"] != "skipped" or row["http_status"] is not None):
            host = host_of(src["url"])
            spent[host] = spent.get(host, 1) + 1
    # Requests kept back for the sitemaps, which are read after the sources.
    kept_back = min(limits.sitemap_max_requests, max_requests // 4) if sitemaps_due else 0
    budget = Budget(
        max_requests - kept_back,
        max_per_host,
        spent_total=sum(spent.values()),
        spent_per_host=spent,
    )
    fetcher = PoliteFetcher(http, delay=delay, sleep=sleep, clock=clock, budget=budget)
    robots = RobotsCache(
        fetcher, http.headers.get("User-Agent", "cardmaxxing-scraper/1.0"), obey=obey_robots
    )
    fetcher.gate = robots.check

    changed: list[ChangedDocument] = []
    unchanged = errors = skipped = signals = 0
    disallowed = backed_off = blocked = needs_render = left_due = 0
    budget_reached: str | None = None
    skips: list[int] = []
    forbidden: list[int] = []
    thin: list[tuple[int, int]] = []
    failures: list[tuple[int, FetchError]] = []
    docs: list[tuple[Any, FetchedDocument]] = []
    # Pages known from a sitemap, asked for tonight: per issuer, an earlier pass included.
    sitemap_asked = Counter(
        s["issuer_id"]
        for s in sources
        if s["sitemap_url"] is not None
        and s["id"] in earlier
        and (earlier[s["id"]]["outcome"] != "skipped" or earlier[s["id"]]["http_status"])
    )
    sitemap_left = 0

    for src in sources:
        sid = src["id"]
        row = earlier.get(sid)
        if row is not None and _settled(row):
            if row["outcome"] == "new":
                if src["tier"] == 4:
                    signals += 1
                else:
                    changed.append(ChangedDocument(sid, row["document_sha256"], src["tier"]))
            elif row["outcome"] == "unchanged":
                unchanged += 1
            elif row["outcome"] == "error":
                errors += 1
            else:
                skipped += 1
                if row["http_status"] is not None:
                    needs_render += 1
            continue
        if row is None:
            if not src["active"] or not is_due(src["last_fetched_at"], src["cadence"], now):
                skips.append(sid)
                skipped += 1
                continue
            if src["next_fetch_after"] is not None and src["next_fetch_after"] > now:
                skips.append(sid)
                skipped += 1
                backed_off += 1
                continue
        elif not src["active"]:
            skipped += 1  # inactive source with an earlier error row: leave the row alone
            continue

        host = host_of(src["url"])
        if host in fetcher.held:
            if row is None:
                skips.append(sid)
                skipped += 1
            else:
                errors += 1  # its earlier error row stands
            continue
        if src["role"] == "sitemap" and row is None:
            if (
                sitemap_asked[src["issuer_id"]] >= limits.sitemap_max_pages_per_issuer
                or sitemap_asked.total() >= limits.sitemap_max_pages
            ):
                sitemap_left += 1
                continue
            sitemap_asked[src["issuer_id"]] += 1
        cap = budget.exhausted(host)
        if storage_full is None and stored - stored_before >= room:
            storage_full = (
                f"new documents reach DATABASE_MAX_MB ({database_max_mb}); nothing more is stored"
            )
        if storage_full is not None:
            left_due += 1
            if row is not None:
                errors += 1
            continue
        if stored >= max_store_mb * MB:
            cap = CAP_STORE
        elif deadline is not None and clock() >= deadline:
            cap = CAP_TIME
        if cap is not None:
            budget_reached = (budget_reached or cap) if cap == CAP_HOST else cap
            left_due += 1
            if row is not None:
                errors += 1
            continue
        try:
            doc = fetch_document(fetcher, src["url"], src["format"], renderer, src["hosts"])
        except BudgetReached as exc:
            budget_reached = (budget_reached or exc.cap) if exc.cap == CAP_HOST else exc.cap
            left_due += 1
            if row is not None:
                errors += 1
            continue
        except HostHeld:
            if row is None:
                skips.append(sid)
                skipped += 1
            else:
                errors += 1
            continue
        except Disallowed:
            log.warning("robots.txt forbids source %s; setting it inactive", sid)
            forbidden.append(sid)
            skipped += 1
            disallowed += 1
            continue
        except NeedsRender as exc:
            log.info("source %s is a script shell (%s)", sid, exc)
            thin.append((sid, exc.http_status))
            skipped += 1
            needs_render += 1
            continue
        except FetchError as exc:
            log.warning("fetch failed for source %s: %s", sid, exc)
            failures.append((sid, exc))
            errors += 1
            continue
        except Exception as exc:  # one bad source must not stop the night
            log.exception("unexpected failure for source %s", sid)
            failures.append((sid, FetchError(f"{type(exc).__name__}: {exc}")))
            errors += 1
            continue
        if src["tier"] == 4:
            doc = _tier4_stub(src["url"], doc.text_sha256 or doc.sha256)
        docs.append((src, doc))
        if doc.sha256 != src["last_sha256"] and _is_new(doc, src):
            stored += len(doc.content)

    if storage_full is not None:
        log.error("%s; %d due sources left", storage_full, left_due)
    elif budget_reached is not None:
        log.warning("%s reached; %d due sources left for a later night", budget_reached, left_due)

    try:
        for sid in skips:
            conn.execute(
                """INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome)
                   VALUES (%s, %s, %s, 'skipped') ON CONFLICT (run_id, source_id) DO NOTHING""",
                (run.id, sid, now),
            )
        for sid in forbidden:
            _record_skip(conn, run.id, sid, now, None)
            conn.execute(
                "UPDATE sources SET fetch_state = 'disallowed', active = false WHERE id = %s",
                (sid,),
            )
        for sid, status in thin:
            _record_skip(conn, run.id, sid, now, status)
            conn.execute(
                """UPDATE sources SET last_fetched_at = %s, fetch_state = 'needs_render',
                                      consecutive_errors = 0, next_fetch_after = NULL
                   WHERE id = %s""",
                (now, sid),
            )
        for sid, exc in failures:
            _record_error(conn, run.id, sid, now, exc)
            if sid in earlier and earlier[sid]["outcome"] == "error":
                continue  # an earlier pass of this night counted it
            # A 'blocked' source that is active was turned on again by the owner: it
            # starts from zero, so one more failure does not block it at once.
            count = conn.execute(
                """UPDATE sources SET
                          consecutive_errors = CASE WHEN fetch_state = 'blocked' THEN 1
                                                    ELSE consecutive_errors + 1 END,
                          fetch_state = CASE WHEN fetch_state = 'blocked' THEN 'ok'
                                             ELSE fetch_state END
                   WHERE id = %s RETURNING consecutive_errors""",
                (sid,),
            ).fetchone()["consecutive_errors"]
            if count >= BLOCK_AFTER:
                log.warning("source %s failed %d times in a row; blocked", sid, count)
                conn.execute(
                    "UPDATE sources SET fetch_state = 'blocked', active = false WHERE id = %s",
                    (sid,),
                )
                blocked += 1
            elif count >= HOLD_AFTER:
                conn.execute(
                    "UPDATE sources SET next_fetch_after = %s WHERE id = %s",
                    (now + HOLD_FOR, sid),
                )
                backed_off += 1
        for src, doc in docs:
            sid = src["id"]
            is_new = _is_new(doc, src)
            stored_sha = doc.sha256
            if (
                not is_new
                and doc.text_sha256 is not None
                and doc.text_sha256 == src["last_text_sha256"]
                and _document_exists(conn, src["last_sha256"])
            ):
                # Same text as last time: point at the document already stored.
                stored_sha = src["last_sha256"]
            else:
                _store_document(conn, doc)
            conn.execute(
                """INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome, http_status, document_sha256)
                   VALUES (%s, %s, %s, %s, %s, %s)
                   ON CONFLICT (run_id, source_id) DO UPDATE
                   SET fetched_at = EXCLUDED.fetched_at, outcome = EXCLUDED.outcome,
                       http_status = EXCLUDED.http_status, document_sha256 = EXCLUDED.document_sha256,
                       error = NULL""",
                (run.id, sid, now, "new" if is_new else "unchanged", doc.http_status, stored_sha),
            )
            if is_new:
                conn.execute(
                    """UPDATE sources SET last_fetched_at = %s, last_changed_at = %s, last_sha256 = %s,
                                          last_text_sha256 = %s, consecutive_errors = 0,
                                          next_fetch_after = NULL, fetch_state = 'ok'
                       WHERE id = %s""",
                    (now, now, doc.sha256, doc.text_sha256, sid),
                )
                if src["tier"] == 4:
                    signals += 1  # "changed, go look": never data, never extracted
                else:
                    changed.append(ChangedDocument(sid, doc.sha256, src["tier"]))
            else:
                # last_sha256 keeps naming the document the current facts came from.
                conn.execute(
                    """UPDATE sources SET last_fetched_at = %s,
                                          last_text_sha256 = coalesce(last_text_sha256, %s),
                                          consecutive_errors = 0, next_fetch_after = NULL,
                                          fetch_state = 'ok'
                       WHERE id = %s""",
                    (now, doc.text_sha256, sid),
                )
                unchanged += 1
        conn.commit()
    except BaseException:
        conn.rollback()
        raise
    maps = SitemapCounts()
    if sitemaps_due and storage_full is None:
        budget.max_total = max_requests
        maps = walk_sitemaps(
            conn,
            sitemaps_due,
            fetcher=fetcher,
            robots=robots,
            now=now,
            max_requests=limits.sitemap_max_requests,
            out_of_time=lambda: deadline is not None and clock() >= deadline,
        )
    return FetchStageResult(
        changed=changed,
        unchanged=unchanged,
        errors=errors,
        skipped=skipped,
        signals=signals,
        disallowed=disallowed,
        backed_off=backed_off,
        blocked=blocked,
        needs_render=needs_render,
        requests=budget.requests,
        budget_reached=budget_reached,
        stored_bytes=stored,
        robots_unreadable=", ".join(robots.unreadable_hosts) or None,
        robots_ignored=robots.ignored,
        partial_reason=f"{storage_full}; {left_due} due sources left" if storage_full else None,
        sitemaps_walked=maps.walked,
        sitemaps_failed=maps.failed,
        sitemaps_left=maps.left,
        sitemap_pages_added=maps.pages_added,
        sitemap_pages_left=sitemap_left,
    )


def _document_exists(conn: Any, sha256: str | None) -> bool:
    if sha256 is None:
        return False
    return (
        conn.execute("SELECT 1 FROM raw_documents WHERE sha256 = %s", (sha256,)).fetchone()
        is not None
    )


def _record_skip(
    conn: Any, run_id: int, source_id: int, now: datetime, http_status: int | None
) -> None:
    """A source looked at tonight and not kept: robots.txt forbids it (no status),
    or its page is a script shell (the status it answered with)."""
    conn.execute(
        """INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome, http_status)
           VALUES (%s, %s, %s, 'skipped', %s)
           ON CONFLICT (run_id, source_id) DO UPDATE
           SET fetched_at = EXCLUDED.fetched_at, outcome = 'skipped',
               http_status = EXCLUDED.http_status, document_sha256 = NULL, error = NULL""",
        (run_id, source_id, now, http_status),
    )


def _is_new(doc: FetchedDocument, src: Any) -> bool:
    """HTML whose text hash is known on both sides: compare normalised text.
    Otherwise (PDFs, community stubs, a source's first HTML fetch since text
    hashes were introduced): compare the exact bytes."""
    if doc.text_sha256 is not None and src["last_text_sha256"] is not None:
        return doc.text_sha256 != src["last_text_sha256"]
    return doc.sha256 != src["last_sha256"]


def _record_error(conn: Any, run_id: int, source_id: int, now: datetime, exc: FetchError) -> None:
    conn.execute(
        """INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome, http_status, error)
           VALUES (%s, %s, %s, 'error', %s, %s)
           ON CONFLICT (run_id, source_id) DO UPDATE
           SET fetched_at = EXCLUDED.fetched_at, outcome = 'error',
               http_status = EXCLUDED.http_status, document_sha256 = NULL, error = EXCLUDED.error""",
        (run_id, source_id, now, exc.http_status, str(exc)[:1000]),
    )
