"""Snapshot validation: catalog.schema.json plus the cross-reference rules of
catalog-schema.md section 3 that the schema cannot express.

The schema is shipped inside this package (``catalog.schema.json``, a copy of
docs/specs/catalog.schema.json; a test keeps the two identical) so the scraper
container does not need the docs tree.

Last comes what the released app accepts (``released.released_app_problems``, P39): the
same contract stated a second time, from the app's code as tagged v0.1.0 and without
reading the schema file. A document that passes the first two always passes it; it
fails only when the schema or the builder has moved past what phones in use can read.
"""

from __future__ import annotations

import json
from collections import defaultdict
from datetime import date
from functools import cache
from importlib import resources
from typing import Any

from jsonschema import Draft202012Validator

from scraper.publish.released import released_app_problems

LOUNGE_TYPES = ("domestic_airport_lounge", "international_airport_lounge", "railway_lounge")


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


def crossref_problems(doc: dict[str, Any]) -> list[str]:
    """catalog-schema.md section 3, rules 1 to 10."""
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
    programmes = unique(doc.get("lounge_programmes", []), "id", "lounge programme")
    lounges = doc.get("lounges", [])
    unique(lounges, "id", "lounge")
    unique(doc.get("senders", []), "key", "sender")
    product_by_id = {x["id"]: x for x in products_list}

    # Rule 2: references resolve.
    for x in products_list:
        if x["issuer_id"] not in issuers:
            p.append(f"rule 2: product {x['id']} names unknown issuer {x['issuer_id']}")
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
        # Rule 5.
        prod = product_by_id.get(r["product_id"])
        if prod and prod["kind"] == "debit" and r["period"] == "statement_cycle":
            p.append(f"rule 5: rule {r['id']} on debit product uses statement_cycle")
    for lounge in lounges:
        for pid in lounge["programme_ids"]:
            if pid not in programmes:
                p.append(f"rule 2: lounge {lounge['id']} names unknown programme {pid}")
        # Rule 8.
        if (lounge["zone"] is None) != (lounge["kind"] == "railway"):
            p.append(f"rule 8: lounge {lounge['id']} zone does not match its kind")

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

    # Rule 4: one quota series per product and benefit type on any date.
    quota = [r for r in rules if r["quota"] is not None]
    for i, a in enumerate(quota):
        for b in quota[i + 1 :]:
            if (
                a["series"] != b["series"]
                and a["product_id"] == b["product_id"]
                and a["benefit_type"] == b["benefit_type"]
                and _overlap(
                    a["effective_from"], a["effective_to"], b["effective_from"], b["effective_to"]
                )
            ):
                p.append(f"rule 4: quota rules {a['id']} and {b['id']} overlap")

    # Rule 7.
    for x in products_list:
        if x["upi_capable"] and not (x["network"] == "rupay" and x["kind"] == "credit"):
            p.append(f"rule 7: product {x['id']} is upi_capable but not RuPay credit")

    # Rule 9.
    series_product = {r["series"]: r["product_id"] for r in rules}
    for cp in doc.get("card_programmes", []):
        if cp["product_id"] not in products:
            p.append(f"rule 2: card programme names unknown product {cp['product_id']}")
        if cp["programme_id"] not in programmes:
            p.append(f"rule 2: card programme names unknown programme {cp['programme_id']}")
        if series_product.get(cp["rule_series"]) != cp["product_id"]:
            p.append(
                f"rule 9: card programme {cp['product_id']}/{cp['programme_id']} names series"
                f" {cp['rule_series']} that is not a rule of that product"
            )

    # Rule 10.
    prev = doc.get("previous_version")
    if prev is not None and prev >= doc.get("snapshot_version", 0):
        p.append("rule 10: previous_version is not lower than snapshot_version")
    return p


def validate_snapshot(doc: dict[str, Any]) -> None:
    problems = schema_problems(doc) or crossref_problems(doc) or released_app_problems(doc)
    if problems:
        raise SnapshotInvalid(problems)
