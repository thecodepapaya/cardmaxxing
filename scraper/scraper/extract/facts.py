"""Which facts the extract stage accepts, and how a model reply becomes one.

The complete v1 set is the table in server-interfaces.md 4.4; any other entity
type or field is dropped. Value shapes follow catalog.schema.json:

================  ================================  ==================  ===========================
entity_type       entity_id                         field               value
================  ================================  ==================  ===========================
issuer            issuers.id                        typical_grace_days  integer 0..60 or null
card_product      card_products.id                  fees                {joining_paise,
                                                                        annual_paise}
card_product      card_products.id                  not_earned          {categories, mcc}, optional
                                                                        mcc_quote
card_product      card_products.id                  forex_markup        {rate_bp}, without tax
benefit_rule      rule series (catalog id, <= 60)   rule                catalog benefit_rule without
                                                                        id, series, dates and
                                                                        citations; optional
                                                                        mcc_quote, more_quotes
lounge_programme  lounge_programmes.id              identity            {issuer_id, operator, name,
                                                                        label}
lounge_listing    <list>:<CODE>/<terminal>/<zone>:  listing             {name, place_text,
                  <norm name>                                           location_code, city,
                                                                        terminal, zone, kind}
card_programme    <card>:<list>:<rule series>       link                {rule_series, zones, except}
================  ================================  ==================  ===========================

The last three are made in lounge_lists.py, once every part of the document is read: which
list, card, place and rule is meant is decided by code from the words the model copied.

A fact that code cannot settle, or whose rule has a condition no field can state, is kept
with the reason on ExtractedFact.held and waits for the owner, like an unmapped category.

Spend categories (D86). A benefit_rule may only name spend_categories keys. A
key the model puts in eligible_categories or excluded_categories that is not
one is stripped from the value, and kept, with the document terms the model
reports in "unmapped_categories", on ExtractedFact.unmapped_categories. Such a
fact is never dropped and never auto-publishes: the stage records the terms in
status_reason ("unknown_category: ...") and reconcile sends it to review. The same
holds for the categories of not_earned.

Merchant category codes (D106) are kept as printed and mapped to categories here, in
the same step (mcc.py); a code that cannot be mapped is one more unmapped term. Code, never
the model, adds "mcc_categories" to such a value: {category: [codes]} for the categories
that only the codes gave.

A rule that gives the cardholder nothing, such as "No reward points on rent", is
invalid whatever categories it names (catalog-schema.md 3, "What a rule must give").
"""

from __future__ import annotations

import json
import re
from collections.abc import Callable, Mapping
from dataclasses import dataclass, field
from datetime import date, timedelta
from functools import cache
from typing import Any

from jsonschema import Draft202012Validator

from scraper.core.models import Citation, ExtractedFact
from scraper.extract.mcc import MccTable, map_codes, not_quoted, parse_items
from scraper.extract.stated import denied
from scraper.publish.validate import catalog_schema
from scraper.reconcile.benefits import DESCRIBED_TYPES, not_a_benefit, only_bonus_rewards

ID_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{0,79}$")
KEY_RE = re.compile(r"^[a-z][a-z0-9_]{0,63}$")
MERCHANT_RE = re.compile(r"^[a-z0-9][a-z0-9 _.&-]{0,63}$")
SERIES_MAX = 60
# What the phone reads into 32 bits (`pack/parts.py`), and more paise than any bank prints.
INT32_MAX = 2**31 - 1
PAISE_MAX = 10**15


def _schema_enum(name: str) -> tuple[str, ...]:
    return tuple(catalog_schema()["$defs"][name]["enum"])


BENEFIT_TYPES = _schema_enum("benefit_type")
PERIODS = _schema_enum("period_type")
DELIVERIES = _schema_enum("delivery")
COUNTED_TYPES = (
    "domestic_airport_lounge",
    "international_airport_lounge",
    "airport_lounge",
    "railway_lounge",
    "lounge_guest_visit",
    "golf_round",
    "golf_lesson",
    "meet_and_greet",
    "airport_transfer",
    "spa_visit",
)
EARN_TYPES = ("reward_rate", "cashback", "fuel_surcharge_waiver")
GATED_TYPES = ("milestone_reward", "fee_waiver")


class InvalidFact(ValueError):
    """A model-proposed fact that does not fit the catalog. The message is the reason."""


