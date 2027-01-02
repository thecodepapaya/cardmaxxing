"""The fetch stage: load due sources, fetch politely, hash, store, record."""

from __future__ import annotations

import logging
import time
from collections import Counter
from collections.abc import Callable, Collection
from dataclasses import asdict, dataclass, field, replace
from datetime import datetime, timedelta
from typing import Any

import httpx

from scraper.core.config import ConfigError, Settings, load_settings
from scraper.core.db import MB, database_full, database_size
from scraper.core.models import ChangedDocument, FetchStageResult, Run
from scraper.core.order import with_share_for_oldest

from .challenge import FINAL, challenge_in
from .http import (
    CAP_HOST,
    CAP_STORE,
    CAP_TIME,
    Budget,
    BudgetReached,
    Disallowed,
    FetchError,
    HostHeld,
    HttpResponse,
    PoliteFetcher,
    host_of,
    was_refusal,
)
from .normalise import decode_html, html_main_text, sha256_hex
from .render import Renderer, default_renderer
from .robots import RobotsCache
from .scrapingbee import (
    DIRECT,
    PremiumRefused,
    ScrapingBee,
    ServiceError,
    Step,
    ladder,
    steps_from,
)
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
# The stepped fetch. A page last read through ScrapingBee is fetched at most once a week,
# whatever its cadence, each time with the free direct request first; so is one whose
# paid steps cost something and brought nothing.
PAID_EVERY_DAYS = 7
# And at least this often, whatever its cadence: with one paid night a month, 28 to 31 days
# apart, every paid night buys it again, also after one that was up to 3 days late.
PAID_MONTH_DAYS = 25
# After premium credits brought nothing (up to 41 for one page) it waits this long: until
# the next month's paid night. Such a failure counts as PREMIUM_WEIGHT, so three of them
# make the page 'blocked'.
PREMIUM_AGAIN_DAYS = PAID_MONTH_DAYS
PREMIUM_WEIGHT = 2
# A site that answers a paid step with one of these is broken, not closed to us.
SITE_FAULT = {500, 502, 504}
# How long a climb starts at the paid step that last worked before all are tried again.
CHEAPER_EVERY = timedelta(days=84)  # every third monthly paid night
# So many read pages of a site must have needed the same step, and none another, for a new
# page of it to go there at once.
SITE_AGREES = 2
# Pages of cards the owner has not confirmed (P63) that one bank may have on the paid
# steps in a night. Nobody may ever want these cards, and the credits run out.
WAITING_PAID_PER_ISSUER = 5
# How full (of DATABASE_MAX_MB) the database may be when such a card's own page, or a
# document linked from it, is still asked for.
WAITING_ROOM = {"product": 0.75, "document": 0.5}
# source_fetches.fetch_step of a source passed over because its host was left alone.
HELD = "held"
# source_fetches.fetch_step of a bank's page our own request did not bring on a night
# without paid steps (SCRAPINGBEE_MONTHDAY), or on the monthly one past its cap or time: it
# stays due for one that has them, and has not failed. After HOLD_AFTER such nights within
# WAITS_WITHIN, none of them older than its last answer, it is not asked for directly until
# they are older: refusals cost requests, but a site that recovers is soon read again.
WAITS = "waits_paid"
WAITS_WITHIN = timedelta(days=7)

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


def is_due(
    last_fetched_at: datetime | None,
    cadence: str,
    now: datetime,
    *,
    at_least_days: int = 0,
    at_most_days: int = CADENCE_DAYS["monthly"],
) -> bool:
    if last_fetched_at is None:
        return True
    days = max(min(CADENCE_DAYS[cadence], at_most_days), at_least_days)
    return last_fetched_at <= now - timedelta(days=days) + DUE_GRACE


@dataclass(frozen=True)
class PaidSteps:
    """Whether there are paid steps (a key), and whether this pass may use them."""

    exist: bool
    tonight: bool
    monthly: bool  # only one night a month has them


def _paid_steps(
    conn: Any, run: Run, limits: Settings | type[Settings], client: bool, asked: bool
) -> PaidSteps:
    """`asked`: by hand (--paid, --retry-failed), whatever the day."""
    exist = client and bool(limits.scrapingbee_api_key)
    day = limits.scrapingbee_monthday
    tonight = exist and (asked or day is None or _paid_night(conn, run, day))
    return PaidSteps(exist, tonight, monthly=exist and day is not None)


