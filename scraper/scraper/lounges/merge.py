"""In-memory lounge database: resolve lounge-list entries against known lounges and merge them.

`LoungeIndex` is the one place the merge rules live. The database stage (stage.py)
seeds it from the lounges table and persists what it decides; `merge_listings` runs it
over plain lists, which is how the rules are tested.
"""

from __future__ import annotations

from collections.abc import Iterable, Mapping
from dataclasses import dataclass, field, replace
from datetime import date
from typing import Any, Literal

from scraper.lounges.matching import Candidate, Decision, LoungeKey, compare, decide
from scraper.lounges.normalise import (
    lounge_id_for,
    normalise_location_code,
    normalise_lounge_name,
    normalise_terminal,
)

MatchMethod = Literal["exact", "normalised", "manual"]


class InvalidListing(ValueError):
    """The entry has no usable name, location code or kind."""


@dataclass(frozen=True)
class Listing:
    """One lounge-list entry as extracted from a provider's list."""

    programme_id: str
    name: str
    location_code: str
    kind: Literal["airport", "railway"] = "airport"
    terminal: str | None = None
    zone: Literal["domestic", "international", "both"] | None = None
    city: str | None = None
    effective_from: date | None = None
    effective_to: date | None = None
    ref: Any = None  # caller's handle (fact id, source row...), carried through unchanged


@dataclass(frozen=True)
class Alias:
    raw_name: str
    programme_id: str | None
    location_code: str
    raw_terminal: str | None
    normalised_name: str
    method: MatchMethod


@dataclass
class Lounge:
    id: str
    kind: str
    location_code: str
    terminal: str | None
    zone: str | None
    city: str | None
    name: str
    normalised_name: str
    programme_ids: set[str] = field(default_factory=set)
    aliases: list[Alias] = field(default_factory=list)
    needs_review: bool = False

    @property
    def key(self) -> LoungeKey:
        return LoungeKey(
            self.kind, self.location_code, self.terminal, self.zone, self.normalised_name
        )


@dataclass(frozen=True)
class Prepared:
    """A listing with its normalised identity."""

    listing: Listing
    kind: str
    code: str
    terminal: str | None
    zone: str | None
    normalised_name: str

    @property
    def key(self) -> LoungeKey:
        return LoungeKey(self.kind, self.code, self.terminal, self.zone, self.normalised_name)

    @property
    def alias_key(self) -> tuple[str, str, str, str]:
        return (
            self.listing.programme_id,
            self.code,
            self.listing.terminal or "",
            self.normalised_name,
        )


@dataclass(frozen=True)
class Plan:
    prepared: Prepared
    decision: Decision
    existing_alias_lounge: str | None = None  # a known alias already maps this entry

    @property
    def creates_lounge(self) -> bool:
        return self.existing_alias_lounge is None and self.decision.outcome != "match"


@dataclass(frozen=True)
class ReviewFlag:
    listing: Listing
    lounge_id: str  # the separate lounge created for the listing
    reason: str
    score: float
    candidate_ids: tuple[str, ...]


@dataclass(frozen=True)
class Resolution:
    lounge_id: str
    created: bool
    alias: Alias | None  # None when an identical alias already existed
    flag: ReviewFlag | None


@dataclass
class MergeResult:
    lounges: list[Lounge]
    flags: list[ReviewFlag]
    assignments: list[tuple[Listing, str]]  # listing -> lounge id
    rejected: list[tuple[Listing, str]]  # listing -> reason

    def by_id(self) -> dict[str, Lounge]:
        return {x.id: x for x in self.lounges}


_ZONES = {"domestic": "domestic", "dom": "domestic", "international": "international",
          "intl": "international", "int": "international", "both": "both"}  # fmt: skip


def _normalise_zone(raw: object) -> str | None:
    if raw is None:
        return None
    if not isinstance(raw, str):
        raise InvalidListing(f"bad zone {raw!r}")
    key = raw.strip().lower()
    if not key:
        return None
    if key not in _ZONES:
        raise InvalidListing(f"bad zone {raw!r}")
    return _ZONES[key]


def prepare(listing: Listing) -> Prepared:
    if listing.kind not in ("airport", "railway"):
        raise InvalidListing(f"unknown kind {listing.kind!r}")
    code = normalise_location_code(listing.location_code)
    if code is None:
        raise InvalidListing(f"bad location code {listing.location_code!r}")
    if listing.kind == "airport" and len(code) != 3:
        raise InvalidListing(f"airport code must be a 3 letter IATA code, got {code!r}")
    normalised = normalise_lounge_name(listing.name)
    if not normalised:
        raise InvalidListing("lounge name has no letters or digits")
    zone = _normalise_zone(listing.zone) if listing.kind == "airport" else None
    return Prepared(
        listing, listing.kind, code, normalise_terminal(listing.terminal), zone, normalised
    )


