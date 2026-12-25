"""Which URLs of a bank's sitemap look like one card's own page. Deterministic, no
model and no network (server-interfaces.md 4.4, "Sitemaps").

A sitemap names every page of a site; this keeps the few whose path says "one credit
or debit card". The rules know no bank: they are the ways card pages are filed
(``/credit-cards/<slug>``, ``<slug>-debit-card``) and the words that say a page is
something else (a blog, a form, terms, a category). What a single bank files
differently is data, ``SiteRules``, from db/seeds/issuers/sitemaps.json.

A URL kept here is only a page worth reading. Whether it is a card, and what the
card is called, is decided from the page itself (scraper.discover.pagename).
"""

from __future__ import annotations

import re
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from typing import Any
from urllib.parse import unquote, urlsplit, urlunsplit

MAX_URL_CHARS = 500
MAX_LEAF_WORDS = 10


def word_set(text: str) -> frozenset[str]:
    return frozenset(text.split())


# Words of a card's URL that tell no card apart.
GENERIC = frozenset({"card", "cards", "credit", "debit", "creditcard", "debitcard"})
_PAGE_SUFFIX = re.compile(r"\.(html?|aspx?|php|jsp|page)$")
_FILE = re.compile(r"\.[a-z0-9]{2,5}$")
_SPLIT = re.compile(r"[^a-z0-9+]+")
_ODD = re.compile(r"[\s\x00-\x1f\x7f\\]")
_CAMEL = re.compile(r"(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")

# A path segment that files cards: "credit-cards", "retail-cards", "credit-card-types".
_SECTION = re.compile(
    r"^((retail|personal|business|commercial|corporate|banking|secured|consumer)-)?"
    r"((credit|debit|secured)-?)?cards?(-types)?$"
)
# Segments that may stand between the section and the card.
_PASS_THROUGH = frozenset({"product", "products", "details", "detail"})
# Kinds the catalog does not have.
_OTHER_KINDS = word_set(
    """
    prepaid forex travel gift fleet transit metro ncmc-prepaid multicurrency
    """
)
# Sections whose pages are never a card's own.
_SECTION_NO = word_set(
    """
    blog blogs article articles news press media video videos story stories learn learning
    knowledge guide guides tip tips insight insights faq faqs help support care service
    services offer offers campaign campaigns promotion promotions tag tags category
    categories archive about brand link links mediabrand quiz recharge loan loans form forms
    apply application download downloads document documents legal regulatory regulation
    policy policies terms tender tenders notice notices career careers calculator
    calculators erstwhile test sitemap search login
    """
)
# Words of a page's own name that make it something other than a card.
_LEAF_NO = word_set(
    """
    about access account activate activation address advantages apply application approved
    atm authentication balance benefit benefits bill billing block blocking blog bonus
    callback calculator campaign cancel cancellation categories category change charge
    charges cibil claim closure code control controls compare comparison conditions convert
    conversion customer cycles difference dispute document documentation documents donts download
    eligibility email emi error experience faq faqs features fee fees form forms generate
    guide guidelines hotlist functionalities how importance important information
    instruction instructions insurance interest kit kits kfs kyc launch launches liability
    limit limits link list listing loan loans login loss lost mandates manage membership mitc myths
    netbanking news offer offers onboarding online page payment payments pin point points
    policy portal program programme protection rate rates reasons redeem redemption
    redispatch register registration related renewal replace replacement report request
    review safety schedule scheme score secure security service services settlement solution solutions spend
    spending spends statement status stolen tax terms test thankyou tips tnc tokenisation
    tokenization track transaction transactions transfer types understand upgrade usage
    using video unlocking voucher vs waiver ways welcome what when which why your aadhaar
    aadhar pan voter artisan kcc kisan kissan krishi udyami weaver weavers
    """
)
# Language editions of a site (path segments); English is the one that is read.
_LANGUAGES = word_set(
    """
    hi hin hindi ta tam tamil te tel telugu mr mar marathi bn ben bengali bangla gu guj
    gujarati kn kan kannada ml mal malayalam pa pan punjabi or ori odia oriya as asm
    assamese ur urdu ar arabic de fr zh ja ko
    """
)
# A slug made only of these names a kind of card rather than one card.
CATEGORY_WORDS = word_set(
    """
    airline airport all best business cashback commercial contactless corporate dining
    entertainment everyday featured free fuel instant international lifestyle lifetime
    lounge metal movie movies new nri online popular premium reward rewards salaried secured
    shopping student students super travel upi virtual women zero annual amex diners
    mastercard rupay visa
    """
)


