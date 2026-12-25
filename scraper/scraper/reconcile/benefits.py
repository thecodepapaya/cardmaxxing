"""When two facts say the same thing, and when two rule series are one benefit.

``engine_value`` strips what the benefits engine and the lounge merge never read,
so two sources that word one benefit differently do not count as disagreeing. A rule
with neither ``earn`` nor ``quota`` states its reward only in words, so the numbers in
those words stay in.

``same_benefit`` compares two rule series of one product. The model names a series,
so one benefit can arrive under two ids, and the phone's engine would then count it
twice. The rules are in server-interfaces.md 4.4 ("Same benefit, two series").

``not_a_benefit`` says why a rule gives the cardholder nothing (catalog-schema.md 3,
"What a rule must give"). Extract refuses such a rule and the snapshot leaves it out.
"""

from __future__ import annotations

import re
import unicodedata
from collections.abc import Mapping
from decimal import Decimal
from typing import Any, Literal, Protocol

# Shown to the user, never computed with (but see ``stated_numbers``). Merchant codes are
# too: extract has already put the categories they stand for in the lists. For a lounge
# listing the entity id already carries the normalised name, terminal and zone, so
# their spelling is wording too.
WORDING_FIELDS: dict[str, tuple[str, ...]] = {
    "benefit_rule": (
        "title",
        "reward_description",
        "mcc_include",
        "mcc_exclude",
        "mcc_quote",
        "mcc_categories",
        "more_quotes",
        "note",
    ),
    "card_product": (
        "mcc",
        "mcc_quote",
        "mcc_categories",
    ),  # of not_earned; no other value has them
    "lounge_listing": ("name", "place_text", "terminal", "city"),
}
UNORDERED_FIELDS = (
    "eligible_categories",
    "eligible_merchants",
    "excluded_categories",
    "categories",
)

# One count for both airport types, so never beside either of them; the types of which a card
# has one counted series at a time (catalog-schema.md 3, rule 4).
SPLIT_AIRPORT_TYPES = frozenset({"domestic_airport_lounge", "international_airport_lounge"})
LOUNGE_TYPES = (
    "domestic_airport_lounge",
    "international_airport_lounge",
    "airport_lounge",
    "railway_lounge",
    "lounge_guest_visit",
)
# Types that say in words what they give; movie and dining offers may be counted instead.
DESCRIBED_TYPES = frozenset(
    {"concierge", "membership", "insurance_cover", "movie_offer", "dining_offer"}
)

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

# A rule read before ``spend_region`` existed says "abroad only" in its name alone.
ABROAD_RE = re.compile(r"international|overseas|foreign|forex|abroad|outside india")

# "No reward points on rent", "CashPoints will not be earned on fuel", "not eligible for
# cashback". Only words about earning: "no forex markup" and "points never expire" are not.
_REWARD = r"(?:cash ?back|cash ?points?|reward ?points?|rewards?|points?|miles|coins)\b"
_NOT = r"(?:\b(?:not|never|cannot)|n['\u2019]t)\b"
_NO_REWARD_RE = re.compile(
    rf"\b(?:no|zero|nil)\s+(?:(?:bonus|extra|additional|accelerated|base|regular|\w*cash)\s+)*{_REWARD}"
    rf"|{_REWARD}[^.,;()]{{0,60}}{_NOT}[^.,;()]{{0,20}}"
    r"\b(?:earn|accru|award|given|provid|credited|eligible|applicable|offered|available)"
    rf"|{_NOT}\s+(?:be\s+)?(?:earn|accrue|get|receive|eligible\s+(?:for|to\s+earn))"
    rf"\s+(?:any\s+)?{_REWARD}"
    rf"|\b(?:excluded|ineligible|exempt)\s+(?:from|for)\s+(?:\w+\s+)?{_REWARD}"
)
_EXCLUDED_RE = re.compile(
    rf"\b(?:excluded|exclusions?|ineligible)\b|(?:{_NOT}|\b(?:no|nil)\b).*\b{_REWARD}"
)
_BONUS_REWARD_RE = re.compile(
    r"(?P<bonus>\b(?:accelerated|bonus|extra|additional|incremental|milestone|\d+x)\s+"
    rf"(?:[^\s.,;]+\s+){{0,2}}?)?\b{_REWARD}"
)
_CLAUSE_RE = re.compile(r"[.,;:()](?:\s+|$)|\s(?:and|but|while|though|although|however)\s")
# Words that name something given. Read only in clauses that are not an exclusion.
_GIFT_RE = re.compile(
    r"\b(?:waive[rd]?|waivers|complimentary|free|vouchers?|memberships?|discounts?|cover(?:age)?"
    r"|lounges?|concierge|refund(?:ed)?|returned|double|triple|twice|accelerated|bonus|extra"
    r"|transfer(?:red)?|convert(?:ed)?|redeem(?:ed)?|redemption|expir[ey]s?|validity)\b"
    r"|\d+(?:\.\d+)?\s?(?:%|x\b)|\b\d[\d,]*\s+(?:\w+\s+)?(?:points?|cash ?points?|miles|coins)\b"
)
_EARNS_RE = re.compile(
    rf"\b(?:earn\w*|get|enjoy|collect|accru\w*|awarded|given|credited)\b.*\b{_REWARD}"
    rf"|\b{_REWARD}.*\b(?:earned|accrued|awarded|given|credited)\b"
)
# A title of only these words names no reward: "Quarterly net-spend milestone".
_UNNAMED_RE = re.compile(
    r"a|an|the|of|on|for|in|to|and|with|your|our|card|cards|credit|debit|bank"
    r"|cardholder|milestone|milestones|spend|spends|spending|net|total|target"
    r"|threshold|monthly|quarterly|annual|annually|yearly|month|quarter|year"
    r"|anniversary|renewal|welcome|joining|gift|reward|rewards|bonus|benefit|benefits"
    r"|offer|offers|program|programme|special|exclusive|rs|inr|lakh|lakhs|lac|lacs"
    r"|crore|k"
)

