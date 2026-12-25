"""Whether a rule says what its lines say. Deterministic, no model.

A number that is printed (stated.py) may still count something else: the golf rounds of the
same sentence, the international visits, a date. ``counts_printed`` finds the counts that
belong to the rule's kind and period. ``doubts`` names what else the document says that the
rule does not: a spend condition, another period, an end, only add-on cards, another card.
What a rule fails here is never published without the owner."""

from __future__ import annotations

import re
import unicodedata
from collections.abc import Callable, Collection, Iterable, Mapping, Sequence
from dataclasses import dataclass
from decimal import Decimal
from functools import lru_cache
from typing import Any

from scraper.discover.names import contains_words, fold, name_key

NUMBER_WORDS = {
    word: n
    for n, word in enumerate(
        (
            "zero",
            "one",
            "two",
            "three",
            "four",
            "five",
            "six",
            "seven",
            "eight",
            "nine",
            "ten",
            "eleven",
            "twelve",
            "thirteen",
            "fourteen",
            "fifteen",
            "sixteen",
            "seventeen",
            "eighteen",
            "nineteen",
            "twenty",
        )
    )
} | {"once": 1, "single": 1, "twice": 2, "thrice": 3}

_MONTH = r"(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*"
# Numbers that count nothing: dates, times, terminals, footnotes, list numbers.
_NO_COUNT_RE = re.compile(
    rf"\b\d{{1,2}}(?:st|nd|rd|th)?\s+(?:of\s+)?{_MONTH}\b(?:,?\s*'?\d{{2,4}}\b)?"
    rf"|\b{_MONTH}\.?\s+\d{{1,4}}(?:st|nd|rd|th)?\b(?:,?\s*\d{{4}}\b)?"
    r"|\b\d{1,4}[./-]\d{1,2}[./-]\d{2,4}\b|\b(?:19|20)\d\d(?:-\d\d)?\b|\b24\s?[x/]\s?7\b"
    r"|\b(?:terminals?|t|note|clause|section|step|page|annexure|table)[\s.-]*\d+[a-z]?\b"
    r"|\b\d+(?:st|nd|rd|th)\b|[*#†‡^]\s?\d+|^\s*\(?\d{1,2}[.)]\s"
)
_FOREIGN = (
    r"(?:us\s?\$|[$€£¥]|\b(?:usd|eur|gbp|aed|sgd|aud|cad|jpy|chf|thb|dollars?|euros?|pounds?"
    r"|dirhams?|yen|francs?|baht)\b)"
)
_FIGURE = r"\d+(?:,\d+)*(?:\.\d+)?(?:\s*(?:k|lakhs?|lacs?|crores?|cr|million|mn|thousand)\b)?"
_FOREIGN_RE = re.compile(rf"{_FOREIGN}\s*{_FIGURE}|{_FIGURE}\s*(?:us\s+)?{_FOREIGN}")
_RUPEES_RE = re.compile(
    rf"(?:₹|\b(?:rs|inr|rupees?)\b\.?)\s*{_FIGURE}(?:\s*/-)?"
    rf"|{_FIGURE}\s*(?:/-|₹|(?:rs|inr|rupees?)\b)|\b\d+(?:,\d+)+\b"
    r"|\b\d+(?:\.\d+)?\s*(?:k|lakhs?|lacs?|crores?|cr)\b"
)
_NOT_USES = (
    r"(?!\s*(?:%|per\s?cent|x\b)|[\s-]*(?:(?!(?:a|an|per|every|each|in|the|this|any)\b)\w+\s+)?"
    r"(?:points?|days?|months?|years?|hours?|hrs?"
    r"|minutes?|mins?|weeks?|nights?|am|pm|km)\b)"
)
_COUNT_RE = re.compile(
    rf"(?<![\w.,/-])(?P<digits>\d+)(?![\d,.]*\d)(?![a-z]){_NOT_USES}"
    rf"|\b(?P<word>{'|'.join(NUMBER_WORDS)})\b(?!\s+of\s+(?:the|our)\b){_NOT_USES}"
    r"|\b(?P<article>an?)\s+(?!(?:month|quarter|year|week|day)\b)(?:[a-z-]+\s+){0,3}?"
    r"(?:visits?|access|rounds?|lessons?|sessions?|services?|transfers?|tickets?|games?|uses?)\b"
)

