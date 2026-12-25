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

The card's own page is read for a few more fixed forms (own_page_networks, P79): the
network printed inside the card's name, the words of the page's own address, a spec
row, and a few sentences. A line that does not print the card's name never counts
under the title of another card or under "Recommended products": banks' pages carry
tiles of other cards.

The terms, fees and benefits documents linked from that page are read too
(document_networks, P85), for fewer forms: they are written for many cards and speak of
networks for many reasons, so there a line states a network only in a form that can mean
nothing else.

What the model says a page states goes through the same rules (quoted_network): its
quote must stand, as whole words, in the card's own line or under the card's name.
"""

from __future__ import annotations

import re
from collections.abc import Collection, Iterable, Iterator, Mapping, Sequence
from dataclasses import dataclass
from itertools import pairwise
from urllib.parse import unquote, urlsplit

from scraper.core.cardpaths import word_set
from scraper.discover.names import (
    GENERIC_WORDS,
    NETWORK_SPELLINGS,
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
_SENTENCE_END = re.compile(r"(?<=[.?])\s+(?=[A-Z])")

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
ACCEPTANCE_WORDS = frozenset(["accept", "accepts", "accepted", "acceptance", "atm", "atms"])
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


# A digital card that comes beside this one is on a network of its own.
_COMPANIONS = frozenset(["digital", "virtual"])
# Names of payment security programmes, printed on any card's page.
_SECURITY = re.compile(r"\bverified by visa\b|\b(?:mastercard|master card) secure ?code\b")
# Words that set the card beside another one: "Upgrade from your Visa card to the ...".
_COMPARING = frozenset(
    ["unlike", "compare", "compared", "versus", "vs", "upgrade", "upgraded", "switch", "instead"]
)
# What a line that names several networks but no card is about when it is not about
# the card of the page: conversion rates, merchant codes, ways to pay.
_GENERAL_WORDS = frozenset(
    [
        "exchange",
        "rate",
        "rates",
        "conversion",
        "currency",
        "defined",
        "code",
        "codes",
        "category",
        "categories",
        "mcc",
        "payment",
        "payments",
        "pay",
        "cards",
        "all",
        "any",
        "availability",
        "discretion",
        "regulations",
        "guidelines",
        "rules",
        "authorised",
        "authorized",
    ]
)
# The card networks as such: "complain to the card networks (Visa / Mastercard)", "card
# networks such as Visa"; and a definition of which cards some terms are about.
_NETWORKS_AS_SUCH = re.compile(
    r"\bnetworks?\s*(?:\(|,?\s*(?:i\.?\s?e\b|e\.?\s?g\b|such as|like|viz|namely|including)|\bdefine)"
    r"|\beligible cards?\b|\bcard types\b|\bcards? means\b|\bcards? shall mean\b",
    re.I,
)
# A line on what is over: "The Mastercard variant has been withdrawn".
_OVER = re.compile(r"\b(?:withdrawn|ceased|no longer)\b")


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
    # The folded title of a card, or of a list of other cards, the line stands under.
    section: str = ""


# "diners" are also people who eat: the network only as the banks print it.
_DINERS_CLUB = re.compile(
    r"\bdiners (?:club|black|privilege|premium|network|international|variant)\b|^diners$"
)
_ANY_NETWORK = "|".join(s for spellings in NETWORK_SPELLINGS.values() for s in spellings)
_DINERS_LISTED = re.compile(
    rf"\b(?:{_ANY_NETWORK}) (?:and |or )?diners\b|\bdiners (?:and |or )?(?:{_ANY_NETWORK})\b"
)
_OTHER_CARDS = re.compile(
    r"\b(?:recommended|similar|other|related|explore|compare|popular|featured|more)\b"
    r".*\b(?:cards?|products?)\b|\byou (?:may|might) also like\b"
)
MAX_TITLE_WORDS = 8


def _networks_in(text: str) -> list[str]:
    folded = fold(text)
    return [
        n
        for n in networks_named(text)
        if n != "diners" or _DINERS_CLUB.search(folded) or _DINERS_LISTED.search(folded)
    ]


# A network's cards in general, or some other card on it: "10% off with Visa cards",
# "holders can also apply for a RuPay card"; not "this card is a Visa Platinum card".
_CARDS_OF_A_NETWORK = re.compile(
    rf"\b(?:{_ANY_NETWORK}) cards\b"
    rf"|(?<!\bis )\b(?:a|an|any|another) (?:{_ANY_NETWORK})(?: [a-z]+)?(?: credit| debit)? card\b"
)
# What else a line may say of a card and a network: how to pay its bill, what sets the
# conversion rate, what is spent by UPI, the way to the page.
_OTHER_MATTER = re.compile(
    r"\b(?:bill|exchange rates?|conversion|mcc|rupay upi (?!credit|card))\b|^home\b"
)


def states_nothing(text: str) -> bool:
    """Whether a line can never state the card's network, even with its name on it: a
    question, a comparison, a payment security programme, the card networks as such, a
    variant that is no more."""
    folded = fold(text)
    return (
        text.rstrip().endswith("?")
        or bool(_NETWORKS_AS_SUCH.search(text))
        or bool(_OVER.search(folded))
        or bool(_SECURITY.search(folded))
        or bool(set(folded.split()) & _COMPARING)
    )


def _other_matter(text: str) -> bool:
    """The same for a line nobody has pointed at (a quote of the model may be "A Visa
    card"): also a network's cards in general, a bill, a rate, the way to the page."""
    folded = fold(text)
    return (
        states_nothing(text)
        or bool(_CARDS_OF_A_NETWORK.search(folded))
        or bool(_OTHER_MATTER.search(folded))
    )


def refused_quote(quote: str, pages: Iterable[PageLines]) -> bool:
    """Whether a quote kept as the evidence of a network is one these rules no longer
    take: it, or every line of the page it stands in, states nothing."""
    if states_nothing(quote):
        return True
    held = [line for page in pages for _, line in page.lines if quote in line]
    return bool(held) and all(map(states_nothing, held))


# A sentence that goes on about the card named in another one.
_GOES_ON = re.compile(r"(?:it|this card|the card) (?:is|comes|runs)\b")


def _together(line: NetworkLine, names: Iterable[str]) -> bool:
    """Whether a sentence of the line that names a network also names the card, or goes on
    about it: "10% off with Visa. Platinum Credit Card holders get more" does not."""
    names = list(names)
    parts = [fold(p) for p in _SENTENCE_END.split(line.text)]
    return len(parts) == 1 or any(
        _GOES_ON.match(p) or any(contains_words(p, n) for n in names)
        for p in parts
        if _networks_in(p)
    )


def _title(text: str) -> str:
    """`text` folded when it is a title that says which card, or that other cards,
    follow; else ""."""
    if "|" in text or len(text) > 80:
        return ""
    folded = fold(text)
    words = folded.split()
    if not words or len(words) > MAX_TITLE_WORDS:
        return ""
    return folded if words[-1] == "card" or _OTHER_CARDS.search(folded) else ""


def network_lines(pages: Mapping[int, str]) -> list[NetworkLine]:
    """The lines of a document that name a network."""
    out = []
    for number in sorted(pages):
        section = ""
        for raw in pages[number].splitlines():
            text = normalise(raw)
            if (found := _networks_in(text)) or ("master" in text.lower() and _named_master(text)):
                out.append(NetworkLine(text, fold(text), tuple(found), number, section))
            section = _title(text) or section
    return out


def _phrases(line: NetworkLine) -> Iterator[NetworkLine]:
    """`line` when it is short enough to be one statement, and each of its sentences
    that names a network when it has several."""
    if len(line.text) <= MAX_LINE_CHARS:
        yield line
    parts = _SENTENCE_END.split(line.text)
    for part in parts if len(parts) > 1 else ():
        if len(part) <= MAX_LINE_CHARS and (found := _networks_in(part)):
            yield NetworkLine(part, fold(part), tuple(found), line.page, line.section)


def _under_another_card(
    line: NetworkLine, own_words: Collection[str], issuer_names: Iterable[str]
) -> bool:
    """Whether the last title above `line` is another card's, or of a list of cards."""
    if not line.section:
        return False
    if _OTHER_CARDS.search(line.section):
        return True
    words = list(_plain(_marked(line.section, issuer_names)))
    # "Fly high with your Platinum Credit Card": the name is what follows "your".
    start = max((i + 1 for i, w in enumerate(words) if w in _LEAD_WORDS), default=0)
    telling = set(words[start:]) - GENERIC_WORDS - _TITLE_WORDS
    # "Harbour Reward Debit Card" is how a page may print Harbour Rewards.
    own = {w.removesuffix("s") for w in own_words}
    return not {w.removesuffix("s") for w in telling} <= own


def page_networks(lines: Iterable[NetworkLine]) -> set[str]:
    """The networks a page names, but for lines on where cards are accepted (a RuPay
    card's page says that it works at ATMs showing the Diners Club logo) and security
    programmes."""
    return {
        n
        for line in lines
        if not set(line.folded.split()) & ACCEPTANCE_WORDS and not _SECURITY.search(line.folded)
        for n in line.networks
    }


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
            if any(map(states_nothing, own)):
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
    issuer_names: Sequence[str] = (),
) -> list[NetworkClaim]:
    """The networks `lines` state for the card printed as `names` (folded), one claim
    a network, in the catalog's order. `other_names` are its issuer's other cards,
    `elsewhere` the folded lines of the issuer's other stored pages."""
    names = list(names)
    others = [o for o in other_names if not any(contains_words(n, o) for n in names)]
    found: dict[str, NetworkClaim] = {}
    whole = page_networks(lines)
    own_words = {w for n in names for w in n.split()}
    subjects = OTHER_SUBJECT_WORDS | (_COMPANIONS - own_words)
    if own_page:
        # "Platinum Credit Card is offered on Visa Network" settles it: a question about
        # changing over from a Visa card further down the page does not.
        said = [
            line
            for line in lines
            if _ISSUED_ON.search(line.folded)
            and not set(line.folded.split()) & subjects
            and any(contains_words(line.folded, n) for n in names)
            and not any(contains_words(line.folded, o) for o in others)
        ]
        lines = said or lines
    for line in lines:
        if not own_page and not any(contains_words(line.folded, n) for n in names):
            continue
        words = set(line.folded.split())
        if len(line.text) > MAX_LINE_CHARS:
            # A paragraph is no statement; a sentence of it that names the card may be.
            for part in _phrases(line):
                if (
                    not set(part.folded.split()) & subjects
                    and not _other_matter(part.text)
                    and any(contains_words(part.folded, n) for n in names)
                    and not any(contains_words(part.folded, o) for o in others)
                ):
                    for network in part.networks:
                        found.setdefault(network, NetworkClaim(network, part.text, part.page))
            continue
        if words & subjects or _other_matter(line.text):
            continue
        about = any(contains_words(line.folded, n) for n in names) and _together(line, names)
        if len(line.networks) > 1:
            choice = bool(words & CHOICE_WORDS)
        else:
            choice = len(whole) == 1 and not network_known and bool(words & ISSUE_WORDS)
        choice = (
            choice
            and own_page
            and line.folded not in elsewhere
            and not words & _GENERAL_WORDS
            and not _under_another_card(line, own_words, issuer_names)
        )
        if not (about or choice) or any(contains_words(line.folded, o) for o in others):
            continue
        for network in line.networks:
            found.setdefault(network, NetworkClaim(network, line.text, line.page))
    return [found[n] for n in NETWORKS if n in found]