def _paid_night(conn: Any, run: Run, day: int) -> bool:
    """Whether the run's date is the paid day of the month, or the first night with a fetch
    since a paid one that had none (the VM was off). Not the very first run of a database."""
    since = run.run_date.replace(day=day)
    if since > run.run_date:  # this month's is to come: the last one was a month before
        since = (run.run_date.replace(day=1) - timedelta(days=1)).replace(day=day)
    if since == run.run_date:
        return True
    row = conn.execute(
        """SELECT bool_or(run_date < %(since)s) AS before,
                  bool_or(run_date >= %(since)s AND (scrapingbee_credits > 0 OR EXISTS (
                      SELECT 1 FROM source_fetches f WHERE f.run_id = r.id))) AS had
             FROM pipeline_runs r WHERE run_date < %(today)s""",
        {"since": since, "today": run.run_date},
    ).fetchone()
    conn.commit()
    return bool(row["before"]) and not row["had"]


def _due(src: Any, now: datetime, steps: PaidSteps) -> bool:
    """Whether the source is on, not held, and its cadence says tonight. A page that
    costs credits waits for a night that has the paid steps, at least a week after it was
    bought and, whatever its cadence, no longer than a month."""
    held = src["next_fetch_after"] is not None and src["next_fetch_after"] > now
    paid = steps.exist and src["fetch_step"] != DIRECT
    if paid and src["waiting"] and src["last_sha256"] is not None:
        return False  # bought once; again only when the owner has confirmed the card
    if steps.exist and not steps.tonight and (paid or src["waits"] >= HOLD_AFTER):
        return False
    return (
        src["active"]
        and not held
        and is_due(
            src["last_fetched_at"],
            src["cadence"],
            now,
            at_least_days=PAID_EVERY_DAYS if paid else 0,
            at_most_days=PAID_MONTH_DAYS if paid else CADENCE_DAYS["monthly"],
        )
    )


def _looks_like_pdf(body: bytes, content_type: str) -> bool:
    return body[:1024].lstrip().startswith(b"%PDF-") or "application/pdf" in content_type.lower()


class NeedsRender(Exception):
    """The page is only a script shell: under THIN_TEXT_CHARS characters of text,
    and no browser made more of it. Not stored and not sent to the model."""

    def __init__(self, http_status: int, chars: int) -> None:
        super().__init__(f"only {chars} characters of text")
        self.http_status = http_status
        self.chars = chars


class _LeftWaiting(Exception):
    """The page of an unconfirmed card wants a paid step it cannot have tonight: it stays
    due, and that is no failure of the page."""


class _WaitsForPaid(Exception):
    """A bank's page wants a paid step, and tonight has none: it stays due, and that is no
    failure of the page."""


class Challenge(FetchError):
    """A bot check or block page answered 200 instead of the page."""

    def __init__(self, whose: str, http_status: int) -> None:
        super().__init__(f"block page instead of the page ({whose})", http_status, escalate=True)
        self.final = whose in FINAL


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
    failed fetch (Challenge for a block page), and whatever the fetcher raises for a
    request it did not make (Disallowed, BudgetReached, HostHeld).
    """
    resp = fetcher.get(url, hosts=hosts)
    if renderer is None:
        return read_document(resp, fmt)

    def browser() -> str:
        fetcher.charge(url)  # the browser's request counts and waits its turn too
        return renderer.render(url)

    return read_document(resp, fmt, browser)


def read_document(
    resp: HttpResponse, fmt: str, browser: Callable[[], str] | None = None
) -> FetchedDocument:
    """What an answer holds, however it was asked for (see fetch_document). `browser`
    returns the page's HTML after its scripts have run, for a page with little text."""
    if not resp.body:
        raise FetchError("empty response", resp.status, escalate=True)
    if _looks_like_pdf(resp.body, resp.content_type):
        if not resp.body.lstrip().startswith(b"%PDF-"):
            raise FetchError("served as application/pdf but is not a PDF", resp.status)
        return FetchedDocument(resp.body, PDF_CONTENT_TYPE, sha256_hex(resp.body), resp.status)
    html = decode_html(resp.body, resp.content_type)
    text = html_main_text(html)
    if (whose := challenge_in(html, text)) is not None:
        raise Challenge(whose, resp.status)
    if fmt == "pdf":
        raise FetchError(
            f"expected a PDF, got {resp.content_type or 'unknown content type'}", resp.status
        )

    body = resp.body
    content_type = resp.content_type or HTML_CONTENT_TYPE
    if len(text) < THIN_TEXT_CHARS and browser is not None:
        url = resp.final_url
        log.info("thin html from %s (%d chars); rendering with a browser", url, len(text))
        try:
            rendered_html = browser()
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


