"""What a card is called, read from its own page. Deterministic, no model
(server-interfaces.md 4.4, "Sitemaps").

A sitemap gives an address, not a name. The name is taken from the page, and only when
two things the bank wrote agree: the words of the page's address (its slug) and a
heading of the page (``<h1>``, the ``<title>``, ``og:title`` or a JSON-LD name). The
run of heading words that says exactly what the slug says is the name, copied as
printed: from ``/regalia-gold-credit-card`` and the title "Regalia Gold Credit Card:
Fees & Benefits | Northwind Bank" comes "Regalia Gold Credit Card". The slug itself is
never used as a name, and the name must stand in the page's text, where it is quoted.

A page whose heading does not agree, but which calls itself a credit or debit card, is
kept with its heading as printed and a reason, for the owner to look at. Everything
else is not a card's page.
"""

from __future__ import annotations

import json
import re
from collections.abc import Iterable, Sequence
from dataclasses import dataclass
from typing import Any

from bs4 import BeautifulSoup

from scraper.core.cardpaths import CATEGORY_WORDS, GENERIC, slug_words, word_set
from scraper.discover.names import fold
from scraper.extract.citations import normalise
from scraper.extract.text import Page

MAX_NAME_CHARS = 120
MAX_HEADING_CHARS = 300
MAX_JSON_LD_CHARS = 200_000

# Why the owner has to look at a page's name.
CHECK_NAME = "name"  # the heading does not say what the address says
CHECK_CATEGORY = "category"  # the name may be a kind of card ("Travel Credit Card")

_WORD = re.compile(r"[^\W_]+(?:['\u2019][^\W_]+)*|\+|&")
# Words of a slug that name nothing: versions of a page and web shorthand.
_SLUG_NOISE = frozenset({"new", "old", "v1", "v2", "v3", "html", "lp", "cc", "dc", "1", "2"})
# Words that join a name or lead up to one.
_GLUE = word_set(
    """
    a an and the of for from with by in on to your our get apply now introducing presenting
    meet new welcome
    """
)
_NAME_LD_TYPES = ("Product", "CreditCard", "PaymentCard", "FinancialProduct")
# "404", "Page not found": the site's answer for a page that is gone.
_GONE = re.compile(r"\b(404|not found|no longer available|page (is )?unavailable)\b", re.I)


@dataclass(frozen=True)
class PageName:
    """The card a page is about: its name as printed, the line and page it is quoted
    from, its kind, and why the owner must look (None when the name is settled)."""

    name: str
    kind: str
    quote: str
    page: int
    check: str | None = None


@dataclass(frozen=True)
class _Word:
    start: int
    end: int
    key: str  # folded; "" for one that folds to nothing


def _words(text: str) -> list[_Word]:
    out = []
    for m in _WORD.finditer(text):
        raw = m.group()
        key = {"+": "plus", "&": "and"}.get(raw) or fold(raw).replace(" ", "")
        out.append(_Word(m.start(), m.end(), key))
    return out


def _core(words: Iterable[str], issuer_words: frozenset[str]) -> list[str]:
    return [w for w in words if w and w not in GENERIC and w not in issuer_words and w not in _GLUE]


def _same(a: Sequence[str], b: Sequence[str]) -> bool:
    return bool(a) and ("".join(a) == "".join(b) or sorted(a) == sorted(b))


def _span(text: str, wanted: Sequence[str], issuer_words: frozenset[str]) -> str | None:
    """The run of `text` that says `wanted` and nothing else, with the bank's name
    before it and "Credit Card" after it when they are printed there. None when there
    is none, or when the text runs on ("Times Platinum" is not "platinum"), or names
    several cards ("Travel Credit Cards")."""
    words = _words(text)

    def joined(i: int) -> bool:
        """Whether word i+1 follows word i with nothing but a space or hyphen."""
        return text[words[i].end : words[i + 1].start].strip(" \u00a0-\u2122\u00ae") == ""

    def skip(w: str) -> bool:
        return w in GENERIC or w in issuer_words

    for i, first in enumerate(words):
        if not _core([first.key], issuer_words):
            continue
        for j in range(i, min(len(words), i + 14)):
            core = _core((w.key for w in words[i : j + 1]), issuer_words)
            if len("".join(core)) > len("".join(wanted)):
                break
            if not _same(core, wanted):
                continue
            lo, hi = i, j
            while lo > 0 and skip(words[lo - 1].key) and joined(lo - 1):
                lo -= 1
            while hi + 1 < len(words) and skip(words[hi + 1].key) and joined(hi):
                hi += 1
            if lo > 0 and joined(lo - 1) and words[lo - 1].key not in _GLUE:
                break  # the name starts earlier than the slug says
            ends = any(w.key == "card" for w in words[j : hi + 1])
            if any(w.key == "cards" for w in words[i : hi + 1]):
                break
            if not ends and hi + 1 < len(words) and joined(hi) and words[hi + 1].key not in _GLUE:
                break  # it runs on
            # The bank's name after "Card" belongs to the next phrase.
            while hi > j and words[hi].key not in GENERIC:
                hi -= 1
            end = words[hi].end
            if "(" in text[words[lo].start : end] and text[end : end + 1] == ")":
                end += 1
            return text[words[lo].start : end]
    return None


