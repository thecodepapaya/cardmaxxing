"""Which facts the extract stage accepts, and how a model reply becomes one.

Entity types and ids follow server-interfaces.md 4.4; value shapes follow the
catalog snapshot (catalog-schema.md, catalog.schema.json):

=================  =====================================  ==============  =========================
entity_type        entity_id                              field           value
=================  =====================================  ==============  =========================
issuer             issuers.id                             name, short_name, typical_grace_days, website
card_product       card_products.id                       name, short_name, kind, network, digital_only,
                                                          upi_capable, co_brand, status, aliases, fees
lounge_programme   lounge_programmes.id                   name, operator
lounge_listing     <programme_id>:<LOCATION>:<norm name>  listing         {name, location_code, terminal,
                                                                           kind, zone, city}
card_programme     <card_product_id>:<programme_id>       link            {rule_series}
benefit_rule       rule series, "<card_product_id>.<slug>" rule           benefit rule body (below)
=================  =====================================  ==============  =========================

A benefit rule body is the catalog's benefit_rule object without id, series,
product_id, effective dates and citations (those come from the fact itself).
"""

from __future__ import annotations

import json
import re
import unicodedata
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from datetime import date, timedelta
from typing import Any

from scraper.core.models import Citation, ExtractedFact

ID_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{0,79}$")
KEY_RE = re.compile(r"^[a-z][a-z0-9_]{0,63}$")
MERCHANT_RE = re.compile(r"^[a-z0-9][a-z0-9 _.&-]{0,63}$")
LOCATION_RE = re.compile(r"^[A-Z]{2,5}$")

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
NETWORKS = ("visa", "mastercard", "rupay", "amex", "diners")
OPERATORS = (*NETWORKS, "aggregator", "issuer")


class InvalidFact(ValueError):
    """A model-proposed fact that does not fit the catalog. The message is the reason."""


@dataclass(frozen=True)
class KnownEntities:
    issuers: frozenset[str]
    products: frozenset[str]
    programmes: frozenset[str]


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


def _url(v: Any) -> str:
    v = _text()(v)
    if not re.match(r"^https?://\S+$", v):
        raise InvalidFact("value must be an http(s) URL")
    return v


def _string_list(v: Any) -> list[str]:
    if not isinstance(v, list) or not all(isinstance(x, str) and x.strip() for x in v):
        raise InvalidFact("value must be a list of non-empty strings")
    return [x.strip() for x in v]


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
    _nullable(_text())(v["reward_description"])
    if bt in LOUNGE_TYPES and v["quota"] is None:
        raise InvalidFact("lounge benefits need a quota")
    if bt in EARN_TYPES and v["earn"] is None:
        raise InvalidFact(f"{bt} needs earn")
    if bt in GATED_TYPES and v["spend_gate"] is None:
        raise InvalidFact(f"{bt} needs a spend_gate")
    return {k: v[k] for k in _RULE_KEYS}


def normalise_lounge_name(name: str) -> str:
    """server-interfaces.md 4.4: NFKD, drop non-ASCII marks, lowercase, '&' -> 'and',
    every non-alphanumeric run -> one space, strip. Kept here (identical to the
    lounges stage's rule) so extract does not depend on that package."""
    decomposed = unicodedata.normalize("NFKD", name)
    ascii_only = "".join(c for c in decomposed if not unicodedata.combining(c) and ord(c) < 128)
    lowered = ascii_only.lower().replace("&", " and ")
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
    terminal = _nullable(_text(16))(v["terminal"])
    city = _nullable(_text())(v["city"])
    return {
        "name": name,
        "location_code": code.strip().upper(),
        "terminal": terminal,
        "kind": kind,
        "zone": zone,
        "city": city,
    }


# entity_type -> field -> value checker
FIELDS: dict[str, dict[str, Callable[[Any], Any]]] = {
    "issuer": {
        "name": _text(),
        "short_name": _text(24),
        "typical_grace_days": _nullable(_int_range(0, 60)),
        "website": _url,
    },
    "card_product": {
        "name": _text(),
        "short_name": _text(40),
        "kind": _enum("credit", "debit"),
        "network": _enum(*NETWORKS),
        "digital_only": _bool,
        "upi_capable": _bool,
        "co_brand": _nullable(_text()),
        "status": _enum("active", "discontinued"),
        "aliases": _string_list,
        "fees": _fees,
    },
    "lounge_programme": {
        "name": _text(),
        "operator": _enum(*OPERATORS),
    },
    "lounge_listing": {"listing": _listing},
    "card_programme": {"link": lambda v: _card_programme_value(v)},
    "benefit_rule": {"rule": _rule},
}


def _card_programme_value(v: Any) -> dict:
    v = _obj(v, ("rule_series",))
    if not isinstance(v["rule_series"], str) or not ID_RE.match(v["rule_series"]):
        raise InvalidFact("rule_series must be a catalog id")
    return {"rule_series": v["rule_series"]}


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
    if entity_type == "lounge_programme":
        if raw_id not in known.programmes:
            raise InvalidFact(f"unknown lounge programme {raw_id!r}")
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
        if not value["rule_series"].startswith(product + "."):
            raise InvalidFact("rule_series must belong to the card product")
        return raw_id
    if entity_type == "benefit_rule":
        if not ID_RE.match(raw_id):
            raise InvalidFact("benefit rule series must be a catalog id")
        product = raw_id.split(".", 1)[0]
        if "." not in raw_id or product not in known.products:
            raise InvalidFact("benefit rule series must be '<card_product_id>.<slug>'")
        return raw_id
    raise InvalidFact(f"unknown entity_type {entity_type!r}")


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
    )


def db_effective_to(inclusive_end: date | None) -> date | None:
    """Catalog ranges are inclusive; extracted_facts uses daterange '[)'."""
    return None if inclusive_end is None else inclusive_end + timedelta(days=1)