# -- the card's own page (P79) ----------------------------------------------------

# The tiers of a network's name ("Visa Infinite").
TIER_WORDS = frozenset(
    ["classic", "gold", "platinum", "titanium", "signature", "infinite", "world", "select"]
)
# "Master" alone is Mastercard only before one of its own tiers, or "credit"/"debit",
# and only where a name begins: not in "Money Master Credit Card".
_MASTER_NEXT = frozenset(["classic", "gold", "platinum", "titanium", "world", "credit", "debit"])
# What may stand before a card's name. Any other word makes it another card's name:
# "Select Visa Debit Card" in "Signature Select Visa Debit Card".
_LEAD_WORDS = word_set(
    "a an the this that your our my new with on of for to from and or under is about get"
)
# Further words of a title that name no card ("Apply for Debit Card").
_TITLE_WORDS = word_set(
    "apply now eligibility documentation fees charges features benefits offers how use using"
    " activate block know view in by you why choose documents required who can what are it"
    " international domestic"
)
_DENIALS = word_set("not no except excluding without unlike never cannot isn aren neither nor")
_COMPANION_WORDS = _COMPANIONS | {"addon", "add", "link", "linked", "upi"}

_NET = f"(?:{_ANY_NETWORK})"
_TIER = "(?:" + "|".join(sorted(TIER_WORDS)) + ")"
_SPEC_ROW = re.compile(
    r"(?:card (?:platform|type|network)|network(?: type)?)\s*[|:]\s*([^|]{1,80})", re.I
)
# "Platinum Credit Card is offered on Visa Network"; one card, not "cards".
_ISSUED_ON = re.compile(
    rf"\bcard is (?:issued|offered|available) (?:only )?(?:on|in|with) (?:the )?{_NET}"
    rf"(?: {_TIER})? (?:network|platform|variant)\b"
)
_LOUNGE_HEADING = re.compile(
    rf"(?:[a-z0-9] )?(?:(?:domestic|international|airport) )*lounge access (?:{_NET} ){{2,}}card"
)
_IN_BRACKETS = re.compile(rf"\(\s*({_NET})\s*\)", re.I)
# Where one phrase ends and another begins; a network and a name on two sides of it do
# not belong together: "10% off with Visa. Platinum Credit Card holders get more".
_PHRASE_END = re.compile(r"[.:;,!?]\s+|\s[-\u2013\u2014]\s|\||[()]")
# "Credit Card- VISA", "Credit Card (RuPay variant)", not "Card Visa offers".
_AFTER_NAME = re.compile(
    rf"\bcard\s*(?:[-\u2013\u2014:|]|\()\s*({_NET})\b(?!\s+(?:offer|lounge|benefit|privilege))",
    re.I,
)
# In a document the networks must also end the phrase: "Credit Card - Visa transactions"
# and "Credit Card (Visa rules apply)" say nothing.
_NET_TIER = rf"{_NET}\b(?:\s+{_TIER}\b)?"
_AFTER_NAME_ALONE = re.compile(
    rf"\bcard\s*(?:[-\u2013\u2014:|]|\()\s*"
    rf"({_NET_TIER}(?:\s*(?:/|,|&|\band\b|\bor\b)\s*{_NET_TIER})*)"
    r"(?=\W*$|\s*[).;|]|\s+[-\u2013\u2014]\s|\s+(?:variants?|networks?|platforms?)\b)",
    re.I,
)
# "Mastercard/Harbour Credit Card" lists two things; "Harbour Visa/RuPay Credit Card" does not.
_NET_SLASH = re.compile(rf"\b({_NET})\s*/\s*(?!{_NET}\b)", re.I)


