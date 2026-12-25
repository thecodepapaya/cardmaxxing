"""Lounge lists, their lounges, and the cards that open them (lounges-and-benefits.md 5.2
to 5.4). The model copies words; code decides what they mean.

The model names a list by the label it is printed under ("Set A"), a card and a place as
printed, and never an id. When every part of a document is read, ``resolve`` finds the list
in the catalog or mints a candidate, looks the place up in ``places.json``, matches the card
by its name, and takes the benefit rule from the card's own. What does not come out as
exactly one is held for the owner; a name that is not in the document is refused."""

from __future__ import annotations

import re
from collections.abc import Collection, Iterable, Mapping, Sequence
from dataclasses import dataclass, field, replace
from datetime import date
from typing import Any

from scraper.core.models import Citation, ExtractedFact
from scraper.discover.names import (
    NETWORK_SPELLINGS,
    contains_words,
    fold,
    name_key,
    networks_named,
    variant_key,
)
from scraper.extract.citations import normalise
from scraper.extract.facts import (
    LOUNGE_FIELDS,
    InvalidFact,
    RuleRef,
    parse_dates,
    parse_page,
    parse_value,
    quotes_of,
    reason,
    take_unexpressed,
)
from scraper.extract.reading import CardName, cards_named
from scraper.extract.stated import CELL_RE, around, near
from scraper.lounges.normalise import listing_entity_id, normalise_lounge_name, normalise_terminal
from scraper.lounges.places import Place, lookup, places
from scraper.reconcile.benefits import LOUNGE_TYPES
from scraper.reconcile.stage import UNKNOWN

ZONES = ("abroad", "domestic", "international")
# What the page must say for a zone to count.
_ZONE_WORDS = {
    "domestic": re.compile(r"\bdom(?:estic)?\b", re.IGNORECASE),
    "international": re.compile(r"\bint(?:ernationa|')?l?\b", re.IGNORECASE),
    "abroad": re.compile(
        r"\babroad\b|\boverseas\b|\bworldwide\b|\bglobal(?:ly)?\b|outside\s+(?:of\s+)?india"
        r"|across\s+the\s+(?:world|globe)",
        re.IGNORECASE,
    ),
}
_NETWORK = "|".join(
    re.escape(s).replace(r"\ ", r"\s?") for names in NETWORK_SPELLINGS.values() for s in names
)
# "the Visa lounge programme", "RuPay Select lounges": which of its lists is not said.
_NETWORK_LISTS_RE = re.compile(
    rf"\b(?:{_NETWORK})\s+(?:club\s+)?(?:\w+\s+)?(?:lounges?|programmes?|programs?)\b(?:\s+program(?:me)?)?",
    re.IGNORECASE,
)


@dataclass(frozen=True)
class Programme:
    """A row of lounge_programmes."""

    id: str
    name: str
    operator: str
    issuer_id: str | None = None
    label: str | None = None
    aliases: tuple[str, ...] = ()
    lifecycle: str = "listed"
    same_as: str | None = None  # the owner said it is this other list

    @property
    def names(self) -> tuple[str, ...]:
        """The name shown, and those it had: the owner may have renamed it."""
        return (self.name, *self.aliases)


@dataclass(frozen=True)
class Card:
    id: str
    name: str
    network: str
    kind: str
    aliases: tuple[str, ...]
    issuer_id: str
    issuer_names: tuple[str, ...]


@dataclass(frozen=True)
class Context:
    """What the catalog knows, for one document."""

    issuer_id: str | None
    programme_id: str | None  # the list the source is about
    cards: Sequence[Card] = ()  # those the source may speak about
    programmes: Sequence[Programme] = ()
    # The rooms of each list by id, with every name the list gave them.
    rooms: Mapping[str, Mapping[str, Collection[str]]] = field(default_factory=dict)
    linked: Collection[tuple[str, str]] = ()  # (card, rule series) that have a list already
    asked: Collection[str] = ()  # candidates another document has put before the owner


@dataclass(frozen=True)
class _Item:
    entity_type: str
    label: str
    value: dict[str, Any]
    quote: str
    page: int | None
    dates: tuple[date | None, date | None]
    held: tuple[str, ...]


def _strings(value: Mapping[str, Any], key: str) -> list[str]:
    raw = value.get(key)
    if raw is None:
        return []
    if not isinstance(raw, list) or not all(isinstance(x, str) for x in raw):
        raise InvalidFact(f"{key} must be a list of strings")
    return list(dict.fromkeys(x.strip() for x in raw if x.strip()))