def _strings(value: Any) -> Iterable[str]:
    if isinstance(value, dict):
        kinds = value.get("@type")
        kinds = kinds if isinstance(kinds, list) else [kinds]
        if isinstance(value.get("name"), str) and any(k in _NAME_LD_TYPES for k in kinds):
            yield value["name"]
        for v in value.values():
            yield from _strings(v)
    elif isinstance(value, list):
        for v in value:
            yield from _strings(v)


def headings(content: bytes) -> tuple[list[str], list[str]]:
    """(the page's ``<h1>`` texts, its other names: og:title, title, JSON-LD)."""
    soup = BeautifulSoup(content, "html.parser")

    def clean(text: Any) -> str:
        return normalise(str(text or ""))[:MAX_HEADING_CHARS]

    h1 = [clean(t.get_text(" ")) for t in soup.find_all("h1")]
    other = [clean(t.get("content")) for t in soup.find_all("meta", property="og:title")]
    if soup.title is not None:
        other.append(clean(soup.title.get_text(" ")))
    for tag in soup.find_all("script", type="application/ld+json"):
        raw = tag.string or ""
        if len(raw) <= MAX_JSON_LD_CHARS:
            try:
                other += [clean(n) for n in _strings(json.loads(raw))]
            except ValueError, RecursionError:
                continue
    return list(dict.fromkeys(filter(None, h1))), list(dict.fromkeys(filter(None, other)))


def _kind_named(text: str) -> str | None:
    """'credit' or 'debit' when `text` says "credit card" or "debit card", one only."""
    folded = f" {fold(text)} "
    said = [k for k in ("credit", "debit") if f" {k} card " in folded]
    return said[0] if len(said) == 1 else None


def _quote(name: str, pages: Sequence[Page]) -> tuple[str, int] | None:
    """The first line that prints `name` as whole words, else the name itself."""
    pattern = re.compile(rf"(?<!\w){re.escape(name)}(?!\w)")
    for page in pages:
        for line in map(normalise, page.text.splitlines()):
            if pattern.search(line):
                return (line if len(line) <= MAX_HEADING_CHARS else name), page.number
    for page in pages:
        if pattern.search(normalise(page.text)):
            return name, page.number
    return None


def read_name(
    url: str,
    content: bytes,
    pages: Sequence[Page],
    *,
    kind: str | None,
    issuer_names: Iterable[str],
) -> PageName | None:
    """The card `url`'s stored page is about, or None when it is no card's page."""
    issuer_words = frozenset(w for n in issuer_names for w in fold(n).split()) | {"bank"}
    slug = [w for w in slug_words(url) if w not in _SLUG_NOISE]
    wanted = _core((fold(w).replace(" ", "") for w in slug), issuer_words)
    h1, other = headings(content)
    if any(_GONE.search(t) for t in (*h1, *other)):
        return None

    for text in (*h1, *other):
        name = _span(text, wanted, issuer_words)
        if name is None or len(name) > MAX_NAME_CHARS:
            continue
        found = _quote(name, pages)
        if found is None:
            # The title says it; the page may print it in other capitals.
            line = next(
                (
                    (span, page.number)
                    for page in pages
                    for raw in page.text.splitlines()
                    if (span := _span(normalise(raw)[:MAX_HEADING_CHARS], wanted, issuer_words))
                    and "card" in fold(span).split()
                ),
                None,
            )
            if line is None or (found := _quote(line[0], pages)) is None:
                continue
            name = line[0]
        said = _kind_named(name) or kind or _kind_named(" . ".join((*h1, *other)))
        if said is None:
            return None
        if kind is not None and said != kind:
            break
        check = CHECK_CATEGORY if set(wanted) <= CATEGORY_WORDS else None
        return PageName(name, said, found[0], found[1], check)

    # The headings do not say what the address says. A page that calls itself one
    # card is shown to the owner under its own heading.
    said = _kind_named(" . ".join((*h1, *other)))
    if said is None or (kind is not None and said != kind):
        return None
    for text in (*h1, *other):
        words = set(fold(text).split())
        if (
            len(text) <= MAX_NAME_CHARS
            and ("card" in words or words & set(wanted))
            and "cards" not in words
            and (found := _quote(text, pages))
        ):
            return PageName(text, said, found[0], found[1], CHECK_NAME)
    return None
