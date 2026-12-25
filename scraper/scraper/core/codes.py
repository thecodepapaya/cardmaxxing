"""Where a merchant category code stands in a quote (data-pack.md section 9).

A code or range is written as the catalog has it: ``"6513"``, ``"3000-3299"``. It counts as
printed only when the quote has those digits as a number of their own that is not plainly
something else (an amount, a percentage, a masked card ending, part of a phone number). A range counts only when it is printed as a range: two codes of a list are not one.
"""

from __future__ import annotations

import re
from collections.abc import Iterable

RANGE_WORD = r"(?:[-~\u2010-\u2015\u2212]|to|till|until|upto|up\s+to|through|thru)"
_BEFORE_NO_CODE_RE = re.compile(
    r"(?:[\u20b9\u20ac\u00a3]|(?<![A-Za-z])\$|\b(?:Rs|INR|USD|Rupees)\b\.?)\s*$"  # an amount
    r"|\d\.$"  # the end of a decimal
    r"|[xX*\u2022]{2}-?$"  # a masked ending; "Fuel* 5541" is a footnote mark
    r"|\+\d{1,3}[\s-]?$",  # a phone number with its country code
    re.I,
)
_AFTER_NO_CODE_RE = re.compile(r"\.\d|\s?/-|\s?%")
_JOINED_BEFORE_RE = re.compile(r"\d-$")
_JOINED_AFTER_RE = re.compile(r"-\d")


def _is_code(text: str, start: int, end: int) -> bool:
    before, after = text[max(0, start - 12) : start], text[end : end + 4]
    if _BEFORE_NO_CODE_RE.search(before) or _AFTER_NO_CODE_RE.match(after):
        return False
    # Between two joined groups of digits: part of a phone number.
    return not (_JOINED_BEFORE_RE.search(before) and _JOINED_AFTER_RE.match(after))


def find_code(item: str, quote: str) -> tuple[int, int] | None:
    """The span of the first place where ``quote`` prints ``item``, or None."""
    first, _, last = item.partition("-")
    pattern = rf"(?<!\d){first}(?!\d)"
    if last:
        there, back = (
            rf"{a}\s*{RANGE_WORD}\s*(?:MCCs?\s*)?{b}" for a, b in ((first, last), (last, first))
        )
        pattern = rf"(?<!\d)(?:{there}|{back})(?!\d)"
    for m in re.finditer(pattern, quote, re.I):
        if _is_code(quote, m.start(), m.end()):
            return m.span()
    return None


def covers(items: Iterable[str], item: str) -> bool:
    """Whether one of ``items`` is ``item`` or a range that holds all of it."""
    first, _, last = item.partition("-")
    for other in items:
        start, _, end = other.partition("-")
        if start <= first and (last or first) <= (end or start):
            return True
    return False


def quote_parts(quote: str, items: list[str], size: int) -> list[str]:
    """``quote`` cut to ``size`` characters, and as many more cuts of it as it takes to
    print every one of ``items`` that the whole quote prints."""
    parts = [quote[:size]]
    if len(quote) <= size:
        return parts
    left = [i for i in items if find_code(i, quote) and not find_code(i, parts[0])]
    while left:
        start = min(find_code(i, quote)[0] for i in left)
        # From a word a little before the code, which often is what the code is called.
        begin = quote.rfind(" ", 0, max(0, start - 60)) + 1
        if start - begin > size // 2:
            begin = start
        parts.append(quote[begin : begin + size])
        now = [i for i in left if not find_code(i, parts[-1])]
        if len(now) == len(left):  # cannot happen while size is far above a code's length
            break
        left = now
    return parts