@dataclass(frozen=True)
class KnownEntities:
    issuers: frozenset[str]
    products: frozenset[str]
    # spend_categories ids; a rule may only name these (catalog-schema.md 3, rule 2).
    categories: frozenset[str] = frozenset()
    mcc: MccTable = field(default_factory=MccTable)


@dataclass(frozen=True)
class RuleRef:
    """A benefit rule the catalog or this document has, and the line that states it."""

    id: str
    product_id: str
    benefit_type: str
    quote: str


# ---------------------------------------------------------------------------
# Small value checkers. Each returns the cleaned value or raises InvalidFact.
# ---------------------------------------------------------------------------


def _is_int(v: Any) -> bool:
    return isinstance(v, int) and not isinstance(v, bool)


def _text(max_len: int | None = None) -> Callable[[Any], Any]:
    def check(v: Any) -> str:
        if not isinstance(v, str) or not v.strip():
            raise InvalidFact("value must be a non-empty string")
        v = v.strip()
        if max_len is not None and len(v) > max_len:
            raise InvalidFact(f"value longer than {max_len} characters")
        return v

    return check


def _nullable(inner: Callable[[Any], Any]) -> Callable[[Any], Any]:
    return lambda v: None if v is None else inner(v)


def _enum(*allowed: str) -> Callable[[Any], Any]:
    def check(v: Any) -> str:
        if v not in allowed:
            raise InvalidFact(f"value must be one of {', '.join(allowed)}")
        return v

    return check


def _bool(v: Any) -> bool:
    if not isinstance(v, bool):
        raise InvalidFact("value must be true or false")
    return v


def _int_range(lo: int, hi: int | None = None) -> Callable[[Any], Any]:
    def check(v: Any) -> int:
        if not _is_int(v) or v < lo or (hi is not None and v > hi):
            raise InvalidFact(f"value must be an integer >= {lo}" + (f" and <= {hi}" if hi else ""))
        return v

    return check


def _obj(v: Any, required: tuple[str, ...], optional: tuple[str, ...] = ()) -> dict:
    if not isinstance(v, dict):
        raise InvalidFact("value must be an object")
    missing = [k for k in required if k not in v]
    extra = [k for k in v if k not in required and k not in optional]
    if missing:
        raise InvalidFact(f"value is missing {', '.join(missing)}")
    if extra:
        raise InvalidFact(f"value has unknown keys {', '.join(sorted(extra))}")
    return v


def _fees(v: Any) -> dict:
    v = _obj(v, ("joining_paise", "annual_paise"))
    for k in v:
        _int_range(0, PAISE_MAX)(v[k])
    return {"joining_paise": v["joining_paise"], "annual_paise": v["annual_paise"]}


def _key_list(pattern: re.Pattern[str], what: str) -> Callable[[Any], list[str]]:
    def check(v: Any) -> list[str]:
        if not isinstance(v, list) or not all(isinstance(x, str) and pattern.match(x) for x in v):
            raise InvalidFact(f"{what} must be a list of keys")
        if len(set(v)) != len(v):
            raise InvalidFact(f"{what} has duplicates")
        return v

    return check


def _codes(v: dict, key: str) -> list[str]:
    codes, unreadable = _parse_codes(v, key)
    if unreadable:
        raise InvalidFact(f"{key}: {unreadable[0]!r} is not a merchant category code")
    return codes


def _parse_codes(v: dict, key: str) -> tuple[list[str], list[str]]:
    try:
        return parse_items(v.get(key))
    except ValueError as exc:
        raise InvalidFact(f"{key}: {exc}") from exc


def _take_unreadable_codes(value: Any) -> tuple[Any, tuple[tuple[str, str], ...]]:
    """The reply's value with only real codes in its lists, and the rest ("30xx") as
    unmapped terms: a code that cannot be read is no reason to lose the fact."""
    if not isinstance(value, dict):
        return value, ()
    held: list[tuple[str, str]] = []
    value = dict(value)
    for key in (*_RULE_CODE_KEYS, "mcc"):
        if key in value:
            value[key], unreadable = _parse_codes(value, key)
            lst = "eligible" if key == "mcc_include" else "excluded"
            held += [(lst, f"MCC {text}"[:UNMAPPED_TERM_MAX]) for text in unreadable]
    return value, tuple(held)