def _string(value: Mapping[str, Any], key: str, *, required: bool = True) -> str | None:
    raw = value.get(key)
    if (raw is None or raw == "") and not required:
        return None
    if not isinstance(raw, str) or not normalise_lounge_name(raw):
        raise InvalidFact(f"{key} must be the printed words")
    return " ".join(raw.split())


def _one_of(value: Mapping[str, Any], key: str, allowed: Sequence[str | None]) -> str | None:
    if value.get(key) not in allowed:
        raise InvalidFact(f"{key} must be one of {', '.join(str(a) for a in allowed)}")
    return value.get(key)


_KEYS = {
    "lounge_programme": {"name"},
    "lounge_listing": {"name", "place_text", "address_text", "terminal", "zone", "kind"},
    "card_programme": {"card", "benefit_type", "zones", "except"},
}


def read_item(item: Mapping[str, Any], chunk_pages: tuple[int, ...]) -> _Item:
    """One reply item about a lounge list, its shape checked, or InvalidFact."""
    entity_type = str(item.get("entity_type"))
    if item.get("field") != LOUNGE_FIELDS[entity_type]:
        raise InvalidFact(f"unknown field {item.get('field')!r} for {entity_type}")
    label = item.get("entity_id") or ""
    if not isinstance(label, str):
        raise InvalidFact("entity_id must be the list's label")
    value, held = take_unexpressed(parse_value(item))
    if not isinstance(value, dict):
        raise InvalidFact("value must be an object")
    if extra := sorted(set(value) - _KEYS[entity_type]):
        raise InvalidFact(f"value has unknown keys {', '.join(extra)}")
    if entity_type == "lounge_programme":
        value = {"name": _string(value, "name")}
    elif entity_type == "lounge_listing":
        value = {
            "name": _string(value, "name"),
            "place_text": _string(value, "place_text"),
            "address_text": _string(value, "address_text", required=False),
            "terminal": _string(value, "terminal", required=False),
            "zone": _one_of(value, "zone", (None, "domestic", "international", "both")),
            "kind": _one_of(value, "kind", ("airport", "railway")),
        }
        if value["kind"] == "railway" and value["zone"] is not None:
            raise InvalidFact("a railway lounge has no zone")
    else:
        zones = _strings(value, "zones")
        if not set(zones) <= set(ZONES):
            raise InvalidFact(f"zones must be of {', '.join(ZONES)}")
        value = {
            "card": _string(value, "card"),
            "benefit_type": _one_of(value, "benefit_type", LOUNGE_TYPES),
            "zones": sorted(set(zones)),
            "except": _strings(value, "except"),
        }
    return _Item(
        entity_type,
        " ".join(label.split()),
        value,
        str(item["quote"]),
        parse_page(item, chunk_pages),
        parse_dates(item),
        held,
    )


def _heading_printed(item: _Item, text: str) -> bool:
    label = fold(item.label)
    return near(item.value["name"], item.quote, text) and (
        not item.label or contains_words(fold(text), label)
    )


def _tells_apart(folded_name: str) -> set[str]:
    """The words of a list's name that say which of a bank's lists it is."""
    found = {z for z in ("domestic", "international") if _ZONE_WORDS[z].search(folded_name)}
    found |= {w for w in ("rail", "priority pass", "dreamfolks") if w in folded_name}
    return found | set(networks_named(folded_name))


def _slug(text: str) -> str:
    return fold(text).replace(" ", "-")


def _mint(ctx: Context, label: str, name: str) -> Programme:
    networks = networks_named(name)
    operator = (
        "issuer" if ctx.issuer_id else networks[0] if len(networks) == 1 else "aggregator"
    )  # fmt: skip
    base = f"{ctx.issuer_id or operator}-lounges{'-' + _slug(label) if label else ''}"[:76]
    taken, names = {p.id for p in ctx.programmes}, {p.name for p in ctx.programmes}
    n, new_id = 1, base
    while new_id in taken:
        n += 1
        new_id = f"{base}-{n}"
    full = name if not label or contains_words(fold(name), fold(label)) else f"{name}, {label}"
    n, unique = 1, full
    while unique in names:
        n += 1
        unique = f"{full} ({n})"
    return Programme(new_id, unique, operator, ctx.issuer_id, label or None, (), "candidate")