@dataclass
class Climb:
    """One source on the paid steps. `first` is how the direct request failed."""

    first: Exception
    last: Exception  # how the last step that said something about the page failed
    step: str = DIRECT  # that step, or the one that worked
    said: list[str] = field(default_factory=list)
    credits: int = 0
    premium_credits: int = 0  # of `credits`
    all_steps: bool = True  # no paid step was left out because a dearer one worked before
    cut: bool = False  # ended for want of credits, time or ScrapingBee, not of steps
    later: bool = False  # cut by the night's cap or its time: another night may do
    no_premium: bool = False  # cut because the account may not use the premium proxy

    @property
    def weight(self) -> int:
        """What a failure adds to sources.consecutive_errors."""
        return PREMIUM_WEIGHT if self.premium_credits else 1


def _escalates(exc: Exception) -> bool:
    """Whether another step may still bring the page this one did not."""
    return isinstance(exc, HostHeld | NeedsRender) or (isinstance(exc, FetchError) and exc.escalate)


def _open_scrapingbee(
    conn: Any,
    run: Run,
    limits: Settings | type[Settings],
    http: httpx.Client | None,
    fetcher: PoliteFetcher,
    sleep: Callable[[float], None],
    clock: Callable[[], float],
) -> ScrapingBee | None:
    """ScrapingBee with what tonight has spent already, or None without a key."""
    if http is None or not limits.scrapingbee_api_key:
        return None

    def on_spend(credits: int) -> None:
        # At once and on its own: a night that dies must still know what it spent.
        conn.execute(
            "UPDATE pipeline_runs SET scrapingbee_credits = scrapingbee_credits + %s WHERE id = %s",
            (credits, run.id),
        )
        conn.commit()

    spent = conn.execute(
        "SELECT scrapingbee_credits AS n FROM pipeline_runs WHERE id = %s", (run.id,)
    ).fetchone()["n"]
    conn.commit()
    return ScrapingBee(
        http,
        key=limits.scrapingbee_api_key,
        base_url=limits.scrapingbee_base_url,
        steps=ladder(limits.scrapingbee_premium),
        max_credits=limits.scrapingbee_max_credits,
        spent_tonight=spent,
        on_spend=on_spend,
        pace=lambda url: fetcher.pace(host_of(url)),
        sleep=sleep,
        clock=clock,
    )


def _climb(
    src: Any,
    climb: Climb,
    bee: ScrapingBee,
    *,
    robots: RobotsCache | None,
    in_time: Callable[[], bool],
    start: str | None = None,
) -> FetchedDocument | None:
    """Ask for the page by one paid step after another; the document, or None with the
    reasons in `climb`.

    With `start`, the step saved for this page or its site, the climb begins there; else at
    the first. A step is passed over when it cannot help: one without scripts for a page
    that is a script shell, one with them for a PDF. A page that is gone ends the climb.
    Premium comes only after the cheaper steps failed, tonight or when `start` was learned;
    a page that is a script shell for them did not fail so, nor one whose site is broken.
    `robots` is given only when its rules are obeyed, and then checks where the page came
    from.
    """
    steps = bee.steps if start is None else steps_from(bee.steps, start)
    if steps[0].premium and isinstance(climb.first, NeedsRender):
        steps, start = bee.steps, None  # the site lets us in now; only its scripts are missing
    climb.all_steps = steps == bee.steps
    # A block page tonight: what an earlier night took for a shell may have been one too.
    shell = isinstance(climb.first, NeedsRender) or (
        src["fetch_state"] == "needs_render" and not isinstance(climb.first, Challenge)
    )

    def fits(step: Step) -> bool:
        return not (step.renders and src["format"] == "pdf") and (step.renders or not shell)

    # What it may still cost: the whole climb, or the one step that is known to work.
    at_most = steps[0].credits if start else sum(s.credits for s in steps if fits(s))
    if not bee.has_room(at_most):
        climb.cut = climb.later = True
        bee.stats.unserved += 1
        return None
    premium = False
    for step in steps:
        if not fits(step):
            continue
        last = climb.last if climb.step != DIRECT else None  # of a paid step
        if step.premium and not premium and _premium_is_no_help(last):
            break
        if step.renders and step.premium and isinstance(last, Challenge) and last.final:
            break  # a plain no, even to premium: 25 credits for scripts change nothing
        premium = step.premium
        if not in_time():
            climb.cut = climb.later = True
            break
        if not bee.affords(step):
            climb.cut, climb.later = True, bee.capped
            climb.no_premium = step.premium and bee.premium_refused
            break
        before = bee.stats.credits
        try:
            resp = bee.get(step, src["url"], src["hosts"])
            if robots is not None:
                robots.check(resp.final_url)
            doc = read_document(resp, src["format"])
        except ServiceError as exc:
            log.warning("scrapingbee failed for source %s: %s", src["id"], exc)
            climb.said.append(f"{step.name}: {exc}")
            climb.cut = True
            climb.no_premium = isinstance(exc, PremiumRefused)
            break
        except Disallowed:
            raise
        except (NeedsRender, FetchError) as exc:
            climb.step, climb.last = step.name, exc
            climb.said.append(f"{step.name}: {exc}")
            shell = shell or isinstance(exc, NeedsRender)
            if not _escalates(exc):
                break
        else:
            climb.step = step.name
            rescued = bee.stats.rescued
            rescued[step.name] = rescued.get(step.name, 0) + 1
            return doc
        finally:
            cost = bee.stats.credits - before
            climb.credits += cost
            climb.premium_credits += cost if step.premium else 0
    if climb.cut:
        bee.stats.unserved += 1
    return None


