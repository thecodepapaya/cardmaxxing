"""Period arithmetic: half-open [from, to) ranges with open ends.

Checked three ways: exhaustively against a brute-force day-by-day model, against
Postgres's own daterange '&&' (which the facts_one_published_per_period
exclusion constraint uses), and against the lounges stage's copy of the rule.
The dates sit on month ends and leap days, where off-by-one errors hide.
"""

from __future__ import annotations

import itertools
from datetime import date, timedelta

import pytest

from scraper.extract.facts import db_effective_to
from scraper.lounges.stage import _overlaps as lounges_overlaps
from scraper.publish.snapshot import range_empty, render_to
from scraper.reconcile.periods import contains, ends_after, overlaps, starts_before

# Around the 2028 leap day and a 31-day month end.
POINTS = [
    date(2028, 1, 31),
    date(2028, 2, 1),
    date(2028, 2, 28),
    date(2028, 2, 29),
    date(2028, 3, 1),
]
BOUNDS: list[date | None] = [None, *POINTS]
# Every non-empty half-open range over the points (None = unbounded at that end).
RANGES = [
    (f, t) for f, t in itertools.product(BOUNDS, BOUNDS) if f is None or t is None or f < t
]
WINDOW = [POINTS[0] - timedelta(days=2) + timedelta(days=i) for i in range(36)]


def _days(f: date | None, t: date | None) -> set[date]:
    return {d for d in WINDOW if (f is None or f <= d) and (t is None or d < t)}


def test_window_covers_every_point_with_margin() -> None:
    assert WINDOW[0] < min(POINTS) and WINDOW[-1] > max(POINTS)
    assert len(RANGES) == 21


@pytest.mark.parametrize(("a", "b"), list(itertools.product(RANGES, RANGES)))
def test_overlaps_matches_day_by_day_model(a, b) -> None:
    expected = bool(_days(*a) & _days(*b))
    assert overlaps(*a, *b) is expected
    assert overlaps(*b, *a) is expected  # symmetric
    assert lounges_overlaps(*a, *b) is expected  # the lounges stage agrees


@pytest.mark.parametrize("r", RANGES)
def test_contains_matches_day_by_day_model(r) -> None:
    inside = _days(*r)
    for day in WINDOW:
        assert contains(*r, day) is (day in inside), (r, day)
        # a one-day range [day, day+1) overlaps r exactly when r contains day
        assert overlaps(*r, day, day + timedelta(days=1)) is (day in inside)


@pytest.mark.parametrize(
    ("a_from", "a_to", "b_from", "b_to", "expected"),
    [
        # back to back across a leap day: Feb ends on the 29th, March starts on the 1st
        (date(2028, 2, 1), date(2028, 3, 1), date(2028, 3, 1), None, False),
        (date(2028, 2, 1), date(2028, 3, 1), date(2028, 2, 29), None, True),
        # non-leap February ends on the 28th
        (date(2027, 2, 1), date(2027, 3, 1), date(2027, 2, 28), date(2027, 3, 1), True),
        # a quarter and the next one touch but do not overlap
        (date(2026, 10, 1), date(2027, 1, 1), date(2027, 1, 1), date(2027, 4, 1), False),
        # both open ended
        (None, None, None, None, True),
        (None, date(2026, 1, 1), date(2025, 12, 31), date(2026, 1, 1), True),
        (None, date(2026, 1, 1), date(2026, 1, 1), None, False),
    ],
)
def test_overlaps_calendar_cases(a_from, a_to, b_from, b_to, expected) -> None:
    assert overlaps(a_from, a_to, b_from, b_to) is expected


