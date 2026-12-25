"""What app 0.1.3 refuses in a `catalog` of format 1 beyond `catalog.1.schema.json`.

Frozen: see the package. Transcribed from the app as released, in its order, and reading
nothing else: `core-model` `catalog/Catalog.kt` (32-bit numbers, days and times that
exist), `net/CatalogSchemaCheck.kt` (order of codes and zones) and
`net/CatalogCrossCheck.kt` (catalog-schema.md section 3).
"""

from __future__ import annotations

import itertools
import re
from collections import defaultdict
from collections.abc import Iterator
from datetime import datetime
from typing import Any

INT_MAX = 2**31 - 1
SPLIT_AIRPORT_TYPES = {"domestic_airport_lounge", "international_airport_lounge"}
LOUNGE_TYPES = SPLIT_AIRPORT_TYPES | {"airport_lounge", "railway_lounge", "lounge_guest_visit"}


def _exists(value: str | None) -> bool:
    """Whether a day or time of the schema's form exists: no 30 February, year 0 or 24:00."""
    try:
        return value is None or bool(datetime(*(int(n) for n in re.findall("[0-9]+", value)[:6])))
    except ValueError:
        return False


def _ascending(values: list[str]) -> bool:
    return all(a < b for a, b in itertools.pairwise(values))


def _codes(values: list[str]) -> bool:
    return all(v[:4] <= v[-4:] for v in values) and _ascending(values)


def _values(s: dict[str, Any], out: list[str]) -> None:
    """The decode and `CatalogSchemaCheck`: every value by itself."""

    def exists(value: str | None, what: str) -> None:
        if not _exists(value):
            out.append(f"{what}: {value} does not exist")

    def int32(value: int | None, what: str) -> None:
        if value is not None and value > INT_MAX:
            out.append(f"{what}: {value} is over 32 bits")

    def citations(items: list[dict[str, Any]], owner: str) -> None:
        for c in items:
            int32(c.get("page"), f"{owner} page")
            exists(c["retrieved_at"], f"{owner} retrieved_at")

    exists(s["generated_at"], "generated_at")
    for i in s["issuers"]:
        citations(i["citations"], f"issuer {i['id']}")
    for p in s["products"]:
        owner = f"product {p['id']}"
        citations(p["citations"], owner)
        if "not_earned" in p:
            citations(p["not_earned"]["citations"], f"{owner} not_earned")
            if not _ascending(p["not_earned"]["categories"]):
                out.append(f"{owner} not_earned categories are not ascending")
            if not _codes(p["not_earned"]["mcc"]):
                out.append(f"{owner} not_earned mcc is backwards or not ascending")
    for r in s["benefit_rules"]:
        owner = f"rule {r['id']}"
        citations(r["citations"], owner)
        exists(r["effective_from"], f"{owner} effective_from")
        exists(r["effective_to"], f"{owner} effective_to")
        int32(r["quota"], f"{owner} quota")
        int32(r.get("quota_limit", {}).get("quota"), f"{owner} quota_limit")
        int32((r["earn"] or {}).get("points"), f"{owner} points")
        for key in ("mcc_include", "mcc_exclude"):
            if not _codes(r.get(key, [])):
                out.append(f"{owner} {key} is backwards or not ascending")
    for cp in s["card_programmes"]:
        owner = f"card programme {cp['product_id']}/{cp['programme_id']}"
        citations(cp["citations"], owner)
        exists(cp["effective_from"], f"{owner} effective_from")
        exists(cp["effective_to"], f"{owner} effective_to")
        for key in ("zones", "except"):
            if not _ascending(cp.get(key, [])):
                out.append(f"{owner} {key} are not ascending")
    for e in s["changelog"]:
        if "citation" in e:
            citations([e["citation"]], f"changelog entry {e['id']}")


def _overlaps(a: dict[str, Any], b: dict[str, Any]) -> bool:
    """Inclusive days, no end is open. Both are four-digit years, so text orders them."""
    end = "9999-12-31"
    return a["effective_from"] <= (b["effective_to"] or end) and b["effective_from"] <= (
        a["effective_to"] or end
    )


def _overlapping(items: list[dict[str, Any]]) -> Iterator[tuple[dict[str, Any], dict[str, Any]]]:
    return (pair for pair in itertools.combinations(items, 2) if _overlaps(*pair))


def _one_count(a: str, b: str) -> bool:
    """One count for both airport types is never beside either of them."""
    return a == b or ("airport_lounge" in (a, b) and bool({a, b} & SPLIT_AIRPORT_TYPES))