def _marked(text: str, issuer_names: Iterable[str]) -> list[str]:
    """The folded words of `text` without the bank's name, each network as "@visa"."""
    padded = f" {fold(text)} "
    for name in sorted({fold(n) for n in issuer_names if n}, key=len, reverse=True):
        padded = padded.replace(f" {name} ", " ")
    for network, spellings in NETWORK_SPELLINGS.items():
        if network == "diners" and "diners" not in _networks_in(text):
            continue
        for spelling in spellings:
            padded = re.sub(rf"(?<= ){spelling}(?= )", f"@{network}", padded)
    # The registry has "Northwind Bank Limited", pages print "Northwind Bank".
    words = [w for w in padded.split() if w not in ("bank", "limited", "ltd")]
    for i, (word, following) in enumerate(pairwise(words)):
        starts = i == 0 or words[i - 1] in _LEAD_WORDS or words[i - 1].startswith("@")
        if word == "master" and following in _MASTER_NEXT and starts:
            words[i] = "@mastercard"
    return words


def _named_master(text: str) -> bool:
    return any("@mastercard" in _marked(part, ()) for part in _PHRASE_END.split(text))


def _plain(words: Iterable[str]) -> tuple[str, ...]:
    return tuple(w for w in words if not w.startswith("@"))


@dataclass(frozen=True)
class OwnCard:
    """How a card's own page may print it."""

    names: frozenset[tuple[str, ...]]  # words without the bank's and networks' names
    words: frozenset[str]  # every word of its names
    address: str  # the folded last part of the page's URL, "" unless it names a network

    @classmethod
    def of(
        cls, names: Iterable[str], other_names: Iterable[str], url: str, issuer_names: Sequence[str]
    ) -> OwnCard:
        def bare(words: Iterable[str]) -> tuple[str, ...]:
            return tuple(w for w in words if w not in ("credit", "debit"))

        others = {_plain(_marked(n, issuer_names)) for n in other_names}
        others_bare = {bare(o) for o in others}
        forms, every = set(), set()
        for name in names:
            words = _plain(_marked(name, issuer_names))
            every |= set(words)
            # What follows "Card" is a remark: "Platinum Plus Debit Card (Discontinued)".
            # Not when the name without it is another card's.
            if "card" in words:
                cut = words[: words.index("card") + 1]
                words = words if cut != words and cut in others else cut
            telling = set(words) - GENERIC_WORDS
            if len(words) >= 2 and telling:
                forms.add(words)
                # "Applicable to Harbour Visa Infinite card holders"
                if len(telling) >= 2 and bare(words) not in others_bare:
                    forms.add(bare(words))
        slug = unquote(urlsplit(url).path).rstrip("/").rsplit("/", 1)[-1]
        address = fold(re.sub(r"\.[a-z]{3,5}$", "", slug))
        telling = (
            set(variant_key(address, issuer_names).split()) if _networks_in(address) else set()
        )
        # An address that shares no word with the card's name is not its name.
        return cls(frozenset(forms), frozenset(every), address if telling & every else "")


