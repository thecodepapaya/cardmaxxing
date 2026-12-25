"""The table of the part `fx_rates`: its rules, its bytes and how two are joined.

A table maps a day to {currency: millionths of a rupee for one unit}. Pure: the same
tables give the same bytes, whatever the clock says.
"""

from __future__ import annotations

import re
from collections.abc import Iterable, Mapping
from datetime import date, timedelta
from typing import Any

from scraper.pack.canonical import PackError, canonical, load

FORMAT = 1
SOURCE = "ecb"
# Days before the newest one that are kept: a year of milestones and a month over.
KEEP_DAYS = 400
MAX_BYTES = 256 * 1024
# A million rupees for one unit: above any currency's worth, and what the phone accepts.
MAX_MICROS = 10**12
# A rate this far from the last one, in percent of the smaller of the two, is not
# believed. The largest move in a day of the bundled table is 9.5%.
MAX_STEP = 25
# After this many days without a believed rate a currency may have moved this far.
STEP_DAYS = 10
MAX_LATE_STEP = 100

Table = Mapping[date, Mapping[str, int]]

_DAY_RE = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}")
_CODE_RE = re.compile(r"[A-Z]{3}")


def merge(*tables: Table) -> dict[date, dict[str, int]]:
    """Every day of `tables`, a later table's day replacing an earlier one's, cut to
    KEEP_DAYS before the newest day."""
    days: dict[date, dict[str, int]] = {}
    for table in tables:
        days.update({day: dict(rates) for day, rates in table.items()})
    if not days:
        return {}
    oldest = max(days) - timedelta(days=KEEP_DAYS)
    return {day: days[day] for day in sorted(days) if day >= oldest}


def screen(known: Table, fetched: Table) -> tuple[dict[date, dict[str, int]], dict[str, date]]:
    """`fetched` without the rates that cannot be right, and for each currency that lost
    one the first such day. A rate is compared with the last believed one before it, or
    with the one known for its own day. A known rate that is missing or not believed in
    `fetched` stays. A real jump is believed once STEP_DAYS have passed."""
    believed: dict[date, dict[str, int]] = {}
    refused: dict[str, date] = {}
    last: dict[str, tuple[date, int]] = {}
    for day in sorted({*known, *fetched}):
        row = dict(known.get(day, {}))
        for code, rate in fetched.get(day, {}).items():
            before = last.get(code) or ((day, row[code]) if code in row else None)
            if before and not _believable(before[1], rate, (day - before[0]).days):
                refused.setdefault(code, day)
            else:
                row[code] = rate
        last.update({code: (day, rate) for code, rate in row.items()})
        if day in fetched and row:
            believed[day] = row
    return believed, refused


def _believable(before: int, rate: int, days: int) -> bool:
    step = MAX_STEP if days <= STEP_DAYS else MAX_LATE_STEP
    return max(before, rate) * 100 <= min(before, rate) * (100 + step)


def write_part(table: Table) -> bytes:
    """The part's canonical bytes. Raises PackError for a table that breaks its rules."""
    currencies = sorted({code for rates in table.values() for code in rates})
    content = canonical(
        {
            "currencies": currencies,
            "days": [
                {"date": day.isoformat(), "rates": [table[day].get(code) for code in currencies]}
                for day in sorted(table)
            ],
            "format": FORMAT,
            "source": SOURCE,
        }
    )
    read_part(content)
    return content


def read_part(content: bytes) -> dict[date, dict[str, int]]:
    """Check the part's bytes and return its table."""
    if len(content) > MAX_BYTES:
        raise PackError("too_large", f"fx_rates: {len(content)} bytes, limit {MAX_BYTES}")
    doc = load(content)
    table = read_table(doc)
    if canonical(doc) != content:
        raise PackError("part", "fx_rates: not in canonical form")
    return table


def read_table(doc: Any) -> dict[date, dict[str, int]]:
    """The table of a decoded part. Raises PackError when it breaks a rule."""
    if not isinstance(doc, dict) or set(doc) != {"currencies", "days", "format", "source"}:
        raise PackError("part", "fx_rates: not a rate table")
    if type(doc["format"]) is not int or doc["format"] != FORMAT or doc["source"] != SOURCE:
        raise PackError("part", "fx_rates: unknown format or source")
    currencies, days = doc["currencies"], doc["days"]
    if (
        not isinstance(currencies, list)
        or not currencies
        or not all(isinstance(c, str) and _CODE_RE.fullmatch(c) and c != "INR" for c in currencies)
        or currencies != sorted(set(currencies))
    ):
        raise PackError("part", "fx_rates: currencies are not ascending, unique foreign codes")
    if not isinstance(days, list) or not days:
        raise PackError("part", "fx_rates: no days")
    table: dict[date, dict[str, int]] = {}
    last = date.min
    for row in days:
        if not isinstance(row, dict) or set(row) != {"date", "rates"}:
            raise PackError("part", "fx_rates: a day is malformed")
        day, rates = _day(row["date"]), row["rates"]
        if day <= last:
            raise PackError("part", f"fx_rates: days are not ascending at {day}")
        if not isinstance(rates, list) or len(rates) != len(currencies):
            raise PackError("part", f"fx_rates: {day} has not one rate a currency")
        if not all(r is None or (type(r) is int and 1 <= r <= MAX_MICROS) for r in rates):
            raise PackError("part", f"fx_rates: {day} has a rate that is none")
        table[day] = {c: r for c, r in zip(currencies, rates, strict=True) if r is not None}
        last = day
    return table


def next_part(older: Iterable[bytes], fetched: Table | None) -> bytes:
    """The part for the next pack: the tables of `older` parts, oldest first (the
    bundled file, then the newest pack's), then tonight's. With nothing fetched it is
    what was there, so a night without the source changes nothing."""
    return write_part(merge(*(read_part(part) for part in older), fetched or {}))


def _day(value: object) -> date:
    if not isinstance(value, str) or not _DAY_RE.fullmatch(value):
        raise PackError("part", "fx_rates: a date is not YYYY-MM-DD")
    try:
        return date.fromisoformat(value)
    except ValueError as exc:
        raise PackError("part", f"fx_rates: {value} is not a day") from exc