def _cross(s: dict[str, Any], out: list[str]) -> None:
    """`CatalogCrossCheck`, rule numbers of catalog-schema.md section 3."""
    for items, key in (
        ("issuers", "id"),
        ("products", "id"),
        ("spend_categories", "id"),
        ("benefit_rules", "id"),
        ("senders", "key"),
    ):
        ids = [x[key] for x in s[items]]
        if len(set(ids)) != len(ids):
            out.append(f"1: {items} have an id twice")

    issuers = {i["id"] for i in s["issuers"]}
    products = {p["id"]: p for p in s["products"]}
    categories = {c["id"] for c in s["spend_categories"]}
    series: dict[str, list[dict[str, Any]]] = defaultdict(list)
    counted: dict[str, list[dict[str, Any]]] = defaultdict(list)

    for p in s["products"]:
        if p["issuer_id"] not in issuers:
            out.append(f"2: product {p['id']} names an unknown issuer")
        if not categories.issuperset(p.get("not_earned", {}).get("categories", ())):
            out.append(f"2: product {p['id']} not_earned names an unknown category")
        if p["upi_capable"] and (p["kind"], p["network"]) != ("credit", "rupay"):
            out.append(f"7: product {p['id']} is upi_capable but not a RuPay credit card")
    for sender in s["senders"]:
        if sender["issuer_id"] not in issuers:
            out.append(f"2: sender {sender['key']} names an unknown issuer")
    for r in s["benefit_rules"]:
        series[r["series"]].append(r)
        if r["benefit_type"] in LOUNGE_TYPES and (r["quota"] is not None or "unlimited" in r):
            counted[r["product_id"]].append(r)
        eligible, excluded = set(r["eligible_categories"]), set(r["excluded_categories"])
        if r["product_id"] not in products:
            out.append(f"2: rule {r['id']} names an unknown product")
        elif products[r["product_id"]]["kind"] == "debit" and r["period"] == "statement_cycle":
            out.append(f"5: rule {r['id']} uses statement_cycle on a debit product")
        if not categories.issuperset(eligible | excluded):
            out.append(f"2: rule {r['id']} names an unknown category")
        if eligible & excluded:
            out.append(f"6: rule {r['id']} includes and excludes a category")
        if set(r.get("mcc_include", ())) & set(r.get("mcc_exclude", ())):
            out.append(f"6: rule {r['id']} includes and excludes a merchant code")

    for name, rules in series.items():
        if len({(r["product_id"], r["benefit_type"]) for r in rules}) > 1:
            out.append(f"3: series {name} spans products or benefit types")
        out += [
            f"3: series {name} has overlapping versions {a['id']} and {b['id']}"
            for a, b in _overlapping(rules)
        ]
    for rules in counted.values():
        out += [
            f"4: two counted lounge series overlap: {a['id']} and {b['id']}"
            for a, b in _overlapping(rules)
            if a["series"] != b["series"] and _one_count(a["benefit_type"], b["benefit_type"])
        ]

    links: dict[tuple[str, str, str], list[dict[str, Any]]] = defaultdict(list)
    for cp in s["card_programmes"]:
        rules = series.get(cp["rule_series"], [])
        links[cp["product_id"], cp["programme_id"], cp["rule_series"]].append(cp)
        if cp["product_id"] not in products:
            out.append(f"2: a card programme names unknown product {cp['product_id']}")
        if not rules or any(r["product_id"] != cp["product_id"] for r in rules):
            out.append(f"9: {cp['rule_series']} is no rule series of {cp['product_id']}")
            continue
        kind = rules[0]["benefit_type"]
        if (
            kind not in LOUNGE_TYPES
            or (kind == "railway_lounge" and "zones" in cp)
            or (kind == "international_airport_lounge" and "zones" not in cp)
        ):
            out.append(f"9: a card programme of {cp['rule_series']} does not fit its rule")
    for (_, _, name), same in links.items():
        if any(_overlapping(same)):
            out.append(f"11: a card programme of {name} is in force twice")

    if s.get("previous_version", 0) >= s["snapshot_version"]:
        out.append("10: previous_version is not lower than snapshot_version")
    for item in (*s["benefit_rules"], *s["card_programmes"]):
        if item["effective_to"] is not None and item["effective_to"] < item["effective_from"]:
            out.append(f"{item.get('id', item.get('rule_series'))} ends before it starts")


def problems(doc: dict[str, Any]) -> list[str]:
    """Why the app refuses `doc`, which matches the schema; empty when it reads it."""
    out: list[str] = []
    _values(doc, out)
    if not out:
        _cross(doc, out)
    return out
