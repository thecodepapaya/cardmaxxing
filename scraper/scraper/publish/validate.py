"""Snapshot validation: catalog.schema.json plus the cross-reference rules of
catalog-schema.md section 3 that the schema cannot express.

The schema is shipped inside this package (``catalog.schema.json``, a copy of
docs/specs/catalog.schema.json; a test keeps the two identical) so the scraper
container does not need the docs tree.
"""

from __future__ import annotations

import json
from collections import defaultdict
from datetime import date
from functools import cache
from importlib import resources
from typing import Any

from jsonschema import Draft202012Validator

# The types a card link may name, and of which a card has one counted series at a time: a
# voucher message names a type, not a series.
LOUNGE_TYPES = (
    "domestic_airport_lounge",
    "international_airport_lounge",
    "airport_lounge",
    "railway_lounge",
    "lounge_guest_visit",
)
# One count for both airport types, so never beside either of them.
SPLIT_AIRPORT_TYPES = frozenset({"domestic_airport_lounge", "international_airport_lounge"})
# What tells card links apart; at most one with the same key is in force on a day.
CARD_LINK_KEY = ("product_id", "programme_id", "rule_series")


class SnapshotInvalid(ValueError):
    """The built snapshot breaks the schema or a cross-reference rule."""

    def __init__(self, problems: list[str]) -> None:
        self.problems = problems
        super().__init__("snapshot is invalid: " + "; ".join(problems[:20]))


@cache
def catalog_schema() -> dict[str, Any]:
    text = resources.files("scraper.publish").joinpath("catalog.schema.json").read_text("utf-8")
    return json.loads(text)


@cache
def _validator() -> Draft202012Validator:
    schema = catalog_schema()
    Draft202012Validator.check_schema(schema)
    return Draft202012Validator(schema)


def schema_problems(doc: dict[str, Any]) -> list[str]:
    out = []
    for err in sorted(_validator().iter_errors(doc), key=lambda e: list(e.absolute_path)):
        path = "/".join(str(p) for p in err.absolute_path) or "(root)"
        out.append(f"schema: {path}: {err.message}")
    return out


def _d(value: str | None) -> date | None:
    return None if value is None else date.fromisoformat(value)


def _overlap(a_from: str, a_to: str | None, b_from: str, b_to: str | None) -> bool:
    """Inclusive ranges, null end = open."""
    af, at, bf, bt = _d(a_from), _d(a_to), _d(b_from), _d(b_to)
    assert af is not None and bf is not None
    return (bt is None or af <= bt) and (at is None or bf <= at)


def _one_count(a: str, b: str) -> bool:
    """Whether two lounge types share the count a voucher message is taken from."""
    if a == b:
        return True
    return "airport_lounge" in (a, b) and bool(SPLIT_AIRPORT_TYPES & {a, b})


def link_problem(benefit_type: str, zones: list[str] | None) -> str | None:
    """Why a card link of a rule of this type with these zones is not allowed, or None."""
    if benefit_type not in LOUNGE_TYPES:
        return f"its rule is a {benefit_type}, not a lounge benefit"
    if benefit_type == "railway_lounge" and zones is not None:
        return "a railway rule has no zones"
    if benefit_type == "international_airport_lounge" and zones is None:
        return "where international visits work is not stated (zones)"
    return None


