"""What the released app, v0.1.0, accepts as a catalog snapshot (P39).

Phones already installed decode a snapshot strictly and throw the whole of it away on
the first thing they do not know: a property, an enum value, a null where a value is
required, an empty ``citations`` list. A snapshot they reject leaves them on old data
with no way for the server to find out, so the build checks every document against the
released rules before it is stored (``validate.validate_snapshot``).

This file is a second, independent statement of those rules. It is transcribed from the
app as tagged ``v0.1.0`` and reads nothing else:

- ``SHAPES`` and ``ENUMS``: ``core-model`` ``catalog/Catalog.kt`` and ``BenefitType``,
  decoded with ``ignoreUnknownKeys = false`` and ``explicitNulls = true`` (a property
  without a default is required, also when it is nullable).
- ``_semantic``: ``net/CatalogSchemaCheck.kt`` (patterns, lengths, ranges, the rules that
  tie a benefit type to its shape).
- ``_cross``: ``net/CatalogCrossCheck.kt`` (catalog-schema.md section 3).

It does not load ``catalog.schema.json``. So an edit to the schema that the released app
cannot read fails here, and it must never be "fixed" by editing this file: the app on
phones does not change. A later app with a wider contract gets its own snapshot route
(decisions.md Q25), not a change here.
"""

from __future__ import annotations

import re
from collections import defaultdict
from datetime import date
from typing import Any

__all__ = ["released_app_problems"]

SUPPORTED_SCHEMA_VERSION = 1

ENUMS: dict[str, frozenset[str]] = {
    "product_kind": frozenset({"credit", "debit"}),
    "network": frozenset({"visa", "mastercard", "rupay", "amex", "diners"}),
    "product_status": frozenset({"active", "discontinued"}),
    "period": frozenset(
        {
            "calendar_month",
            "calendar_quarter",
            "calendar_year",
            "statement_cycle",
            "card_anniversary_year",
        }
    ),
    "measured_over": frozenset({"previous_period", "current_period"}),
    "delivery": frozenset(
        {"swipe", "voucher", "app", "statement_credit", "reward_points", "on_request"}
    ),
    "benefit_type": frozenset(
        {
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
        }
    ),
    "operator": frozenset(
        {"visa", "mastercard", "rupay", "amex", "diners", "aggregator", "issuer"}
    ),
    "lounge_kind": frozenset({"airport", "railway"}),
    "lounge_zone": frozenset({"domestic", "international"}),
    "sender_kind": frozenset({"transactional", "service", "promotional"}),
    "change_op": frozenset({"add", "update", "remove"}),
    "change_entity": frozenset(
        {
            "issuer",
            "product",
            "spend_category",
            "benefit_rule",
            "lounge_programme",
            "lounge",
            "card_programme",
            "sender",
        }
    ),
    "change_reason": frozenset(
        {"source_changed", "new_source", "review_approved", "correction", "rollback", "expired"}
    ),
}

# A type is: "int" | "str" | "bool" | "instant" | "date" | "any" | "earn",
# ("enum", name) | ("obj", shape name) | ("list", type) | ("null", type).
# A property is (type, required). Optional properties may be absent; when present they
# may be null only if their type says so (the app's optional fields are nullable).
_CITATION = ("obj", "citation")
_CITATIONS = ("list", _CITATION)

