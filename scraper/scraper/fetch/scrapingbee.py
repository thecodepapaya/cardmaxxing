"""The paid steps of the stepped fetch: a page read through ScrapingBee
(server-interfaces.md 4.4, "Stepped fetch"; decisions.md D110, D112, P64, P77).

API facts relied on (https://www.scrapingbee.com/documentation/, read 2026-12-25):

- The key goes in an ``Authorization: Bearer`` header (the ``api_key`` parameter is
  deprecated), so no URL, and nothing that prints a URL, ever holds it.
- ``render_js`` is on unless switched off: 1 credit without it, 5 with it.
- ``premium_proxy``: 10 credits without JavaScript, 25 with it. ``country_code=in`` is
  offered with it, at no stated extra cost. ``stealth_proxy`` (75) is never used.
- Billed: 200, 404, 410, 413. Not billed: 400, 401, 403, 429, 500. ``Spb-Cost`` states it.
- A target status other than 2xx, 404, 410 and 413 comes back as 500, the target's own
  in ``Spb-Initial-Status-Code``. ``transparent_status_code`` would bill refusals and is
  not used.
- ``Spb-Resolved-Url`` is the page's address after redirects.
- ScrapingBee answers within 140 s. We wait longer, so a cost is always heard.
- A file (anything but HTML) may be 2 MB, and is to be asked for without rendering.

Only the page's URL is sent: no cookie, no forwarded header.
"""

from __future__ import annotations

import logging
import re
import time
from collections.abc import Callable, Collection
from dataclasses import dataclass, field

import httpx

from .http import FetchError, HttpResponse, check_redirect, read_body, retry_after

log = logging.getLogger("scraper.fetch")

DIRECT = "direct"  # sources.fetch_step of a page our own request reads


@dataclass(frozen=True)
class Step:
    """One paid way to ask for a page. `credits` is its list price."""

    name: str
    credits: int
    params: dict[str, str]
    renders: bool = False  # runs the page's scripts
    premium: bool = False  # bought only when the site keeps the cheaper steps out too


_PREMIUM = {"premium_proxy": "true", "country_code": "in"}
# After the direct request, cheapest first. One more step is one more line. Premium goes
# without JavaScript first: a refusal is not billed, and a block looks at who asks more
# often than at whether scripts run, so 10 credits often save 25.
STEPS: tuple[Step, ...] = (
    Step("scrapingbee", 1, {"render_js": "false"}),
    Step("scrapingbee_js", 5, {"render_js": "true"}, renders=True),
    Step("scrapingbee_premium", 10, {"render_js": "false", **_PREMIUM}, premium=True),
    Step(
        "scrapingbee_premium_js", 25, {"render_js": "true", **_PREMIUM}, renders=True, premium=True
    ),
)
PLAIN = STEPS[0]

TIMEOUT = httpx.Timeout(150.0, connect=10.0)
BILLED_STATUS = {200, 404, 410, 413}
# Times ScrapingBee itself fails in a row before it is left alone for the night.
STOP_AFTER = 3
DEFAULT_RETRY_S = 5.0


class ServiceError(FetchError):
    """ScrapingBee itself failed. Says nothing about the page."""


class PremiumRefused(ServiceError):
    """The account may not use the premium proxy. The cheaper steps still work."""


# What an answer to a premium request says when it is the account that may not have it.
# Only looked for: never logged or stored.
_PLAN_WORDS = re.compile(rb"premium|\bplan\b|\btrial\b|upgrade", re.I)


@dataclass
class BeeStats:
    """pipeline_runs.stats.fetch.scrapingbee. All but `night_credits` count this pass."""

    requests: int = 0
    credits: int = 0
    credits_by_step: dict[str, int] = field(default_factory=dict)
    rescued: dict[str, int] = field(default_factory=dict)  # sources read, by step
    unserved: int = 0  # sources that wanted a step and could not have it
    night_credits: int = 0  # all passes of this night
    credits_left: int | None = None  # of the account; None when it could not be read
    stopped: str | None = None  # why some or all of the night went without