class _Lists:
    """Which row of lounge_programmes each printed list is."""

    def __init__(self, ctx: Context, items: Sequence[_Item]) -> None:
        self.ctx = ctx
        self.single = len({fold(i.label) for i in items}) == 1
        self.headings = {
            fold(i.label): i for i in reversed(items) if i.entity_type == "lounge_programme"
        }
        self.new: list[Programme] = []
        self._found: dict[str, Programme | None] = {}

    def get(self, label: str) -> Programme | None:
        key = fold(label)
        if key not in self._found:
            self._found[key] = self._known(key) or self._minted(key, label)
        return self._found[key]

    def _known(self, key: str) -> Programme | None:
        source = next((p for p in self.ctx.programmes if p.id == self.ctx.programme_id), None)
        if source is not None:
            if source.label is not None and fold(source.label) == key:
                return source
            if self.single and (not key or source.label is None):
                return source
        heading = self.headings.get(key)
        name = fold(heading.value["name"]) if heading else ""
        if self.ctx.issuer_id:
            own = [p for p in self.ctx.programmes if p.issuer_id == self.ctx.issuer_id]
        else:
            networks = networks_named(name)
            own = [
                p
                for p in self.ctx.programmes
                if p.issuer_id is None and networks == [p.operator]
            ]  # fmt: skip
        same = [p for p in own if fold(p.label or "") == key]
        if len({self._meant(p).id for p in same}) > 1:  # _mint puts the label behind the heading
            printed = (name, f"{name} {key}")
            same = [p for p in same if any(fold(n) in printed for n in p.names)]
        elif same and _tells_apart(name) - _tells_apart(
            fold(" ".join(n for p in same for n in p.names))
        ):
            same = []  # a bank's international list is not its domestic one
        meant = {m.id: m for p in same if (m := self._meant(p))}
        return next(iter(meant.values())) if len(meant) == 1 and (key or self.single) else None

    def _meant(self, p: Programme) -> Programme:
        """The list the owner said a found one is, or the list itself."""
        return next((t for t in self.ctx.programmes if t.id == p.same_as), p)

    def _minted(self, key: str, label: str) -> Programme | None:
        heading = self.headings.get(key)
        if heading is None:
            return None
        known = replace(self.ctx, programmes=[*self.ctx.programmes, *self.new])
        self.new.append(_mint(known, label, heading.value["name"]))
        return self.new[-1]


def printed_terminal(terminal: str, quote: str, page_text: str) -> bool:
    """Whether the terminal stands near the quote, as its label or as a cell of its own."""
    window = " \n ".join(line for lines in around(quote, page_text) for line in lines)
    label = normalise_terminal(terminal)
    if label is None:
        return normalise(terminal) in normalise(window)
    number = re.escape(label.removeprefix("T"))
    return bool(re.search(rf"\bT(?:erminal|erm)?[\s.-]*{number}\b", window, re.IGNORECASE)) or near(
        label.removeprefix("T"), quote, page_text
    )


def place_beside(kind: str, place_text: str, quote: str, page_text: str) -> str | None:
    """Another place that the quote's own line gives in a cell, when it does not give the
    room's: the city of the row above is near the quote too."""
    wanted = normalise(quote)
    rows = [x for x in page_text.splitlines() if wanted in normalise(x)] or [quote]
    beside = None
    for row in rows:
        if contains_words(fold(row), fold(place_text)):
            return None
        cells = [c.strip() for c in CELL_RE.split(row)]
        beside = beside or next((c for c in cells if c and lookup(kind, c)), None)
    return beside


def _place(kind: str, place_text: str, address: str) -> Place | None:
    hits = lookup(kind, place_text)
    if len(hits) == 1:
        return hits[0]
    text = fold(address)
    if hits:
        found = [
            p for p in hits if any(contains_words(text, fold(n)) for n in (p.name, *p.aliases))
        ]
    else:
        # The city is not known, so only an airport's own name decides: a "Delhi Road" is in
        # many towns.
        found = [
            p for p in places().values()
            if p.kind == kind == "airport" and contains_words(text, fold(p.name))
        ]  # fmt: skip
    return found[0] if len(found) == 1 else None