Match = Literal["duplicate", "possible"]
NotABenefit = Literal["exclusion_only", "no_reward_stated", "no_rate_stated"]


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
    if entity_type == "benefit_rule" and value.get("earn") is None and not _counted(value):
        out["stated_numbers"] = stated_numbers(value.get("title"), value.get("reward_description"))
    return out


def _counted(rule: Mapping[str, Any]) -> bool:
    """Whether the rule gives a number of uses, or any number of them."""
    return rule.get("quota") is not None or bool(rule.get("unlimited"))


def one_count(a: str, b: str) -> bool:
    """Whether two lounge types share the count a voucher message is taken from."""
    return a == b or ("airport_lounge" in (a, b) and bool(SPLIT_AIRPORT_TYPES & {a, b}))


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


def _fold(text: str | None) -> str:
    return " ".join(unicodedata.normalize("NFKC", text or "").casefold().split())


def not_a_benefit(rule: Mapping[str, Any]) -> NotABenefit | None:
    """Why a rule gives the cardholder nothing, or None when it is a benefit.

    A rule with ``earn``, ``quota`` or ``unlimited`` gives that, a fee waiver gives what its
    type says, and a described type (concierge, insurance) what its description says. Any other rule gives only what its words say, so the words are what is read.
    Losing a real benefit is worse than keeping a line of filler, so a rule goes only when
    its words are known to give nothing:

    - ``exclusion_only``: they say what earns nothing ("No reward points on rent"), and no
      other clause names something given ("1% fuel surcharge waived, no points on fuel").
    - ``no_reward_stated``: no ``reward_description``, and a title that names no reward.
    - ``no_rate_stated``: an ungated "other" rule that says only that the card earns
      points or cashback, with no number.
    """
    if rule.get("earn") is not None or _counted(rule):
        return None
    kind, gated = rule.get("benefit_type"), rule.get("spend_gate") is not None
    if kind == "fee_waiver" or (kind in DESCRIBED_TYPES and _fold(rule.get("reward_description"))):
        return None
    title, reward = _fold(rule.get("title")), _fold(rule.get("reward_description"))
    clauses = [c for text in (title, reward) for c in _CLAUSE_RE.split(text) if c]
    gives = any(_GIFT_RE.search(c) for c in clauses if not _NO_REWARD_RE.search(c))
    if _NO_REWARD_RE.search(title) and not gives:
        return "exclusion_only"
    if not reward:
        if not _names_nothing(title, rule):
            return None
        return "exclusion_only" if _only_excludes(rule) else "no_reward_stated"
    if kind != "other" or gated or gives:
        return None
    # What stands before the exclusion counts, unless it only lists spend ("Rent, fuel, tax
    # payments earn no points").
    parts = re.split(r"[.,;:()](?:\s+|$)", reward)
    at = next((i for i, part in enumerate(parts) if _NO_REWARD_RE.search(part)), None)
    if at is not None and all(len(part.split()) <= 2 for part in parts[:at]):
        return "exclusion_only"
    if stated_numbers(title, reward):
        return None
    if _only_excludes(rule) and _EXCLUDED_RE.search(f"{title} {reward}"):
        return "exclusion_only"
    if any(_EARNS_RE.search(part) and not _NO_REWARD_RE.search(part) for part in parts):
        return "no_rate_stated"
    return None


def only_bonus_rewards(text: str) -> bool:
    """Whether every reward a text speaks of is one on top of the card's own: "No
    accelerated points on rent" does not say that rent earns nothing."""
    found = list(_BONUS_REWARD_RE.finditer(_fold(text)))
    return bool(found) and all(m["bonus"] for m in found)


def _names_nothing(title: str, rule: Mapping[str, Any]) -> bool:
    excluded = {w for c in rule.get("excluded_categories") or () for w in c.split("_")}
    words = set(re.findall(r"[^\W\d_]+", title)) - excluded
    return all(_UNNAMED_RE.fullmatch(w) for w in words)


