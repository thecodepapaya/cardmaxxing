"""HTTP fetching: one user agent, a gap between requests to a host, request
budgets, and no way round a refusal of its own (server-interfaces.md 4.4, fetch; what
a refusal leads to is the stepped fetch, scrapingbee.py).

What this layer never does: retry a 403, a 429, a time-out or a connection
error; change the user agent; use a proxy; follow a redirect without checking
the target the same way as the first URL, or off the issuer's own hosts.
"""

from __future__ import annotations

import ipaddress
import logging
import socket
import time
from collections.abc import Callable, Collection, Mapping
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

# The most one response may hold. A bank's terms are a few MB as a PDF; a web page
# is far smaller, and stored documents are never deleted.
MAX_PDF_BYTES = 20 * 1024 * 1024
MAX_PAGE_BYTES = 5 * 1024 * 1024
# The longest one response may take in all (the read timeout is per piece).
MAX_RESPONSE_S = 180.0
MAX_REDIRECTS = 5
# A server fault may be asked again within the night (each try counts as a request).
RETRY_STATUS = {500, 502, 503, 504}
REDIRECT_STATUS = {301, 302, 303, 307, 308}
# The site said no, or said slow down. Never retried; counted towards back-off.
REFUSAL_STATUS = {403, 429}
# Statuses that keep us out of a page that may well exist.
BLOCKED_STATUS = REFUSAL_STATUS | {401, 407}
# Refusals, time-outs and connection errors in a row from one host before the
# host is left alone for the rest of the night. A 429 does it at once.
HOST_HOLD_AFTER = 3
# Settings whose cap left work for a later night (FetchStageResult.budget_reached).
CAP_TOTAL = "FETCH_MAX_REQUESTS"
CAP_HOST = "FETCH_MAX_PER_HOST"
CAP_STORE = "FETCH_MAX_STORE_MB"
CAP_TIME = "RUN_TIME_LIMIT_S"
TIMEOUT_PREFIX = "timed out: "
CONNECTION_PREFIX = "connection failed: "
DEFAULT_HEADERS = {
    "Accept": "text/html,application/xhtml+xml,application/pdf;q=0.9,*/*;q=0.5",
    "Accept-Language": "en-IN,en;q=0.9",
}


class FetchError(Exception):
    """A fetch that failed for good; the message is stored in source_fetches.error.

    `refusal` is True for a 403, a 429, a time-out or a connection error: the
    outcomes that are not asked again in the same night.

    `escalate` is True when another way of asking may still bring the page (the
    stepped fetch): by default a refusal, a 401, a 407 or a server fault. A page that
    is gone, too large or of the wrong kind is so however it is asked for.
    """

    def __init__(
        self,
        message: str,
        http_status: int | None = None,
        *,
        refusal: bool = False,
        escalate: bool | None = None,
    ) -> None:
        super().__init__(message)
        self.http_status = http_status
        self.refusal = refusal
        if escalate is None:
            escalate = refusal or (
                http_status is not None and (http_status in BLOCKED_STATUS or http_status >= 500)
            )
        self.escalate = escalate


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


def _bare(host: str) -> str:
    return host.lower().rstrip(".").removeprefix("www.")


def _host_port(url: str) -> tuple[str, int | None]:
    """Host without a leading ``www.``, and the port when it is not the scheme's own."""
    parts = urlsplit(url)
    try:
        port = parts.port
    except ValueError as exc:
        raise FetchError(f"invalid url: {url[:200]}") from exc
    default = {"http": 80, "https": 443}.get(parts.scheme)
    return _bare(parts.hostname or ""), None if port == default else port


def resolve_host(host: str) -> list[str]:
    """Every address `host` resolves to. Its own function so tests can replace it."""
    return [str(info[4][0]) for info in socket.getaddrinfo(host, None, type=socket.SOCK_STREAM)]


def is_public_address(address: str) -> bool:
    ip = ipaddress.ip_address(address.split("%", 1)[0])
    if isinstance(ip, ipaddress.IPv6Address) and ip.ipv4_mapped is not None:
        ip = ip.ipv4_mapped
    return ip.is_global and not ip.is_multicast