# --- which benefit a piece of a line is about ------------------------------------------

_KINDS = {
    "domestic": r"\bdom(?:estic)?\b",
    "international": r"\bint(?:ernationa|')?l?\b|\boverseas\b|\babroad\b",
    "lounge": r"\blounges?\b",
    "rail": r"\brail\w*",
    "guest": r"\bguests?\b|\bcompanions?\b|\baccompan\w+",
    "round": r"\brounds?\b|\bgames?\b|\bgreen fees?\b",
    "lesson": r"\blessons?\b|\bcoaching\b",
    "meet": r"\bmeet\b|\bgreet\b",
    "transfer": r"\btransfers?\b|\bpick-?\s?ups?\b|\blimousines?\b|\bchauffeur\w*",
    "spa": r"\bspas?\b|\bmassages?\b",
    "movie": r"\bmovies?\b|\bcinemas?\b",
    "dining": r"\bdining\b|\brestaurants?\b|\bmeals?\b",
    "voucher": r"\bvouchers?\b",
}
_KINDS_RE = {k: re.compile(v) for k, v in _KINDS.items()}
_OWN = {
    "domestic_airport_lounge": {"domestic"},
    "international_airport_lounge": {"international"},
    "airport_lounge": {"domestic", "international"},
    "railway_lounge": {"rail"},
    "lounge_guest_visit": {"guest"},
    "golf_round": {"round"},
    "golf_lesson": {"lesson"},
    "meet_and_greet": {"meet"},
    "airport_transfer": {"transfer"},
    "spa_visit": {"spa"},
    "movie_offer": {"movie"},
    "dining_offer": {"dining"},
}
COUNTED = frozenset(_OWN) - {"movie_offer", "dining_offer"}
_LOUNGE_KINDS = {t for t in _OWN if "lounge" in t}
_GAMES = {"golf_round": "lesson", "golf_lesson": "round"}

_CUT_RE = re.compile(
    r"\s*(?:[,;|•+]|\.\s|\)|\b(?:and|or|plus|while|but)\b|&|(?<=[a-z])/|\s[-\u2013\u2014]\s(?=[a-z]))\s*"
    r"|\s*\((?=\s*(?:max\w*|up\s?to|limit\w*|capped|at\s+most|not\s+more)?\W*(?:of\s+)?\d)"
)
_GATE_TAIL_RE = re.compile(r"\b(?:on|with|for|upon|after|if|when|by)?\s*(?:\w+\s+){0,2}spen[dt]\w*")

# --- periods ---------------------------------------------------------------------------

_BEFORE = r"(?:previous|preceding|prior|last|past|earlier|immediately\s+preceding)"
_N = rf"(?:\d+|{'|'.join(NUMBER_WORDS)})"
_BEFORE_RE = re.compile(rf"\b{_BEFORE}\b")
_NEXT_RE = re.compile(r"\b(?:next|following|subsequent|succeeding)\b")
_WINDOW_RE = re.compile(
    rf"\b{_BEFORE}\s+(?P<n>{_N}\s+)?(?:completed\s+)?(?:calendar\s+|statement\s+|billing\s+"
    r"|anniversary\s+|membership\s+|card\s+)?"
    r"(?P<unit>months?|quarters?|years?|cycles?|statements?)\b"
)
_UNITS = {
    "other": re.compile(
        rf"\bhalf[\s-]*year\w*|\bfinancial\s+year|\bfiscal\b|\bf\.?y\.?\b|\bbi-?\w+ly\b"
        rf"|\b(?!(?:3|three|12|twelve|1|one)\b){_N}\s+(?:calendar\s+)?months\b"
        rf"|\bweek(?:ly|s)?\b|\bapril\b[^.]{{0,12}}\bmarch\b|\blifetime\b"
    ),
    "quarter": re.compile(r"\bquarter(?:ly|s)?\b|\b(?:3|three)\s+(?:calendar\s+)?months\b|\bqtr\b"),
    "month": re.compile(r"\bmonth(?:ly)?\b|\bp\.?m\.?(?=\W|$)|\b(?:statement|billing)\b"),
    "year": re.compile(
        r"\byear(?:ly)?\b|\bannual(?:ly)?\b|\bannum\b|\bp\.?a\.?(?=\W|$)|\banniversary\b"
        r"|\b(?:12|twelve)\s+months\b"
    ),
}
UNIT_OF = {
    "calendar_month": "month",
    "statement_cycle": "month",
    "calendar_quarter": "quarter",
    "calendar_year": "year",
    "card_anniversary_year": "year",
}