SHAPES: dict[str, dict[str, tuple[Any, bool]]] = {
    "snapshot": {
        "schema_version": ("int", True),
        "snapshot_version": ("int", True),
        "previous_version": (("null", "int"), False),
        "rollback_of": (("null", "int"), False),
        "generated_at": ("instant", True),
        "datasets": (("obj", "datasets"), True),
        "issuers": (("list", ("obj", "issuer")), True),
        "products": (("list", ("obj", "product")), True),
        "spend_categories": (("list", ("obj", "spend_category")), True),
        "benefit_rules": (("list", ("obj", "benefit_rule")), True),
        "lounge_programmes": (("list", ("obj", "lounge_programme")), True),
        "lounges": (("list", ("obj", "lounge")), True),
        "card_programmes": (("list", ("obj", "card_programme")), True),
        "senders": (("list", ("obj", "sender")), True),
        "changelog": (("list", ("obj", "changelog_entry")), True),
    },
    "datasets": {
        "card_rules": (("obj", "dataset_version"), True),
        "lounges": (("obj", "dataset_version"), True),
    },
    "dataset_version": {"version": ("int", True), "updated_at": ("instant", True)},
    "citation": {
        "source_id": ("str", True),
        "tier": ("int", True),
        "url": ("str", True),
        "document_sha256": ("str", True),
        "page": (("null", "int"), False),
        "quote": ("str", True),
        "retrieved_at": ("instant", True),
    },
    "issuer": {
        "id": ("str", True),
        "name": ("str", True),
        "short_name": ("str", True),
        "typical_grace_days": (("null", "int"), True),
        "website": (("null", "str"), False),
        "citations": (_CITATIONS, True),
    },
    "fees": {"joining_paise": ("int", True), "annual_paise": ("int", True)},
    "product": {
        "id": ("str", True),
        "issuer_id": ("str", True),
        "name": ("str", True),
        "short_name": ("str", True),
        "kind": (("enum", "product_kind"), True),
        "network": (("enum", "network"), True),
        "digital_only": ("bool", True),
        "upi_capable": ("bool", True),
        "co_brand": (("null", "str"), True),
        "fees": (("null", ("obj", "fees")), False),
        "status": (("enum", "product_status"), True),
        "aliases": (("list", "str"), True),
        "citations": (_CITATIONS, True),
    },
    "spend_category": {"id": ("str", True), "name": ("str", True)},
    "spend_gate": {
        "threshold_paise": ("int", True),
        "measured_over": (("enum", "measured_over"), True),
    },
    "cap": {"amount": ("int", True)},
    "benefit_rule": {
        "id": ("str", True),
        "series": ("str", True),
        "product_id": ("str", True),
        "benefit_type": (("enum", "benefit_type"), True),
        "title": ("str", True),
        "period": (("enum", "period"), True),
        "quota": (("null", "int"), True),
        "spend_gate": (("null", ("obj", "spend_gate")), True),
        "earn": (("null", "earn"), True),
        "cap": (("null", ("obj", "cap")), True),
        "eligible_categories": (("list", "str"), True),
        "eligible_merchants": (("list", "str"), True),
        "excluded_categories": (("list", "str"), True),
        "upi_spend_counts": ("bool", True),
        "delivery": (("enum", "delivery"), True),
        "reward_description": (("null", "str"), True),
        "effective_from": ("date", True),
        "effective_to": (("null", "date"), True),
        "citations": (_CITATIONS, True),
    },
    "lounge_programme": {
        "id": ("str", True),
        "name": ("str", True),
        "operator": (("enum", "operator"), True),
        "citations": (_CITATIONS, True),
    },
    "lounge": {
        "id": ("str", True),
        "kind": (("enum", "lounge_kind"), True),
        "name": ("str", True),
        "normalised_name": ("str", True),
        "location_code": ("str", True),
        "city": ("str", True),
        "terminal": (("null", "str"), True),
        "zone": (("null", ("enum", "lounge_zone")), True),
        "programme_ids": (("list", "str"), True),
        "citations": (_CITATIONS, True),
    },
    "card_programme": {
        "product_id": ("str", True),
        "programme_id": ("str", True),
        "rule_series": ("str", True),
        "effective_from": ("date", True),
        "effective_to": (("null", "date"), True),
        "citations": (_CITATIONS, True),
    },
    "sender": {
        "key": ("str", True),
        "issuer_id": ("str", True),
        "kind": (("enum", "sender_kind"), True),
    },
    "field_change": {"path": ("str", True), "before": ("any", True), "after": ("any", True)},
    "changelog_entry": {
        "op": (("enum", "change_op"), True),
        "entity": (("enum", "change_entity"), True),
        "id": ("str", True),
        "summary": ("str", True),
        "fields": (("list", ("obj", "field_change")), False),
        "reason": (("enum", "change_reason"), True),
        "citation": (("null", _CITATION), False),
    },
    # Earn is decoded by its "unit".
    "earn_paise": {"unit": ("str", True), "rate_bp": ("int", True)},
    "earn_points": {
        "unit": ("str", True),
        "points": ("int", True),
        "per_spend_paise": ("int", True),
    },
}