def check_redirect(url: str, first_url: str, hosts: Collection[str]) -> None:
    """Raise FetchError unless a redirect from `first_url` may go to `url`.

    It may stay on the first URL's own host and port, or go to one of `hosts` (the
    issuer's) on the scheme's own port; a leading ``www.`` makes no other host. A
    host other than the first URL's must resolve to public addresses only, so an
    open redirect cannot read something inside our network as a bank's document."""
    target, first = _host_port(url), _host_port(first_url)
    own = target == first or (target[0] == first[0] and target[1] is None)
    if not own and (target[1] is not None or target[0] not in {_bare(h) for h in hosts}):
        raise FetchError(f"redirect to another site refused: {host_of(url)[:200]}", escalate=True)
    host = urlsplit(url).hostname or ""
    if host == (urlsplit(first_url).hostname or ""):
        return
    try:
        addresses = resolve_host(host)
    except OSError as exc:
        raise FetchError(f"{CONNECTION_PREFIX}{type(exc).__name__}: {exc}", refusal=True) from exc
    if not addresses or not all(is_public_address(a) for a in addresses):
        raise FetchError(f"redirect to a host that is not public refused: {host[:200]}")


@dataclass(frozen=True)
class HttpResponse:
    status: int
    body: bytes
    content_type: str
    final_url: str
    location: str | None = None  # set on a redirect answer only


def retry_after(resp: httpx.Response) -> float | None:
    """Seconds the answer asks us to wait, at most a minute; None when it says nothing."""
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


def read_body(
    resp: httpx.Response, *, clock: Callable[[], float], cut_at: int | None = None
) -> bytes:
    """The whole body, or its first `cut_at` bytes; FetchError when it is larger
    than its kind may be or takes too long."""
    body = bytearray()
    started = clock()
    named_pdf = "application/pdf" in resp.headers.get("content-type", "").lower()
    for chunk in resp.iter_bytes():
        body += chunk
        if cut_at is not None and len(body) >= cut_at:
            return bytes(body[:cut_at])
        pdf = named_pdf or body[:1024].lstrip().startswith(b"%PDF-")
        limit = MAX_PDF_BYTES if pdf else MAX_PAGE_BYTES
        if cut_at is None and len(body) > limit:
            raise FetchError(f"response larger than {limit} bytes", resp.status_code)
        if clock() - started > MAX_RESPONSE_S:
            raise FetchError(
                f"{TIMEOUT_PREFIX}response took more than {MAX_RESPONSE_S:.0f} s", refusal=True
            )
    return bytes(body)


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
        # The issuer's hosts of the URL being fetched; its robots.txt files too may
        # redirect only there.
        self._hosts: Collection[str] = ()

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
        self.pace(host)

    def pace(self, host: str) -> None:
        """Wait until `host` may be asked again, by us or by something else for us."""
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

    def get(
        self,
        url: str,
        *,
        check: bool = True,
        retry: bool = True,
        hosts: Collection[str] | None = None,
        cut_at: int | None = None,
    ) -> HttpResponse:
        """GET `url`, following up to MAX_REDIRECTS redirects one request at a time.

        Raises FetchError (Disallowed from the gate), BudgetReached or HostHeld.
        `check=False` skips the gate (robots.txt itself); `retry=False` makes a
        server fault final at once. `hosts` are the hosts besides the URL's own a
        redirect may go to (see check_redirect; default: those of the last call).
        `cut_at` keeps only that many bytes of the body instead of a size limit.
        """
        if hosts is not None:
            self._hosts = hosts
        first_url = url
        redirects = 0
        while True:
            if urlsplit(url).scheme not in ("http", "https") or not host_of(url):
                raise FetchError(f"invalid url: {url[:200]}")
            if redirects:
                check_redirect(url, first_url, self._hosts)
            if check and self.gate is not None:
                self.gate(url)
            resp = self._request(url, retry=retry, cut_at=cut_at)
            if resp.location is None:
                return resp
            redirects += 1
            if redirects > MAX_REDIRECTS:
                raise FetchError(f"too many redirects (more than {MAX_REDIRECTS})", resp.status)
            url = urljoin(url, resp.location)

    def _request(self, url: str, *, retry: bool, cut_at: int | None = None) -> HttpResponse:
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
                        pause = retry_after(resp) or pause
                    elif status in REFUSAL_STATUS:
                        self._refused(host, status)
                        raise FetchError(f"HTTP {status}", status, refusal=True)
                    elif status in REDIRECT_STATUS and resp.headers.get("location"):
                        self._refusals[host] = 0
                        return HttpResponse(status, b"", "", url, resp.headers["location"])
                    elif status >= 300:
                        raise FetchError(f"HTTP {status}", status)
                    else:
                        body = read_body(resp, clock=self._clock, cut_at=cut_at)
                        self._refusals[host] = 0
                        return HttpResponse(
                            status=status,
                            body=body,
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