@lru_cache(maxsize=20_000)
def plain(text: str) -> str:
    """Lower case, one space, and no superscript: NFKC would make "visits²" a 2."""
    kept = "".join(" " if unicodedata.decomposition(c).startswith("<super>") else c for c in text)
    return " ".join(unicodedata.normalize("NFKC", kept).casefold().split())


def periods(text: str) -> set[str]:
    """The periods a text counts by, without the one its spends are measured over."""
    text = _WINDOW_RE.sub(" ", text)
    found = {"other"} if _UNITS["other"].search(text) else set()
    text = _UNITS["other"].sub(" ", text)
    return found | {u for u in ("quarter", "month", "year") if _UNITS[u].search(text)}


@dataclass(frozen=True)
class _Count:
    n: int
    kinds: frozenset[str]  # what the piece it stands in is about
    periods: frozenset[str]
    each: bool


def _pieces(text: str) -> list[str]:
    """The parts of a line that each hold a count. One without joins the part before it, and
    at the start of a line the part after it."""
    out: list[str] = []
    head = ""
    end = 0
    cuts = [(m.start(), m.end(), m.group()) for m in _CUT_RE.finditer(text)]
    for start, stop, cut in [*cuts, (len(text), len(text), "")]:
        part = text[end:start]
        end = stop
        if _COUNT_RE.search(part):
            out.append(f"{head} {part}{cut}".strip())
            head = ""
        elif out and not (cut.strip() in ("|", "-", "\u2013") and _kinds(part)):
            out[-1] += f" {part}{cut}"
        else:
            head += f" {part}{cut}"
    if out and head:
        out[-1] += head
    return out


def _kinds(text: str) -> frozenset[str]:
    text = re.sub(r"\binternational\s+airports?\b", "airport", text)
    return frozenset(k for k, p in _KINDS_RE.items() if p.search(text))


def _uses(text: str) -> str:
    """The line without the figures that count no use: amounts and dates."""
    for pattern in (_NO_COUNT_RE, _FOREIGN_RE, _RUPEES_RE):
        text = pattern.sub(" ~ ", text)
    return text


def _counts(quote: str) -> list[_Count]:
    out: list[_Count] = []
    kinds: frozenset[str] = frozenset()
    for piece in _pieces(_uses(plain(quote))):
        # A part that names nothing goes on about the one before it: "2 a quarter".
        here = _kinds(piece)
        kinds = here if here - {"lounge"} else kinds | here
        when = frozenset(periods(_GATE_TAIL_RE.split(piece)[0]))
        for m in _COUNT_RE.finditer(piece):
            n = int(m["digits"]) if m["digits"] else NUMBER_WORDS.get(m["word"] or "", 1)
            out.append(_Count(n, kinds, when, bool(re.search(r"\beach\b|respectively", piece))))
    return out