def _second_quote(v: Any, what: str) -> dict | None:
    """Another passage of the document, where the codes or numbers stand that are not in the
    fact's own quote. ``page`` is left out when the model gives none."""
    if v is None:
        return None
    v = _obj(v, ("quote",), ("page",))
    if not isinstance(v["quote"], str):
        raise InvalidFact(f"{what}: quote must be a string")
    if not v["quote"].strip():
        return None
    page = _nullable(_int_range(1, INT32_MAX))(v.get("page"))
    return {**({} if page is None else {"page": page}), "quote": v["quote"]}


def _not_earned(v: Any) -> dict:
    v = _obj(v, ("categories", "mcc"), ("mcc_quote",))
    value = {
        "categories": sorted(_key_list(KEY_RE, "categories")(v["categories"])),
        "mcc": _codes(v, "mcc"),
    }
    quote = _second_quote(v.get("mcc_quote"), "mcc_quote")
    return {**value, "mcc_quote": quote} if quote else value


def _forex_markup(v: Any) -> dict:
    v = _obj(v, ("rate_bp",))
    return {"rate_bp": _int_range(0, 1000)(v["rate_bp"])}


_RULE_CODE_KEYS = ("mcc_include", "mcc_exclude")
# Left out of a rule when they do not apply; a null in the reply means the same.
_RULE_OPTIONAL_KEYS = ("unlimited", "quota_limit", "spend_region", "note")
MORE_QUOTES_MAX = 5
_RULE_KEYS = (
    "product_id",
    "benefit_type",
    "title",
    "period",
    "quota",
    "spend_gate",
    "earn",
    "cap",
    "eligible_categories",
    "eligible_merchants",
    "excluded_categories",
    "upi_spend_counts",
    "delivery",
    "reward_description",
)


def _spend_gate(v: Any) -> dict | None:
    if v is None:
        return None
    v = {k: x for k, x in _obj(v, ("threshold_paise", "measured_over"), ("months",)).items()
         if x is not None}  # fmt: skip
    _int_range(1, PAISE_MAX)(v.get("threshold_paise"))
    if (
        _enum("previous_period", "current_period", "previous_months")(v.get("measured_over"))
        == "previous_months"
    ):
        _int_range(1, 12)(v.get("months"))
    elif "months" in v:
        raise InvalidFact("months goes only with previous_months")
    return v


def _optional_parts(v: dict) -> dict[str, Any]:
    """The rule's keys of _RULE_OPTIONAL_KEYS that say something."""
    out: dict[str, Any] = {}
    if v.get("unlimited") is not None and _bool(v["unlimited"]):
        out["unlimited"] = True
    if v.get("quota_limit") is not None:
        limit = _obj(v["quota_limit"], ("quota", "period"))
        _int_range(1, INT32_MAX)(limit["quota"])
        _enum("calendar_month", "calendar_quarter")(limit["period"])
        out["quota_limit"] = limit
    if v.get("spend_region") is not None:
        out["spend_region"] = _enum("foreign", "india")(v["spend_region"])
    if v.get("note") is not None:
        out["note"] = _text(200)(v["note"])
    return out


def _more_quotes(v: Any) -> list[dict]:
    """Further lines that state the rule, each a citation of its own in the snapshot."""
    if v is None:
        return []
    if not isinstance(v, list) or len(v) > MORE_QUOTES_MAX:
        raise InvalidFact(f"more_quotes must be a list of at most {MORE_QUOTES_MAX}")
    quotes = [q for item in v if (q := _second_quote(item, "more_quotes")) is not None]
    return [q for i, q in enumerate(quotes) if q not in quotes[:i]]


def _earn(v: Any) -> dict | None:
    if v is None:
        return None
    if not isinstance(v, dict):
        raise InvalidFact("earn must be an object or null")
    if v.get("unit") == "paise":
        v = _obj(v, ("unit", "rate_bp"))
        _int_range(1, 10000)(v["rate_bp"])
    elif v.get("unit") == "points":
        v = _obj(v, ("unit", "points", "per_spend_paise"))
        _int_range(1, INT32_MAX)(v["points"])
        _int_range(1, PAISE_MAX)(v["per_spend_paise"])
    else:
        raise InvalidFact("earn.unit must be paise or points")
    return v