def _cards(ctx: Context, printed: str, quote: str) -> list[Card]:
    """The listed cards the printed name means: one, or one card on its several networks."""

    def pool() -> Iterable[Card]:
        words = fold(printed)
        for c in ctx.cards:
            # A page of no bank must say whose "Platinum" it is.
            if ctx.issuer_id is None and not any(
                contains_words(words, fold(n)) for n in c.issuer_names if n
            ):
                continue
            kinds = {"credit", "debit"} & set(words.split())
            if not kinds or c.kind in kinds:
                yield c

    cards = list(pool())
    for key in (name_key, variant_key):
        hits = [
            c
            for c in cards
            if (k := key(printed, c.issuer_names))
            and k in {key(n, c.issuer_names) for n in (c.name, *c.aliases)}
        ]
        if hits:
            break
    if len({(c.issuer_id, c.kind, fold(c.name)) for c in hits}) > 1:
        return []
    named = networks_named(f"{printed} {quote}")
    return [c for c in hits if not named or c.network in named]


def _room(rooms: Mapping[str, Collection[str]], name: str) -> str | None:
    wanted = normalise_lounge_name(name)
    hits = [i for i, names in rooms.items() if wanted in names]
    return hits[0] if len(hits) == 1 else None


def _zones(benefit_type: str, zones: Iterable[str], text: str) -> list[str] | None:
    """The stated zones the text really speaks of; None when it is silent."""
    if benefit_type == "railway_lounge":
        return None
    return sorted(z for z in zones if _ZONE_WORDS[z].search(text)) or None


class LoungeReader:
    """The lounge items of one document's parts, until all of them are read."""

    def __init__(self) -> None:
        self.items: list[_Item] = []

    def labels(self) -> list[str]:
        """The lists found so far, for the message about the next part."""
        found = (
            i.label or i.value["name"] for i in self.items if i.entity_type == "lounge_programme"
        )
        return list(dict.fromkeys(found))

    def add(self, item: Mapping[str, Any], chunk_pages: tuple[int, ...]) -> None:
        self.items.append(read_item(item, chunk_pages))

    def resolve(
        self, ctx: Context, sha256: str, pages: Mapping[int, str], rules: Sequence[RuleRef]
    ) -> tuple[list[ExtractedFact], list[Programme], list[str]]:
        """(facts, lists to mint, why items were refused)."""

        def text_of(item: _Item) -> str:
            return pages.get(item.page, "") if item.page else "\n".join(pages.values())

        # A list whose name is not printed must not be minted either.
        invented = [
            i for i in self.items
            if i.entity_type == "lounge_programme" and not _heading_printed(i, text_of(i))
        ]  # fmt: skip
        items = [i for i in self.items if i not in invented]
        lists = _Lists(ctx, items)
        facts: list[ExtractedFact] = []
        refused = ["the list's name is not printed there"] * len(invented)
        for item in items:
            try:
                facts += self._facts(ctx, lists, item, text_of(item), sha256, rules)
            except InvalidFact as exc:
                refused.append(str(exc))
        return facts, lists.new, refused

    def _facts(
        self,
        ctx: Context,
        lists: _Lists,
        item: _Item,
        text: str,
        sha256: str,
        rules: Sequence[RuleRef],
    ) -> list[ExtractedFact]:
        value = item.value
        programme = lists.get(item.label)
        list_id = programme.id if programme else UNKNOWN
        held = list(item.held)
        if programme is None and item.entity_type != "lounge_programme":
            held.append(reason("list_unknown", item.label))

        def fact(entity_id: str, body: dict[str, Any], why: Sequence[str]) -> ExtractedFact:
            return ExtractedFact(
                item.entity_type,
                entity_id,
                LOUNGE_FIELDS[item.entity_type],
                body,
                *item.dates,
                Citation(sha256, item.page, item.quote),
                held=tuple(why),
            )

        if item.entity_type == "lounge_programme":
            if programme is None or programme.lifecycle != "candidate" or programme.id in ctx.asked:
                return []  # known already; there is nothing (more) to ask the owner
            body = {
                "issuer_id": programme.issuer_id,
                "operator": programme.operator,
                "name": value["name"],
                "label": programme.label,
            }
            return [fact(programme.id, body, held)]

        if item.entity_type == "lounge_listing":
            place = _place(
                value["kind"],
                value["place_text"],
                value["address_text"]
                if value["address_text"] and normalise(value["address_text"]) in normalise(text)
                else "",
            )
            if place is None:
                held.append(reason("place_unknown", value["place_text"]))
            zone = value["zone"]
            words = ("domestic", "international") if zone == "both" else (zone,) if zone else ()
            if not all(_ZONE_WORDS[w].search(text) for w in words):
                zone = None
            body = {
                "name": value["name"],
                "place_text": value["place_text"],
                "location_code": place.code if place else None,
                "city": place.city if place else None,
                "terminal": value["terminal"],
                "zone": zone,
                "kind": value["kind"],
            }
            coded = {**body, "location_code": place.code if place else UNKNOWN}
            return [fact(listing_entity_id(list_id, coded), body, held)]

        if not near(value["card"], item.quote, text):
            raise InvalidFact(f"card {value['card']!r} is not printed there")
        kind = value["benefit_type"]
        zones = _zones(kind, value["zones"], text)
        if kind == "international_airport_lounge" and zones is None:
            held.append(reason("zones_unknown", item.quote))
        rooms = ctx.rooms.get(list_id, {})
        except_ids = set()
        for name in value["except"]:
            if normalise(name) not in normalise(text) or (room := _room(rooms, name)) is None:
                held.append(reason("lounge_unknown", name))
            else:
                except_ids.add(room)
        body = {"rule_series": None, "zones": zones, "except": sorted(except_ids)}
        cards = _cards(ctx, value["card"], item.quote)
        names = [CardName(c.id, c.name, c.issuer_names) for c in ctx.cards]
        on_line = cards_named(item.quote, names)
        if cards and on_line and not on_line & {c.id for c in cards}:
            raise InvalidFact(f"card {value['card']!r}: the line is about {sorted(on_line)}")
        if not cards:
            why = [*held, reason("card_unknown", value["card"])]
            entity_id = f"{UNKNOWN}:{list_id}:{UNKNOWN}"
            return [fact(entity_id, {**body, "card": value["card"]}, why)]
        out = []
        for card in cards:
            own = [r for r in rules if r.product_id == card.id and r.benefit_type == kind]
            if len({r.id for r in own}) > 1:  # the one stated by the same line
                own = [r for r in own if normalise(r.quote) == normalise(item.quote)]
            if len({r.id for r in own}) == 1:
                series, why = own[0].id, held
            else:
                series, why = None, [*held, reason("rule_unknown", value["card"])]
            out.append(
                fact(
                    f"{card.id}:{list_id}:{series or UNKNOWN}", {**body, "rule_series": series}, why
                )
            )
        return out