def _in_name(
    line: NetworkLine,
    card: OwnCard,
    issuer_names: Sequence[str],
    *,
    shared: bool,
    after: re.Pattern[str] = _AFTER_NAME,
) -> set[str]:
    """The networks printed inside, right before or set off right after the card's name:
    "Harbour Mastercard Credit Card", "Harbour Credit Card (RuPay variant)"."""
    found: set[str] = set()
    names = card.names
    if shared:
        # "Visa Platinum Debit Card" in the bank's menu may be another product than its
        # "Platinum Debit Card", and a name without its kind may be the other kind's.
        full = {n for n in names if n[-1] != "card" or set(n) & {"credit", "debit"}}
        names = {n for n in full if len(set(n) - GENERIC_WORDS) >= 2}

    def ends_of(words: Sequence[str]) -> Iterator[tuple[int, int]]:
        """Where a name of the card stands in `words`, networks before it included."""
        plain = [(i, w) for i, w in enumerate(words) if not w.startswith("@")]
        for name in names:
            for at in range(len(plain) - len(name) + 1):
                run = plain[at : at + len(name)]
                if tuple(w for _, w in run) != name:
                    continue
                if at and plain[at - 1][1] not in _LEAD_WORDS:
                    continue
                following = plain[at + len(name)][1] if at + len(name) < len(plain) else "card"
                if name[-1] != "card" and following not in GENERIC_WORDS:
                    continue  # "First Kite" in "First Kite Black"
                yield (plain[at - 1][0] + 1 if at else 0), run[-1][0] + 1

    for part in _PHRASE_END.split(_NET_SLASH.sub(r"\1 | ", line.text)):
        words = _marked(part, issuer_names)
        for start, end in ends_of(words):
            found |= {w[1:] for w in words[start:end] if w.startswith("@")}
    for match in after.finditer(line.text):
        before = line.text[: match.start() + len("card")]
        words = _marked(_PHRASE_END.split(before)[-1], issuer_names)
        if any(end == len(words) for _, end in ends_of(words)):
            found |= set(networks_named(match[1]))
    return found


