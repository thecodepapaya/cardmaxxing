"""night_of: the pipeline night is the calendar date in India Standard Time (UTC+05:30,
no daylight saving), whatever zone the caller's clock is in."""

from __future__ import annotations

from datetime import UTC, date, datetime, timedelta, timezone
from zoneinfo import ZoneInfo

import pytest

from scraper.core.runs import night_of

IST = timezone(timedelta(hours=5, minutes=30))


@pytest.mark.parametrize(
    ("now", "night"),
    [
        # midnight IST is 18:30 UTC the day before; the edge is exact to the microsecond
        (datetime(2026, 12, 23, 18, 29, 59, 999999, tzinfo=UTC), date(2026, 12, 23)),
        (datetime(2026, 12, 23, 18, 30, tzinfo=UTC), date(2026, 12, 24)),
        # month ends
        (datetime(2027, 1, 31, 18, 30, tzinfo=UTC), date(2027, 2, 1)),
        (datetime(2027, 4, 30, 18, 29, tzinfo=UTC), date(2027, 4, 30)),
        # leap day and the day after, and a non-leap February end
        (datetime(2028, 2, 28, 18, 30, tzinfo=UTC), date(2028, 2, 29)),
        (datetime(2028, 2, 29, 18, 30, tzinfo=UTC), date(2028, 3, 1)),
        (datetime(2027, 2, 28, 18, 30, tzinfo=UTC), date(2027, 3, 1)),
        # year end
        (datetime(2026, 12, 31, 18, 30, tzinfo=UTC), date(2027, 1, 1)),
        (datetime(2026, 12, 31, 18, 29, tzinfo=UTC), date(2026, 12, 31)),
        # already in IST
        (datetime(2027, 1, 1, 0, 0, tzinfo=IST), date(2027, 1, 1)),
        (datetime(2026, 12, 31, 23, 59, 59, tzinfo=IST), date(2026, 12, 31)),
        # a zone behind UTC: 20:00 on the 23rd in New York (EST, UTC-5) is 06:30 on the 24th in India
        (datetime(2026, 12, 23, 20, 0, tzinfo=ZoneInfo("America/New_York")), date(2026, 12, 24)),
        # a daylight-saving zone on its change day does not shift India's date
        (datetime(2027, 3, 14, 3, 30, tzinfo=ZoneInfo("America/New_York")), date(2027, 3, 14)),
        # a zone ahead of India: 03:00 in Tokyo is still the previous day in India
        (datetime(2027, 1, 1, 3, 0, tzinfo=ZoneInfo("Asia/Tokyo")), date(2026, 12, 31)),
    ],
)
def test_night_of_table(now: datetime, night: date) -> None:
    assert night_of(now) == night


def test_every_hour_of_a_year_maps_to_the_ist_date() -> None:
    """India has no DST: the night is always the UTC instant shifted by exactly 5h30."""
    t = datetime(2028, 1, 1, tzinfo=UTC)
    end = datetime(2029, 1, 1, tzinfo=UTC)
    while t < end:
        assert night_of(t) == (t + timedelta(hours=5, minutes=30)).date()
        t += timedelta(minutes=30)


@pytest.mark.parametrize(
    "naive",
    [datetime(2026, 12, 23, 12, 0), datetime(2028, 2, 29, 0, 0)],
)
def test_naive_datetime_is_refused(naive: datetime) -> None:
    with pytest.raises(ValueError, match="aware"):
        night_of(naive)
