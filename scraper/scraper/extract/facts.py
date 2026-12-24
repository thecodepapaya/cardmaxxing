"""Which facts the extract stage accepts, and how a model reply becomes one.

The complete v1 set is the table in server-interfaces.md 4.4; any other entity
type or field is dropped. Value shapes follow catalog.schema.json:

==============  ==================================  ==================  =================================
entity_type     entity_id                           field               value
==============  ==================================  ==================  =================================
issuer          issuers.id                          typical_grace_days  integer 0..60 or null
card_product    card_products.id                    fees                {joining_paise, annual_paise}
benefit_rule    rule series (catalog id, <= 60)     rule                catalog benefit_rule without id,
                                                                        series, dates and citations
lounge_listing  <programme_id>:<CODE>:<norm name>   listing             {name, location_code, terminal,
                                                                         kind, zone, city}
card_programme  <card_product_id>:<programme_id>    rule_series         a benefit_rule series (string)
==============  ==================================  ==================  =================================

Spend categories (D86). A benefit_rule may only name spend_categories keys. A
key the model puts in eligible_categories or excluded_categories that is not
one is stripped from the value, and kept, with the document terms the model
reports in "unmapped_categories", on ExtractedFact.unmapped_categories. Such a
fact is never dropped and never auto-publishes: the stage records the terms in
status_reason ("unknown_category: ...") and reconcile sends it to review.
"""

from __future__ import annotations

import json
import re
import unicodedata
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from datetime import date, timedelta
from functools import cache
from typing import Any

from jsonschema import Draft202012Validator

from scraper.core.models import Citation, ExtractedFact
from scraper.publish.validate import catalog_schema

ID_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{0,79}$")
KEY_RE = re.compile(r"^[a-z][a-z0-9_]{0,63}$")
MERCHANT_RE = re.compile(r"^[a-z0-9][a-z0-9 _.&-]{0,63}$")
LOCATION_RE = re.compile(r"^[A-Z]{2,5}$")
SERIES_MAX = 60

BENEFIT_TYPES = (
    "domestic_airport_lounge",
    "international_airport_lounge",
    "railway_lounge",
    "milestone_reward",
    "fee_waiver",
    "reward_rate",
    "cashback",
    "fuel_surcharge_waiver",
    "welcome_benefit",
    "other",
)
LOUNGE_TYPES = ("domestic_airport_lounge", "international_airport_lounge", "railway_lounge")
EARN_TYPES = ("reward_rate", "cashback", "fuel_surcharge_waiver")
GATED_TYPES = ("milestone_reward", "fee_waiver")
PERIODS = (
    "calendar_month",
    "calendar_quarter",
    "calendar_year",
    "statement_cycle",
    "card_anniversary_year",
)
DELIVERIES = ("swipe", "voucher", "app", "statement_credit", "reward_points", "on_request")


class InvalidFact(ValueError):
    """A model-proposed fact that does not fit the catalog. The message is the reason."""


@dataclass(frozen=True)
class KnownEntities:
    issuers: frozenset[str]
    products: frozenset[str]
    programmes: frozenset[str]
    # spend_categories ids; a rule may only name these (catalog-schema.md 3, rule 2).
    categories: frozenset[str] = frozenset()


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


def _obj(v: Any, required: tuple[str, ...]) -> dict:
    if not isinstance(v, dict):
        raise InvalidFact("value must be an object")
    missing = [k for k in required if k not in v]
    extra = [k for k in v if k not in required]
    if missing:
        raise InvalidFact(f"value is missing {', '.join(missing)}")
    if extra:
        raise InvalidFact(f"value has unknown keys {', '.join(sorted(extra))}")
    return v


def _fees(v: Any) -> dict:
    v = _obj(v, ("joining_paise", "annual_paise"))
    for k in v:
        _int_range(0)(v[k])
    return {"joining_paise": v["joining_paise"], "annual_paise": v["annual_paise"]}


def _key_list(pattern: re.Pattern[str], what: str) -> Callable[[Any], list[str]]:
    def check(v: Any) -> list[str]:
        if not isinstance(v, list) or not all(isinstance(x, str) and pattern.match(x) for x in v):
            raise InvalidFact(f"{what} must be a list of keys")
        if len(set(v)) != len(v):
            raise InvalidFact(f"{what} has duplicates")
        return v

    return check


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
    v = _obj(v, ("threshold_paise", "measured_over"))
    _int_range(1)(v["threshold_paise"])
    _enum("previous_period", "current_period")(v["measured_over"])
    return v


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
        _int_range(1)(v["points"])
        _int_range(1)(v["per_spend_paise"])
    else:
        raise InvalidFact("earn.unit must be paise or points")
    return v


