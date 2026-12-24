"""robots.txt: fetched once per site and night, and obeyed (server-interfaces.md 4.4).

A URL is allowed only when the rules for our own user agent and the rules for
`*` both allow it. A robots.txt that answers 404 (or another plain 4xx) means
there are no rules. One that cannot be read (5xx, time-out, connection error)
or that is itself refused (401, 403, 429) holds the whole host back for the
night: without the rules nothing on it is requested.
"""

from __future__ import annotations

import logging
from urllib.parse import urlsplit
from urllib.robotparser import RobotFileParser

from .http import Disallowed, FetchError, HostHeld, PoliteFetcher, host_of

log = logging.getLogger("scraper.fetch")

# Longer files are cut here before parsing (RFC 9309 asks for at least 500 KiB).
MAX_ROBOTS_BYTES = 500 * 1024
# A Crawl-delay longer than the configured gap is honoured up to this many seconds.
MAX_CRAWL_DELAY_S = 30.0
# robots.txt answers that mean "ask later", not "no rules".
HOLD_STATUS = {401, 403, 429}


class RobotsCache:
    """Answers "may this URL be requested?" for one night."""

    def __init__(self, fetcher: PoliteFetcher, user_agent: str) -> None:
        self.fetcher = fetcher
        self.user_agent = user_agent
        # Per site (scheme and host): the parsed rules, or None for "no rules".
        self._rules: dict[str, RobotFileParser | None] = {}
        # Sites whose robots.txt could not be read tonight, with the reason.
        self._unreadable: dict[str, str] = {}

    @property
    def unreadable_hosts(self) -> tuple[str, ...]:
        """Hosts asked nothing tonight because their robots.txt could not be read."""
        return tuple(sorted(host_of(site) for site in self._unreadable))

    def check(self, url: str) -> None:
        """Raise Disallowed when robots.txt forbids `url`.

        Raises HostHeld when the rules cannot be read, and BudgetReached when
        there is no request left to read them with.
        """
        parts = urlsplit(url)
        site = f"{parts.scheme.lower()}://{parts.netloc.lower()}"
        if site in self._unreadable:
            raise HostHeld(host_of(url), self._unreadable[site])
        if site not in self._rules:
            self._rules[site] = self._load(site)
        rules = self._rules[site]
        if rules is None:
            return
        if not (rules.can_fetch(self.user_agent, url) and rules.can_fetch("*", url)):
            raise Disallowed("disallowed by robots.txt")

    def _load(self, site: str) -> RobotFileParser | None:
        robots_url = f"{site}/robots.txt"
        host = host_of(robots_url)
        try:
            resp = self.fetcher.get(robots_url, check=False, retry=False, cut_at=MAX_ROBOTS_BYTES)
        except FetchError as exc:
            status = exc.http_status
            if status is not None and 400 <= status < 500 and status not in HOLD_STATUS:
                return None
            reason = f"robots.txt could not be read ({exc})"
            self._unreadable[site] = reason
            self.fetcher.hold(host, reason)
            raise HostHeld(host, reason) from exc
        # utf-8-sig: a byte order mark must not hide the first User-agent line.
        text = resp.body.decode("utf-8-sig", errors="replace")
        rules = RobotFileParser()
        rules.parse(text.splitlines())
        asked = [rules.crawl_delay(self.user_agent), rules.crawl_delay("*")]
        wanted = max((float(d) for d in asked if d), default=0.0)
        if wanted > self.fetcher.delay:
            self.fetcher.host_delay[host] = min(wanted, MAX_CRAWL_DELAY_S)
        return rules
