"""HTTP fetching: one user agent, a gap between requests to a host, request
budgets, and no way round a refusal (server-interfaces.md 4.4, fetch).

What this layer never does: retry a 403, a 429, a time-out or a connection
error; change the user agent; use a proxy; follow a redirect without checking
the target the same way as the first URL.
"""

from __future__ import annotations

import logging
import time
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from datetime import UTC, datetime
from email.utils import parsedate_to_datetime
from urllib.parse import urljoin, urlsplit

import httpx

from scraper.core.config import (
    DEFAULT_FETCH_HOST_DELAY_S,
    DEFAULT_FETCH_MAX_PER_HOST,
    DEFAULT_FETCH_MAX_REQUESTS,
)

log = logging.getLogger("scraper.fetch")

MAX_BYTES = 40 * 1024 * 1024
MAX_REDIRECTS = 5
# A server fault may be asked again within the night (each try counts as a request).
RETRY_STATUS = {500, 502, 503, 504}
REDIRECT_STATUS = {301, 302, 303, 307, 308}
# The site said no, or said slow down. Never retried; counted towards back-off.
REFUSAL_STATUS = {403, 429}
# Refusals, time-outs and connection errors in a row from one host before the
# host is left alone for the rest of the night. A 429 does it at once.
HOST_HOLD_AFTER = 3
# Settings whose cap left work for a later night (FetchStageResult.budget_reached).
CAP_TOTAL = "FETCH_MAX_REQUESTS"
CAP_HOST = "FETCH_MAX_PER_HOST"
TIMEOUT_PREFIX = "timed out: "
CONNECTION_PREFIX = "connection failed: "
DEFAULT_HEADERS = {
    "Accept": "text/html,application/xhtml+xml,application/pdf;q=0.9,*/*;q=0.5",
    "Accept-Language": "en-IN,en;q=0.9",
}


class FetchError(Exception):
    """A fetch that failed for good; the message is stored in source_fetches.error.

    `refusal` is True for a 403, a 429, a time-out or a connection error: the
    outcomes sources.consecutive_errors counts.
    """

    def __init__(
        self, message: str, http_status: int | None = None, *, refusal: bool = False
    ) -> None:
        super().__init__(message)
        self.http_status = http_status
        self.refusal = refusal


class Disallowed(FetchError):
    """robots.txt forbids the URL (or a URL it redirects to). Nothing was requested."""


class BudgetReached(Exception):
    """A request cap is used up; the request was not made. `cap` names the setting."""

    def __init__(self, cap: str, host: str) -> None:
        super().__init__(f"{cap} reached ({host})")
        self.cap = cap
        self.host = host


class HostHeld(Exception):
    """The host is left alone for the rest of the night; the request was not made."""

    def __init__(self, host: str, reason: str) -> None:
        super().__init__(f"{host} held for the night: {reason}")
        self.host = host
        self.reason = reason


def was_refusal(http_status: int | None, error: str | None) -> bool:
    """Whether a stored source_fetches error row records a refusal (see FetchError)."""
    return http_status in REFUSAL_STATUS or (error or "").startswith(
        (TIMEOUT_PREFIX, CONNECTION_PREFIX)
    )


def host_of(url: str) -> str:
    """Lower-case host, with the port when the URL names one."""
    parts = urlsplit(url)
    host = (parts.hostname or "").lower()
    try:
        port = parts.port
    except ValueError:
        port = None
    return f"{host}:{port}" if port else host


@dataclass(frozen=True)
class HttpResponse:
    status: int
    body: bytes
    content_type: str
    final_url: str
    location: str | None = None  # set on a redirect answer only


class Budget:
    """Requests allowed tonight: in all, and to one host. Every request counts,
    robots.txt, redirects and retries included."""

    def __init__(
        self,
        max_total: int = DEFAULT_FETCH_MAX_REQUESTS,
        max_per_host: int = DEFAULT_FETCH_MAX_PER_HOST,
        *,
        spent_total: int = 0,
        spent_per_host: Mapping[str, int] | None = None,
    ) -> None:
        self.max_total = max_total
        self.max_per_host = max_per_host
        self._total = spent_total
        self._per_host = dict(spent_per_host or {})
        self.requests = 0  # made through this object, earlier spending not included

    def exhausted(self, host: str) -> str | None:
        """The cap that forbids another request to `host`, or None."""
        if self._total >= self.max_total:
            return CAP_TOTAL
        if self._per_host.get(host, 0) >= self.max_per_host:
            return CAP_HOST
        return None

    def take(self, host: str) -> None:
        cap = self.exhausted(host)
        if cap is not None:
            raise BudgetReached(cap, host)
        self._total += 1
        self._per_host[host] = self._per_host.get(host, 0) + 1
        self.requests += 1