def _rule(v: Any) -> dict:
    v = _obj(v, _RULE_KEYS, (*_RULE_CODE_KEYS, *_RULE_OPTIONAL_KEYS, "mcc_quote", "more_quotes"))
    _series_id(v["product_id"], "product_id")
    bt = _enum(*BENEFIT_TYPES)(v["benefit_type"])
    _text(80)(v["title"])
    _nullable(_enum(*PERIODS))(v["period"])
    _nullable(_int_range(1, INT32_MAX))(v["quota"])
    gate = _spend_gate(v["spend_gate"])
    optional = _optional_parts(v)
    unlimited = "unlimited" in optional
    _earn(v["earn"])
    if v["cap"] is not None:
        _int_range(1, PAISE_MAX)(_obj(v["cap"], ("amount",))["amount"])
        if v["earn"] is None:
            raise InvalidFact("cap needs earn")
    _key_list(KEY_RE, "eligible_categories")(v["eligible_categories"])
    _key_list(MERCHANT_RE, "eligible_merchants")(v["eligible_merchants"])
    _key_list(KEY_RE, "excluded_categories")(v["excluded_categories"])
    if set(v["eligible_categories"]) & set(v["excluded_categories"]):
        raise InvalidFact("a category is both eligible and excluded")
    codes = {k: items for k in _RULE_CODE_KEYS if (items := _codes(v, k))}
    if len(codes) == 2 and set(codes["mcc_include"]) & set(codes["mcc_exclude"]):
        raise InvalidFact("a code is both included and excluded")
    _bool(v["upi_spend_counts"])
    _enum(*DELIVERIES)(v["delivery"])
    _nullable(_text(200))(v["reward_description"])
    # The conditional rules of catalog.schema.json $defs/benefit_rule (allOf),
    # checked here first so the reason names the problem plainly.
    if unlimited and v["quota"] is not None:
        raise InvalidFact("an unlimited benefit has no quota")
    if bt in COUNTED_TYPES and v["quota"] is None and not unlimited:
        raise InvalidFact(f"{bt} needs a quota or unlimited")
    if bt in COUNTED_TYPES and v["earn"] is not None:
        raise InvalidFact(f"{bt} has no earn")
    if (
        bt in DESCRIBED_TYPES
        and v["quota"] is None
        and not unlimited
        and not v["reward_description"]
    ):
        raise InvalidFact(f"{bt} needs a reward_description")
    if bt in EARN_TYPES and v["earn"] is None:
        raise InvalidFact(f"{bt} needs earn")
    if bt in GATED_TYPES:
        if v["spend_gate"] is None:
            raise InvalidFact(f"{bt} needs a spend_gate")
        if v["quota"] is not None or v["earn"] is not None:
            raise InvalidFact(f"{bt} has no quota and no earn")
    if v["earn"] is not None and (v["quota"] is not None or v["spend_gate"] is not None):
        raise InvalidFact("a rule with earn has no quota and no spend_gate")
    rule = {k: v[k] for k in _RULE_KEYS} | {"spend_gate": gate} | codes | optional
    # Then the schema itself, so a staged rule can never make the snapshot invalid
    # even if the schema gains a rule this module does not spell out.
    _check_against_schema(rule)
    # Last, what the schema cannot say: a rule must give something. Its exclusions are not
    # moved to the card's earning rules, whose citations do not state them; they are in the
    # message, so the log shows what was dropped.
    reason = not_a_benefit(rule)
    if reason is not None:
        excluded = [*rule["excluded_categories"], *codes.get("mcc_exclude", ())]
        raise InvalidFact(
            f"not a benefit ({reason}): {rule['title']!r},"
            f" excludes {', '.join(excluded) or 'nothing'}"
        )
    if quote := _second_quote(v.get("mcc_quote"), "mcc_quote"):
        rule["mcc_quote"] = quote
    if quotes := _more_quotes(v.get("more_quotes")):
        rule["more_quotes"] = quotes
    return rule


# Placeholders for the parts of a snapshot benefit_rule that are not in the
# fact value (they come from the fact's entity_id, dates and citation, and are
# checked elsewhere). Errors under these keys are ignored.
_RULE_WRAPPER: dict[str, Any] = {
    "id": "placeholder.rule",
    "series": "placeholder.rule",
    "effective_from": "2000-01-01",
    "effective_to": None,
    "citations": [],
}