def own_page_networks(
    lines: Sequence[NetworkLine],
    card: OwnCard,
    other_names: Iterable[str],
    issuer_names: Sequence[str],
    *,
    elsewhere: Collection[str] = (),
) -> list[NetworkClaim]:
    """The networks the card's own page states in one of the fixed forms below, one
    claim a network, in the catalog's order. `elsewhere` as for stated_networks: such
    a line counts only as a spec row or when it prints the card's name or address."""
    others = list(other_names)
    whole = page_networks(lines)
    found: dict[str, NetworkClaim] = {}

    def claim(networks: Iterable[str], line: NetworkLine) -> None:
        for network in networks:
            found.setdefault(network, NetworkClaim(network, line.text, line.page))

    def foreign(line: NetworkLine) -> bool:
        return _under_another_card(line, card.words, issuer_names)

    # "Card Type | Visa": one value, the same in every such row of the page. A page
    # that compares cards has several values, or several rows.
    rows = [
        (line, _networks_in(m[1]))
        for line in lines
        if (m := _SPEC_ROW.fullmatch(line.text))
        and _is_network_value(m[1])
        and not any(contains_words(line.folded, o) for o in others)
    ]
    rows = [(line, named) for line, named in rows if named]
    if len({tuple(named) for _, named in rows}) == 1 and not foreign(rows[0][0]):
        claim(rows[0][1], rows[0][0])

    phrases = [(part, whole.folded in elsewhere) for whole in lines for part in _phrases(whole)]
    for line, shared in phrases:
        text, words = line.folded, set(line.folded.split())
        if words & _DENIALS or _other_matter(line.text):
            continue
        words -= card.words  # "Digital" in the card's own name says nothing here
        if words & (_COMPANION_WORDS - {"upi", "link"}):
            continue
        claim(_in_name(line, card, issuer_names, shared=shared), line)
        if card.address and contains_words(text, card.address):
            claim(_networks_in(card.address), line)
        if words & _COMPANION_WORDS or any(contains_words(text, o) for o in others):
            continue
        if shared:
            continue
        # "<card> is accepted at all outlets that accept Mastercard", on a page that
        # names no other network. Cards of others carry Diners and Amex marks abroad.
        if (
            len(line.networks) == 1
            and line.networks[0] not in ("diners", "amex")
            and whole <= set(line.networks)
        ):
            said = " ".join(_plain(_marked(line.text, issuer_names)))
            for name in card.names:
                if re.match(rf"(?:your |the )?{' '.join(name)} is accepted\b", said) and re.search(
                    rf"\bthat accept {_NET}$", text
                ):
                    claim(line.networks, line)
        if foreign(line):
            continue
        # "8 visits a quarter (VISA) and 6 visits a quarter (Mastercard)"; with a word
        # of tiers or of cards it is the bank's list for all its cards.
        if (
            len({m.lower() for m in _IN_BRACKETS.findall(line.text)}) > 1
            and "visits" in words
            and not words & (TIER_WORDS | {"card", "cards", "variant", "variants"})
        ):
            claim(line.networks, line)
        if _LOUNGE_HEADING.fullmatch(text):
            claim(line.networks, line)
        if words & OTHER_SUBJECT_WORDS or len(line.networks) != 1:
            continue
        if said_on := _ISSUED_ON.search(text):
            subject = _plain(_marked(text[: said_on.start()], issuer_names))
            telling = [w for w in subject if w not in _LEAD_WORDS | GENERIC_WORDS]
            # "Trip Kite" is how a page may print TripKite.
            if set(telling) <= card.words or "".join(telling) in card.words:
                claim(line.networks, line)
    return merge_claims(found.values())


