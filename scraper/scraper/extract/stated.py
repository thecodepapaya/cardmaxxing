"""Whether what a fact says stands literally in the text it cites. Deterministic, no model.

``missing_numbers`` looks for every number of a benefit rule in the rule's quotes;
``near`` finds a name that a table wraps over several lines around the quote
(lounges-and-benefits.md 5.2); ``unnamed_type`` asks whether the page speaks of the benefit
at all; ``denied`` recognises "No golf benefit"."""

from __future__ import annotations

import re
from collections.abc import Iterable, Mapping
from decimal import Decimal
from typing import Any

from scraper.extract.citations import normalise
from scraper.extract.reading import (
    counts_printed,
    months_printed,
    number_words,
    plain,
    rupee_text,
)
from scraper.reconcile.benefits import ABROAD_RE, stated_numbers

_NOTHING_RE = re.compile(r"\b(?:nil|zero|no|free)\b", re.IGNORECASE)

# One of these stands on the page of a rule of the type. The older types have no entry: their
# words differ too much from bank to bank.
_TYPE_WORDS = {
    "domestic_airport_lounge": r"lounge",
    "international_airport_lounge": r"lounge",
    "airport_lounge": r"lounge",
    "railway_lounge": r"rail|station",
    "lounge_guest_visit": r"guest|companion|accompan|family|add-?on|supplementary",
    "golf_round": r"golf",
    "golf_lesson": r"golf",
    "meet_and_greet": r"meet|greet|assist",
    "airport_transfer": r"transfer|pick-?\s?up|drop|limousine|chauffeur|cab",
    "spa_visit": r"\bspas?\b|massage",
    "movie_offer": r"movie|cinema|film",
    "dining_offer": r"dining|dine|restaurant|meal",
    "concierge": r"concierge",
    "membership": r"member",
    "insurance_cover": r"insur|cover|liability|protect",
}
TYPE_WORDS = {k: re.compile(v, re.IGNORECASE) for k, v in _TYPE_WORDS.items()}
_NOT_GIVEN = (
    r"(?:not\s+(?:available|applicable|offered|provided|included)|nil|n/?a|discontinued|withdrawn)"
)


def denied(benefit_type: str, quote: str) -> bool:
    """Whether the quote says that the card has no such benefit: "No golf benefit",
    "Concierge: not available". "No spend needed for golf" and "cover is not available for
    add-on cards" do not."""
    word = _TYPE_WORDS.get(benefit_type)
    if word is None:
        return False
    text = normalise(quote)
    return bool(
        re.search(
            rf"\bno\s+(?:(?:complimentary|free|airport|domestic|international)\s+)*(?:{word})",
            text,
            re.IGNORECASE,
        )
        or re.fullmatch(
            rf"[^.;]*(?:{word})[^.;]{{0,30}}?[\s:|-]+(?:(?:is|are)\s+)?{_NOT_GIVEN}\W*",
            text,
            re.IGNORECASE,
        )
    )


def unnamed_type(benefit_type: str, page_text: str) -> bool:
    word = TYPE_WORDS.get(benefit_type)
    return word is not None and not word.search(page_text)


class _Numbers:
    """The numbers some quotes print, in digits or words. Uses are read by counts_printed."""

    def __init__(self, quotes: Iterable[str]) -> None:
        self.quotes = list(quotes)
        self.printed = stated_numbers(*map(plain, self.quotes))
        self.money = stated_numbers(*map(rupee_text, self.quotes))
        self.words = set().union(*map(number_words, self.quotes)) if self.quotes else set()

    def has(self, amount: Decimal | int, *units: str) -> bool:
        return any((u, Decimal(amount)) in self.printed for u in units) or (
            "" in units and amount in self.words
        )

    def rupees(self, paise: int) -> bool:
        amount = Decimal(paise) / 100
        return ("inr", amount) in self.money or ("", amount) in self.money

    def percent(self, rate_bp: int) -> bool:
        return self.has(Decimal(rate_bp) / 100, "%")