ID = re.compile(r"^[a-z0-9][a-z0-9._-]{0,79}\Z")
KEY = re.compile(r"^[a-z][a-z0-9_]{0,63}\Z")
MERCHANT = re.compile(r"^[a-z0-9][a-z0-9 _.&-]{0,63}\Z")
SHA256 = re.compile(r"^[0-9a-f]{64}\Z")
NORMALISED_NAME = re.compile(r"^[a-z0-9 ]+\Z")
LOCATION_CODE = re.compile(r"^[A-Z]{2,5}\Z")
SENDER_KEY = re.compile(r"^[A-Z0-9]{2,20}\Z")
DATE = re.compile(r"^[0-9]{4}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])\Z")
INSTANT = re.compile(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]{1,9})?Z\Z")

LOUNGE_TYPES = {"domestic_airport_lounge", "international_airport_lounge", "railway_lounge"}
EARN_TYPES = {"reward_rate", "cashback", "fuel_surcharge_waiver"}
GATE_TYPES = {"milestone_reward", "fee_waiver"}


# ---------------------------------------------------------------------------
# Strict decode
# ---------------------------------------------------------------------------


def _is_int(v: Any) -> bool:
    return isinstance(v, int) and not isinstance(v, bool)


def _decode(v: Any, t: Any, path: str, out: list[str]) -> None:
    """Report what a strict decode of `v` as type `t` would refuse."""
    if isinstance(t, tuple):
        kind, arg = t
        if kind == "null":
            if v is not None:
                _decode(v, arg, path, out)
        elif kind == "enum":
            if not isinstance(v, str) or v not in ENUMS[arg]:
                out.append(f"{path}: {v!r} is not a value the released app knows ({arg})")
        elif kind == "list":
            if not isinstance(v, list):
                out.append(f"{path}: not a list")
                return
            for i, item in enumerate(v):
                _decode(item, arg, f"{path}/{i}", out)
        elif kind == "obj":
            _decode_object(v, SHAPES[arg], path, out)
        return
    if t == "any":
        return
    if t == "earn":
        unit = v.get("unit") if isinstance(v, dict) else None
        if unit not in ("paise", "points"):
            out.append(f"{path}: earn unit {unit!r} is not one the released app knows")
            return
        _decode_object(v, SHAPES[f"earn_{unit}"], path, out)
    elif v is None:
        out.append(f"{path}: null where the released app requires a value")
    elif t == "int":
        if not _is_int(v):
            out.append(f"{path}: not an integer")
    elif t == "bool":
        if not isinstance(v, bool):
            out.append(f"{path}: not a boolean")
    elif not isinstance(v, str):
        out.append(f"{path}: not a string")
    elif t == "instant":
        if not INSTANT.match(v):
            out.append(f"{path}: not a UTC instant")
    elif t == "date":
        if not DATE.match(v):
            out.append(f"{path}: not a YYYY-MM-DD date")
        else:
            try:
                date.fromisoformat(v)
            except ValueError:
                out.append(f"{path}: not a real date")


def _decode_object(v: Any, shape: dict[str, tuple[Any, bool]], path: str, out: list[str]) -> None:
    if not isinstance(v, dict):
        out.append(f"{path}: not an object")
        return
    for name in v:
        if name not in shape:
            out.append(f"{path}/{name}: a property the released app does not know")
    for name, (t, required) in shape.items():
        if name not in v:
            if required:
                out.append(f"{path}/{name}: missing")
            continue
        _decode(v[name], t, f"{path}/{name}", out)


# ---------------------------------------------------------------------------
# CatalogSchemaCheck
# ---------------------------------------------------------------------------


