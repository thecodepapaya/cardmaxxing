"""Optional JavaScript rendering through Playwright.

Isolated on purpose: nothing else in the package imports playwright, and it is
imported only inside `PlaywrightRenderer.render`. Without the package, or
without SCRAPER_ENABLE_PLAYWRIGHT=1, `default_renderer()` returns None and the
fetch stage works over plain HTTP alone.
"""

from __future__ import annotations

import importlib.util
import os
from collections.abc import Mapping
from typing import Protocol

from .http import FetchError


class Renderer(Protocol):
    def render(self, url: str) -> str:
        """Return the HTML of the page after scripts have run. Raise FetchError on failure."""


class PlaywrightRenderer:
    def __init__(
        self, user_agent: str = "cardcatalog-scraper/1.0", timeout_ms: int = 45_000
    ) -> None:
        self.user_agent = user_agent
        self.timeout_ms = timeout_ms

    def render(self, url: str) -> str:
        try:
            from playwright.sync_api import Error as PlaywrightError
            from playwright.sync_api import sync_playwright
        except ImportError as exc:  # pragma: no cover - depends on optional extra
            raise FetchError("playwright is not installed") from exc
        try:
            with sync_playwright() as pw:
                browser = pw.chromium.launch()
                try:
                    page = browser.new_context(user_agent=self.user_agent).new_page()
                    page.goto(url, wait_until="networkidle", timeout=self.timeout_ms)
                    return page.content()
                finally:
                    browser.close()
        except PlaywrightError as exc:  # pragma: no cover - needs a browser
            raise FetchError(f"playwright: {exc}") from exc


def playwright_available() -> bool:
    return importlib.util.find_spec("playwright") is not None


def default_renderer(
    env: Mapping[str, str] = os.environ, user_agent: str = "cardcatalog-scraper/1.0"
) -> Renderer | None:
    if env.get("SCRAPER_ENABLE_PLAYWRIGHT", "") not in {"1", "true", "yes"}:
        return None
    if not playwright_available():
        return None
    return PlaywrightRenderer(user_agent=user_agent)