class LoungeIndex:
    def __init__(self) -> None:
        self.lounges: dict[str, Lounge] = {}
        self._by_code: dict[tuple[str, str], list[str]] = {}
        self._alias_map: dict[tuple[str, str, str, str], str] = {}
        # A closed room -> the room the owner said it is. What matches the first is the second.
        self.same_as: dict[str, str] = {}

    # -- seeding ---------------------------------------------------------
    def add_lounge(self, lounge: Lounge) -> None:
        self.lounges[lounge.id] = lounge
        self._by_code.setdefault((lounge.kind, lounge.location_code), []).append(lounge.id)
        for a in lounge.aliases:
            self._remember(a, lounge.id)

    @staticmethod
    def _alias_key(a: Alias) -> tuple[str, str, str, str]:
        return (a.programme_id or "", a.location_code, a.raw_terminal or "", a.normalised_name)

    def _remember(self, a: Alias, lounge_id: str) -> None:
        self._alias_map[self._alias_key(a)] = lounge_id

    # -- resolving -------------------------------------------------------
    def _known_alias(self, p: Prepared) -> str | None:
        """The lounge a known alias names. Aliases carry no zone, so one is trusted only
        when no other lounge of the same name and terminal could be meant, or when a
        person made it."""
        known = self._alias_map.get(p.alias_key)
        if known is None:
            return None
        lounge = self.lounges[known]
        if any(a.method == "manual" and self._alias_key(a) == p.alias_key for a in lounge.aliases):
            return known
        if p.zone is not None:
            return known if lounge.zone in (None, p.zone) else None
        twins = (
            other
            for lid in self._by_code.get((p.kind, p.code), ())
            if (other := self.lounges[lid]).zone != lounge.zone
            and (other.terminal, other.normalised_name) == (lounge.terminal, lounge.normalised_name)
        )
        return None if any(twins) else known

    def plan(self, listing: Listing) -> Plan:
        p = prepare(listing)
        known = self._known_alias(p)
        if known is not None:
            known = self.same_as.get(known, known)
            return Plan(p, Decision("match", known, 1.0, "known alias"), known)
        best: dict[str, Candidate] = {}
        for lid in self._by_code.get((p.kind, p.code), ()):
            lounge = self.lounges[lid]
            alias_names = tuple(sorted({a.normalised_name for a in lounge.aliases}))
            c = compare(p.key, lid, lounge.key, alias_names)
            if c is None:
                continue
            c = replace(c, lounge_id=self.same_as.get(lid, lid))
            other = best.get(c.lounge_id)
            if other is None or _strength(c) > _strength(other):
                best[c.lounge_id] = c
        return Plan(p, decide(list(best.values())))

    def apply(self, plan: Plan) -> Resolution:
        """Record the plan: attach to the matched lounge, or create a separate one."""
        p, listing = plan.prepared, plan.prepared.listing
        decision = plan.decision
        created = False
        flag: ReviewFlag | None = None
        if decision.outcome == "match":
            assert decision.lounge_id is not None
            lounge = self.lounges[decision.lounge_id]
            method: MatchMethod = "normalised"
        else:
            lounge = self._create(p)
            created, method = True, "exact"
            if decision.outcome == "review":
                lounge.needs_review = True
                flag = ReviewFlag(
                    listing,
                    lounge.id,
                    decision.reason,
                    decision.score,
                    tuple(c.lounge_id for c in decision.candidates),
                )
        lounge.programme_ids.add(listing.programme_id)
        if not lounge.city and listing.city:
            lounge.city = listing.city
        if lounge.zone is None and lounge.kind == "airport" and p.zone:
            lounge.zone = p.zone
        alias: Alias | None = Alias(
            listing.name.strip(),
            listing.programme_id,
            p.code,
            listing.terminal,
            p.normalised_name,
            method,
        )
        assert alias is not None
        if plan.existing_alias_lounge is not None:
            alias = None
        else:
            lounge.aliases.append(alias)
            self._remember(alias, lounge.id)
        return Resolution(lounge.id, created, alias, flag)

    def _create(self, p: Prepared) -> Lounge:
        base = lounge_id_for(p.code, p.terminal, p.normalised_name)
        lid, n = base, 1
        while lid in self.lounges:
            n += 1
            suffix = f"-{n}"
            lid = base[: 80 - len(suffix)] + suffix
        lounge = Lounge(
            id=lid, kind=p.kind, location_code=p.code, terminal=p.terminal, zone=p.zone,
            city=p.listing.city, name=p.listing.name.strip(), normalised_name=p.normalised_name,
        )  # fmt: skip
        self.add_lounge(lounge)
        return lounge


def _strength(c: Candidate) -> tuple[bool, bool, float]:
    return (c.exact, c.terminal_equal, c.score)


def sort_key(listing: Listing) -> tuple:
    """Stable processing order so the result does not depend on input order."""
    try:
        p = prepare(listing)
        return (
            p.code, p.kind, p.terminal or "", p.normalised_name, p.zone or "",
            listing.programme_id, 0,
        )  # fmt: skip
    except InvalidListing:
        return ("~", "", "", listing.name, "", listing.programme_id, 1)


def merge_listings(listings: Iterable[Listing], existing: Iterable[Lounge] = ()) -> MergeResult:
    """Merge lounge-list entries from any number of programmes into one lounge list."""
    index = LoungeIndex()
    for lounge in existing:
        index.add_lounge(lounge)
    flags: list[ReviewFlag] = []
    assignments: list[tuple[Listing, str]] = []
    rejected: list[tuple[Listing, str]] = []
    for listing in sorted(listings, key=sort_key):
        try:
            res = index.apply(index.plan(listing))
        except InvalidListing as exc:
            rejected.append((listing, str(exc)))
            continue
        assignments.append((listing, res.lounge_id))
        if res.flag:
            flags.append(res.flag)
    lounges = sorted(index.lounges.values(), key=lambda x: x.id)
    return MergeResult(lounges, flags, assignments, rejected)


def admitting_cards(lounge: Lounge, programme_cards: Mapping[str, Iterable[str]]) -> list[str]:
    """Which cards admit a lounge: union over its programmes of `programme_cards[programme]`."""
    out: set[str] = set()
    for pid in lounge.programme_ids:
        out.update(programme_cards.get(pid, ()))
    return sorted(out)
