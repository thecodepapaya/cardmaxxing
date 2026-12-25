"""The airports and stations a lounge can be at: `places.json`, reviewed by hand, one row
a line, each with where its code was checked (lounges-and-benefits.md 5.2).

The data pack takes a place's city and name from here and never from a lounge's row, whose
words a model may have written.
"""

from __future__ import annotations

import json
from dataclasses import dataclass
from functools import cache
from importlib import resources

from scraper.lounges.normalise import normalise_lounge_name


@dataclass(frozen=True)
class Place:
    kind: str  # 'airport' | 'railway'
    code: str
    name: str
    city: str
    country: str
    aliases: tuple[str, ...]

    def is_called(self, text: str) -> bool:
        """Whether `text` is its city, its name or another spelling of either."""
        wanted = normalise_lounge_name(text)
        return any(
            wanted == normalise_lounge_name(n) for n in (self.city, self.name, *self.aliases)
        )


@cache
def places() -> dict[tuple[str, str], Place]:
    """Every known place by (kind, code)."""
    rows = json.loads(resources.files("scraper.lounges").joinpath("places.json").read_bytes())
    keys = ("kind", "code", "name", "city", "country")
    return {
        (r["kind"], r["code"]): Place(*(r[k] for k in keys), aliases=tuple(r["aliases"]))
        for r in rows
    }


def lookup(kind: str, text: str) -> list[Place]:
    """The places of a kind called exactly `text`, or whose code it is in capitals: one is a
    hit, several (Goa has two airports) say too little."""
    code = text.strip()
    return [
        p for p in places().values() if p.kind == kind and (p.code == code or p.is_called(text))
    ]
