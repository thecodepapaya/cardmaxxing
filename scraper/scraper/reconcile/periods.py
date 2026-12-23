"""Date-range helpers shared by reconcile and publish.

The database stores fact periods half-open, like ``daterange(from, to, '[)')``:
``effective_to`` is the first day the fact no longer applies, and ``None`` at
either end means unbounded. These helpers follow the same convention, so they
agree with the ``facts_one_published_per_period`` exclusion constraint.
"""

from __future__ import annotations

from datetime import date
from typing import Protocol


class Dated(Protocol):
    @property
    def effective_from(self) -> date | None: ...

    @property
    def effective_to(self) -> date | None: ...


def overlaps(
    a_from: date | None, a_to: date | None, b_from: date | None, b_to: date | None
) -> bool:
    """True when the half-open ranges [a_from, a_to) and [b_from, b_to) share a day."""
    a_starts_before_b_ends = b_to is None or a_from is None or a_from < b_to
    b_starts_before_a_ends = a_to is None or b_from is None or b_from < a_to
    return a_starts_before_b_ends and b_starts_before_a_ends


def contains(f: date | None, t: date | None, day: date) -> bool:
    """True when `day` lies in [f, t)."""
    return (f is None or f <= day) and (t is None or day < t)


def facts_overlap(a: Dated, b: Dated) -> bool:
    return overlaps(a.effective_from, a.effective_to, b.effective_from, b.effective_to)


def starts_before(a: date | None, b: date | None) -> bool:
    """Strict order of two start dates, where None means 'since forever'."""
    if a == b:
        return False
    if a is None:
        return True
    if b is None:
        return False
    return a < b


def ends_after(a: date | None, b: date | None) -> bool:
    """Strict order of two end dates, where None means 'open-ended'."""
    if a == b:
        return False
    if a is None:
        return True
    if b is None:
        return False
    return a > b