def _rule(v: Any) -> dict:
    v = _obj(v, _RULE_KEYS)
    _series_id(v["product_id"], "product_id")
    bt = _enum(*BENEFIT_TYPES)(v["benefit_type"])
    _text(80)(v["title"])
    _enum(*PERIODS)(v["period"])
    _nullable(_int_range(1))(v["quota"])
    _spend_gate(v["spend_gate"])
    _earn(v["earn"])
    if v["cap"] is not None:
        _int_range(1)(_obj(v["cap"], ("amount",))["amount"])
        if v["earn"] is None:
            raise InvalidFact("cap needs earn")
    _key_list(KEY_RE, "eligible_categories")(v["eligible_categories"])
    _key_list(MERCHANT_RE, "eligible_merchants")(v["eligible_merchants"])
    _key_list(KEY_RE, "excluded_categories")(v["excluded_categories"])
    if set(v["eligible_categories"]) & set(v["excluded_categories"]):
        raise InvalidFact("a category is both eligible and excluded")
    _bool(v["upi_spend_counts"])
    _enum(*DELIVERIES)(v["delivery"])
    _nullable(_text(200))(v["reward_description"])
    # The conditional rules of catalog.schema.json $defs/benefit_rule (allOf),
    # checked here first so the reason names the problem plainly.
    if bt in LOUNGE_TYPES:
        if v["quota"] is None:
            raise InvalidFact("lounge benefits need a quota")
        if v["earn"] is not None:
            raise InvalidFact("lounge benefits have no earn")
    if bt in EARN_TYPES and v["earn"] is None:
        raise InvalidFact(f"{bt} needs earn")
    if bt in GATED_TYPES:
        if v["spend_gate"] is None:
            raise InvalidFact(f"{bt} needs a spend_gate")
        if v["quota"] is not None or v["earn"] is not None:
            raise InvalidFact(f"{bt} has no quota and no earn")
    if v["earn"] is not None and (v["quota"] is not None or v["spend_gate"] is not None):
        raise InvalidFact("a rule with earn has no quota and no spend_gate")
    rule = {k: v[k] for k in _RULE_KEYS}
    # Then the schema itself, so a staged rule can never make the snapshot invalid
    # even if the schema gains a rule this module does not spell out.
    _check_against_schema(rule)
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


def normalise_lounge_name(name: str) -> str:
    """server-interfaces.md 4.4: NFKD, drop non-ASCII marks, lowercase, '&' -> 'and',
    every non-alphanumeric run -> one space, strip. Kept here (identical to the
    lounges stage's rule) so extract does not depend on that package."""
    decomposed = unicodedata.normalize("NFKD", name)
    # Only combining marks are dropped; any other non-ASCII character (a curly apostrophe,
    # an en dash) is a separator like any other non-alphanumeric character.
    unmarked = "".join(c for c in decomposed if not unicodedata.combining(c))
    lowered = unmarked.lower().replace("&", " and ")
    return " ".join(re.sub(r"[^a-z0-9]+", " ", lowered).split())


def _listing(v: Any) -> dict:
    v = _obj(v, ("name", "location_code", "terminal", "kind", "zone", "city"))
    name = _text()(v["name"])
    if not normalise_lounge_name(name):
        raise InvalidFact("lounge name has no letters or digits")
    code = v["location_code"]
    if not isinstance(code, str) or not LOCATION_RE.match(code.strip().upper()):
        raise InvalidFact("location_code must be 2 to 5 letters")
    kind = _enum("airport", "railway")(v["kind"])
    zone = _enum("domestic", "international", None)(v["zone"])
    if kind == "railway" and zone is not None:
        raise InvalidFact("a railway lounge has no zone")
    terminal = _nullable(_text())(v["terminal"])
    city = _nullable(_text())(v["city"])
    return {
        "name": name,
        "location_code": code.strip().upper(),
        "terminal": terminal,
        "kind": kind,
        "zone": zone,
        "city": city,
    }


def _series_id(v: Any, what: str = "rule series") -> str:
    if not isinstance(v, str) or not ID_RE.match(v) or len(v) > SERIES_MAX:
        raise InvalidFact(f"{what} must be a catalog id of at most {SERIES_MAX} characters")
    return v