def _is_network_value(value: str) -> bool:
    """Whether a spec row's value is networks and their tiers and nothing else, but
    for a remark in brackets: "Mastercard / RuPay (for NRO accounts)"."""
    words = set(_plain(_marked(re.sub(r"\([^)]*\)", " ", value), ())))
    return words <= TIER_WORDS | GENERIC_WORDS | {"and", "or", "variant", "network"}


def merge_claims(*claims: Iterable[NetworkClaim]) -> list[NetworkClaim]:
    """One claim a network, the first given, in the catalog's order."""
    found: dict[str, NetworkClaim] = {}
    for claim in (c for group in claims for c in group):
        found.setdefault(claim.network, claim)
    return [found[n] for n in NETWORKS if n in found]


# -- the documents linked from the card's own page (P85) --------------------------

# A document titled so is about a programme, whatever cards and networks it names.
_PROGRAMME_WORDS = word_set(
    "lounge lounges offer offers golf campaign campaigns promotion promotions"
)
# What else a line of terms may say of a card and a network: ways to pay, what a network
# gives its holders, and which card was or will be exchanged for which.
_DOCUMENT_SUBJECTS = (
    OTHER_SUBJECT_WORDS
    | _PROGRAMME_WORDS
    | _DENIALS
    | _COMPANION_WORDS
    | word_set(
        "programme program programs pay paid paying payment payments via using transfer"
        " privileges concierge logo symbol website portal eg example"
        " migrate migrated migration replace replaced replacement convert converted"
        " discontinued erstwhile earlier previously formerly old until upto till existing"
        " moved closed stopped changed phased"
        " if unless whether depending availability discretion"
    )
)
_TITLE_LINES = 3
# A paper about one card names it at its top.
_OPENING_WORDS = 40