def _citation(c: dict[str, Any], owner: str, out: list[str]) -> None:
    if not ID.match(c["source_id"]):
        out.append(f"{owner}: citation source_id breaks the id pattern")
    if not 1 <= c["tier"] <= 3:
        out.append(f"{owner}: cites a tier {c['tier']} source")
    if not c["url"]:
        out.append(f"{owner}: citation has an empty url")
    if not SHA256.match(c["document_sha256"]):
        out.append(f"{owner}: citation document_sha256 is not lower-case hex sha256")
    if c.get("page") is not None and c["page"] < 1:
        out.append(f"{owner}: citation page below 1")
    if not 1 <= len(c["quote"]) <= 1000:  # code points, as the app counts
        out.append(f"{owner}: citation quote length out of range")


def _citations(items: list[dict[str, Any]], owner: str, out: list[str]) -> None:
    if not items:
        out.append(f"{owner}: has no citations")
    for c in items:
        _citation(c, owner, out)


def _id(value: str, what: str, out: list[str]) -> None:
    if not ID.match(value):
        out.append(f"{what} {value!r} breaks the id pattern")


def _rule(r: dict[str, Any], out: list[str]) -> None:
    label = f"rule {r['id']}"
    _id(r["id"], "benefit rule id", out)
    _id(r["series"], f"{label} series", out)
    _id(r["product_id"], f"{label} product_id", out)
    if not 1 <= len(r["title"]) <= 80:
        out.append(f"{label}: title length out of range")
    if r["quota"] is not None and r["quota"] < 1:
        out.append(f"{label}: quota below 1")
    gate, earn, cap = r["spend_gate"], r["earn"], r["cap"]
    if gate is not None and gate["threshold_paise"] < 1:
        out.append(f"{label}: spend_gate threshold below 1 paisa")
    if earn is not None:
        if earn["unit"] == "paise" and not 1 <= earn["rate_bp"] <= 10000:
            out.append(f"{label}: rate_bp out of range")
        if earn["unit"] == "points" and (earn["points"] < 1 or earn["per_spend_paise"] < 1):
            out.append(f"{label}: points earn below 1")
    if cap is not None and cap["amount"] < 1:
        out.append(f"{label}: cap below 1")
    for name, pattern in (
        ("eligible_categories", KEY),
        ("excluded_categories", KEY),
        ("eligible_merchants", MERCHANT),
    ):
        if any(not pattern.match(x) for x in r[name]):
            out.append(f"{label}: {name} has a value that breaks its pattern")
        if len(set(r[name])) != len(r[name]):
            out.append(f"{label}: {name} repeats a value")
    if r["reward_description"] is not None and len(r["reward_description"]) > 200:
        out.append(f"{label}: reward_description longer than 200")
    _citations(r["citations"], label, out)

    kind, quota = r["benefit_type"], r["quota"]
    if kind in LOUNGE_TYPES and (quota is None or earn is not None):
        out.append(f"{label}: a lounge benefit needs a quota and no earn rate")
    if kind in EARN_TYPES and (earn is None or quota is not None or gate is not None):
        out.append(f"{label}: an earn benefit needs an earn rate and no quota or gate")
    if kind in GATE_TYPES and (gate is None or quota is not None or earn is not None):
        out.append(f"{label}: a spend-threshold benefit needs a gate and no quota or earn rate")
    if earn is None and cap is not None:
        out.append(f"{label}: has a cap without an earn rate")
    if earn is not None and (quota is not None or gate is not None):
        out.append(f"{label}: has an earn rate with a quota or gate")