@cache
def _rule_validator() -> Draft202012Validator:
    schema = catalog_schema()
    return Draft202012Validator(
        {
            "$schema": schema.get("$schema"),
            "$defs": schema["$defs"],
            "$ref": "#/$defs/benefit_rule",
        }
    )


def _check_against_schema(rule: dict) -> None:
    errors = sorted(
        (
            e
            for e in _rule_validator().iter_errors({**_RULE_WRAPPER, **rule})
            if not (e.absolute_path and e.absolute_path[0] in _RULE_WRAPPER)
        ),
        key=lambda e: [str(p) for p in e.absolute_path],
    )
    if errors:
        err = errors[0]
        path = "/".join(str(p) for p in err.absolute_path) or "rule"
        raise InvalidFact(f"rule breaks catalog.schema.json at {path}: {err.message}")


def _series_id(v: Any, what: str = "rule series") -> str:
    if not isinstance(v, str) or not ID_RE.match(v) or len(v) > SERIES_MAX:
        raise InvalidFact(f"{what} must be a catalog id of at most {SERIES_MAX} characters")
    return v


# entity_type -> field -> value checker (server-interfaces.md 4.4, complete for v1)
FIELDS: dict[str, dict[str, Callable[[Any], Any]]] = {
    "issuer": {"typical_grace_days": _nullable(_int_range(0, 60))},
    "card_product": {
        "fees": _fees,
        "not_earned": _not_earned,
        "forex_markup": _forex_markup,
    },
    "benefit_rule": {"rule": _rule},
}
# Read by lounge_lists.py, which has the fields of the reply for each.
LOUNGE_FIELDS: dict[str, str] = {
    "lounge_programme": "identity",
    "lounge_listing": "listing",
    "card_programme": "link",
}


def _entity_id(entity_type: str, raw_id: Any, value: Any, known: KnownEntities) -> str:
    if not isinstance(raw_id, str) or not raw_id.strip():
        raise InvalidFact("entity_id is empty")
    raw_id = raw_id.strip()
    if entity_type == "issuer":
        if raw_id not in known.issuers:
            raise InvalidFact(f"unknown issuer {raw_id!r}")
        return raw_id
    if entity_type == "card_product":
        if raw_id not in known.products:
            raise InvalidFact(f"unknown card product {raw_id!r}")
        return raw_id
    if entity_type == "benefit_rule":
        _series_id(raw_id)
        product = value["product_id"]
        if product not in known.products:
            raise InvalidFact(f"unknown card product {product!r}")
        # Series are "<card_product_id>.<slug>"; every version of a series must
        # name the same product (catalog-schema.md 3, rule 3).
        prefix = raw_id.split(".", 1)[0] if "." in raw_id else None
        if prefix is not None and prefix in known.products and prefix != product:
            raise InvalidFact(
                f"rule series {raw_id!r} belongs to product {prefix!r}, not {product!r}"
            )
        # Category keys outside spend_categories are not fatal: _map_categories strips
        # them from the value and carries them as unmapped terms for review.
        return raw_id
    raise InvalidFact(f"unknown entity_type {entity_type!r}")


UNMAPPED_LISTS = ("eligible", "excluded")
UNMAPPED_TERM_MAX = 80


def _map_categories(
    field_name: str, value: dict, quote: str, known: KnownEntities
) -> tuple[dict, tuple[tuple[str, str], ...]]:
    """Make a checked rule or not_earned value name only spend_categories ids.

    Other keys are dropped and returned as unmapped (list, key) pairs, so the fact goes to
    review instead of being lost (D86). Then the value's codes are mapped (mcc.py). The
    rule is checked again, so an approved fact can never break the snapshot."""
    rule = field_name == "rule"
    include, exclude = (value.get(k, []) for k in (_RULE_CODE_KEYS if rule else ("", "mcc")))
    eligible = value["eligible_categories"] if rule else []
    excluded = value["excluded_categories" if rule else "categories"]
    unmapped = tuple(
        (lst, c)
        for lst, keys in zip(UNMAPPED_LISTS, (eligible, excluded), strict=True)
        for c in keys
        if c not in known.categories
    )
    mapped = map_codes(
        known.mcc,
        known.categories,
        include=include,
        exclude=exclude,
        eligible=[c for c in eligible if c in known.categories],
        excluded=[c for c in excluded if c in known.categories],
    )
    value = dict(value)
    # A second quote is kept only when a code needs it.
    if not not_quoted((*include, *exclude), quote):
        value.pop("mcc_quote", None)
    if rule:
        value["eligible_categories"], value["excluded_categories"] = (
            mapped.eligible,
            mapped.excluded,
        )
        value = _rule(value)
    else:
        value["categories"] = sorted(mapped.excluded)
    if mapped.added:
        # Why the categories no word of the document named are there, for the review page.
        value["mcc_categories"] = mapped.added
    return value, (*unmapped, *mapped.held)