def _premium_is_no_help(last: Exception | None) -> bool:
    """Whether what a cheaper paid step met is nothing a better address could change."""
    return isinstance(last, NeedsRender) or (
        isinstance(last, FetchError) and last.http_status in SITE_FAULT
    )


class SiteSteps:
    """The step that last read each page, by site: what is saved for the pages, and what a
    site's other pages say of a new one."""

    def __init__(self, conn: Any, now: datetime) -> None:
        self._since = now - CHEAPER_EVERY + DUE_GRACE
        self._steps: dict[str, dict[int, str]] = {}
        for row in conn.execute(
            """SELECT id, url, fetch_step FROM sources
                WHERE CASE WHEN fetch_step = %s
                      THEN last_sha256 IS NOT NULL AND consecutive_errors = 0 AND fetch_state = 'ok'
                      ELSE cheaper_tried_at > %s END""",
            (DIRECT, self._since),
        ).fetchall():
            self.add(row, row["fetch_step"])

    def add(self, src: Any, step: str) -> None:
        self._steps.setdefault(host_of(src["url"]), {})[src["id"]] = step

    def start(self, src: Any, steps: tuple[Step, ...]) -> str | None:
        """The paid step to go to at once when our own request does not bring `src`, or
        None for the first: the one that last read it, until CHEAPER_EVERY has passed since
        all were tried; for a page never read and never failed, the one that read all other
        pages of its site, when these are SITE_AGREES or more."""
        name = None
        if (tried := src["cheaper_tried_at"]) is not None:
            name = src["fetch_step"] if tried > self._since else None
        elif src["last_sha256"] is None and not src["consecutive_errors"]:
            read = list(self._steps.get(host_of(src["url"]), {}).values())
            if len(read) >= SITE_AGREES and len(set(read)) == 1:
                name = read[0]
        step = next((s for s in steps if s.name == name), None)
        if step is None or (step.renders and src["format"] == "pdf"):
            return None
        return step.name


def _verdict(climb: Climb) -> Exception:
    """How a source no step read is recorded: as the direct request failed, unless there
    was none, or a paid step learned what the page is (gone, too large, a script shell
    even with its scripts run)."""
    first, last = climb.first, climb.last
    if isinstance(last, NeedsRender):
        return last
    asked = isinstance(first, NeedsRender | FetchError)
    outcome = first if asked and _escalates(last) else last
    if not isinstance(outcome, FetchError):
        return outcome
    said = [str(first), *climb.said] if isinstance(first, FetchError) else climb.said
    return FetchError("; ".join(said), outcome.http_status, refusal=outcome.refusal)


def _waiting_since(src: Any) -> datetime:
    """When the source became due: its creation if it was never fetched."""
    last = src["last_fetched_at"]
    return (
        src["created_at"] if last is None else last + timedelta(days=CADENCE_DAYS[src["cadence"]])
    )


def _work_order(sources: list[Any], due: Callable[[Any], bool]) -> list[Any]:
    """`sources` (in priority order) with those that may be asked tonight first: banks'
    listing pages, then documents and cards' pages, then pages known only from a
    sitemap, then the own pages of cards the owner has not confirmed, then their
    documents (P63), so no cap, and no credit, is used up on a later group while an
    earlier one waits. Listing pages are few and due weekly, so they leave most nights to
    the rest. In the first two groups every fourth place goes to the source that has been
    due longest."""
    waiting = [s for s in sources if due(s)]
    return [
        *with_share_for_oldest([s for s in waiting if s["role"] == "index"], _waiting_since),
        *with_share_for_oldest(
            [s for s in waiting if s["role"] not in ("index", "sitemap") and not s["waiting"]],
            _waiting_since,
        ),
        *(s for s in waiting if s["role"] == "sitemap"),
        *(s for s in waiting if s["waiting"] and s["role"] == "product"),
        *(s for s in waiting if s["waiting"] and s["role"] == "document"),
        *(s for s in sources if not due(s)),
    ]


