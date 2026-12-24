"""When two facts say the same thing, and when two rule series are one benefit.

``engine_value`` strips what the benefits engine and the lounge merge never read,
so two sources that word one benefit differently do not count as disagreeing. A rule
with neither ``earn`` nor ``quota`` states its reward only in words, so the numbers in
those words stay in.

``same_benefit`` compares two rule series of one product. The model names a series,
so one benefit can arrive under two ids, and the phone's engine would then count it
twice. The rules are in server-interfaces.md 4.4 ("Same benefit, two series").
"""

from __future__ import annotations

import re
import unicodedata
from collections.abc import Mapping
from decimal import Decimal
from typing import Any, Literal, Protocol

# Shown to the user, never computed with (but see ``stated_numbers``). For a lounge
# listing the entity id already carries the normalised name, terminal and zone, so
# their spelling is wording too.
WORDING_FIELDS: dict[str, tuple[str, ...]] = {
    "benefit_rule": ("title", "reward_description"),
    "lounge_listing": ("name", "terminal", "city"),
}
UNORDERED_FIELDS = ("eligible_categories", "eligible_merchants", "excluded_categories")

# Slug words that say nothing about which benefit it is.
GENERIC_WORDS = frozenset(
    {"spend", "reward", "benefit", "offer", "program", "programme", "the", "on", "and", "for", "of"}
)

_MULTIPLIERS = {
    **dict.fromkeys(("k", "thousand"), 1_000),
    **dict.fromkeys(("l", "lac", "lacs", "lakh", "lakhs"), 100_000),
    **dict.fromkeys(("mn", "million"), 1_000_000),
    **dict.fromkeys(("cr", "crore", "crores"), 10_000_000),
}
_RUPEE = r"₹|\b(?:rs|inr|rupees?)\b\.?"
_NUMBER_RE = re.compile(
    rf"(?P<before>{_RUPEE}|\$|\busd\b)?\s*"
    r"(?P<digits>\d+(?:,\d+)*(?:\.\d+)?)"
    rf"(?:\s*(?P<times>{'|'.join(sorted(_MULTIPLIERS, key=len, reverse=True))})\b)?"
    rf"(?:\s*(?P<after>%|per\s?cent\b|pct\b|/-|(?:{_RUPEE}|usd\b)(?!\s*\d)))?"
)

# The catalog has no field for "abroad only", so only a rule's name can say it.
_ABROAD_RE = re.compile(r"international|overseas|foreign|forex|abroad")

Match = Literal["duplicate", "possible"]


class RuleFact(Protocol):
    @property
    def entity_id(self) -> str: ...
    @property
    def value(self) -> Any: ...
    @property
    def citation_document_sha256(self) -> str: ...


def engine_value(entity_type: str, value: Any) -> Any:
    """The part of a fact's value that decides anything."""
    wording = WORDING_FIELDS.get(entity_type)
    if wording is None or not isinstance(value, Mapping):
        return value
    out = {k: v for k, v in value.items() if k not in wording}
    for key in UNORDERED_FIELDS:
        if isinstance(out.get(key), list):
            out[key] = sorted(out[key], key=str)
    if entity_type == "benefit_rule" and value.get("earn") is None and value.get("quota") is None:
        out["stated_numbers"] = stated_numbers(value.get("title"), value.get("reward_description"))
    return out


def stated_numbers(*texts: str | None) -> frozenset[tuple[str, Decimal]]:
    """The numbers a text gives, each with its unit: "inr", "usd", "%" or "" (none).

    "Rs 1.5 lakh", "₹1,50,000" and "150000 rupees" are one number."""
    found = set()
    for text in texts:
        folded = unicodedata.normalize("NFKC", text or "").casefold()
        # "Rs500" has no word boundary after "Rs".
        folded = re.sub(r"\b(rs|inr|usd)(?=\d)", r"\1 ", folded)
        for m in _NUMBER_RE.finditer(folded):
            marks = (m["before"] or "", m["after"] or "")
            if marks[1].startswith(("%", "p")):
                unit = "%"
            elif "$" in marks or "usd" in marks:
                unit = "usd"
            else:
                unit = "inr" if any(marks) else ""
            amount = Decimal(m["digits"].replace(",", "")) * _MULTIPLIERS.get(m["times"], 1)
            found.add((unit, amount))
    return frozenset(found)


def slug_words(series: str, product_id: str) -> frozenset[str]:
    """The telling words of a series slug: singular, without the generic ones."""
    slug = series.removeprefix(product_id).lstrip(".")
    words = {
        w[:-1] if len(w) > 3 and w.endswith("s") and not w.endswith("ss") else w
        for w in re.split(r"[^a-z0-9]+", slug)
        if w
    }
    return frozenset(words - GENERIC_WORDS or words)


def _scope(rule: Mapping[str, Any]) -> frozenset[tuple[str, str]]:
    """What spend the rule is about; empty means all spend."""
    return frozenset(
        (key, item)
        for key in ("eligible_categories", "eligible_merchants")
        for item in rule.get(key) or ()
    )


def _numbers(rule: Mapping[str, Any]) -> tuple[Any, ...]:
    earn, gate = rule.get("earn"), rule.get("spend_gate")
    if earn:
        return ("earn", *sorted(earn.items()))
    if gate:
        return ("gate", gate["threshold_paise"], rule.get("period"))
    return ()


def _abroad(rule: RuleFact) -> bool:
    return bool(_ABROAD_RE.search(f"{rule.entity_id} {rule.value.get('title')}".casefold()))


def quota_clash(a: RuleFact, b: RuleFact) -> bool:
    """Two quota series of one product and type: the catalog allows one at a time
    (catalog-schema.md 3, rule 4), so publishing both would fail the snapshot."""
    x, y = a.value, b.value
    return (
        a.entity_id != b.entity_id
        and isinstance(x, Mapping)
        and isinstance(y, Mapping)
        and all(x.get(k) == y.get(k) for k in ("product_id", "benefit_type"))
        and x.get("quota") is not None
        and y.get("quota") is not None
    )


def same_benefit(a: RuleFact, b: RuleFact) -> Match | None:
    """How likely two rule facts of different series are one benefit.

    "duplicate": certain enough to take a published one back, so everything the engine
    computes with is equal. "possible": enough to ask the owner before publishing.
    None: different benefits, or the same series.
    """
    x, y = a.value, b.value
    if a.entity_id == b.entity_id or not isinstance(x, Mapping) or not isinstance(y, Mapping):
        return None
    if any(x.get(k) != y.get(k) for k in ("product_id", "benefit_type")):
        return None
    same_engine_value = engine_value("benefit_rule", x) == engine_value("benefit_rule", y)
    same_value = same_engine_value and _abroad(a) == _abroad(b)
    product = str(x.get("product_id"))
    same_name = slug_words(a.entity_id, product) == slug_words(b.entity_id, product)
    if same_name or quota_clash(a, b):
        return "duplicate" if same_value else "possible"

    scope_x, scope_y = _scope(x), _scope(y)
    overlap = scope_x == scope_y or bool(scope_x & scope_y)
    if not overlap or not _numbers(x) or not _numbers(y):
        return None
    equal_numbers = _numbers(x) == _numbers(y)
    same_document = a.citation_document_sha256 == b.citation_document_sha256
    if x.get("earn") and y.get("earn"):
        if same_value:
            return "duplicate"
        return "possible" if equal_numbers or not same_document else None
    if equal_numbers:  # two rewards can share one threshold, so never "duplicate"
        return "possible"
    if x.get("benefit_type") == "fee_waiver" and not same_document:
        return "possible"
    return None
