"""Work order with a share kept for what has waited longest."""

from __future__ import annotations

from collections.abc import Callable, Sequence
from typing import Any

# Every this-many-th place goes to the item that has waited longest, whatever its
# priority, so a source with no issuer (priority 0) is never starved.
OLDEST_EVERY = 4


def with_share_for_oldest[T](
    items: Sequence[T], waiting_since: Callable[[T], Any], every: int = OLDEST_EVERY
) -> list[T]:
    """`items`, given in priority order, with every `every`-th place taken by the
    item not yet placed whose `waiting_since` is smallest (ties: the given order)."""
    by_age = iter(sorted(range(len(items)), key=lambda i: waiting_since(items[i])))
    by_priority = iter(range(len(items)))
    placed: set[int] = set()
    out: list[T] = []
    while len(out) < len(items):
        queue = by_age if len(out) % every == every - 1 else by_priority
        index = next(i for i in queue if i not in placed)
        placed.add(index)
        out.append(items[index])
    return out