def _settled(row: Any, may_climb: bool) -> bool:
    """Whether an earlier row of this night stands: everything but an error that
    was not a refusal. A refused source is not asked twice in one night, nor is one the
    paid steps could not read, nor one whose host was left alone, unless this pass has the
    paid steps for it (`may_climb`) and that one had not. A source that was only not due
    is looked at again: it may have been switched on since."""
    if row["outcome"] == "skipped":
        passed_over = row["fetch_step"] in (HELD, WAITS) and not may_climb
        return row["http_status"] is not None or passed_over
    return (
        row["outcome"] != "error"
        or was_refusal(row["http_status"], row["error"])
        or row["fetch_step"] not in (None, DIRECT)
    )


# Sources whose last fetch brought no page: what `scraper fetch --retry-failed` asks for.
# Of those that only wait for a paid night, not the pages of cards nobody has confirmed:
# they can be many, and have a limit of their own (WAITING_PAID_PER_ISSUER).
FAILED = f"""(s.fetch_state IN ('blocked', 'needs_render')
              OR s.consecutive_errors > 0
              OR EXISTS (SELECT 1 FROM source_fetches w
                          WHERE w.source_id = s.id AND w.fetch_step = '{WAITS}'
                            AND w.fetched_at > coalesce(s.last_fetched_at, '-infinity')
                            AND NOT EXISTS (SELECT 1 FROM card_products c
                                             WHERE c.id = s.card_product_id
                                               AND c.lifecycle <> 'listed'
                                               AND s.role IN ('product', 'document'))))
            AND (s.active OR s.fetch_state = 'blocked')"""


# With the banks asked for by hand; NULL is every source.
OF_ISSUERS = "(%(issuers)s::text[] IS NULL OR s.issuer_id = ANY(%(issuers)s::text[]))"