def _only_excludes(rule: Mapping[str, Any]) -> bool:
    excludes = rule.get("excluded_categories") or rule.get("mcc_exclude")
    return bool(excludes) and not rule.get("mcc_include") and not _scope(rule)


def _canonical(rule: Mapping[str, Any], categories: frozenset[str]) -> dict[str, Any]:
    """The rule in the one form two documents' ways of stating it share.

    Cashback paid in points is a percentage when the rule's own words give that
    percentage: "1% CashBack" at 1 point per Rs 100 means a point is a rupee, and so is
    the cap. An eligible list that with the exclusions names every category is all spend."""
    out = dict(rule)
    earn, cap = rule.get("earn"), rule.get("cap")
    if rule.get("benefit_type") == "cashback" and earn and earn.get("unit") == "points":
        rate_bp, rest = divmod(earn["points"] * 1_000_000, earn["per_spend_paise"])
        words = stated_numbers(rule.get("title"), rule.get("reward_description"))
        if not rest and ("%", Decimal(rate_bp) / 100) in words:
            out["earn"] = {"unit": "paise", "rate_bp": rate_bp}
            out["cap"] = cap and {"amount": cap["amount"] * 100}
    eligible = set(rule.get("eligible_categories") or ())
    if (
        categories
        and eligible
        and eligible | set(rule.get("excluded_categories") or ()) >= categories
    ):
        out["eligible_categories"] = out["eligible_merchants"] = []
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


def _abroad(rule: RuleFact) -> bool:
    return bool(ABROAD_RE.search(f"{rule.entity_id} {rule.value.get('title')}".casefold()))


def quota_clash(a: RuleFact, b: RuleFact) -> bool:
    """Two counted lounge series of one product and type, or ``airport_lounge`` beside the
    domestic or international one: the catalog allows one at a time (catalog-schema.md 3,
    rule 4), so publishing both would fail the snapshot."""
    x, y = a.value, b.value
    if a.entity_id == b.entity_id or not isinstance(x, Mapping) or not isinstance(y, Mapping):
        return False
    types = (str(x.get("benefit_type")), str(y.get("benefit_type")))
    return (
        x.get("product_id") == y.get("product_id")
        and all(t in LOUNGE_TYPES for t in types)
        and one_count(*types)
        and _counted(x)
        and _counted(y)
    )


def same_benefit(
    a: RuleFact, b: RuleFact, categories: frozenset[str] = frozenset()
) -> Match | None:
    """How likely two rule facts of different series are one benefit.

    "duplicate": certain enough to take a published one back, so everything the engine
    computes with is equal. "possible": enough to ask the owner before publishing.
    None: different benefits, or the same series. ``categories``: every spend category id,
    to see that a list naming them all is no limit.
    """
    x, y = a.value, b.value
    if a.entity_id == b.entity_id or not isinstance(x, Mapping) or not isinstance(y, Mapping):
        return None
    if x.get("product_id") != y.get("product_id"):
        return None
    if x.get("benefit_type") != y.get("benefit_type"):
        return "possible" if quota_clash(a, b) else None
    x, y = _canonical(x, categories), _canonical(y, categories)
    same_engine_value = engine_value("benefit_rule", x) == engine_value("benefit_rule", y)
    described = x.get("benefit_type") in DESCRIBED_TYPES and not (_counted(x) or _counted(y))
    same_value = (
        same_engine_value
        and _abroad(a) == _abroad(b)
        # Accident cover and lost-card cover are told apart by their words alone.
        and (
            not described
            or _fold(x.get("reward_description")) == _fold(y.get("reward_description"))
        )
    )
    product = str(x.get("product_id"))
    same_name = slug_words(a.entity_id, product) == slug_words(b.entity_id, product)
    if same_name or quota_clash(a, b):
        return "duplicate" if same_value else "possible"

    scope_x, scope_y = _scope(x), _scope(y)
    overlap = scope_x == scope_y or bool(scope_x & scope_y)
    same_document = a.citation_document_sha256 == b.citation_document_sha256
    if _counted(x) or _counted(y) or described:
        if same_value:
            return "duplicate"
        # One document lists several; another one may word the same benefit its own way.
        if same_document or not overlap:
            return None
        if described and x.get("benefit_type") != "concierge":
            numbers = stated_numbers(x.get("reward_description"))
            same = numbers == stated_numbers(y.get("reward_description"))
            return "possible" if numbers and same else None
        return "possible"
    if not overlap or not _numbers(x) or not _numbers(y):
        return None
    equal_numbers = _numbers(x) == _numbers(y)
    if x.get("earn") and y.get("earn"):
        if same_value:
            return "duplicate"
        return "possible" if equal_numbers or not same_document else None
    if equal_numbers:  # two rewards can share one threshold, so never "duplicate"
        return "possible"
    if x.get("benefit_type") == "fee_waiver" and not same_document:
        return "possible"
    return None
