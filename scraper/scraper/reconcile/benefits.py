"""When two facts say the same thing, and when two rule series are one benefit.

``engine_value`` strips what the benefits engine and the lounge merge never read,
so two sources that word one benefit differently do not count as disagreeing.

``same_benefit`` compares two rule series of one product. The model names a series,
so one benefit can arrive under two ids, and the phone's engine would then count it
twice. The rules are in server-interfaces.md 4.4 ("Same benefit, two series").
"""

from __future__ import annotations

import re
from collections.abc import Mapping
from typing import Any, Literal, Protocol

# Shown to the user, never computed with. For a lounge listing the entity id already
# carries the normalised name, terminal and zone, so their spelling is wording too.
WORDING_FIELDS: dict[str, tuple[str, ...]] = {
    "benefit_rule": ("title", "reward_description"),
    "lounge_listing": ("name", "terminal", "city"),
}
UNORDERED_FIELDS = ("eligible_categories", "eligible_merchants", "excluded_categories")

# Slug words that say nothing about which benefit it is.
GENERIC_WORDS = frozenset(
    {"spend", "reward", "benefit", "offer", "program", "programme", "the", "on", "and", "for", "of"}
)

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
    return out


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


def same_benefit(a: RuleFact, b: RuleFact) -> Match | None:
    """How likely two rule facts of different series are one benefit.

    "duplicate": certain enough to take a published one back. "possible": enough to
    ask the owner before publishing. None: different benefits, or the same series.
    """
    x, y = a.value, b.value
    if a.entity_id == b.entity_id or not isinstance(x, Mapping) or not isinstance(y, Mapping):
        return None
    if any(x.get(k) != y.get(k) for k in ("product_id", "benefit_type")):
        return None
    if x.get("quota") is not None and y.get("quota") is not None:
        return "duplicate"  # catalog-schema.md 3, rule 4: one quota series per product and type

    scope_x, scope_y = _scope(x), _scope(y)
    equal_scope = scope_x == scope_y
    overlap = equal_scope or bool(scope_x & scope_y)
    equal_numbers = _numbers(x) == _numbers(y)
    same_document = a.citation_document_sha256 == b.citation_document_sha256
    product = str(x.get("product_id"))

    if slug_words(a.entity_id, product) == slug_words(b.entity_id, product):
        # One document that gives two numbers is describing two benefits; and two
        # rules about unrelated spend may merely share a name.
        unrelated = bool(scope_x and scope_y) and not overlap
        if (same_document and not equal_numbers) or unrelated:
            return "possible"
        return "duplicate"
    if not overlap or not _numbers(x) or not _numbers(y):
        return None
    if x.get("earn") and y.get("earn"):
        if equal_numbers and equal_scope and x["upi_spend_counts"] == y["upi_spend_counts"]:
            return "duplicate"
        return "possible" if equal_numbers or not same_document else None
    if equal_numbers:  # two rewards can share one threshold, so never "duplicate"
        return "possible"
    if x.get("benefit_type") == "fee_waiver" and not same_document:
        return "possible"
    return None