def failed_sources(conn: Any, issuers: Collection[str] | None = None) -> list[dict[str, Any]]:
    rows = conn.execute(
        f"""SELECT s.id, s.issuer_id, s.url, s.role, s.fetch_state, s.active, s.consecutive_errors
              FROM sources s WHERE {FAILED} AND {OF_ISSUERS} ORDER BY s.issuer_id, s.id""",
        {"issuers": list(issuers) if issuers else None},
    ).fetchall()
    conn.commit()
    return rows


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
    scrapingbee: httpx.Client | None = None,
    retry_failed: bool = False,
    paid: bool = False,
    issuers: Collection[str] | None = None,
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
    bank's sitemap (role 'sitemap') come after the rest and have caps of their own; the
    sitemaps themselves are walked at the end (sitemaps.py). The pages of cards the owner
    has not confirmed come last (P63), and only while the database has room to spare
    (WAITING_ROOM), so they never take the place of the cards on phones.

    With `scrapingbee` (a client of its own) and SCRAPINGBEE_API_KEY, a bank's page the
    direct request does not bring is asked for by the paid steps (scrapingbee.py) before
    it is recorded as failed. Of the pages of unconfirmed cards that is at most
    WAITING_PAID_PER_ISSUER a night for one bank, and once for each page; the others that
    want a paid step stay due and are no failure.

    With SCRAPINGBEE_MONTHDAY only that night of the month (the run's date), or the first
    after it when it had no run, has the paid steps, unless `paid` or `retry_failed` asks
    for them. On the others a bank's page that needs one is left for it (WAITS): it stays
    due and no failure is counted.

    `retry_failed` asks for exactly the sources whose last fetch failed (FAILED), once,
    whatever their hold, their cadence, `blocked` or what this night did before. One that
    fails again keeps its state and its count; a 'blocked' one that answers is on again.
    No sitemap is read. `issuers` narrows it to the pages of those banks.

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
            f"""SELECT s.id, s.url, s.tier, s.format, s.cadence, s.active, s.last_fetched_at,
                      s.last_sha256, s.last_text_sha256, s.next_fetch_after, s.created_at,
                      s.role, s.issuer_id, s.sitemap_url, s.fetch_state,
                      s.fetch_step, s.cheaper_tried_at, s.consecutive_errors,
                      coalesce(s.role IN ('product', 'document') AND p.lifecycle <> 'listed',
                               false) AS waiting,
                      (SELECT count(*) FROM source_fetches w
                        WHERE w.source_id = s.id AND w.fetch_step = %(waits)s
                          AND w.fetched_at > %(week)s
                          AND w.fetched_at > coalesce(s.last_fetched_at, '-infinity')) AS waits,
                      coalesce(i.domains, '{{}}') AS hosts
               FROM sources s LEFT JOIN issuers i ON i.id = s.issuer_id
                              LEFT JOIN card_products p ON p.id = s.card_product_id
               WHERE {FAILED if retry_failed else "true"} AND {OF_ISSUERS}
               ORDER BY s.priority DESC, s.consecutive_errors ASC,
                        s.last_fetched_at ASC NULLS FIRST, s.id""",
            {
                "waits": WAITS,
                "week": now - WAITS_WITHIN,
                "issuers": list(issuers) if issuers and retry_failed else None,
            },
        ).fetchall()
        earlier = {
            r["source_id"]: r
            for r in conn.execute(
                """SELECT source_id, outcome, document_sha256, http_status, error, fetch_step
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
        if retry_failed:
            earlier = {}
    except BaseException:
        conn.rollback()
        raise
    steps = _paid_steps(conn, run, limits, scrapingbee is not None, paid or retry_failed)

    def due(src: Any) -> bool:
        return retry_failed or _due(src, now, steps)

    sources = _work_order(sources, due)
    walk_maps = limits.sitemap_max_requests > 0 and not retry_failed
    sitemaps_due = due_issuers(conn, now) if walk_maps else []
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
        if row is not None and (
            row["outcome"] != "skipped"
            or row["http_status"] is not None
            or row["fetch_step"] == WAITS
        ):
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
    site_steps = SiteSteps(conn, now)
    conn.commit()
    client = scrapingbee if steps.tonight else None
    bee = _open_scrapingbee(conn, run, limits, client, fetcher, sleep, clock)

    changed: list[ChangedDocument] = []
    unchanged = errors = skipped = signals = 0
    disallowed = backed_off = blocked = needs_render = left_due = 0
    budget_reached: str | None = None
    skips: list[int] = []
    held_back: list[int] = []
    waits: list[int] = []
    paid_left = 0
    forbidden: list[int] = []
    thin: list[tuple[int, int]] = []
    failures: list[tuple[int, FetchError]] = []
    docs: list[tuple[Any, FetchedDocument]] = []
    climbs: dict[int, Climb] = {}
    # Pages known from a sitemap, asked for tonight: per issuer, an earlier pass included.
    sitemap_asked = Counter(
        s["issuer_id"]
        for s in sources
        if s["sitemap_url"] is not None
        and s["id"] in earlier
        and (earlier[s["id"]]["outcome"] != "skipped" or earlier[s["id"]]["http_status"])
    )
    sitemap_left = waiting_left = 0
    # Pages of unconfirmed cards that went to the paid steps tonight, per issuer.
    waiting_paid = Counter(
        s["issuer_id"]
        for s in sources
        if s["waiting"]
        and s["id"] in earlier
        and earlier[s["id"]]["fetch_step"] not in (None, DIRECT, HELD, WAITS)
    )

    for src in sources:
        sid = src["id"]
        row = earlier.get(sid)
        # Only banks' pages are sent to ScrapingBee.
        bank = src["issuer_id"] is not None
        may_climb = bee is not None and bank
        settled = row is not None and _settled(row, may_climb)
        if row is not None and row["outcome"] == "skipped" and not settled:
            row = None  # as if this pass were the night's first
        if row is not None and settled:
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
                paid_left += row["fetch_step"] == WAITS
                if row["http_status"] is not None:
                    needs_render += 1
            continue
        if row is None:
            if not due(src):
                skips.append(sid)
                skipped += 1
                if steps.exist and not steps.tonight:
                    paid_left += _due(src, now, replace(steps, tonight=True))
                # On and due by its cadence, so only its back-off keeps it.
                in_turn = is_due(src["last_fetched_at"], src["cadence"], now)
                backed_off += src["active"] and in_turn and src["next_fetch_after"] is not None
                continue
        elif not src["active"]:
            skipped += 1  # inactive source with an earlier error row: leave the row alone
            continue

        host = host_of(src["url"])
        if host in fetcher.held and not may_climb:
            if row is None:
                held_back.append(sid)
                skipped += 1
            else:
                errors += 1  # its earlier error row stands
            continue
        if src["role"] == "sitemap" and row is None and not retry_failed:
            if (
                sitemap_asked[src["issuer_id"]] >= limits.sitemap_max_pages_per_issuer
                or sitemap_asked.total() >= limits.sitemap_max_pages
            ):
                sitemap_left += 1
                continue
            sitemap_asked[src["issuer_id"]] += 1
        if src["waiting"] and row is None:
            taken = database_max_mb * MB - (room - (stored - stored_before))
            if taken > database_max_mb * MB * WAITING_ROOM[src["role"]]:
                waiting_left += 1
                continue
        cap = None if retry_failed and may_climb else budget.exhausted(host)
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
            try:
                doc = fetch_document(fetcher, src["url"], src["format"], renderer, src["hosts"])
            except (BudgetReached, HostHeld, NeedsRender, FetchError) as exc:
                # A cap ends the direct requests, not a retry of a page known to refuse them.
                worth_it = _escalates(exc) or (retry_failed and isinstance(exc, BudgetReached))
                unreadable = obey_robots and host in robots.unreadable_hosts
                kept_from_us = _escalates(exc) and not isinstance(exc, HostHeld)
                paid_later = bank and steps.exist and not steps.tonight
                if paid_later and kept_from_us and not unreadable:
                    log.info("source %s waits for a paid step: %s", sid, exc)
                    raise _WaitsForPaid from exc
                if not may_climb or not worth_it or unreadable:
                    raise
                if obey_robots:
                    robots.check(src["url"])
                if src["waiting"] and not retry_failed:
                    if waiting_paid[src["issuer_id"]] >= WAITING_PAID_PER_ISSUER:
                        raise _LeftWaiting from exc
                    waiting_paid[src["issuer_id"]] += 1
                climb = climbs[sid] = Climb(exc, exc)
                try:
                    found = _climb(
                        src,
                        climb,
                        bee,
                        robots=robots if obey_robots else None,
                        in_time=lambda: deadline is None or clock() < deadline,
                        start=site_steps.start(src, bee.steps),
                    )
                finally:
                    if climb.credits:
                        # At once: outcomes are written at the end, and a run killed before
                        # that must not leave the page to be bought again tomorrow.
                        _hold(conn, sid, now, climb)
                        conn.commit()
                if found is None:
                    # Next month's credits may do, or an account that has premium. Not once
                    # something was paid: that must count, or it is paid for ever.
                    wait = climb.no_premium or (climb.later and steps.monthly)
                    if wait and not climb.credits and not src["waiting"] and not retry_failed:
                        del climbs[sid]
                        raise _WaitsForPaid from exc
                    if src["waiting"] and climb.cut and not climb.credits and not retry_failed:
                        del climbs[sid]
                        raise _LeftWaiting from exc
                    raise _verdict(climb) from exc
                doc = found
        except _LeftWaiting:
            waiting_left += 1
            if row is not None:
                errors += 1  # its earlier error row stands
            continue
        except _WaitsForPaid:
            if row is None:
                waits.append(sid)
                paid_left += 1
                skipped += 1
            else:
                errors += 1  # its earlier error row stands
            continue
        except BudgetReached as exc:
            budget_reached = (budget_reached or exc.cap) if exc.cap == CAP_HOST else exc.cap
            left_due += 1
            if row is not None:
                errors += 1
            continue
        except HostHeld:
            if row is None:
                held_back.append(sid)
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
        site_steps.add(src, climbs[sid].step if sid in climbs else DIRECT)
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
        passed_over = [*((sid, HELD) for sid in held_back), *((sid, WAITS) for sid in waits)]
        for sid, why in passed_over:
            conn.execute(
                """INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome, fetch_step)
                   VALUES (%s, %s, %s, 'skipped', %s)
                   ON CONFLICT (run_id, source_id) DO UPDATE
                   SET fetch_step = EXCLUDED.fetch_step, fetched_at = EXCLUDED.fetched_at
                   WHERE source_fetches.outcome = 'skipped'""",
                (run.id, sid, now, why),
            )
        for sid in forbidden:
            _record_skip(conn, run.id, sid, now, None)
            conn.execute(
                "UPDATE sources SET fetch_state = 'disallowed', active = false WHERE id = %s",
                (sid,),
            )
        for sid, status in thin:
            _record_skip(conn, run.id, sid, now, status)
            climb = climbs.get(sid)
            # Credits that only ever bring a script shell must come to an end too.
            paid_for = climb is not None and climb.credits > 0
            before = earlier.get(sid)
            counted = before is not None and before["outcome"] == "error"  # by an earlier pass
            counts = paid_for and not retry_failed and not counted
            keep = paid_for and retry_failed  # by hand: its state and its count stay
            weight = climb.weight if climb is not None else 1
            count = conn.execute(
                """UPDATE sources SET last_fetched_at = %(now)s, next_fetch_after = NULL,
                          consecutive_errors = CASE
                              WHEN %(keep)s THEN consecutive_errors
                              WHEN NOT %(counts)s THEN 0
                              WHEN fetch_state = 'blocked' THEN %(weight)s
                              ELSE consecutive_errors + %(weight)s END,
                          active = active OR (fetch_state = 'blocked' AND NOT %(keep)s),
                          fetch_state = CASE WHEN fetch_state = 'blocked' AND %(keep)s
                                             THEN fetch_state ELSE 'needs_render' END
                   WHERE id = %(id)s RETURNING consecutive_errors""",
                {
                    "now": now,
                    "keep": keep or (paid_for and counted),
                    "counts": counts,
                    "weight": weight,
                    "id": sid,
                },
            ).fetchone()["consecutive_errors"]
            if counts and count >= BLOCK_AFTER:
                _block(conn, sid, count)
                blocked += 1
        for sid, exc in failures:
            _record_error(conn, run.id, sid, now, exc)
            if sid in earlier and earlier[sid]["outcome"] == "error":
                continue  # an earlier pass of this night counted it
            if retry_failed:
                continue  # asked for by hand: no step towards 'blocked', nor out of it
            # A 'blocked' source that is active was turned on again by the owner: it
            # starts from zero, so one more failure does not block it at once.
            weight = climbs[sid].weight if sid in climbs else 1
            count = conn.execute(
                """UPDATE sources SET
                          consecutive_errors = CASE WHEN fetch_state = 'blocked' THEN %s
                                                    ELSE consecutive_errors + %s END,
                          fetch_state = CASE WHEN fetch_state = 'blocked' THEN 'ok'
                                             ELSE fetch_state END
                   WHERE id = %s RETURNING consecutive_errors""",
                (weight, weight, sid),
            ).fetchone()["consecutive_errors"]
            if count >= BLOCK_AFTER:
                _block(conn, sid, count)
                blocked += 1
            elif count >= HOLD_AFTER:
                conn.execute(
                    "UPDATE sources SET next_fetch_after = greatest(next_fetch_after, %s) WHERE id = %s",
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
                                          next_fetch_after = NULL, fetch_state = 'ok',
                                          active = active OR fetch_state = 'blocked'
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
                                          fetch_state = 'ok',
                                          active = active OR fetch_state = 'blocked'
                       WHERE id = %s""",
                    (now, doc.text_sha256, sid),
                )
                unchanged += 1
        _record_steps(conn, run.id, now, climbs, {src["id"] for src, _ in docs})
        for sid in [*(src["id"] for src, _ in docs), *(s for s, _ in [*thin, *failures])]:
            if sid not in climbs:
                conn.execute(
                    "UPDATE source_fetches SET fetch_step = %s WHERE run_id = %s AND source_id = %s",
                    (DIRECT, run.id, sid),
                )
        conn.execute(
            """UPDATE sources SET fetch_step = %s, cheaper_tried_at = NULL
               WHERE id = ANY(%s) AND fetch_step <> %s""",
            (DIRECT, [s["id"] for s, _ in docs if s["id"] not in climbs], DIRECT),
        )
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
            bee=None if obey_robots else bee,
            paid_later=steps.exist and not steps.tonight and not obey_robots,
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
        scrapingbee=asdict(bee.stats) if bee is not None else None,
        waiting_pages_left=waiting_left,
        paid_pages_left=paid_left,
    )


