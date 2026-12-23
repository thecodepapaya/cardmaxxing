"""HTTP fetching: headers, timeouts, retries, politeness."""

from __future__ import annotations

import logging
import time
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from email.utils import parsedate_to_datetime
from urllib.parse import urlsplit

import httpx

log = logging.getLogger("scraper.fetch")

MAX_BYTES = 40 * 1024 * 1024
RETRY_STATUS = {408, 425, 429, 500, 502, 503, 504}
DEFAULT_HEADERS = {
    "Accept": "text/html,application/xhtml+xml,application/pdf;q=0.9,*/*;q=0.5",
    "Accept-Language": "en-IN,en;q=0.9",
}


class FetchError(Exception):
    """A fetch that failed for good; the message is stored in source_fetches.error."""

    def __init__(self, message: str, http_status: int | None = None) -> None:
        super().__init__(message)
        self.http_status = http_status


@dataclass(frozen=True)
class HttpResponse:
    status: int
    body: bytes
    content_type: str
    final_url: str


class PoliteFetcher:
    """GETs URLs with retries and a minimum gap between requests to one host."""

    def __init__(
        self,
        http: httpx.Client,
        *,
        delay: float = 2.0,
        retries: int = 3,
        backoff: float = 1.5,
        timeout: float = 30.0,
        sleep: Callable[[float], None] = time.sleep,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.http = http
        self.delay = delay
        self.retries = retries
        self.backoff = backoff
        self.timeout = httpx.Timeout(timeout, connect=10.0)
        self._sleep = sleep
        self._clock = clock
        self._last: dict[str, float] = {}

    def _wait_turn(self, url: str) -> None:
        host = urlsplit(url).netloc.lower()
        last = self._last.get(host)
        if last is not None:
            gap = self.delay - (self._clock() - last)
            if gap > 0:
                self._sleep(gap)
        self._last[host] = self._clock()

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
            except (TypeError, ValueError):
                return None

    def get(self, url: str) -> HttpResponse:
        last_error = "no attempt made"
        last_status: int | None = None
        for attempt in range(self.retries + 1):
            self._wait_turn(url)
            pause = self.backoff * (2**attempt)
            try:
                with self.http.stream(
                    "GET", url, headers=DEFAULT_HEADERS, timeout=self.timeout, follow_redirects=True
                ) as resp:
                    last_status = resp.status_code
                    if resp.status_code in RETRY_STATUS:
                        last_error = f"HTTP {resp.status_code}"
                        pause = self._retry_after(resp) or pause
                    elif resp.status_code >= 400:
                        raise FetchError(f"HTTP {resp.status_code}", resp.status_code)
                    else:
                        chunks: list[bytes] = []
                        size = 0
                        for chunk in resp.iter_bytes():
                            size += len(chunk)
                            if size > MAX_BYTES:
                                raise FetchError(
                                    f"response larger than {MAX_BYTES} bytes", resp.status_code
                                )
                            chunks.append(chunk)
                        return HttpResponse(
                            status=resp.status_code,
                            body=b"".join(chunks),
                            content_type=resp.headers.get("content-type", ""),
                            final_url=str(resp.url),
                        )
            except FetchError:
                raise
            except httpx.TooManyRedirects as exc:
                raise FetchError(f"too many redirects: {exc}") from exc
            except httpx.InvalidURL as exc:
                raise FetchError(f"invalid url: {exc}") from exc
            except httpx.HTTPError as exc:
                last_error = f"{type(exc).__name__}: {exc}"
                last_status = None
            if attempt < self.retries:
                log.info("retrying %s in %.1fs (%s)", url, pause, last_error)
                self._sleep(pause)
        raise FetchError(f"{last_error} after {self.retries + 1} attempts", last_status)