# entity_type -> field -> value checker (server-interfaces.md 4.4, complete for v1)
FIELDS: dict[str, dict[str, Callable[[Any], Any]]] = {
    "issuer": {"typical_grace_days": _nullable(_int_range(0, 60))},
    "card_product": {"fees": _fees},
    "benefit_rule": {"rule": _rule},
    "lounge_listing": {"listing": _listing},
    "card_programme": {"rule_series": _series_id},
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
    if entity_type == "lounge_listing":
        # The model may give just the programme id or the full composite id;
        # the id is always rebuilt from the value so it is canonical.
        programme = raw_id.split(":", 1)[0]
        if programme not in known.programmes:
            raise InvalidFact(f"unknown lounge programme {programme!r}")
        return f"{programme}:{value['location_code']}:{normalise_lounge_name(value['name'])}"
    if entity_type == "card_programme":
        product, _, programme = raw_id.partition(":")
        if product not in known.products:
            raise InvalidFact(f"unknown card product {product!r}")
        if programme not in known.programmes:
            raise InvalidFact(f"unknown lounge programme {programme!r}")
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
        # Category keys outside spend_categories are not fatal: build_fact strips
        # them from the value and carries them as unmapped terms for review.
        return raw_id
    raise InvalidFact(f"unknown entity_type {entity_type!r}")


UNMAPPED_LISTS = ("eligible", "excluded")
UNMAPPED_TERM_MAX = 80


def _strip_unknown_categories(
    rule: dict, known: KnownEntities
) -> tuple[dict, tuple[tuple[str, str], ...]]:
    """Drop category keys that are not spend_categories ids from a checked rule.

    The dropped keys are returned as unmapped (list, key) pairs, so the fact goes
    to review instead of being lost (D86). The stripped rule is checked again, so
    an approved fact can never break the snapshot."""
    unmapped: list[tuple[str, str]] = []
    stripped = dict(rule)
    for lst in UNMAPPED_LISTS:
        key = f"{lst}_categories"
        keep = [c for c in rule[key] if c in known.categories]
        unmapped.extend((lst, c) for c in rule[key] if c not in known.categories)
        stripped[key] = keep
    if not unmapped:
        return rule, ()
    return _rule(stripped), tuple(unmapped)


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
    if entity_type not in FIELDS:
        raise InvalidFact(f"unknown entity_type {entity_type!r}")
    field = item.get("field")
    checker = FIELDS[entity_type].get(field) if isinstance(field, str) else None
    if checker is None:
        raise InvalidFact(f"unknown field {field!r} for {entity_type}")

    raw_value = item.get("value_json")
    try:
        value = json.loads(raw_value) if isinstance(raw_value, str) else raw_value
    except json.JSONDecodeError as exc:
        raise InvalidFact("value_json is not valid JSON") from exc
    value = checker(value)
    unmapped: tuple[tuple[str, str], ...] = ()
    if entity_type == "benefit_rule":
        value, unmapped = _strip_unknown_categories(value, known)
        unmapped = merge_unmapped(unmapped, _reported_unmapped(item.get("unmapped_categories")))
    entity_id = _entity_id(entity_type, item.get("entity_id"), value, known)

    effective_from = _parse_date(item.get("effective_from"), "effective_from")
    effective_to = _parse_date(item.get("effective_to"), "effective_to")
    if effective_from and effective_to and effective_to < effective_from:
        raise InvalidFact("effective_to is before effective_from")

    page = item.get("page")
    if page is not None and (not _is_int(page) or page < 1):
        raise InvalidFact("page must be a positive integer or null")
    if page is None and len(chunk_pages) == 1:
        page = chunk_pages[0]

    quote = item.get("quote")
    return ExtractedFact(
        entity_type=entity_type,
        entity_id=entity_id,
        field=field,
        value=value,
        effective_from=effective_from,
        effective_to=effective_to,
        citation=Citation(document_sha256=document_sha256, page=page, quote=quote or ""),
        unmapped_categories=unmapped,
    )


def db_effective_to(inclusive_end: date | None) -> date | None:
    """Catalog ranges are inclusive; extracted_facts uses daterange '[)'.

    The last representable day (9999-12-31, "until further notice") has no
    following day, so it means open-ended."""
    if inclusive_end is None or inclusive_end == date.max:
        return None
    return inclusive_end + timedelta(days=1)