def _block(conn: Any, sid: int, count: int) -> None:
    log.warning("source %s failed, count %d; blocked", sid, count)
    conn.execute("UPDATE sources SET fetch_state = 'blocked', active = false WHERE id = %s", (sid,))


def _hold(conn: Any, sid: int, now: datetime, climb: Climb) -> None:
    """A page some of whose steps were paid for is not asked for again before a week,
    PREMIUM_AGAIN_DAYS when premium was among them, also when the climb was cut short."""
    days = PREMIUM_AGAIN_DAYS if climb.premium_credits else PAID_EVERY_DAYS
    conn.execute(
        "UPDATE sources SET next_fetch_after = greatest(next_fetch_after, %s) WHERE id = %s",
        (now + timedelta(days=days) - DUE_GRACE, sid),
    )


def _record_steps(
    conn: Any,
    run_id: int,
    now: datetime,
    climbs: dict[int, Climb],
    read: set[int],
) -> None:
    """How far tonight's climbs got and where the next ones start. Runs after the
    outcomes are written, in their transaction."""
    for sid, climb in climbs.items():
        if climb.step != DIRECT or not isinstance(climb.first, HostHeld | BudgetReached):
            conn.execute(
                "UPDATE source_fetches SET fetch_step = %s WHERE run_id = %s AND source_id = %s",
                (climb.step, run_id, sid),
            )
        if sid in read:
            conn.execute(
                """UPDATE sources SET fetch_step = %s,
                          cheaper_tried_at = CASE WHEN %s THEN %s
                                                  ELSE coalesce(cheaper_tried_at, %s) END
                   WHERE id = %s""",
                (climb.step, climb.all_steps, now, now, sid),
            )
            continue
        # Not read: the next climb tries every step, unless none was tried now.
        if climb.step != DIRECT:
            conn.execute("UPDATE sources SET cheaper_tried_at = NULL WHERE id = %s", (sid,))
        if climb.credits:
            _hold(conn, sid, now, climb)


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
               http_status = EXCLUDED.http_status, document_sha256 = NULL, error = NULL,
               fetch_step = NULL""",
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
               http_status = EXCLUDED.http_status, document_sha256 = NULL, error = EXCLUDED.error,
               fetch_step = NULL""",
        (run_id, source_id, now, exc.http_status, str(exc)[:1000]),
    )