def codes_of(fact: ExtractedFact) -> list[str]:
    """Every merchant code or range on the fact."""
    value = fact.value if isinstance(fact.value, dict) else {}
    return [i for k in (*_RULE_CODE_KEYS, "mcc") for i in value.get(k, ())]


def missing_codes(fact: ExtractedFact, *more_quotes: str) -> list[str]:
    """The fact's codes that do not stand in its quote, nor in ``more_quotes``."""
    return not_quoted(codes_of(fact), fact.citation.quote, *more_quotes)


def _reported_unmapped(raw: Any) -> tuple[tuple[str, str], ...]:
    """The model's unmapped_categories items that are well formed; others are ignored.
    A missing or malformed list counts as empty (older replies have none)."""
    if not isinstance(raw, list):
        return ()
    out: list[tuple[str, str]] = []
    for it in raw:
        if not isinstance(it, dict):
            continue
        lst, term = it.get("list"), it.get("term")
        if lst not in UNMAPPED_LISTS or not isinstance(term, str):
            continue
        term = " ".join(term.split())
        if not term:
            continue
        if len(term) > UNMAPPED_TERM_MAX:
            term = term[: UNMAPPED_TERM_MAX - 1].rstrip() + "…"
        out.append((lst, term))
    return tuple(out)


def reason(word: str, text: str = "") -> str:
    """One item of ExtractedFact.held: a word of reconcile's HELD_REASONS and the printed
    words it is about."""
    text = " ".join(text.split()).replace('"', "'")
    if len(text) > UNMAPPED_TERM_MAX:
        text = text[: UNMAPPED_TERM_MAX - 1].rstrip() + "…"
    return f'{word}: "{text}"'


def take_unexpressed(value: Any) -> tuple[Any, tuple[str, ...]]:
    """The reply's value without "unexpressed", and what that says: the document's words for
    conditions no field can state. Such a fact is the owner's to accept."""
    if not isinstance(value, dict) or "unexpressed" not in value:
        return value, ()
    value = dict(value)
    raw = value.pop("unexpressed")
    if raw is None:
        return value, ()
    if not isinstance(raw, list) or not all(isinstance(t, str) for t in raw):
        raise InvalidFact("unexpressed must be a list of strings")
    return value, tuple(dict.fromkeys(reason("not_expressible", t) for t in raw if t.strip()))


def quotes_of(fact: ExtractedFact) -> list[str]:
    """The fact's quote and those beside it."""
    more = fact.value.get("more_quotes", ()) if isinstance(fact.value, dict) else ()
    return [fact.citation.quote, *(q["quote"] for q in more)]


def parse_dates(item: Mapping[str, Any]) -> tuple[date | None, date | None]:
    effective_from = _parse_date(item.get("effective_from"), "effective_from")
    effective_to = _parse_date(item.get("effective_to"), "effective_to")
    if effective_from and effective_to and effective_to < effective_from:
        raise InvalidFact("effective_to is before effective_from")
    return effective_from, effective_to


def check_text(item: Any) -> None:
    """Raise InvalidFact for a reply item the database cannot store: a NUL or half a
    surrogate pair, which the JSON of a reply can hold, would lose the whole document."""
    try:
        whole = json.dumps(item, ensure_ascii=False)
        whole.encode()
        if isinstance(raw := item.get("value_json"), str):
            whole += json.dumps(json.loads(raw), ensure_ascii=False)
            whole.encode()
    except (ValueError, RecursionError) as exc:
        raise InvalidFact("the item is not valid text") from exc
    if "\\u0000" in whole:
        raise InvalidFact("the item has a NUL character")