@dataclass(frozen=True)
class PathRule:
    """A path pattern; ``*`` is one segment, a last ``**`` any number of them."""

    path: str
    kind: str | None = None


@dataclass(frozen=True)
class SiteRules:
    """What one bank's site does differently (issuer_sitemaps.rules)."""

    include: tuple[PathRule, ...] = ()
    exclude: tuple[str, ...] = ()
    sitemaps: tuple[str, ...] = ()
    off: bool = False

    @classmethod
    def of(cls, raw: Mapping[str, Any] | None) -> SiteRules:
        raw = raw or {}
        return cls(
            include=tuple(PathRule(r["path"], r.get("kind")) for r in raw.get("include", ())),
            exclude=tuple(raw.get("exclude", ())),
            sitemaps=tuple(raw.get("sitemaps", ())),
            off=bool(raw.get("off")),
        )


@dataclass(frozen=True)
class CardPage:
    url: str
    kind: str | None  # 'credit', 'debit', or None when the path does not say


def _segments(url: str) -> list[str]:
    segments = [s for s in unquote(urlsplit(url).path).split("/") if s]
    if segments:
        segments[-1] = _PAGE_SUFFIX.sub("", segments[-1], count=1) or segments[-1]
        segments[-1] = re.sub(r"\.(HTML?|ASPX?|PHP)$", "", segments[-1])
    return segments


def leaf_words(url: str) -> list[str]:
    """The words of a URL's last path segment, lower-case ("RegaliaGold.html" and
    "regalia-gold" alike); a ``+`` is the word plus."""
    segments = _segments(url)
    if not segments:
        return []
    leaf = segments[-1]
    if not re.search(r"[-_ ]", leaf):
        leaf = _CAMEL.sub("-", leaf)
    return [w for w in _SPLIT.split(leaf.lower().replace("+", " plus ")) if w]


def slug_words(url: str) -> list[str]:
    """The words of a card page's address that name the card, the generic ones left
    out. One word ("platinum-credit-card") under a card's or partner's own segment
    says too little, so that segment's words come first."""
    segments = _segments(url)
    words = [w for w in leaf_words(url) if w not in GENERIC]
    if len(words) > 1 or len(segments) < 3:
        return words
    above = segments[-2].lower()
    filing = any(_SECTION.match(s.lower()) for s in segments[:-2])
    if not filing or _SECTION.match(above) or above in _PASS_THROUGH:
        return words
    return [w for w in _SPLIT.split(above) if w and w not in GENERIC and w not in words] + words


def url_key(url: str) -> str:
    """Equal for the spellings of one page's address: scheme, ``www.``, case, a final
    slash and a page suffix do not count. For comparing only, never for fetching."""
    host = (urlsplit(url).hostname or "").removeprefix("www.")
    return host + "/" + "/".join(s.lower() for s in _segments(url))


def _matches(pattern: str, segments: Sequence[str]) -> bool:
    want = [s for s in pattern.lower().split("/") if s]
    if want and want[-1] == "**":
        want = want[:-1]
        if len(segments) <= len(want):
            return False
        segments = segments[: len(want)]
    if len(want) != len(segments):
        return False
    return all(
        re.fullmatch(".*".join(map(re.escape, w.split("*"))), s)
        for w, s in zip(want, segments, strict=True)
    )


def _words(segment: str) -> set[str]:
    return {w for w in _SPLIT.split(segment) if w}


def _kind_of(words: Iterable[str]) -> str | None:
    words = set(words)
    credit = bool(words & {"credit", "creditcard", "creditcards"})
    debit = bool(words & {"debit", "debitcard", "debitcards"})
    return None if credit == debit else "credit" if credit else "debit"