def _about(kind: str | None, count: _Count, others: Sequence[_Count]) -> bool:
    own = _OWN.get(kind or "")
    if own is None:
        return True
    specific = count.kinds - {"lounge"}
    if kind == "airport_lounge":
        # "8 domestic and 4 international" is two counts, not one for both.
        zones = specific & own
        apart = len(zones) == 1 and any(len(o.kinds & own) == 1 and o.kinds & own != zones
                                        for o in others)  # fmt: skip
        return not (specific - own) and not apart
    if own == {"domestic"} or own == {"international"}:
        both = {"domestic", "international"} <= specific
        if both and not count.each:
            return False  # one count for both
    if kind in _GAMES:
        return _GAMES[kind] not in specific or bool(own & specific)
    if kind not in _LOUNGE_KINDS and "lounge" in count.kinds and not own & specific:
        return False
    return not specific or bool(own & specific)


def counts_printed(
    n: int, quotes: Iterable[str], kind: str | None = None, period: str | None = None
) -> bool:
    """Whether a quote gives this many uses, of this kind and in this period."""
    unit = UNIT_OF.get(period or "")
    for quote in quotes:
        counts = _counts(quote)
        for c in counts:
            if c.n != n or not _about(kind, c, counts):
                continue
            if unit is None or not c.periods or unit in c.periods:
                return True
    return False


def months_printed(n: int, quotes: Iterable[str]) -> bool:
    """Whether a quote measures spends over the previous n months."""
    for quote in quotes:
        for m in _WINDOW_RE.finditer(plain(quote)):
            if m["unit"].startswith("month") and _number(m["n"]) == n:
                return True
    return False


def _number(text: str | None) -> int:
    text = (text or "1").strip()
    return int(text) if text.isdigit() else NUMBER_WORDS.get(text, 0)


def rupee_text(quote: str) -> str:
    """The quote without amounts of another currency and figures that are no money; a bare
    number beside another currency is of no clear currency."""
    text = _NO_COUNT_RE.sub(" ", plain(quote))
    if re.search(_FOREIGN, text):
        return " ; ".join(_RUPEES_RE.findall(_FOREIGN_RE.sub(" ; ", text)))
    return re.sub(rf"(?<![\w.]){_FIGURE}(?=\s+(?:\w+\s+)?(?:points?|miles|visits?|days?)\b)",
                  lambda m: m.group() if _marked(text, m.start()) else " ; ", text)  # fmt: skip


def _marked(text: str, at: int) -> bool:
    return bool(re.search(r"(?:₹|\b(?:rs|inr|rupees?)\b\.?)\s*$", text[:at]))


def number_words(text: str) -> set[Decimal]:
    """The numbers above one that a text gives in words: "Six visits"."""
    return {
        Decimal(NUMBER_WORDS[w])
        for w in re.findall(r"[a-z]+", plain(text))
        if NUMBER_WORDS.get(w, 0) > 1
    }


# --- what the document says and the rule does not ----------------------------------------

_SPEND_RE = re.compile(r"\bspen(?:d|ds|ding|dings|t)\b")
_NO_SPEND_RE = re.compile(r"\b(?:no|without|irrespective\s+of|regardless\s+of)\b[^.;]{0,30}\bspend")
_ENDED_RE = re.compile(
    r"\bdiscontinued\b|(?<!cash )\bwithdrawn\b|\bno\s+longer\b|\bceased\b|\bcease\s+to\b"
    r"|\b(?:has|have|will|shall)\s+(?:been\s+|be\s+)?(?:stop|stopped|removed)\b"
    r"|\b(?:not|nor)\s+(?:available|applicable|valid|offered|provided|extended)\s+"
    r"(?:on|for|to|with|under)\s+(?:this|the)\s+(?:\w+\s+){0,2}(?:card|variant|product)s?\b"
)
_ADD_ON_RE = re.compile(r"\b(?:add-?\s?on|supplementary|additional)\s+(?:\w+\s+)?card")
_PRIMARY_RE = re.compile(r"\bprimary\b|\bprincipal\b|\bmain\s+card|\bboth\b|\ball\s+card")
_LOUNGE_RE = re.compile(r"\blounges?\b")
_KIND_WORDS = {
    "golf_round": r"\bgolf\b", "golf_lesson": r"\bgolf\b", "meet_and_greet": r"\bgreet\b",
    "airport_transfer": _KINDS["transfer"], "spa_visit": _KINDS["spa"],
}  # fmt: skip