def missing_numbers(rule: Mapping[str, Any], quotes: Iterable[str]) -> list[str]:
    """The rule's numbers, in its fields and in its texts, that none of its quotes prints. A
    count must be printed of the rule's own benefit and period, an amount in rupees."""
    printed = _Numbers(quotes)
    gate, limit = rule.get("spend_gate") or {}, rule.get("quota_limit") or {}
    earn, cap = rule.get("earn") or {}, rule.get("cap") or {}
    kind = rule.get("benefit_type")
    missing: list[str] = []

    def need(found: bool, number: Decimal | int) -> None:
        if not found:
            missing.append(f"{Decimal(number):f}")

    for n, period in (
        (rule.get("quota"), rule.get("period")),
        (limit.get("quota"), limit.get("period")),
    ):
        if n is not None:
            need(counts_printed(n, printed.quotes, kind, period), n)
    if gate:
        need(printed.rupees(gate["threshold_paise"]), Decimal(gate["threshold_paise"]) / 100)
    if months := gate.get("months"):
        need(months_printed(months, printed.quotes), months)
    if earn.get("unit") == "paise":
        need(printed.percent(earn["rate_bp"]), Decimal(earn["rate_bp"]) / 100)
    elif earn and not printed.has(
        # "5% CashBack", paid as 5 points per Rs 100, prints only the percentage.
        Decimal(earn["points"] * 10_000) / earn["per_spend_paise"],
        "%",
    ):
        need(printed.has(earn["points"], ""), earn["points"])
        need(printed.rupees(earn["per_spend_paise"]), Decimal(earn["per_spend_paise"]) / 100)
    if cap and earn.get("unit") == "paise":
        need(printed.rupees(cap["amount"]), Decimal(cap["amount"]) / 100)
    elif cap:
        need(printed.has(cap["amount"], "", "inr"), cap["amount"])
    texts = [t for k in ("title", "reward_description", "note") if (t := rule.get(k))]
    for unit, amount in sorted(stated_numbers(*texts)):
        if unit == "inr":
            need(printed.rupees(int(amount * 100)), amount)
        else:
            need(printed.has(amount, *(("", "inr") if not unit else (unit,))), amount)
    for amount in sorted(set().union(*map(number_words, texts)) if texts else ()):
        need(printed.has(amount, ""), amount)
    return list(dict.fromkeys(missing))


_PERCENT_PIECE_RE = re.compile(r"[;|]|,\s|\.\s|\s(?:and|but)\s|\s&\s")
_MARKUP_RE = re.compile(r"forex|foreign|currency|mark-?\s?up|conversion|overseas|international")


def prints_percent(rate_bp: int, quote: str) -> bool:
    """Whether the quote gives this percentage as the markup, not as something beside it."""
    pieces = _PERCENT_PIECE_RE.split(plain(quote))
    pieces = [p for p in pieces if (_MARKUP_RE.search(p) and "%" in p) or (_MARKUP_RE.search(p)
              and _NOTHING_RE.search(p))] or pieces  # fmt: skip
    if any(_Numbers([p]).percent(rate_bp) for p in pieces):
        return True
    return rate_bp == 0 and any(
        _NOTHING_RE.search(p) and not any(u == "%" for u, _ in stated_numbers(p)) for p in pieces
    )


def speaks_of_abroad(text: str) -> bool:
    return bool(ABROAD_RE.search(text.casefold()))


# --- a text near its quote -------------------------------------------------------------

_MARKS = "*#†‡^"
CELL_RE = re.compile(r"\s\|\s|\s{2,}|\t")
_PART_RE = re.compile(r"\s\|\s|\s{2,}|\t|, |[()]")  # "Bengaluru, Terminal 2" is a cell of two parts
NEAR_LINES = 3
NEAR_PIECES = 4


def _clean(text: str) -> tuple[str, ...]:
    """The words of a text, without the footnote marks at its ends or any lone dash."""
    words = [w for w in normalise(text).split() if any(c.isalnum() for c in w)]
    if words:
        words[0] = words[0].lstrip(_MARKS)
        words[-1] = words[-1].rstrip(_MARKS)
    return tuple(w for w in words if w)


def _has_run(words: tuple[str, ...], run: tuple[str, ...]) -> bool:
    n = len(run)
    return any(words[i : i + n] == run for i in range(len(words) - n + 1))


def around(quote: str, page_text: str) -> list[list[str]]:
    """The non-blank lines from three above to three below each place the quote stands."""
    lines = [line for line in page_text.splitlines() if line.strip()]
    flat = [normalise(line) for line in lines]
    needle = normalise(quote)
    found = []
    for start in range(len(lines)):
        joined = ""
        for end in range(start, len(lines)):
            joined = f"{joined} {flat[end]}".strip()
            if needle in joined:
                # Not when the quote only begins on a later line.
                if needle not in " ".join(flat[start + 1 : end + 1]):
                    found.append(lines[max(0, start - NEAR_LINES) : end + 1 + NEAR_LINES])
                break
            if len(joined) > len(needle) + len(flat[start]):
                break
    return found


def near(text: str, quote: str, page_text: str) -> bool:
    """Whether ``text`` is printed in the quote, or in at most four whole cells on lines of
    their own (or parts of one between commas), in order, within three lines of it."""
    wanted = _clean(text)
    if not wanted:
        return False
    if _has_run(tuple(w.strip(_MARKS) for w in _clean(quote)), wanted):
        return True

    def rest(cells: list[set[tuple[str, ...]]], words: tuple[str, ...], pieces: int) -> bool:
        if not words:
            return True
        return pieces > 0 and any(
            rest(cells[i + 1 :], words[len(cell) :], pieces - 1)
            for i, line in enumerate(cells)
            for cell in line
            if cell and words[: len(cell)] == cell
        )

    return any(
        rest([{_clean(c) for r in (CELL_RE, _PART_RE) for c in r.split(line.strip())}
              for line in window], wanted, NEAR_PIECES)
        for window in around(quote, page_text)
    )  # fmt: skip