def crossref_problems(doc: dict[str, Any]) -> list[str]:
    """catalog-schema.md section 3, rules 1 to 11 (8 is the part lounges's, `pack/parts.py`)."""
    p: list[str] = []

    def unique(items: list[dict], key: str, what: str) -> set[str]:
        seen: set[str] = set()
        for it in items:
            k = it.get(key)
            if k in seen:
                p.append(f"rule 1: duplicate {what} {k}")
            seen.add(k)
        return seen

    issuers = unique(doc.get("issuers", []), "id", "issuer")
    products_list = doc.get("products", [])
    products = unique(products_list, "id", "product")
    categories = unique(doc.get("spend_categories", []), "id", "spend category")
    rules = doc.get("benefit_rules", [])
    unique(rules, "id", "benefit rule")
    unique(doc.get("senders", []), "key", "sender")
    product_by_id = {x["id"]: x for x in products_list}

    # Rule 2: references resolve.
    for x in products_list:
        if x["issuer_id"] not in issuers:
            p.append(f"rule 2: product {x['id']} names unknown issuer {x['issuer_id']}")
        for c in x.get("not_earned", {}).get("categories", ()):
            if c not in categories:
                p.append(f"rule 2: product {x['id']} names unknown category {c}")
    for s in doc.get("senders", []):
        if s["issuer_id"] not in issuers:
            p.append(f"rule 2: sender {s['key']} names unknown issuer {s['issuer_id']}")
    for r in rules:
        if r["product_id"] not in products:
            p.append(f"rule 2: rule {r['id']} names unknown product {r['product_id']}")
        for c in (*r["eligible_categories"], *r["excluded_categories"]):
            if c not in categories:
                p.append(f"rule 2: rule {r['id']} names unknown category {c}")
        # Rule 6.
        both = set(r["eligible_categories"]) & set(r["excluded_categories"])
        if both:
            p.append(f"rule 6: rule {r['id']} both allows and excludes {sorted(both)}")
        codes = set(r.get("mcc_include", ())) & set(r.get("mcc_exclude", ()))
        if codes:
            p.append(f"rule 6: rule {r['id']} both includes and excludes MCC {sorted(codes)}")
        # Rule 5.
        prod = product_by_id.get(r["product_id"])
        if prod and prod["kind"] == "debit" and r["period"] == "statement_cycle":
            p.append(f"rule 5: rule {r['id']} on debit product uses statement_cycle")

    # Rule 3: series versions do not overlap and agree on product and type.
    series: dict[str, list[dict]] = defaultdict(list)
    for r in rules:
        series[r["series"]].append(r)
    for name, versions in series.items():
        if len({(v["product_id"], v["benefit_type"]) for v in versions}) > 1:
            p.append(f"rule 3: series {name} mixes products or benefit types")
        for i, a in enumerate(versions):
            for b in versions[i + 1 :]:
                if _overlap(
                    a["effective_from"], a["effective_to"], b["effective_from"], b["effective_to"]
                ):
                    p.append(f"rule 3: {a['id']} and {b['id']} overlap")

    # Rule 4: one counted series per product and lounge type on any date.
    counted = [
        r
        for r in rules
        if r["benefit_type"] in LOUNGE_TYPES and (r["quota"] is not None or r.get("unlimited"))
    ]
    for i, a in enumerate(counted):
        for b in counted[i + 1 :]:
            if (
                a["series"] != b["series"]
                and a["product_id"] == b["product_id"]
                and _one_count(a["benefit_type"], b["benefit_type"])
                and _overlap(
                    a["effective_from"], a["effective_to"], b["effective_from"], b["effective_to"]
                )
            ):
                p.append(f"rule 4: lounge rules {a['id']} and {b['id']} overlap")

    # Rule 7.
    for x in products_list:
        if x["upi_capable"] and not (x["network"] == "rupay" and x["kind"] == "credit"):
            p.append(f"rule 7: product {x['id']} is upi_capable but not RuPay credit")

    # Rules 9 and 11. Whether the list exists is a rule across parts (`pack/parts.py`).
    series_rule = {r["series"]: r for r in rules}
    links: dict[tuple[str, str, str], list[dict]] = defaultdict(list)
    for cp in doc.get("card_programmes", []):
        name = "/".join(cp[k] for k in CARD_LINK_KEY)
        if cp["product_id"] not in products:
            p.append(f"rule 2: card programme names unknown product {cp['product_id']}")
        rule = series_rule.get(cp["rule_series"])
        if rule is None or rule["product_id"] != cp["product_id"]:
            p.append(f"rule 9: card programme {name} names a series that is no rule of the product")
        elif problem := link_problem(rule["benefit_type"], cp.get("zones")):
            p.append(f"rule 9: card programme {name}: {problem}")
        for key in ("zones", "except"):
            if cp.get(key, []) != sorted(cp.get(key, [])):
                p.append(f"rule 9: card programme {name}: {key} is not ascending")
        for other in links[tuple(cp[k] for k in CARD_LINK_KEY)]:
            if _overlap(
                cp["effective_from"],
                cp["effective_to"],
                other["effective_from"],
                other["effective_to"],
            ):
                p.append(f"rule 11: card programme {name} is in force twice")
        links[tuple(cp[k] for k in CARD_LINK_KEY)].append(cp)

    # Rule 10.
    prev = doc.get("previous_version")
    if prev is not None and prev >= doc.get("snapshot_version", 0):
        p.append("rule 10: previous_version is not lower than snapshot_version")
    return p


def validate_snapshot(doc: dict[str, Any]) -> None:
    problems = schema_problems(doc) or crossref_problems(doc)
    if problems:
        raise SnapshotInvalid(problems)
