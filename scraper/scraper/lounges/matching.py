"""Matching a lounge-list entry against known lounges.

Rules, all deterministic:

* Kind (airport / railway) and location code must be equal; otherwise it is another lounge.
* Two known terminals that differ, or two known zones that differ: another lounge.
* Names are compared as sets of "core" tokens (generic words such as "lounge" dropped,
  a few synonyms folded). Different digits, or a differing discriminating word such as
  "domestic" / "international" / "arrival", make them different lounges.
* Otherwise a score in [0, 1] (mean of a fuzzy token Jaccard and a character ratio).
  Score >= MATCH_THRESHOLD with the same terminal merges. A lower score down to
  REVIEW_THRESHOLD, a terminal known on one side only, or several candidates over the
  threshold are weak: the entry is left as a separate lounge and flagged for review.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from difflib import SequenceMatcher
from typing import Literal

MATCH_THRESHOLD = 0.88
REVIEW_THRESHOLD = 0.5
_TOKEN_FUZZ = 0.85  # two tokens count as the same word at this ratio (len >= 5 only)

GENERIC = frozenset(
    {"lounge", "the", "at", "by", "and", "of", "airport", "terminal", "railway", "station",
     "junction", "rail", "a"}
)  # fmt: skip
SYNONYMS = {
    "lounges": "lounge", "intl": "international", "int": "international", "dom": "domestic",
    "arrivals": "arrival", "departures": "departure", "executive": "executive",
    "stn": "station", "jn": "junction",
}  # fmt: skip
DISCRIMINATORS = frozenset(
    {"domestic", "international", "arrival", "departure", "transit", "business", "first",
     "economy", "family", "gold", "silver", "platinum", "black", "ac", "non"}
)  # fmt: skip


@dataclass(frozen=True)
class LoungeKey:
    """What identifies a lounge for matching purposes."""

    kind: str
    location_code: str
    terminal: str | None
    zone: str | None
    normalised_name: str


def core_tokens(normalised_name: str) -> tuple[str, ...]:
    toks = [SYNONYMS.get(t, t) for t in normalised_name.split()]
    core = [t for t in toks if t not in GENERIC]
    return tuple(core or toks)


def _same_word(a: str, b: str) -> bool:
    if a == b:
        return True
    if a.isdigit() or b.isdigit() or min(len(a), len(b)) < 5:
        return False
    return SequenceMatcher(None, a, b).ratio() >= _TOKEN_FUZZ


def name_similarity(a: str, b: str) -> float:
    """Similarity of two normalised names; 0.0 when a hard difference rules a merge out."""
    ta, tb = core_tokens(a), core_tokens(b)
    if sorted(ta) == sorted(tb):
        return 1.0
    sa, sb = set(ta), set(tb)
    if {t for t in sa if t.isdigit()} != {t for t in sb if t.isdigit()}:
        return 0.0
    if (sa ^ sb) & DISCRIMINATORS and not _fuzzy_covers(sa ^ sb):
        return 0.0
    # Greedy, order-independent alignment of tokens (sorted, so deterministic).
    left, right = sorted(sa), sorted(sb)
    used: set[int] = set()
    common = 0
    for x in left:
        for j, y in enumerate(right):
            if j not in used and _same_word(x, y):
                used.add(j)
                common += 1
                break
    union = len(left) + len(right) - common
    jaccard = common / union if union else 0.0
    ratio = SequenceMatcher(None, " ".join(sorted(ta)), " ".join(sorted(tb))).ratio()
    return round((jaccard + ratio) / 2, 4)


def _fuzzy_covers(diff: set[str]) -> bool:
    """True when every differing discriminator is only a spelling variant of another token."""
    for t in diff & DISCRIMINATORS:
        if not any(o != t and _same_word(t, o) for o in diff):
            return False
    return True


@dataclass(frozen=True)
class Candidate:
    """One scored lounge considered for a listing."""

    lounge_id: str
    score: float
    exact: bool  # same terminal and identical normalised name
    terminal_known_both: bool


@dataclass(frozen=True)
class Decision:
    outcome: Literal["match", "new", "review"]
    lounge_id: str | None = None  # set for match
    score: float = 0.0
    reason: str = ""
    candidates: tuple[Candidate, ...] = field(default_factory=tuple)  # review candidates


def compare(listing: LoungeKey, lounge: LoungeKey, names: tuple[str, ...] = ()) -> Candidate | None:
    """Score `listing` against one lounge (and its alias names). None = clearly another lounge."""
    if listing.kind != lounge.kind or listing.location_code != lounge.location_code:
        return None
    if listing.zone and lounge.zone and listing.zone != lounge.zone:
        return None
    both = listing.terminal is not None and lounge.terminal is not None
    if both and listing.terminal != lounge.terminal:
        return None
    all_names = (lounge.normalised_name, *names)
    exact = both_or_neither(listing, lounge) and listing.normalised_name in all_names
    score = max(name_similarity(listing.normalised_name, n) for n in all_names)
    return Candidate("", score, exact, both)


def both_or_neither(a: LoungeKey, b: LoungeKey) -> bool:
    return a.terminal == b.terminal


def decide(scored: list[tuple[str, LoungeKey, Candidate]]) -> Decision:
    """Pick match / new / review from candidates already filtered by `compare`.

    `scored` holds (lounge_id, lounge key, candidate) for every non-None comparison.
    """
    exact = sorted(lid for lid, _, c in scored if c.exact)
    if len(exact) == 1:
        return Decision("match", exact[0], 1.0, "same code, terminal and normalised name")
    if len(exact) > 1:
        return _review(scored, "several lounges share this exact identity")
    strong = [(lid, c) for lid, _, c in scored if c.terminal_known_both_or_neither and c.score >= MATCH_THRESHOLD]  # noqa: E501
    if len(strong) == 1:
        lid, c = strong[0]
        return Decision("match", lid, c.score, "similar name, same terminal")
    if len(strong) > 1:
        return _review(scored, "several lounges match the name")
    weak = [c for _, _, c in scored if c.score >= REVIEW_THRESHOLD]
    if weak:
        unknown = any(not c.terminal_known_both_or_neither for c in weak)
        reason = "terminal unknown on one side" if unknown else "name only weakly similar"
        return _review(scored, reason)
    return Decision("new", reason="no candidate")


def _review(scored: list[tuple[str, LoungeKey, Candidate]], reason: str) -> Decision:
    cands = tuple(
        sorted(
            (
                Candidate(lid, c.score, c.exact, c.terminal_known_both)
                for lid, _, c in scored
                if c.score >= REVIEW_THRESHOLD
            ),
            key=lambda c: (-c.score, c.lounge_id),
        )
    )
    return Decision("review", None, cands[0].score if cands else 0.0, reason, cands)
