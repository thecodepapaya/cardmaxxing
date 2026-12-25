"""Which networks a stored page states for a card. Deterministic, no model.

A network's name somewhere on a page says little: pages print "accepted at all Visa
merchants" and list other cards. Here a network counts only through one line of the
page that speaks about the card (server-interfaces.md 4.4, "Networks"):

* on any page, a line that prints the card's name and the network;
* on the card's own page, a line with a word of choice or issue that names two or
  more networks ("Available on Visa and RuPay"), or that names the only network of
  the whole page ("Issued on RuPay"), for a card whose network is not known. A line
  another stored page of the bank prints too is its menu or an advertisement for
  another card, and does not count here.

A line that also prints another card's name, or speaks of acceptance, ATMs, offers
or lounges, says nothing. The line is kept as the quote the owner sees.

What the model says a page states goes through the same rules (quoted_network): its
quote must stand, as whole words, in the card's own line or under the card's name.
"""

from __future__ import annotations

import re
from collections.abc import Collection, Iterable, Mapping, Sequence
from dataclasses import dataclass

from scraper.discover.names import (
    NETWORKS,
    contains_words,
    fold,
    networks_named,
    short_name,
    variant_key,
)
from scraper.extract.citations import normalise

MAX_LINE_CHARS = 300
# How far under a card's name a quoted line may stand and still be about that card.
MAX_BLOCK_CHARS = 600

# Generic words; no bank's or card's name.
CHOICE_WORDS = frozenset(
    [
        "variant",
        "variants",
        "available",
        "choose",
        "choice",
        "issued",
        "option",
        "options",
        "network",
        "networks",
        "platform",
        "platforms",
    ]
)
# What makes a line naming one network a statement about the card. "Choose" is not
# enough: pages explain how to choose a RuPay card in a payment app.
ISSUE_WORDS = frozenset(["issued", "network", "networks", "variant", "variants"])
OTHER_SUBJECT_WORDS = frozenset(
    [
        "accept",
        "accepts",
        "accepted",
        "acceptance",
        "atm",
        "atms",
        "merchant",
        "merchants",
        "outlet",
        "outlets",
        "not",
        "except",
        "excluding",
        "offer",
        "offers",
        "lounge",
        "lounges",
    ]
)


@dataclass(frozen=True)
class NetworkClaim:
    """A network and the literal page text that states it."""

    network: str
    quote: str
    page: int


@dataclass(frozen=True)
class NetworkLine:
    text: str  # as on the page, whitespace normalised
    folded: str
    networks: tuple[str, ...]
    page: int


def network_lines(pages: Mapping[int, str]) -> list[NetworkLine]:
    """The lines of a document that name a network."""
    out = []
    for number in sorted(pages):
        for raw in pages[number].splitlines():
            text = normalise(raw)
            if found := networks_named(text):
                out.append(NetworkLine(text, fold(text), tuple(found), number))
    return out


def printed_names(name: str, aliases: Iterable[str], issuer_names: Sequence[str]) -> frozenset[str]:
    """The folded forms a page may print a card's name in. One word alone ("Gold")
    is too little to say that a line is about the card."""
    forms = {fold(n) for n in (name, short_name(name, issuer_names), *aliases)}
    return frozenset(f for f in forms if len(f.split()) >= 2)


def telling_names(names: Iterable[str], issuer_names: Sequence[str]) -> frozenset[str]:
    """The printed names that tell the card from any other: "credit card" and
    "northwind bank credit card" stand in every second line of a bank's page."""
    return frozenset(n for n in names if variant_key(n, issuer_names))


@dataclass(frozen=True)
class PageLines:
    """A page as its lines, joined by one space: the text a quote is looked up in."""

    number: int
    text: str
    lines: tuple[tuple[int, str], ...]  # (offset in text, line)

    @classmethod
    def of(cls, number: int, raw: str) -> PageLines:
        lines, at = [], 0
        for line in filter(None, map(normalise, raw.splitlines())):
            lines.append((at, line))
            at += len(line) + 1
        return cls(number, " ".join(line for _, line in lines), tuple(lines))


def quoted_network(
    network: str,
    quote: str,
    names: Collection[str],
    other_names: Collection[str],
    pages: Iterable[PageLines],
) -> NetworkClaim | None:
    """The claim that `quote` states `network` for the card printed as `names`
    (folded), or None. The quote is only the model's word for where to look, so the
    whole lines it stands in decide: they must print no other card and speak of no
    other subject, and print the card's name or stand under it, before the name of
    any other card."""
    if network not in NETWORKS or network not in networks_named(quote):
        return None
    others = [o for o in other_names if not any(contains_words(n, o) for n in names)]

    def prints(line: str, forms: Iterable[str]) -> bool:
        folded = fold(line)
        return any(folded == f or (" " in f and contains_words(folded, f)) for f in forms)

    for page in pages:
        for match in re.finditer(rf"(?<!\w){re.escape(quote)}(?!\w)", page.text):
            touched = [
                i
                for i, (at, line) in enumerate(page.lines)
                if at < match.end() and match.start() < at + len(line)
            ]
            own = [page.lines[i][1] for i in touched]
            if any(prints(line, others) for line in own):
                continue
            if any(set(fold(line).split()) & OTHER_SUBJECT_WORDS for line in own):
                continue
            if any(prints(line, names) for line in own):
                return NetworkClaim(network, quote, page.number)
            for at, line in reversed(page.lines[: touched[0]]):
                if match.start() - at > MAX_BLOCK_CHARS or prints(line, others):
                    break
                if prints(line, names):
                    return NetworkClaim(network, quote, page.number)
    return None


def stated_networks(
    lines: Sequence[NetworkLine],
    names: Iterable[str],
    other_names: Iterable[str],
    *,
    own_page: bool,
    network_known: bool,
    elsewhere: Collection[str] = (),
) -> list[NetworkClaim]:
    """The networks `lines` state for the card printed as `names` (folded), one claim
    a network, in the catalog's order. `other_names` are its issuer's other cards,
    `elsewhere` the folded lines of the issuer's other stored pages."""
    names = list(names)
    others = [o for o in other_names if not any(contains_words(n, o) for n in names)]
    found: dict[str, NetworkClaim] = {}
    whole = {n for line in lines for n in line.networks}
    for line in lines:
        words = set(line.folded.split())
        if len(line.text) > MAX_LINE_CHARS or words & OTHER_SUBJECT_WORDS:
            continue
        about = any(contains_words(line.folded, n) for n in names)
        if len(line.networks) > 1:
            choice = bool(words & CHOICE_WORDS)
        else:
            choice = len(whole) == 1 and not network_known and bool(words & ISSUE_WORDS)
        choice = choice and own_page and line.folded not in elsewhere
        if not (about or choice) or any(contains_words(line.folded, o) for o in others):
            continue
        for network in line.networks:
            found.setdefault(network, NetworkClaim(network, line.text, line.page))
    return [found[n] for n in NETWORKS if n in found]
