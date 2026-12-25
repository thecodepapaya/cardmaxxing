"""The European Central Bank's euro reference rates, crossed to the rupee.

One XML file holds the last 90 days, so one request a night is enough and a missed
night heals itself. The ECB lets anyone reuse the figures when it is named as the
source and changes are stated (data-pack.md section 15); crossing them is a change.

A currency the ECB does not quote is added only when its central bank holds it at a
fixed rate to one that is quoted (PEGS).
"""

from __future__ import annotations

import re
import xml.etree.ElementTree as ET
from datetime import date
from fractions import Fraction
from typing import Any

import httpx

from scraper.core.config import DEFAULT_FX_RATES_URL
from scraper.core.log import get_logger
from scraper.pack.canonical import PackError
from scraper.pack.fx_rates import MAX_MICROS, Table, screen

log = get_logger(__name__)

DAILY_URL = DEFAULT_FX_RATES_URL
# The same file since 1999, 8 MB: only for making the bundled table.
HISTORY_URL = "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-hist.xml"
MAX_BYTES = 16 * 1024 * 1024

# code -> (the currency it is fixed to, how many units of it make one of that).
# Official parities, each checked on 2026-12-25 against a central bank's published
# mid rates (within 0.3%; the Bhutanese ngultrum is not in that table).
PEGS: dict[str, tuple[str, Fraction]] = {
    "AED": ("USD", Fraction("3.6725")),
    "BHD": ("USD", Fraction("0.376")),
    "JOD": ("USD", Fraction("0.709")),
    "OMR": ("USD", Fraction("0.3845")),
    "QAR": ("USD", Fraction("3.64")),
    "SAR": ("USD", Fraction("3.75")),
    "BND": ("SGD", Fraction(1)),
    "MOP": ("HKD", Fraction("1.03")),
    "BTN": ("INR", Fraction(1)),
    "NPR": ("INR", Fraction("1.6")),
}

_CUBE = "{http://www.ecb.int/vocabulary/2002-08-01/eurofxref}Cube"


def parse(content: bytes) -> dict[date, dict[str, int]]:
    """The file as a table to the rupee. A day without the rupee is left out."""
    if b"<!DOCTYPE" in content or b"<!ENTITY" in content:
        raise PackError("part", "ecb: the file declares entities")
    try:
        root = ET.fromstring(content)
        table = {}
        for day in root.iter(_CUBE):
            if "time" not in day.attrib:
                continue
            per_euro = {c.attrib["currency"]: _rate(c.attrib["rate"]) for c in day}
            if "INR" in per_euro:
                table[date.fromisoformat(day.attrib["time"])] = _to_rupees(per_euro)
    except (ET.ParseError, LookupError, ValueError) as exc:
        raise PackError("part", f"ecb: the file is not as expected: {exc}") from exc
    if not table:
        raise PackError("part", "ecb: no day with a rupee rate")
    return table


def _rate(text: str) -> Fraction:
    value = Fraction(text) if re.fullmatch(r"[0-9]{1,9}(\.[0-9]{1,9})?", text) else Fraction(0)
    if value <= 0:
        raise ValueError(f"{text[:40]!r} is no rate")
    return value


def _to_rupees(per_euro: dict[str, Fraction]) -> dict[str, int]:
    rupee = per_euro["INR"]
    rupees = {code: rupee / rate for code, rate in per_euro.items()} | {"EUR": rupee}
    for code, (anchor, units) in PEGS.items():
        if code not in rupees and anchor in rupees:
            rupees[code] = rupees[anchor] / units
    del rupees["INR"]
    # Millionths, half up. A rate that rounds to none is no rate.
    micros = {code: int(value * 1_000_000 + Fraction(1, 2)) for code, value in rupees.items()}
    return {code: value for code, value in micros.items() if 0 < value <= MAX_MICROS}


def fetch(http: httpx.Client, url: str = DAILY_URL) -> dict[date, dict[str, int]]:
    """One request. Raises httpx.HTTPError or PackError."""
    body = bytearray()
    with http.stream("GET", url) as response:
        response.raise_for_status()
        if response.status_code != 200:
            raise PackError("part", f"ecb: GET answered {response.status_code}")
        for chunk in response.iter_bytes():
            body += chunk
            if len(body) > MAX_BYTES:
                raise PackError("too_large", "ecb: the file is too large")
    return parse(bytes(body))


def nightly(http: httpx.Client, url: str, known: Table) -> tuple[Table | None, dict[str, Any]]:
    """`fetch` for the nightly run, and what the review page's Runs say of it
    (pipeline_runs.stats.fx_rates). Rates are a convenience, so a night without them
    fails nothing; a rate that cannot be right is left out (`screen`)."""
    try:
        table, refused = screen(known, fetch(http, url))
    except (PackError, httpx.HTTPError, httpx.InvalidURL) as exc:
        error = f"{type(exc).__name__}: {exc}"[:300]
        log.warning("fx.fetch_failed", extra={"error": error})
        return None, {"error": error, "newest": _newest(known), "refused": {}}
    first = {code: day.isoformat() for code, day in sorted(refused.items())}
    if first:
        log.warning("fx.refused", extra={"refused": first})
    return table, {"error": None, "newest": _newest({**known, **table}), "refused": first}


def _newest(table: Table) -> str | None:
    return max(table).isoformat() if table else None