class ScrapingBee:
    """Reads pages for credits until the account has none left, or the night's
    `max_credits` (0: no cap) are spent. `on_spend` is called with each cost at once."""

    def __init__(
        self,
        http: httpx.Client,
        *,
        key: str,
        base_url: str,
        steps: tuple[Step, ...] = STEPS,
        max_credits: int = 0,
        spent_tonight: int = 0,
        on_spend: Callable[[int], None] = lambda _: None,
        pace: Callable[[str], None] = lambda _: None,
        sleep: Callable[[float], None] = time.sleep,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.http = http
        self._auth = {"Authorization": f"Bearer {key}", "User-Agent": "scraper"}
        self.base_url = base_url
        self.steps = steps  # those that may be bought, cheapest first
        self.max_credits = max_credits
        self.stats = BeeStats(night_credits=spent_tonight)
        self._on_spend = on_spend
        self._pace = pace
        self._sleep = sleep
        self._clock = clock
        self._down = False
        self.premium_refused = False  # the account may not use the premium proxy
        self.capped = False  # the last thing asked about was over `max_credits`
        self._usage_read = False
        self._troubles = 0

    def affords(self, step: Step) -> bool:
        """Whether `step` may be bought now. Asks for the account's credits on first use."""
        self.capped = False
        if not self._usage_read:
            self._read_usage()
        if self._down or (step.premium and self.premium_refused):
            return False
        left = self.stats.credits_left
        if self.max_credits and self.stats.night_credits + step.credits > self.max_credits:
            self.capped = True
            why = f"SCRAPINGBEE_MAX_CREDITS ({self.max_credits}) reached"
        elif left is not None and left < step.credits:
            why = f"no credits left for {step.name} (account has {left})"
        else:
            return True
        self._note(why)
        return False

    def has_room(self, credits: int) -> bool:
        """Whether the night's cap leaves `credits`, the most one page may still cost: one
        begun and cut short pays for the cheap steps and never gets to the dear one. A cap
        smaller than that is no reason to buy nothing."""
        self.capped = 0 < self.max_credits - self.stats.night_credits < credits <= self.max_credits
        if self.capped:
            self._note(f"SCRAPINGBEE_MAX_CREDITS ({self.max_credits}) nearly reached")
        return not self.capped

    def _note(self, why: str) -> None:
        if self.stats.stopped is None:
            log.warning("scrapingbee: %s", why)
            self.stats.stopped = why

    def _stop(self, why: str) -> None:
        self._down = True
        self._note(why)

    def _trouble(self, what: str) -> None:
        self._troubles += 1
        if self._troubles >= STOP_AFTER:
            self._stop(f"failed {self._troubles} times in a row, last: {what}")

    def _read_usage(self) -> None:
        """The account's credits: one request, no scrape. Unreadable, it is no obstacle:
        ScrapingBee itself says when there are none (401)."""
        self._usage_read = True
        try:
            resp = self.http.get(
                f"{self.base_url}/usage",
                headers=self._auth,
                timeout=TIMEOUT,
                follow_redirects=False,
            )
            if resp.status_code == 401:
                self._stop("the key was refused")
                return
            data = resp.json() if resp.status_code == 200 else {}
            self.stats.credits_left = max(
                0, int(data["max_api_credit"]) - int(data["used_api_credit"])
            )
        except (httpx.HTTPError, ValueError, KeyError, TypeError) as exc:
            log.warning("scrapingbee: credits left could not be read (%s)", type(exc).__name__)

    def _spend(self, step: Step, cost: int) -> None:
        if not cost:
            return
        self.stats.credits += cost
        self.stats.night_credits += cost
        by_step = self.stats.credits_by_step
        by_step[step.name] = by_step.get(step.name, 0) + cost
        if self.stats.credits_left is not None:
            self.stats.credits_left = max(0, self.stats.credits_left - cost)
        self._on_spend(cost)

    @staticmethod
    def _cost(resp: httpx.Response, step: Step) -> int:
        stated = resp.headers.get("Spb-Cost", "").strip()
        if stated.isascii() and stated.isdigit():
            return int(stated)
        return step.credits if resp.status_code in BILLED_STATUS else 0

    def get(self, step: Step, url: str, hosts: Collection[str]) -> HttpResponse:
        """Read `url` by `step`. The caller asked `affords` first.

        Raises ServiceError when ScrapingBee itself failed, FetchError when the page did.
        No message holds anything ScrapingBee or httpx printed.
        """
        wait = self._ask(step, url, hosts, last=False)
        if isinstance(wait, HttpResponse):
            return wait
        self._sleep(wait)  # too many requests at once: not billed, asked once more
        again = self._ask(step, url, hosts, last=True)
        assert isinstance(again, HttpResponse)
        return again

    def _ask(
        self, step: Step, url: str, hosts: Collection[str], *, last: bool
    ) -> HttpResponse | float:
        self._pace(url)
        self.stats.requests += 1
        charged = False
        try:
            with self.http.stream(
                "GET",
                self.base_url,
                params={**step.params, "url": url},
                headers=self._auth,
                timeout=TIMEOUT,
                follow_redirects=False,
            ) as resp:
                self._spend(step, self._cost(resp, step))
                charged = True
                if resp.status_code == 429 and not last:
                    return retry_after(resp) or DEFAULT_RETRY_S
                return self._answer(resp, step, url, hosts)
        except httpx.HTTPError as exc:
            kind = type(exc).__name__
            if not charged and not isinstance(exc, httpx.ConnectError | httpx.ConnectTimeout):
                self._spend(step, step.credits)  # it may have been read and billed
            self._trouble(kind)
            if isinstance(exc, httpx.TimeoutException):
                raise FetchError(f"timed out: {kind}", escalate=True) from None
            raise ServiceError(f"not reached: {kind}") from None

    def _refuses_premium(self, resp: httpx.Response) -> bool:
        """Whether this answer to a premium request says that the account may not make one.
        A 401 may also mean no credits: then the next cheap step gets one too."""
        if resp.status_code == 401:
            return True
        if resp.status_code not in (400, 402, 403):
            return False
        return _PLAN_WORDS.search(read_body(resp, clock=self._clock, cut_at=2000)) is not None

    def _answer(
        self, resp: httpx.Response, step: Step, url: str, hosts: Collection[str]
    ) -> HttpResponse:
        status = resp.status_code
        if step.premium and self._refuses_premium(resp):
            self.premium_refused = True
            self._note(f"the account may not use the premium proxy (HTTP {status})")
            raise PremiumRefused("premium proxy not available")
        if status == 401:
            self._stop("the key was refused, or no credits are left")
            raise ServiceError("key refused or no credits")
        if status not in (200, 404, 410, 413) and status < 500:
            self._trouble(f"HTTP {status}")
            raise ServiceError(f"answered HTTP {status}")
        self._troubles = 0
        if status in (404, 410):
            raise FetchError(f"HTTP {status}", status)
        if status == 413:
            raise FetchError("page larger than ScrapingBee returns")
        if status >= 500:
            target = resp.headers.get("Spb-Initial-Status-Code", "")
            if target.isascii() and target.isdigit() and 400 <= int(target) <= 599:
                raise FetchError(f"HTTP {int(target)}", int(target))
            raise FetchError("the page could not be read", escalate=True)
        final = resp.headers.get("Spb-Resolved-Url", "").strip()
        if not final.startswith(("https://", "http://")):
            raise FetchError("ScrapingBee did not say which page it read")
        check_redirect(final, url, hosts)
        body = read_body(resp, clock=self._clock)
        kind = resp.headers.get("content-type") or resp.headers.get("Spb-Content-Type", "")
        if step.renders and "pdf" not in kind.lower() and _is_utf8(body):
            # A browser writes the page out as UTF-8, whatever its own meta tag still says.
            kind = "text/html; charset=utf-8"
        return HttpResponse(status=200, body=body, content_type=kind, final_url=final)


def _is_utf8(body: bytes) -> bool:
    try:
        body.decode("utf-8")
    except UnicodeDecodeError:
        return False
    return True


def ladder(premium: bool) -> tuple[Step, ...]:
    """The paid steps there are, with or without the premium ones (SCRAPINGBEE_PREMIUM)."""
    return tuple(step for step in STEPS if premium or not step.premium)


def steps_from(steps: tuple[Step, ...], name: str) -> tuple[Step, ...]:
    """`steps` from the one called `name` on; all of them when it is none of them (the
    direct request, or a premium step while those are off)."""
    at = next((i for i, step in enumerate(steps) if step.name == name), 0)
    return steps[at:]