def _semantic(s: dict[str, Any], out: list[str]) -> None:
    if s["schema_version"] != SUPPORTED_SCHEMA_VERSION:
        out.append(f"schema_version {s['schema_version']} is not one the released app reads")
    if s["snapshot_version"] < 1:
        out.append("snapshot_version below 1")
    for name in ("previous_version", "rollback_of"):
        if s.get(name) is not None and s[name] < 1:
            out.append(f"{name} below 1")
    for name in ("card_rules", "lounges"):
        if s["datasets"][name]["version"] < 1:
            out.append(f"datasets.{name}.version below 1")

    for i in s["issuers"]:
        _id(i["id"], "issuer id", out)
        if not i["name"]:
            out.append(f"issuer {i['id']}: empty name")
        if not 1 <= len(i["short_name"]) <= 24:
            out.append(f"issuer {i['id']}: short_name length out of range")
        grace = i["typical_grace_days"]
        if grace is not None and not 0 <= grace <= 60:
            out.append(f"issuer {i['id']}: typical_grace_days out of range")
        _citations(i["citations"], f"issuer {i['id']}", out)
    for p in s["products"]:
        _id(p["id"], "product id", out)
        _id(p["issuer_id"], f"product {p['id']} issuer_id", out)
        if not p["name"]:
            out.append(f"product {p['id']}: empty name")
        if not 1 <= len(p["short_name"]) <= 40:
            out.append(f"product {p['id']}: short_name length out of range")
        fees = p.get("fees")
        if fees is not None and (fees["joining_paise"] < 0 or fees["annual_paise"] < 0):
            out.append(f"product {p['id']}: negative fee")
        if any(not a for a in p["aliases"]):
            out.append(f"product {p['id']}: empty alias")
        _citations(p["citations"], f"product {p['id']}", out)
    for c in s["spend_categories"]:
        if not KEY.match(c["id"]):
            out.append(f"spend category id {c['id']!r} breaks the key pattern")
        if not c["name"]:
            out.append(f"spend category {c['id']}: empty name")
    for r in s["benefit_rules"]:
        _rule(r, out)
    for g in s["lounge_programmes"]:
        _id(g["id"], "lounge programme id", out)
        if not g["name"]:
            out.append(f"lounge programme {g['id']}: empty name")
        _citations(g["citations"], f"lounge programme {g['id']}", out)
    for x in s["lounges"]:
        label = f"lounge {x['id']}"
        _id(x["id"], "lounge id", out)
        if not x["name"]:
            out.append(f"{label}: empty name")
        if not NORMALISED_NAME.match(x["normalised_name"]):
            out.append(f"{label}: normalised_name breaks its pattern")
        if not LOCATION_CODE.match(x["location_code"]):
            out.append(f"{label}: location_code breaks its pattern")
        if not x["city"]:
            out.append(f"{label}: empty city")
        if not x["programme_ids"]:
            out.append(f"{label}: no programme_ids")
        if len(set(x["programme_ids"])) != len(x["programme_ids"]):
            out.append(f"{label}: repeats a programme id")
        for pid in x["programme_ids"]:
            _id(pid, f"{label} programme id", out)
        _citations(x["citations"], label, out)
    for cp in s["card_programmes"]:
        label = f"card programme {cp['product_id']}/{cp['programme_id']}"
        for name in ("product_id", "programme_id", "rule_series"):
            _id(cp[name], f"{label} {name}", out)
        _citations(cp["citations"], label, out)
    for sd in s["senders"]:
        if not SENDER_KEY.match(sd["key"]):
            out.append(f"sender key {sd['key']!r} breaks its pattern")
        _id(sd["issuer_id"], f"sender {sd['key']} issuer_id", out)
    for e in s["changelog"]:
        if not e["id"]:
            out.append("changelog entry has an empty id")
        if not 1 <= len(e["summary"]) <= 280:
            out.append(f"changelog entry {e['id']}: summary length out of range")
        if any(not f["path"] for f in e.get("fields") or []):
            out.append(f"changelog entry {e['id']}: empty field path")
        if e.get("citation") is not None:
            _citation(e["citation"], f"changelog entry {e['id']}", out)


# ---------------------------------------------------------------------------
# CatalogCrossCheck
# ---------------------------------------------------------------------------


def _overlaps(a: dict[str, Any], b: dict[str, Any]) -> bool:
    a_end = a["effective_to"] or "9999-12-31"
    b_end = b["effective_to"] or "9999-12-31"
    return a["effective_from"] <= b_end and b["effective_from"] <= a_end