_NET_LIST = rf"{_NET}(?: {_TIER})?(?: (?:(?:and|or) )?(?:the )?{_NET}(?: {_TIER})?)*"
_DOCUMENT_ISSUED_ON = re.compile(
    rf"\bcard (?:(?:is|will be|shall be) )?(?:currently )?(?:issued|offered|available)"
    rf" (?:currently )?(?:only )?(?:on|in|with|under) (?:the )?({_NET_LIST})"
    rf" (?:networks?|platforms?|variants?)\b"
)
# Not "a card issued on the RuPay network", "if the card is issued on ...".
_THIS_CARD = re.compile(r"(?:the|this|your)(?: (?:credit|debit))? card")
_DOCUMENT_SPEC = re.compile(
    r"(?:(?:card )?(?:network|platform|variant)|card type)"
    r"(?: ?(?:/|and|or) ?(?:network|platform|variant|type))?",
    re.I,
)
# A PDF breaks sentences: "... if" / "the card is issued on the Visa network", or the
# condition stands on the line below.
_HANGS = re.compile(
    r"\b(?:if|when|whenever|where|wherever|unless|whether|case|provided|that|not|than|until|while"
    r"|a|an|any|the|of|or|and)$"
)
_CONDITION = re.compile(r"(?:if|when|where|unless|provided|subject|depending|as per|or)\b")
# A bank's form names every network there is; no more than two are a statement.
_MAX_STATED = 2
# What stands before a card's name in the title of its paper.
_PAPER_WORDS = word_set(
    "most important terms conditions key fact facts statement schedule policy document details"
    " mitc kfs tnc guide brochure welcome regarding introducing please note"
)
_CELL_END = re.compile(r"\s{2,}|\t|\s*\|\s*")
_LIST_MARK = re.compile(r"^(?:[\u2022\u25aa\u25cf\u00b7*o-]|\(?(?:\d{1,2}|[a-z])[.)])\s+", re.I)


def _document_lines(raw: str) -> Iterator[tuple[str, list[str], bool]]:
    """The lines of a page that name a network, each with its cells: a PDF's text keeps
    columns apart by several spaces, a web page's by "|". A paragraph comes as its
    sentences. Last, whether the line is part of a sentence the lines around it make
    conditional."""
    lines = [line for line in raw.splitlines() if line.strip()]
    for i, line in enumerate(lines):
        text = normalise(line)
        if not (_networks_in(text) or ("master" in text.lower() and _named_master(text))):
            continue
        before, after = (fold(lines[n]) if 0 <= n < len(lines) else "" for n in (i - 1, i + 1))
        part_of = text[:1].islower() or bool(_HANGS.search(before) or _CONDITION.match(after))
        if len(text) <= MAX_LINE_CHARS:
            cells = [_LIST_MARK.sub("", normalise(c)) for c in _CELL_END.split(line.strip())]
            yield text, [c for c in cells if c], part_of
            continue
        for part in _SENTENCE_END.split(text):
            if len(part) <= MAX_LINE_CHARS and _networks_in(part):
                yield part, [part], part_of


def _only_networks(words: Iterable[str]) -> list[str]:
    """The networks of `words` (as _marked gives them) when they are networks and their
    tiers and nothing else: "Visa Signature", not "RuPay Credit Card"."""
    words = list(words)
    if set(_plain(words)) <= TIER_WORDS | {"and", "or", "variant", "network"}:
        return [w[1:] for w in words if w.startswith("@")]
    return []


def _row_networks(
    cells: Sequence[str],
    card: OwnCard,
    others: Collection[frozenset[str]],
    issuer_names: Sequence[str],
) -> set[str]:
    """What a table row, or a line of its own, says that is the card's name and then
    networks alone: "Harbour Credit Card | Visa Signature", "Harbour Credit Card Visa".
    Not when the networks are, or may be, other cards beside it: two such cells, a
    list ("Harbour Credit Card, Visa Signature"), a tier that is the name of another
    card (`others`, their telling words)."""
    found: set[str] = set()
    if sum(bool(_only_networks(_marked(c, issuer_names))) for c in cells) > 1:
        return found
    for cell, following in pairwise([*cells, ""]):
        words = _marked(cell, issuer_names)
        first = next((i for i, w in enumerate(words) if w.startswith("@")), len(words))
        if not _is_card(words[:first], card) or _LISTED_AFTER.search(cell):
            continue
        value = words[first:] or _marked(following, issuer_names)
        if frozenset(_plain(value)) not in others:
            found.update(_only_networks(value))
    return found


_LISTED_AFTER = re.compile(rf"\bcard\s*[,/]\s*{_NET}\b", re.I)


def _is_card(words: Sequence[str], card: OwnCard) -> bool:
    start = next((i for i, w in enumerate(words) if w not in _LEAD_WORDS), len(words))
    return tuple(words[start:]) in card.names


def _names_any(text: str, names: Iterable[tuple[str, ...]]) -> bool:
    return any(contains_words(text, " ".join(n)) for n in names)