def _gated(line: str) -> bool:
    return bool(_SPEND_RE.search(line) and _RUPEES_RE.search(line)) and not _NO_SPEND_RE.search(
        line
    )


def _joined(lines: Sequence[str]) -> Iterable[tuple[int, str]]:
    """Each line, with the one it runs on into."""
    for i, line in enumerate(lines):
        nxt = lines[i + 1] if i + 1 < len(lines) else ""
        runs_on = nxt[:1].islower() and not line.rstrip().endswith((".", ":", ";"))
        yield i, plain(f"{line} {nxt}" if runs_on else line)


def doubts(
    rule: Mapping[str, Any],
    quotes: Sequence[str],
    near: Sequence[str],
    lines: Sequence[str],
    *,
    ended: bool,
    others_line: Callable[[int], bool] | None = None,
) -> list[str]:
    """The printed words (or "period", "year") of each condition the rule leaves out or
    states otherwise. ``near``: the lines around its quote; ``lines``: the document's;
    ``ended``: the fact has a last day; ``others_line``: whether line i is another card's."""
    out: list[str] = []
    said = [plain(q) for q in quotes]
    kind = str(rule.get("benefit_type"))
    gate = rule.get("spend_gate")

    def elsewhere(told: Callable[[str], bool]) -> list[str]:
        """The first line of the document that tells it of this kind of benefit."""
        if kind not in COUNTED:
            return []
        word = _LOUNGE_RE if kind in _LOUNGE_KINDS else re.compile(_KIND_WORDS[kind])
        for i, line in _joined(lines):
            which = _kinds(line) & {"domestic", "international", "rail", "guest"}
            if (
                word.search(line)
                and told(line)
                and not (kind in _LOUNGE_KINDS and which and not which & _OWN[kind])
                and not (others_line and others_line(i))
            ):
                return [lines[i]]
        return []

    if not ended:
        found = [q for q, s in zip(quotes, said, strict=True) if _ENDED_RE.search(s)]
        out += found or elsewhere(lambda line: bool(_ENDED_RE.search(line)))
    if (
        kind != "lounge_guest_visit"
        and any(_ADD_ON_RE.search(s) for s in said)
        and not any(_PRIMARY_RE.search(s) for s in said)
        and rule.get("quota") is not None
    ):
        out += [q for q, s in zip(quotes, said, strict=True) if _ADD_ON_RE.search(s)]

    if rule.get("quota") is not None:
        out += _period_doubts(rule, said, [plain(x) for x in near], [plain(x) for x in lines])
    if gate:
        out += _gate_doubts(rule, gate, quotes, said)
    elif kind in COUNTED:
        out += [q for q, s in zip(quotes, said, strict=True) if _gated(s)] or elsewhere(_gated)
    return list(dict.fromkeys(out))


def _period_doubts(
    rule: Mapping[str, Any], said: list[str], near: list[str], lines: list[str]
) -> list[str]:
    period = rule.get("period")
    unit = UNIT_OF.get(period or "")
    if unit is None:
        return []
    texts = [_GATE_TAIL_RE.split(s)[0] for s in said]
    named = set().union(*(periods(t) for t in texts)) or set().union(*(periods(s) for s in said))
    if not named:
        named = set().union(*(periods(n) for n in near)) if near else set()
    if unit not in named:
        return ["period"]
    return ["year"] if unit == "year" and _which_year(said, lines) != {period} else []


# A year of a benefit runs from January or from the card's own start; "4 a year" says neither.
_YEARS = {
    "calendar_year": re.compile(r"\bcalendar\s+year|\bjan(?:uary)?\b[^.\n]{0,20}\bdec(?:ember)?\b"),
    "card_anniversary_year": re.compile(
        r"\banniversary|\b(?:member(?:ship)?|card(?:holder|\s*member)?(?:ship)?|subscription)\s+year"
        r"|\b(?:year|12\s+months|365\s+days)\s+(?:from|of|after|since)\s+(?:the\s+)?(?:date\s+of\s+)?"
        r"(?:card\s+)?(?:issu|activat|open|set-?up|member)"
    ),
}