def _cross(s: dict[str, Any], out: list[str]) -> None:
    for coll, key, what in (
        ("issuers", "id", "issuer id"),
        ("products", "id", "product id"),
        ("spend_categories", "id", "spend category"),
        ("benefit_rules", "id", "benefit rule id"),
        ("lounge_programmes", "id", "lounge programme id"),
        ("lounges", "id", "lounge id"),
        ("senders", "key", "sender key"),
    ):
        seen: set[str] = set()
        for item in s[coll]:
            if item[key] in seen:
                out.append(f"duplicate {what} {item[key]}")
            seen.add(item[key])

    issuers = {i["id"] for i in s["issuers"]}
    products = {p["id"]: p for p in s["products"]}
    categories = {c["id"] for c in s["spend_categories"]}
    programmes = {g["id"] for g in s["lounge_programmes"]}
    rules = s["benefit_rules"]
    for p in s["products"]:
        if p["issuer_id"] not in issuers:
            out.append(f"product {p['id']} names unknown issuer {p['issuer_id']}")
        if p["upi_capable"] and not (p["kind"] == "credit" and p["network"] == "rupay"):
            out.append(f"product {p['id']} is upi_capable but not a RuPay credit card")
    for sd in s["senders"]:
        if sd["issuer_id"] not in issuers:
            out.append(f"sender {sd['key']} names unknown issuer {sd['issuer_id']}")
    by_series: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for r in rules:
        by_series[r["series"]].append(r)
        if r["product_id"] not in products:
            out.append(f"rule {r['id']} names unknown product {r['product_id']}")
        for c in (*r["eligible_categories"], *r["excluded_categories"]):
            if c not in categories:
                out.append(f"rule {r['id']} names unknown category {c}")
        if set(r["eligible_categories"]) & set(r["excluded_categories"]):
            out.append(f"rule {r['id']} both includes and excludes a category")
        product = products.get(r["product_id"])
        if r["period"] == "statement_cycle" and product and product["kind"] == "debit":
            out.append(f"rule {r['id']} uses statement_cycle on a debit product")
        if r["effective_to"] is not None and r["effective_to"] < r["effective_from"]:
            out.append(f"rule {r['id']} ends before it starts")
    for x in s["lounges"]:
        for pid in x["programme_ids"]:
            if pid not in programmes:
                out.append(f"lounge {x['id']} names unknown programme {pid}")
        if (x["zone"] is None) != (x["kind"] == "railway"):
            out.append(f"lounge {x['id']} zone does not fit its kind")
    for series, versions in by_series.items():
        if len({v["product_id"] for v in versions}) > 1:
            out.append(f"series {series} spans products")
        if len({v["benefit_type"] for v in versions}) > 1:
            out.append(f"series {series} spans benefit types")
        for i, a in enumerate(versions):
            for b in versions[i + 1 :]:
                if _overlaps(a, b):
                    out.append(f"series {series} has overlapping versions {a['id']}, {b['id']}")
    quota: dict[tuple[str, str], list[dict[str, Any]]] = defaultdict(list)
    for r in rules:
        if r["quota"] is not None:
            quota[(r["product_id"], r["benefit_type"])].append(r)
    for group in quota.values():
        for i, a in enumerate(group):
            for b in group[i + 1 :]:
                if a["series"] != b["series"] and _overlaps(a, b):
                    out.append(f"two quota series overlap: {a['id']} and {b['id']}")
    for cp in s["card_programmes"]:
        if cp["product_id"] not in products:
            out.append(f"card programme names unknown product {cp['product_id']}")
        if cp["programme_id"] not in programmes:
            out.append(f"card programme names unknown programme {cp['programme_id']}")
        versions = by_series.get(cp["rule_series"])
        if not versions:
            out.append(f"card programme names unknown rule series {cp['rule_series']}")
        elif any(v["product_id"] != cp["product_id"] for v in versions):
            out.append(f"rule series {cp['rule_series']} is not on product {cp['product_id']}")
    previous = s.get("previous_version")
    if previous is not None and previous >= s["snapshot_version"]:
        out.append("previous_version is not lower than snapshot_version")


def released_app_problems(doc: Any) -> list[str]:
    """Everything that would make app v0.1.0 reject `doc`; empty when it would install it.

    The app stops at the first problem; this lists all of one stage, in the app's order
    of stages: strict decode, then schema details, then cross-references.
    """
    out: list[str] = []
    _decode_object(doc, SHAPES["snapshot"], "", out)
    if out:
        return [f"released app v0.1.0: {p.lstrip('/')}" for p in out]
    _semantic(doc, out)
    if not out:
        _cross(doc, out)
    return [f"released app v0.1.0: {p}" for p in out]