def _is_named(words: Sequence[str], names: Iterable[tuple[str, ...]]) -> bool:
    """Whether one of `names` stands in `words` as a whole name: "Harbour Credit Card" is
    not named in "Blue Harbour Credit Card", nor "Harbour Reward" in "Harbour Reward Plus"."""
    before = _LEAD_WORDS | _TITLE_WORDS | _PAPER_WORDS | GENERIC_WORDS
    return any(
        tuple(words[at : at + len(name)]) == name
        and (at == 0 or words[at - 1] in before)
        and (name[-1] == "card" or (words[at + len(name) :] or ("card",))[0] in GENERIC_WORDS)
        for name in names
        for at in range(len(words) - len(name) + 1)
    )


def _about(
    pages: Sequence[str], title: str, card: OwnCard, others: Iterable[OwnCard], issuer_names
) -> tuple[bool, bool]:
    """Whether a document names the card and is no lounge or offer programme, and whether
    it is about this card alone: its opening names the card, and no other card of the
    bank is in it."""
    top = list(filter(None, map(normalise, pages[0].splitlines())))[:_TITLE_LINES]
    heading = fold(" ".join([re.sub(r"[\W_]+", " ", unquote(title)), *top]))
    if set(heading.split()) & (_PROGRAMME_WORDS - card.words):
        return False, False
    words = _plain(_marked(" ".join(pages), issuer_names))
    if not _names_any(" ".join(words), card.names):
        return False, False
    # "Harbour Credit Card" is no other card inside "Blue Harbour Credit Card".
    rest = f" {' '.join(words)} "
    for own in sorted((" ".join(n) for n in card.names), key=len, reverse=True):
        rest = rest.replace(f" {own} ", " | ")
    strangers = {n for other in others for n in other.names - card.names}
    opening = _plain(_marked(pages[0], issuer_names))[:_OPENING_WORDS]
    return True, _is_named(opening, card.names) and not _names_any(rest, strangers)


def document_networks(
    pages: Mapping[int, str],
    title: str,
    card: OwnCard,
    others: Iterable[OwnCard],
    issuer_names: Sequence[str],
) -> list[NetworkClaim]:
    """The networks a document linked from the card's own page states for the card, one
    claim a network, in the catalog's order. `title` is the document's address and the
    text of the link to it, `others` the issuer's other cards.

    The document must name the card. These lines count: the network inside or set off
    right after the card's full name; the card's name and then networks and their tiers
    alone; "<card> is issued on the N network". A document about this card alone may
    leave the name out of the last one, and may have a row "Card network | N"."""
    lines = [(n, *line) for n in sorted(pages) for line in _document_lines(pages[n])]
    if not lines:
        return []
    others = list(others)
    named, alone = _about([pages[n] for n in sorted(pages)], title, card, others, issuer_names)
    if not named:
        return []
    subjects = _DOCUMENT_SUBJECTS - card.words
    tiers = {frozenset(set(n) - GENERIC_WORDS) for o in others for n in o.names - card.names}
    found: dict[str, NetworkClaim] = {}
    specs: dict[tuple[str, ...], list[NetworkClaim]] = {}
    for number, text, cells, part_of in lines:
        folded = fold(text)
        if set(folded.split()) & subjects or _other_matter(text):
            continue
        stated = _row_networks(cells, card, tiers, issuer_names)
        for cell in cells:
            line = NetworkLine(cell, fold(cell), (), number)
            stated |= _in_name(line, card, issuer_names, shared=not alone, after=_AFTER_NAME_ALONE)
        for sentence in map(fold, _SENTENCE_END.split(_LIST_MARK.sub("", text))):
            if not part_of and (match := _DOCUMENT_ISSUED_ON.search(sentence)):
                subject = _marked(sentence[: match.start() + len("card")], issuer_names)
                if _is_card(subject, card) or (alone and _THIS_CARD.fullmatch(" ".join(subject))):
                    stated |= set(networks_named(match[1]))
        for network in stated if len(stated) <= _MAX_STATED else ():
            found.setdefault(network, NetworkClaim(network, text, number))
        spec = cells[0].split(":", 1) if len(cells) == 1 else cells
        if not alone or len(spec) != 2 or not _DOCUMENT_SPEC.fullmatch(spec[0].strip(" :")):
            continue
        value = _only_networks(_marked(spec[1], ()))
        if 0 < len(set(value)) <= _MAX_STATED:
            specs.setdefault(tuple(value), [NetworkClaim(n, text, number) for n in value])
    # Rows that differ compare cards.
    return merge_claims(found.values(), *(specs.values() if len(specs) == 1 else ()))