class PoliteFetcher:
    """GETs URLs with a minimum gap between requests to one host.

    `gate`, when set, is called with every URL about to be requested (the first
    and each redirect target) and raises to forbid it; the stage sets it to the
    robots.txt check. `budget`, when set, is charged for every request.
    """

    def __init__(
        self,
        http: httpx.Client,
        *,
        delay: float = DEFAULT_FETCH_HOST_DELAY_S,
        retries: int = 2,
        backoff: float = 1.5,
        timeout: float = 30.0,
        sleep: Callable[[float], None] = time.sleep,
        clock: Callable[[], float] = time.monotonic,
        budget: Budget | None = None,
        gate: Callable[[str], None] | None = None,
    ) -> None:
        self.http = http
        self.delay = delay
        self.retries = retries
        self.backoff = backoff
        self.timeout = httpx.Timeout(timeout, connect=10.0)
        self.budget = budget
        self.gate = gate
        # Hosts left alone for the rest of the night, with the reason.
        self.held: dict[str, str] = {}
        # A longer gap a host asked for (robots.txt Crawl-delay).
        self.host_delay: dict[str, float] = {}
        self._sleep = sleep
        self._clock = clock
        self._last: dict[str, float] = {}
        self._refusals: dict[str, int] = {}

    def hold(self, host: str, reason: str) -> None:
        if host not in self.held:
            log.warning("leaving %s alone for the rest of the night: %s", host, reason)
            self.held[host] = reason

    def charge(self, url: str) -> None:
        """Account for one request to `url`'s host made by something else (a browser)."""
        host = host_of(url)
        self._before_request(host)

    def _before_request(self, host: str) -> None:
        if host in self.held:
            raise HostHeld(host, self.held[host])
        if self.budget is not None:
            self.budget.take(host)
        last = self._last.get(host)
        if last is not None:
            gap = max(self.delay, self.host_delay.get(host, 0.0)) - (self._clock() - last)
            if gap > 0:
                self._sleep(gap)
        self._last[host] = self._clock()

    def _refused(self, host: str, status: int | None) -> None:
        count = self._refusals.get(host, 0) + 1
        self._refusals[host] = count
        if status == 429:
            self.hold(host, "HTTP 429")
        elif count >= HOST_HOLD_AFTER:
            self.hold(host, f"{count} refused or failed requests in a row")

    @staticmethod
    def _retry_after(resp: httpx.Response) -> float | None:
        value = resp.headers.get("Retry-After")
        if not value:
            return None
        try:
            return min(max(float(value), 0.0), 60.0)
        except ValueError:
            try:
                when = parsedate_to_datetime(value)
                if when.tzinfo is None:
                    when = when.replace(tzinfo=UTC)
                return min(max((when - datetime.now(UTC)).total_seconds(), 0.0), 60.0)
            except TypeError, ValueError:
                return None

    def get(self, url: str, *, check: bool = True, retry: bool = True) -> HttpResponse:
        """GET `url`, following up to MAX_REDIRECTS redirects one request at a time.

        Raises FetchError (Disallowed from the gate), BudgetReached or HostHeld.
        `check=False` skips the gate (robots.txt itself); `retry=False` makes a
        server fault final at once.
        """
        redirects = 0
        while True:
            if urlsplit(url).scheme not in ("http", "https") or not host_of(url):
                raise FetchError(f"invalid url: {url[:200]}")
            if check and self.gate is not None:
                self.gate(url)
            resp = self._request(url, retry=retry)
            if resp.location is None:
                return resp
            redirects += 1
            if redirects > MAX_REDIRECTS:
                raise FetchError(f"too many redirects (more than {MAX_REDIRECTS})", resp.status)
            url = urljoin(url, resp.location)

    def _request(self, url: str, *, retry: bool) -> HttpResponse:
        host = host_of(url)
        attempts = (self.retries if retry else 0) + 1
        last_error = "no attempt made"
        last_status: int | None = None
        for attempt in range(attempts):
            self._before_request(host)
            pause = self.backoff * (2**attempt)
            try:
                with self.http.stream(
                    "GET",
                    url,
                    headers=DEFAULT_HEADERS,
                    timeout=self.timeout,
                    follow_redirects=False,
                ) as resp:
                    status = last_status = resp.status_code
                    if status in RETRY_STATUS:
                        last_error = f"HTTP {status}"
                        pause = self._retry_after(resp) or pause
                    elif status in REFUSAL_STATUS:
                        self._refused(host, status)
                        raise FetchError(f"HTTP {status}", status, refusal=True)
                    elif status in REDIRECT_STATUS and resp.headers.get("location"):
                        self._refusals[host] = 0
                        return HttpResponse(status, b"", "", url, resp.headers["location"])
                    elif status >= 300:
                        raise FetchError(f"HTTP {status}", status)
                    else:
                        chunks: list[bytes] = []
                        size = 0
                        for chunk in resp.iter_bytes():
                            size += len(chunk)
                            if size > MAX_BYTES:
                                raise FetchError(f"response larger than {MAX_BYTES} bytes", status)
                            chunks.append(chunk)
                        self._refusals[host] = 0
                        return HttpResponse(
                            status=status,
                            body=b"".join(chunks),
                            content_type=resp.headers.get("content-type", ""),
                            final_url=url,
                        )
            except FetchError:
                raise
            except (httpx.InvalidURL, httpx.UnsupportedProtocol) as exc:
                raise FetchError(f"invalid url: {exc}") from exc
            except httpx.TimeoutException as exc:
                self._refused(host, None)
                raise FetchError(
                    f"{TIMEOUT_PREFIX}{type(exc).__name__}: {exc}", refusal=True
                ) from exc
            except httpx.TransportError as exc:
                self._refused(host, None)
                raise FetchError(
                    f"{CONNECTION_PREFIX}{type(exc).__name__}: {exc}", refusal=True
                ) from exc
            except httpx.HTTPError as exc:
                raise FetchError(f"{type(exc).__name__}: {exc}") from exc
            if attempt < attempts - 1:
                log.info("retrying %s in %.1fs (%s)", url, pause, last_error)
                self._sleep(pause)
        raise FetchError(f"{last_error} after {attempts} attempts", last_status)
