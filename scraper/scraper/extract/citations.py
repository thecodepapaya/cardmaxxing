"""The citation check (D38).

A fact counts only if its quoted text appears literally in the source document.
The only liberty taken is whitespace: Unicode NFC, then every run of whitespace
(including non-breaking spaces) becomes one space, then the ends are stripped.
There is no case folding and no punctuation folding.
"""

from __future__ import annotations

import unicodedata
from collections.abc import Mapping

# Reasons recorded when a citation fails.
REASON_EMPTY_QUOTE = "empty_quote"
REASON_PAGE_NOT_IN_DOCUMENT = "page_not_in_document"
REASON_NOT_ON_PAGE = "quote_not_on_cited_page"
REASON_NOT_IN_DOCUMENT = "quote_not_in_document"


def normalise(text: str) -> str:
    """NFC, collapse every whitespace run to one space, strip."""
    # str.split() with no argument splits on every Unicode whitespace character,
    # including U+00A0 NO-BREAK SPACE and the other Zs spaces.
    return " ".join(unicodedata.normalize("NFC", text).split())


def citation_problem(quote: str, pages: Mapping[int, str], page: int | None) -> str | None:
    """Return None when the citation holds, else a short machine-readable reason."""
    needle = normalise(quote)
    if not needle:
        return REASON_EMPTY_QUOTE
    if page is not None:
        if page not in pages:
            return REASON_PAGE_NOT_IN_DOCUMENT
        if needle in normalise(pages[page]):
            return None
        return REASON_NOT_ON_PAGE
    if any(needle in normalise(text) for text in pages.values()):
        return None
    return REASON_NOT_IN_DOCUMENT


def verify_citation(quote: str, pages: Mapping[int, str], page: int | None) -> bool:
    """True if normalise(quote) is a substring of normalise(page text), on the cited page,
    or on any page when page is None. normalise = Unicode NFC, then every run of
    whitespace (including non-breaking space) becomes one space, then strip.
    No case folding, no punctuation changes: the quote must be literal."""
    return citation_problem(quote, pages, page) is None