def card_page(url: str, rules: SiteRules = SiteRules()) -> CardPage | None:
    """`url` as a card's own page, or None. The host is the caller's to check."""
    if len(url) > MAX_URL_CHARS or urlsplit(url).query:
        return None
    segments = [s.lower() for s in _segments(url)]
    if not segments or _FILE.search(segments[-1]):
        return None
    if any(s in _LANGUAGES for s in segments[:3]):
        return None
    if any(_matches(p, segments) for p in rules.exclude):
        return None
    leaf = leaf_words(url)
    kind = _kind_of(leaf) or next(
        (k for s in reversed(segments[:-1]) if (k := _kind_of(_words(s)))), None
    )
    for rule in rules.include:
        if _matches(rule.path, segments):
            return CardPage(url, rule.kind or kind)

    *parents, _own = segments
    if any(_words(s) & _SECTION_NO for s in parents):
        return None
    if any(_words(s) & _OTHER_KINDS and "card" in s for s in parents) or "prepaid" in parents:
        return None
    if len(leaf) > MAX_LEAF_WORDS or leaf[-1] == "cards" or _SECTION.match("-".join(leaf)):
        return None
    if {w.rstrip("0123456789") for w in leaf} & _LEAF_NO or leaf[:2] == ["add", "on"]:
        return None
    if all(w in GENERIC or w.isdigit() for w in leaf) or leaf[0] in ("default", "index"):
        return None
    if set(leaf) & {"prepaid", "forex", "gift", "fleet"}:
        return None
    if len(leaf) > 1 and leaf[:2] in (["credit", "card"], ["debit", "card"]):
        return None  # "credit-card-for-students": about cards, not one
    named = "card" in leaf[-3:] or leaf[-1] in ("creditcard", "debitcard")
    above = list(parents)
    while above and above[-1] in _PASS_THROUGH:
        above.pop()
    filed = bool(above) and bool(_SECTION.match(above[-1]))
    in_section = any(_SECTION.match(s) for s in parents)
    if filed or (named and (in_section or kind is not None)):
        return CardPage(url, kind)
    return None


def card_pages(urls: Iterable[str], rules: SiteRules = SiteRules()) -> list[CardPage]:
    """The card pages among `urls`, one per card name and kind (a site files some cards
    under two sections): the shortest address, then the first alphabetically, so the
    choice does not depend on the sitemap's order. The result keeps the order of `urls`."""
    best: dict[tuple[str | None, str, str], CardPage] = {}
    order: list[tuple[str | None, str, str]] = []
    for url in urls:
        page = card_page(url, rules)
        if page is None:
            continue
        host = (urlsplit(url).hostname or "").removeprefix("www.")
        words = slug_words(url)
        key = (page.kind, host, " ".join(words))
        if key not in best:
            order.append(key)
            best[key] = page
        elif (len(url), url) < (len(best[key].url), best[key].url):
            best[key] = page
    return [best[k] for k in order]


def on_site(url: str, hosts: Iterable[str], site: str) -> bool:
    """Whether `url` is on one of the issuer's `hosts` (a leading ``www.`` makes no other
    host), on the scheme's own port or exactly where `site`, its website, is. An address
    with a space, a control character or a backslash, which programs read differently, or
    a host written with a final dot is on no site."""
    if _ODD.search(url):
        return False
    try:
        parts, home = urlsplit(url), urlsplit(site)
        port = parts.port
    except ValueError:
        return False
    if parts.scheme not in ("http", "https") or parts.username is not None:
        return False
    host = (parts.hostname or "").removeprefix("www.")
    if not host or host not in {h.removeprefix("www.") for h in hosts}:
        return False
    return port in (None, {"http": 80, "https": 443}[parts.scheme]) or parts.netloc == home.netloc


def https(url: str) -> str:
    """The https address of an http one on the scheme's own port."""
    parts = urlsplit(url)
    if parts.scheme != "http" or parts.port not in (None, 80):
        return url
    return urlunsplit(("https", parts.hostname or "", parts.path, parts.query, ""))
