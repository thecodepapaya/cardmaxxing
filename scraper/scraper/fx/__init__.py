"""Daily reference rates to the rupee, the data-pack part `fx_rates` (data-pack.md
section 15). Phones estimate a foreign payment with them; nothing here knows of any
payment."""

from scraper.fx.ecb import DAILY_URL, HISTORY_URL, fetch, nightly, parse
from scraper.pack.fx_rates import Table, merge, next_part, read_part, screen, write_part

__all__ = [
    "DAILY_URL",
    "HISTORY_URL",
    "Table",
    "fetch",
    "merge",
    "next_part",
    "nightly",
    "parse",
    "read_part",
    "screen",
    "write_part",
]