def parse_page(item: Mapping[str, Any], chunk_pages: tuple[int, ...]) -> int | None:
    page = item.get("page")
    if page is not None and (not _is_int(page) or page < 1):
        raise InvalidFact("page must be a positive integer or null")
    if page is not None and page > INT32_MAX:
        raise InvalidFact("page is over 32 bits")
    return chunk_pages[0] if page is None and len(chunk_pages) == 1 else page


def parse_value(item: Mapping[str, Any]) -> Any:
    raw = item.get("value_json")
    try:
        return json.loads(raw) if isinstance(raw, str) else raw
    except (ValueError, RecursionError) as exc:  # also a number of thousands of digits
        raise InvalidFact("value_json is not valid JSON") from exc


def merge_unmapped(*groups: tuple[tuple[str, str], ...]) -> tuple[tuple[str, str], ...]:
    """Concatenate, dropping repeats (same list, same term ignoring case), first wins."""
    seen: set[tuple[str, str]] = set()
    out: list[tuple[str, str]] = []
    for group in groups:
        for lst, term in group:
            k = (lst, term.casefold())
            if k not in seen:
                seen.add(k)
                out.append((lst, term))
    return tuple(out)


def _parse_date(v: Any, what: str) -> date | None:
    if v is None or v == "":
        return None
    if not isinstance(v, str):
        raise InvalidFact(f"{what} must be YYYY-MM-DD or null")
    try:
        return date.fromisoformat(v.strip())
    except ValueError as exc:
        raise InvalidFact(f"{what} must be YYYY-MM-DD or null") from exc


def build_fact(
    item: Mapping[str, Any],
    *,
    document_sha256: str,
    chunk_pages: tuple[int, ...],
    known: KnownEntities,
) -> ExtractedFact:
    """Turn one model-proposed fact into an ExtractedFact, or raise InvalidFact.

    Dates in the reply are inclusive (as documents state them). The returned
    fact keeps them inclusive; the stage converts effective_to to the
    database's exclusive end when it writes the row.
    """
    entity_type = item.get("entity_type")
    if not isinstance(entity_type, str) or entity_type not in FIELDS:
        raise InvalidFact(f"unknown entity_type {entity_type!r}")
    field = item.get("field")
    checker = FIELDS[entity_type].get(field) if isinstance(field, str) else None
    if checker is None:
        raise InvalidFact(f"unknown field {field!r} for {entity_type}")

    value = parse_value(item)
    quote = item.get("quote") or ""
    unmapped: tuple[tuple[str, str], ...] = ()
    with_codes = field in ("rule", "not_earned")
    held: tuple[str, ...] = ()
    if with_codes:
        value, unreadable = _take_unreadable_codes(value)
    if field == "rule":
        value, held = take_unexpressed(value)
    value = checker(value)
    if field == "rule" and denied(value["benefit_type"], quote):
        raise InvalidFact(f"the quote says there is no {value['benefit_type']}")
    if with_codes:
        value, unmapped = _map_categories(field, value, quote, known)
        unmapped = merge_unmapped(unmapped, unreadable)
        reported = _reported_unmapped(item.get("unmapped_categories"))
        if field == "not_earned":
            # It has one list, whatever the model called it.
            reported = tuple(("excluded", term) for _, term in reported)
            if only_bonus_rewards(quote):
                raise InvalidFact("the quote is about bonus rewards only")
        unmapped = merge_unmapped(unmapped, reported)
        if field == "not_earned" and not (value["categories"] or value["mcc"] or unmapped):
            raise InvalidFact("not_earned names nothing")
    entity_id = _entity_id(entity_type, item.get("entity_id"), value, known)

    effective_from, effective_to = parse_dates(item)
    page = parse_page(item, chunk_pages)
    return ExtractedFact(
        entity_type=entity_type,
        entity_id=entity_id,
        field=field,
        value=value,
        effective_from=effective_from,
        effective_to=effective_to,
        citation=Citation(document_sha256=document_sha256, page=page, quote=quote),
        unmapped_categories=unmapped,
        held=held,
    )


def db_effective_to(inclusive_end: date | None) -> date | None:
    """Catalog ranges are inclusive; extracted_facts uses daterange '[)'.

    The last representable day (9999-12-31, "until further notice") has no
    following day, so it means open-ended."""
    if inclusive_end is None or inclusive_end == date.max:
        return None
    return inclusive_end + timedelta(days=1)