def _which_year(said: Iterable[str], lines: Iterable[str]) -> set[str]:
    """The years the quotes name, or else the document."""

    def named(texts: Iterable[str]) -> set[str]:
        whole = " \n ".join(texts)
        return {y for y, p in _YEARS.items() if p.search(whole)}

    return named(said) or named(lines)


def _gate_doubts(
    rule: Mapping[str, Any], gate: Mapping[str, Any], quotes: Sequence[str], said: Sequence[str]
) -> list[str]:
    """Whether the spends are measured over the time the words say."""
    over = gate["measured_over"]
    windows = [m for s in said for m in _WINDOW_RE.finditer(s)]
    where = next((q for q, s in zip(quotes, said, strict=True) if _WINDOW_RE.search(s)), None)
    if over == "previous_months":
        return []  # missing_numbers reads its months
    if over == "current_period":
        return [where] if where and not any(_NEXT_RE.search(s) for s in said) else []
    unit = UNIT_OF.get(rule.get("period") or "")
    if windows:
        same = any(
            _number(m["n"]) == 1
            and (m["unit"].rstrip("s") == unit
                 or (unit == "month" and m["unit"].startswith(("cycle", "statement"))))
            for m in windows
        )  # fmt: skip
        return [] if same or unit is None else [where or quotes[0]]
    if any(_BEFORE_RE.search(s) or _NEXT_RE.search(s) for s in said):
        return []
    return [next((q for q, s in zip(quotes, said, strict=True) if _gated(s)), quotes[0])]


# --- whose line it is --------------------------------------------------------------------


@dataclass(frozen=True)
class CardName:
    id: str
    name: str
    issuer_names: tuple[str, ...]


@lru_cache(maxsize=64)
def _names(cards: frozenset[CardName]) -> list[tuple[str, frozenset[str], bool]]:
    """Each folded name and telling part of one, with its cards, the longest first."""
    out: dict[tuple[str, bool], set[str]] = {}
    for c in cards:
        out.setdefault((fold(c.name), True), set()).add(c.id)
        out.setdefault((name_key(c.name, c.issuer_names), False), set()).add(c.id)
    rows = [(words, frozenset(ids), whole) for (words, whole), ids in out.items()]
    return sorted(rows, key=lambda r: (-len(r[0]), not r[2], r[0]))


def cards_named(text: str, cards: Collection[CardName]) -> set[str]:
    """The cards a line names: by the whole name, or by its telling words as a label ("Aurora:
    2 visits") or before "card". The longer of two names counts: "Aurora Plus" is not "Aurora"."""
    left = f" {fold(text)} "
    label = fold(re.split(r"[:|\u2013\u2014]| - ", text, maxsplit=1)[0])
    found: set[str] = set()
    for words, ids, whole in _names(frozenset(cards)):
        if not words or not contains_words(left.strip(), words):
            continue
        labelled = {label} & {
            words,
            *(f"{words} {w}" for w in ("card", "credit card", "debit card")),
        }
        if (whole and len(words.split()) > 1) or labelled or re.search(
            rf" {re.escape(words)} (?:(?:credit|debit) )?cards? ", left
        ):  # fmt: skip
            found |= ids
        left = left.replace(f" {words} ", " ~ ")
    return found


def owners_of_lines(lines: Sequence[str], cards: Collection[CardName]) -> list[set[str]]:
    """For each line the cards its text or the last heading above it names; empty: none yet.
    Names on lines that follow each other are one heading ("Aurora", "Borealis")."""
    out: list[set[str]] = []
    current: set[str] = set()
    last = -2
    for i, line in enumerate(lines):
        named = cards_named(line, cards)
        if named:
            current = current | named if last == i - 1 else named
            last = i
        out.append(current)
    return out