def links_of_rules(ctx: Context, rules: Iterable[ExtractedFact]) -> list[ExtractedFact]:
    """The link a rule's own words give: "2 visits a quarter under <a listed list's name>".

    A network's name alone names no list, because a network runs several (Visa's file has
    two): such a rule asks the owner which it is, once."""
    out = []
    for rule in rules:
        kind, card = rule.value["benefit_type"], rule.value["product_id"]
        if kind not in LOUNGE_TYPES:
            continue
        texts = quotes_of(rule)
        folded = [fold(t) for t in texts]
        hits = {
            p.id: i
            for p in ctx.programmes
            if p.lifecycle == "listed"
            for name in (p.name, *p.aliases)
            if not _only_a_network(name)
            for i, text in enumerate(folded)
            if contains_words(text, fold(name))
        }
        zones = _zones(kind, ("abroad",), " ".join(texts))
        held = []
        body: dict[str, Any] = {"rule_series": rule.entity_id, "zones": zones, "except": []}
        if len(hits) == 1:
            [(list_id, at)] = hits.items()
            if kind == "international_airport_lounge" and zones is None:
                held.append(reason("zones_unknown", texts[at]))
        else:
            named = next(
                ((i, m) for i, t in enumerate(texts) if (m := _NETWORK_LISTS_RE.search(t))), None
            )
            if named is None or (card, rule.entity_id) in ctx.linked:
                continue
            list_id, at = UNKNOWN, named[0]
            body["programme"] = " ".join(named[1].group(0).split())
            held.append(reason("programme_ambiguous", body["programme"]))
        if at:
            more = rule.value["more_quotes"][at - 1]
            citation = replace(rule.citation, page=more.get("page"), quote=more["quote"])
        else:
            citation = rule.citation
        out.append(
            ExtractedFact(
                "card_programme",
                f"{card}:{list_id}:{rule.entity_id}",
                "link",
                body,
                rule.effective_from,
                rule.effective_to,
                citation,
                held=tuple(held),
            )
        )
    return out


def _only_a_network(name: str) -> bool:
    words = fold(name)
    return any(words == s for names in NETWORK_SPELLINGS.values() for s in names)