@pytest.mark.db
def test_overlaps_agrees_with_postgres_daterange(pg_conn) -> None:
    pairs = list(itertools.product(RANGES, RANGES))
    rows = pg_conn.execute(
        "SELECT daterange(af, at, '[)') && daterange(bf, bt, '[)') AS o"
        "  FROM unnest(%s::date[], %s::date[], %s::date[], %s::date[]) WITH ORDINALITY"
        "       AS x(af, at, bf, bt, n) ORDER BY n",
        (
            [a[0] for a, _ in pairs],
            [a[1] for a, _ in pairs],
            [b[0] for _, b in pairs],
            [b[1] for _, b in pairs],
        ),
    ).fetchall()
    pg_conn.rollback()
    assert len(rows) == len(pairs)
    for (a, b), row in zip(pairs, rows, strict=True):
        assert overlaps(*a, *b) is row["o"], (a, b)


@pytest.mark.parametrize(("a", "b"), list(itertools.product(BOUNDS, BOUNDS)))
def test_start_and_end_orders_are_strict_total_orders(a, b) -> None:
    # trichotomy: exactly one of a<b, b<a, a==b
    assert [starts_before(a, b), starts_before(b, a), a == b].count(True) == 1
    assert [ends_after(a, b), ends_after(b, a), a == b].count(True) == 1
    # None is "since forever" as a start and "open-ended" as an end
    if a is None and b is not None:
        assert starts_before(a, b) and ends_after(a, b)
    if a is not None and b is not None:
        assert starts_before(a, b) is (a < b)
        assert ends_after(a, b) is (a > b)


@pytest.mark.parametrize(("a", "b", "c"), list(itertools.product(BOUNDS, repeat=3)))
def test_orders_are_transitive(a, b, c) -> None:
    if starts_before(a, b) and starts_before(b, c):
        assert starts_before(a, c)
    if ends_after(a, b) and ends_after(b, c):
        assert ends_after(a, c)


# ---------------------------------------------------------------------------
# Inclusive (documents, snapshot) <-> half-open (database) conversion
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("inclusive_end", "db_end"),
    [
        (date(2027, 1, 31), date(2027, 2, 1)),
        (date(2027, 2, 28), date(2027, 3, 1)),  # non-leap February
        (date(2028, 2, 28), date(2028, 2, 29)),  # leap year: the 29th exists
        (date(2028, 2, 29), date(2028, 3, 1)),
        (date(2100, 2, 28), date(2100, 3, 1)),  # 2100 is not a leap year
        (date(2000, 2, 28), date(2000, 2, 29)),  # 2000 is
        (date(2027, 4, 30), date(2027, 5, 1)),
        (date(2026, 12, 31), date(2027, 1, 1)),  # year end
        (None, None),
    ],
)
def test_inclusive_end_to_database_end(inclusive_end, db_end) -> None:
    assert db_effective_to(inclusive_end) == db_end
    expected = None if inclusive_end is None else inclusive_end.isoformat()
    assert render_to(db_end) == expected  # the snapshot gives back what the document said


def test_round_trip_every_day_of_a_leap_and_a_common_year() -> None:
    day = date(2027, 1, 1)
    while day < date(2029, 1, 1):
        assert render_to(db_effective_to(day)) == day.isoformat()
        assert not range_empty(day, db_effective_to(day))  # a one-day period is not empty
        day += timedelta(days=1)


def test_far_future_end_date_means_open_ended() -> None:
    # "valid until 9999-12-31" must not overflow; it means no known end.
    assert db_effective_to(date.max) is None


@pytest.mark.parametrize(
    ("d_from", "d_to", "empty"),
    [
        (date(2027, 3, 1), date(2027, 3, 1), True),
        (date(2027, 3, 1), date(2027, 3, 2), False),
        (date(2027, 3, 2), date(2027, 3, 1), True),
        (None, None, False),
        (None, date(2000, 1, 1), True),  # ends before the first known start
        (None, date(2000, 1, 2), False),
        (date(2027, 3, 1), None, False),
    ],
)
def test_range_empty(d_from, d_to, empty) -> None:
    assert range_empty(d_from, d_to) is empty
