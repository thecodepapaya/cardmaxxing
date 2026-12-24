#!/usr/bin/env python3
"""Catalog seed tool: validate catalog_seed.json, generate the SQL seed files, load them.

    seedtool.py check                      validate the seed and confirm generated files are current
    seedtool.py generate                   rewrite the generated SQL and JSON files from catalog_seed.json
    seedtool.py load --database-url URL    apply the SQL seeds (once each) and verify the rows

Run with:  uv run --no-project --python 3.12 --with jsonschema --with "psycopg[binary]" \
               python db/seeds/catalog/seedtool.py check

catalog_seed.json is the hand-edited source of truth. The SQL files are generated from it so the
Go migration runner (server-interfaces.md 3.2) can apply them unchanged, and so a typo cannot drift
between the JSON and the SQL. Benefit rules, card programmes, grace days and fees are not table
columns: in the database they are extracted facts that need a stored raw document. They are emitted
to catalog_facts.generated.json as reviewed candidates with their citations, for the scraper's
first runs and the review page.
"""
from __future__ import annotations

import argparse
import copy
import datetime as dt
import json
import re
import sys
from pathlib import Path
from typing import Any

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent.parent
SEED_FILE = HERE / "catalog_seed.json"
SCHEMA_FILE = REPO / "docs" / "specs" / "catalog.schema.json"
FACTS_FILE = HERE / "catalog_facts.generated.json"

ID_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{0,79}$")
KEY_RE = re.compile(r"^[a-z][a-z0-9_]{0,63}$")
MERCHANT_RE = re.compile(r"^[a-z0-9][a-z0-9 _.&-]{0,63}$")

# Tier is fixed by source type (0001_init.sql, sources_tier_matches_type).
TIER_BY_TYPE = {
    "issuer_document": 1,
    "issuer_page": 2,
    "network_page": 3,
    "lounge_programme_page": 3,
    "community": 4,
}
URL_STATUSES = {"ok", "blocked", "linked"}
QUOTA_TYPES = {"domestic_airport_lounge", "international_airport_lounge", "railway_lounge"}

# Generated SQL files, in apply order. They are written to the top level of db/seeds
# (SEEDS_DIR), where every loader applies them in lexical order: 01xx catalog, 02xx
# lounges, 03xx SMS senders and templates (db/seeds/README.md).
SQL_FILES = [
    "0100_catalog_spend_categories.sql",
    "0101_catalog_spend_categories_d85.sql",
    "0102_catalog_spend_categories_d86.sql",
    "0110_catalog_issuers.sql",
    "0120_catalog_card_products.sql",
    "0130_catalog_lounge_programmes.sql",
    "0140_catalog_sources.sql",
]

# Spend categories by the seed file that adds them. The API applies each seed file once
# (server-interfaces.md 3.2), so a category added after a file was first applied must go into a
# new file, or databases seeded earlier never get it. A category's "added_by" (a decision number)
# picks its file; categories without one are the original list in 0100. Never move a category
# between files: 0100 must stay byte-identical once applied.
CATEGORY_FILES = {
    None: "0100_catalog_spend_categories.sql",
    "D85": "0101_catalog_spend_categories_d85.sql",
    "D86": "0102_catalog_spend_categories_d86.sql",
}

SEEDS_ROOT = REPO / "db" / "seeds"  # SEEDS_DIR default (server-interfaces.md 3.2); the SQL lives here

SNAPSHOT_OPEN_START = "2000-01-01"  # how the snapshot renders a NULL effective_from


class SeedError(Exception):
    def __init__(self, errors: list[str]):
        super().__init__("\n".join(errors))
        self.errors = errors


# ---------------------------------------------------------------------------
# Loading and expansion
# ---------------------------------------------------------------------------

def load_seed(path: Path = SEED_FILE) -> dict[str, Any]:
    with path.open(encoding="utf-8") as fh:
        return json.load(fh)


def expand_coral_milestones(seed: dict[str, Any]) -> list[dict[str, Any]]:
    """Turn the stepped Coral milestone into one threshold rule per step."""
    spec = seed.get("coral_milestones")
    if not spec:
        return []
    rules = []
    points_total = spec["first_points"]
    threshold = spec["first_threshold_rupees"]
    first = True
    while points_total <= spec["max_points"]:
        lakhs = threshold // 100000
        series = f"{spec['product_id']}.milestone-{lakhs}l"
        given = spec["first_points"] if first else spec["step_points"]
        rules.append({
            "rule": {
                "id": f"{series}.v1",
                "series": series,
                "product_id": spec["product_id"],
                "benefit_type": "milestone_reward",
                "title": f"Rs {lakhs} lakh annual spend milestone",
                "period": "card_anniversary_year",
                "quota": None,
                "spend_gate": {"threshold_paise": threshold * 100, "measured_over": "current_period"},
                "earn": None,
                "cap": None,
                "eligible_categories": [],
                "eligible_merchants": [],
                "excluded_categories": [],
                "upi_spend_counts": True,
                "delivery": "reward_points",
                "reward_description": f"{given:,} reward points",
                "effective_from": None,
                "effective_to": None,
            },
            "verified": spec["verified"],
            "verification_note": (spec.get("verification_note") or "") + (" " if spec.get("verification_note") else "")
                                 + "Expanded from the stepped milestone: "
                                 f"{spec['first_points']:,} points at Rs {spec['first_threshold_rupees'] // 100000} lakh, "
                                 f"then {spec['step_points']:,} per further Rs {spec['step_rupees'] // 100000} lakh, "
                                 f"up to {spec['max_points']:,} points a card year.",
            "citations": copy.deepcopy(spec["citations"]),
        })
        first = False
        threshold += spec["step_rupees"]
        points_total += spec["step_points"]
    return rules


def all_rules(seed: dict[str, Any]) -> list[dict[str, Any]]:
    return list(seed["benefit_rules"]) + expand_coral_milestones(seed)


# ---------------------------------------------------------------------------
# Validation
# ---------------------------------------------------------------------------

def _rule_schema_validator(definition: str = "benefit_rule"):
    import jsonschema  # imported lazily so `generate` output stays reviewable without it

    schema = json.loads(SCHEMA_FILE.read_text(encoding="utf-8"))
    sub = {
        "$schema": schema.get("$schema", "https://json-schema.org/draft/2020-12/schema"),
        "$defs": schema["$defs"],
        "$ref": f"#/$defs/{definition}",
    }
    cls = jsonschema.validators.validator_for(sub)
    cls.check_schema(sub)
    return cls(sub)


def _snapshot_shaped(rule: dict[str, Any], citations: list[dict[str, Any]], sources: dict[str, dict]) -> dict:
    """The rule (or card programme) as the snapshot builder would render it, with placeholder hashes."""
    out = dict(rule)
    if out["effective_from"] is None:
        out["effective_from"] = SNAPSHOT_OPEN_START
    out["citations"] = _snapshot_citations(citations, sources)
    return out


def _snapshot_citations(citations: list[dict[str, Any]], sources: dict[str, dict]) -> list[dict]:
    rendered = []
    for c in citations:
        src = sources.get(c["source"], {})
        cit = {
            "source_id": "1",
            "tier": min(TIER_BY_TYPE.get(src.get("source_type"), 3), 3),
            "url": src.get("url", "https://invalid.example"),
            "document_sha256": "0" * 64,
            "quote": c["quote"],
            "retrieved_at": "2026-12-23T00:00:00Z",
        }
        if c.get("page") is not None:
            cit["page"] = c["page"]
        rendered.append(cit)
    return rendered


CARD_PROGRAMME_FIELDS = ("product_id", "programme_id", "rule_series", "effective_from", "effective_to")


def card_programme_shaped(cp: dict[str, Any], sources: dict[str, dict]) -> dict:
    """A card programme as the snapshot renders it (catalog.schema.json $defs/card_programme)."""
    return _snapshot_shaped({k: cp.get(k) for k in CARD_PROGRAMME_FIELDS}, cp.get("citations", []), sources)


def _parse_date(value: str | None) -> dt.date | None:
    return None if value is None else dt.date.fromisoformat(value)


def _overlap(a_from, a_to, b_from, b_to) -> bool:
    lo = dt.date.min
    hi = dt.date.max
    return (a_from or lo) <= (b_to or hi) and (b_from or lo) <= (a_to or hi)


def _check_citations(where: str, cits: list[dict], verified: bool, sources: dict, errors: list[str]) -> None:
    if not cits:
        errors.append(f"{where}: needs at least one citation")
        return
    good = 0
    for c in cits:
        src = sources.get(c.get("source"))
        if src is None:
            errors.append(f"{where}: citation source {c.get('source')!r} is not in sources")
            continue
        if not isinstance(c.get("quote"), str) or not c["quote"].strip() or len(c["quote"]) > 1000:
            errors.append(f"{where}: citation quote must be 1..1000 characters")
        if c.get("page") is not None and (not isinstance(c["page"], int) or c["page"] < 1):
            errors.append(f"{where}: citation page must be a positive integer or null")
        if TIER_BY_TYPE[src["source_type"]] <= 3 and src["url_status"] == "ok":
            good += 1
    if verified and good == 0:
        errors.append(f"{where}: verified but no citation comes from a fetched tier 1-3 source")


def validate(seed: dict[str, Any], *, use_schema: bool = True) -> list[dict[str, Any]]:
    """Validate the seed. Returns the expanded rule list; raises SeedError listing every problem."""
    errors: list[str] = []

    def unique(kind: str, values: list[str]) -> set[str]:
        seen: set[str] = set()
        for v in values:
            if v in seen:
                errors.append(f"duplicate {kind} {v!r}")
            seen.add(v)
        return seen

    categories = unique("spend category", [c["id"] for c in seed["spend_categories"]])
    for c in seed["spend_categories"]:
        if not KEY_RE.match(c["id"]) or not c["name"].strip():
            errors.append(f"spend category {c['id']!r}: bad id or empty name")
        if c.get("added_by") not in CATEGORY_FILES:
            errors.append(f"spend category {c['id']!r}: unknown added_by {c.get('added_by')!r} "
                          "(add its seed file to CATEGORY_FILES)")

    issuers = unique("issuer", [i["id"] for i in seed["issuers"]])
    unique("issuer name", [i["name"] for i in seed["issuers"]])
    products = {p["id"]: p for p in seed["products"]}
    unique("product", [p["id"] for p in seed["products"]])
    unique("product (issuer, name, network)", [f"{p['issuer_id']}|{p['name']}|{p['network']}" for p in seed["products"]])
    programmes = unique("lounge programme", [p["id"] for p in seed["lounge_programmes"]])
    unique("lounge programme name", [p["name"] for p in seed["lounge_programmes"]])
    sources = {s["key"]: s for s in seed["sources"]}
    unique("source key", [s["key"] for s in seed["sources"]])
    unique("source url", [s["url"] for s in seed["sources"]])

    for i in seed["issuers"]:
        if not ID_RE.match(i["id"]):
            errors.append(f"issuer {i['id']!r}: bad id")
        if not 1 <= len(i["short_name"]) <= 24:
            errors.append(f"issuer {i['id']}: short_name must be 1..24 characters")
        if i.get("website") and not i["website"].startswith(("http://", "https://")):
            errors.append(f"issuer {i['id']}: website must be http(s)")
        grace = i.get("typical_grace_days")
        if grace is not None:
            if not isinstance(grace["value"], int) or not 0 <= grace["value"] <= 60:
                errors.append(f"issuer {i['id']}: typical_grace_days must be 0..60")
            _check_citations(f"issuer {i['id']} grace days", grace["citations"], grace["verified"], sources, errors)

    for p in seed["products"]:
        where = f"product {p['id']}"
        if not ID_RE.match(p["id"]):
            errors.append(f"{where}: bad id")
        if p["issuer_id"] not in issuers:
            errors.append(f"{where}: unknown issuer {p['issuer_id']!r}")
        if p["kind"] not in ("credit", "debit"):
            errors.append(f"{where}: bad kind")
        if p["network"] not in ("visa", "mastercard", "rupay", "amex", "diners"):
            errors.append(f"{where}: bad network")
        if p["status"] not in ("active", "discontinued"):
            errors.append(f"{where}: bad status")
        if not 1 <= len(p["short_name"]) <= 40:
            errors.append(f"{where}: short_name must be 1..40 characters")
        # Cross-reference rule 7.
        if p["upi_capable"] and not (p["network"] == "rupay" and p["kind"] == "credit"):
            errors.append(f"{where}: upi_capable is only allowed on RuPay credit products")
        if any(not a.strip() for a in p["aliases"]):
            errors.append(f"{where}: empty alias")
        if p.get("network_citations") is not None:
            _check_citations(f"{where} network", p["network_citations"], True, sources, errors)
        if "fee_facts" in p:
            # server-interfaces.md 4.4: a card_product fact has only field 'fees' = {joining_paise, annual_paise}.
            errors.append(f"{where}: fee_facts is not a catalog field; give full fees or list the gap in GAPS.md")
        fees = p.get("fees")
        if fees is not None:
            for k in ("joining_paise", "annual_paise"):
                if not isinstance(fees.get(k), int) or fees[k] < 0:
                    errors.append(f"{where}: fees.{k} must be a non-negative integer")
            _check_citations(f"{where} fees", fees["citations"], fees["verified"], sources, errors)
        if p.get("digital_only_citations"):
            _check_citations(f"{where} digital_only", p["digital_only_citations"], True, sources, errors)

    for lp in seed["lounge_programmes"]:
        if not ID_RE.match(lp["id"]):
            errors.append(f"lounge programme {lp['id']!r}: bad id")
        if lp["operator"] not in ("visa", "mastercard", "rupay", "amex", "diners", "aggregator", "issuer"):
            errors.append(f"lounge programme {lp['id']}: bad operator")

    for s in seed["sources"]:
        where = f"source {s['key']}"
        if not s["url"].startswith(("http://", "https://")):
            errors.append(f"{where}: url must be http(s)")
        if s["source_type"] not in TIER_BY_TYPE:
            errors.append(f"{where}: bad source_type {s['source_type']!r}")
        if s["format"] not in ("pdf", "html"):
            errors.append(f"{where}: bad format")
        if s["cadence"] not in ("daily", "weekly", "monthly"):
            errors.append(f"{where}: bad cadence")
        if s["url_status"] not in URL_STATUSES:
            errors.append(f"{where}: bad url_status")
        if s["issuer_id"] is not None and s["issuer_id"] not in issuers:
            errors.append(f"{where}: unknown issuer {s['issuer_id']!r}")
        if s["card_product_id"] is not None:
            prod = products.get(s["card_product_id"])
            if prod is None:
                errors.append(f"{where}: unknown product {s['card_product_id']!r}")
            elif s["issuer_id"] != prod["issuer_id"]:
                errors.append(f"{where}: issuer does not match the product's issuer")
        if s["programme_id"] is not None and s["programme_id"] not in programmes:
            errors.append(f"{where}: unknown programme {s['programme_id']!r}")

    # Every product needs at least one source, so the scraper has something to fetch.
    for pid in products:
        if not any(s["card_product_id"] == pid for s in seed["sources"]):
            errors.append(f"product {pid}: no source in the registry")

    rules = all_rules(seed)
    validator = _rule_schema_validator() if use_schema else None
    unique("rule id", [r["rule"]["id"] for r in rules])
    series_info: dict[str, tuple[str, str]] = {}
    by_series: dict[str, list[dict]] = {}
    for entry in rules:
        rule = entry["rule"]
        where = f"rule {rule.get('id')}"
        if not ID_RE.match(rule["id"]) or not ID_RE.match(rule["series"]):
            errors.append(f"{where}: bad id or series")
        if len(rule["series"]) > 60:
            errors.append(f"{where}: series longer than 60 characters (server-interfaces.md 4.4)")
        prod = products.get(rule["product_id"])
        if prod is None:
            errors.append(f"{where}: unknown product {rule['product_id']!r}")
        # Cross-reference rule 5.
        elif prod["kind"] == "debit" and rule["period"] == "statement_cycle":
            errors.append(f"{where}: debit products cannot use statement_cycle")
        for key in rule["eligible_categories"] + rule["excluded_categories"]:
            if key not in categories:
                errors.append(f"{where}: unknown spend category {key!r}")
        # Cross-reference rule 6.
        both = set(rule["eligible_categories"]) & set(rule["excluded_categories"])
        if both:
            errors.append(f"{where}: categories both eligible and excluded: {sorted(both)}")
        for m in rule["eligible_merchants"]:
            if not MERCHANT_RE.match(m) or re.sub(r"[^a-z0-9]+", " ", m).strip() != m:
                errors.append(f"{where}: merchant key {m!r} is not in normalised form")
        try:
            frm, to = _parse_date(rule["effective_from"]), _parse_date(rule["effective_to"])
            if frm and to and to < frm:
                errors.append(f"{where}: effective_to before effective_from")
        except ValueError:
            errors.append(f"{where}: bad date")
        if not isinstance(entry.get("verified"), bool):
            errors.append(f"{where}: verified must be true or false")
        if not entry.get("verified") and not entry.get("verification_note"):
            errors.append(f"{where}: unverified rules need a verification_note")
        _check_citations(where, entry.get("citations", []), bool(entry.get("verified")), sources, errors)
        if validator is not None:
            for err in validator.iter_errors(_snapshot_shaped(rule, entry.get("citations", []), sources)):
                path = "/".join(str(p) for p in err.absolute_path)
                errors.append(f"{where}: schema: {path}: {err.message}")
        # Cross-reference rule 3: a series shares product and benefit type.
        info = (rule["product_id"], rule["benefit_type"])
        if series_info.setdefault(rule["series"], info) != info:
            errors.append(f"{where}: series {rule['series']} mixes products or benefit types")
        by_series.setdefault(rule["series"], []).append(rule)

    # Cross-reference rule 3: versions of one series do not overlap.
    for series, versions in by_series.items():
        for i, a in enumerate(versions):
            for b in versions[i + 1:]:
                if _overlap(_parse_date(a["effective_from"]), _parse_date(a["effective_to"]),
                            _parse_date(b["effective_from"]), _parse_date(b["effective_to"])):
                    errors.append(f"series {series}: versions {a['id']} and {b['id']} overlap")

    # Cross-reference rule 4: one quota series per product and lounge type on any date.
    quota_rules = [r["rule"] for r in rules if r["rule"]["quota"] is not None]
    for i, a in enumerate(quota_rules):
        for b in quota_rules[i + 1:]:
            if (a["series"] != b["series"] and a["product_id"] == b["product_id"]
                    and a["benefit_type"] == b["benefit_type"]
                    and _overlap(_parse_date(a["effective_from"]), _parse_date(a["effective_to"]),
                                 _parse_date(b["effective_from"]), _parse_date(b["effective_to"]))):
                errors.append(f"rules {a['id']} and {b['id']}: two quota series for one product and type")

    # Cross-reference rule 9, plus the citation and date rules every fact follows (D10).
    cp_validator = _rule_schema_validator("card_programme") if use_schema else None
    for cp in seed["card_programmes"]:
        where = f"card programme {cp['product_id']}/{cp['programme_id']}"
        if not isinstance(cp.get("verified"), bool):
            errors.append(f"{where}: verified must be true or false")
        _check_citations(where, cp.get("citations", []), bool(cp.get("verified")), sources, errors)
        try:
            frm, to = _parse_date(cp.get("effective_from")), _parse_date(cp.get("effective_to"))
            if frm and to and to < frm:
                errors.append(f"{where}: effective_to before effective_from")
        except ValueError:
            errors.append(f"{where}: bad date")
        if "effective_from" not in cp or "effective_to" not in cp:
            errors.append(f"{where}: effective_from and effective_to are required (null for open)")
        elif cp_validator is not None:
            for err in cp_validator.iter_errors(card_programme_shaped(cp, sources)):
                path = "/".join(str(x) for x in err.absolute_path)
                errors.append(f"{where}: schema: {path}: {err.message}")
        if cp["product_id"] not in products:
            errors.append(f"{where}: unknown product")
        if cp["programme_id"] not in programmes:
            errors.append(f"{where}: unknown programme")
        owner = series_info.get(cp["rule_series"])
        if owner is None:
            errors.append(f"{where}: rule series {cp['rule_series']} does not exist")
        elif owner[0] != cp["product_id"] or owner[1] not in QUOTA_TYPES:
            errors.append(f"{where}: rule series {cp['rule_series']} is not a lounge series of this product")

    if errors:
        raise SeedError(errors)
    return rules


# ---------------------------------------------------------------------------
# Generation
# ---------------------------------------------------------------------------

def q(value: Any) -> str:
    """SQL literal."""
    if value is None:
        return "NULL"
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, int):
        return str(value)
    return "'" + str(value).replace("'", "''") + "'"


def q_array(values: list[str]) -> str:
    if not values:
        return "'{}'::text[]"
    return "ARRAY[" + ", ".join(q(v) for v in values) + "]::text[]"


HEADER = """-- GENERATED by db/seeds/catalog/seedtool.py from catalog_seed.json. Do not edit by hand:
-- edit catalog_seed.json and run `seedtool.py generate`.
-- {what}
-- Seeds run once (server-interfaces.md 3.2). ON CONFLICT DO NOTHING keeps a re-run harmless.
"""


def _values_block(rows: list[str]) -> str:
    return ",\n".join("    " + r for r in rows)


def generate_sql(seed: dict[str, Any]) -> dict[str, str]:
    files: dict[str, str] = {}

    for added_by, name in CATEGORY_FILES.items():
        rows = [f"({q(c['id'])}, {q(c['name'])})" for c in seed["spend_categories"]
                if c.get("added_by") == added_by]
        what = ("Spend categories: the closed list of category keys used by benefit rules." if added_by is None
                else f"Spend categories added by {added_by} (docs/notes/decisions.md). A new file, not an edit of\n"
                     "-- 0100, so databases that already applied 0100 get these rows too.")
        files[name] = (
            HEADER.format(what=what)
            + "\nINSERT INTO spend_categories (id, name) VALUES\n"
            + _values_block(rows) + "\nON CONFLICT (id) DO NOTHING;\n")

    rows = [f"({q(i['id'])}, {q(i['name'])}, {q(i['short_name'])}, 'IN', {q(i.get('website'))})"
            for i in seed["issuers"]]
    files["0110_catalog_issuers.sql"] = (
        HEADER.format(what="Issuers of the seeded cards. Grace days are facts, see catalog_facts.generated.json.")
        + "\nINSERT INTO issuers (id, name, short_name, country, website) VALUES\n"
        + _values_block(rows) + "\nON CONFLICT (id) DO NOTHING;\n")

    rows = [
        f"({q(p['id'])}, {q(p['issuer_id'])}, {q(p['name'])}, {q(p['short_name'])}, {q(p['kind'])}, "
        f"{q(p['network'])}, {q(p['digital_only'])}, {q(p['upi_capable'])}, {q(p['co_brand'])}, "
        f"{q_array(p['aliases'])}, {q(p['status'])})"
        for p in seed["products"]
    ]
    files["0120_catalog_card_products.sql"] = (
        HEADER.format(what="Card products. Fees and benefits are facts, see catalog_facts.generated.json.")
        + "\nINSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, digital_only,\n"
        + "                           upi_capable, co_brand, aliases, status) VALUES\n"
        + _values_block(rows) + "\nON CONFLICT (id) DO NOTHING;\n")

    rows = [f"({q(lp['id'])}, {q(lp['name'])}, {q(lp['operator'])}, {q(lp.get('website'))})"
            for lp in seed["lounge_programmes"]]
    files["0130_catalog_lounge_programmes.sql"] = (
        HEADER.format(what="Lounge programmes that the seeded cards' lounge rules are spent at.")
        + "\nINSERT INTO lounge_programmes (id, name, operator, website) VALUES\n"
        + _values_block(rows) + "\nON CONFLICT (id) DO NOTHING;\n")

    rows = []
    for s in seed["sources"]:
        desc = s["description"]
        if s["url_status"] != "ok":
            desc = f"[url {s['url_status']} on {seed['researched_on']}, unverified] {desc}"
        rows.append(
            f"({q(s['url'])}, {TIER_BY_TYPE[s['source_type']]}, {q(s['source_type'])}, {q(s['format'])}, "
            f"{q(s['cadence'])}, {q(s['issuer_id'])}, {q(s['card_product_id'])}, {q(s['programme_id'])}, "
            f"{q(desc)})")
    files["0140_catalog_sources.sql"] = (
        HEADER.format(what="Source registry: issuer pages and PDFs, lounge lists, network and programme pages.")
        + "\n-- Existing URLs are filtered out before the insert, so a re-run draws no sources.id values.\n"
        + "INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id, card_product_id,\n"
        + "                     programme_id, description)\n"
        + "SELECT v.url, v.tier, v.source_type, v.format, v.cadence, v.issuer_id, v.card_product_id,\n"
        + "       v.programme_id, v.description\n"
        + "  FROM (VALUES\n"
        + _values_block(rows)
        + "\n  ) AS v(url, tier, source_type, format, cadence, issuer_id, card_product_id, programme_id, description)\n"
        + " WHERE NOT EXISTS (SELECT 1 FROM sources s WHERE s.url = v.url)\n"
        + "ON CONFLICT (url) DO NOTHING;\n")
    return files


def generate_facts(seed: dict[str, Any], rules: list[dict[str, Any]]) -> str:
    sources = {s["key"]: s for s in seed["sources"]}

    def cites(cits: list[dict]) -> list[dict]:
        out = []
        for c in cits:
            src = sources[c["source"]]
            out.append({"url": src["url"], "source_type": src["source_type"],
                        "tier": TIER_BY_TYPE[src["source_type"]], "page": c.get("page"), "quote": c["quote"]})
        return out

    facts: dict[str, Any] = {
        "generated_from": "catalog_seed.json",
        "researched_on": seed["researched_on"],
        "note": "Candidate catalog facts with citations. Not loaded into extracted_facts: a fact needs the raw "
                "document it cites (raw_documents), which only the scraper's fetch stage stores. "
                "verified=false entries must go through review before publishing.",
        "issuer_grace_days": [
            {"issuer_id": i["id"], "value": i["typical_grace_days"]["value"],
             "verified": i["typical_grace_days"]["verified"],
             "verification_note": i["typical_grace_days"].get("verification_note"),
             "citations": cites(i["typical_grace_days"]["citations"])}
            for i in seed["issuers"] if i.get("typical_grace_days")
        ],
        "product_fees": [],
        "card_programmes": [
            {**{k: cp[k] for k in CARD_PROGRAMME_FIELDS},
             "fact": {"entity_type": "card_programme", "entity_id": f"{cp['product_id']}:{cp['programme_id']}",
                      "field": "rule_series", "value": cp["rule_series"],
                      "effective_from": cp["effective_from"], "effective_to": _half_open(cp["effective_to"])},
             "verified": cp["verified"], "verification_note": cp.get("verification_note"),
             "citations": cites(cp["citations"])}
            for cp in seed["card_programmes"]
        ],
        "benefit_rules": [],
    }
    facts["product_networks"] = [
        {"product_id": p["id"], "network": p["network"], "verification_note": p.get("verification_note"),
         "citations": cites(p["network_citations"])}
        for p in seed["products"] if p.get("network_citations")
    ]
    for p in seed["products"]:
        if p.get("fees"):
            facts["product_fees"].append({
                "product_id": p["id"], "joining_paise": p["fees"]["joining_paise"],
                "annual_paise": p["fees"]["annual_paise"], "verified": p["fees"]["verified"],
                "verification_note": p["fees"].get("verification_note"), "citations": cites(p["fees"]["citations"])})
    for entry in sorted(rules, key=lambda e: e["rule"]["id"]):
        facts["benefit_rules"].append({
            "rule": entry["rule"], "fact": rule_fact(entry["rule"]), "verified": entry["verified"],
            "verification_note": entry.get("verification_note"), "citations": cites(entry["citations"])})
    return json.dumps(facts, indent=2, ensure_ascii=False) + "\n"


def rule_fact(rule: dict[str, Any]) -> dict[str, Any]:
    """The extracted_facts row a rule becomes (server-interfaces.md 4.4): half-open dates."""
    value = {k: v for k, v in rule.items()
             if k not in ("id", "series", "effective_from", "effective_to", "citations")}
    return {
        "entity_type": "benefit_rule", "entity_id": rule["series"], "field": "rule", "value": value,
        "effective_from": rule["effective_from"], "effective_to": _half_open(rule["effective_to"]),
    }


def _half_open(inclusive_to: str | None) -> str | None:
    """Snapshot dates are inclusive; database dates are half-open (effective_to exclusive)."""
    return None if inclusive_to is None else (dt.date.fromisoformat(inclusive_to) + dt.timedelta(days=1)).isoformat()


def expected_outputs(seed: dict[str, Any], rules: list[dict[str, Any]]) -> dict[Path, str]:
    out = {SEEDS_ROOT / name: text for name, text in generate_sql(seed).items()}
    out[FACTS_FILE] = generate_facts(seed, rules)
    return out


# ---------------------------------------------------------------------------
# Loading into Postgres
# ---------------------------------------------------------------------------

def record_name(sql_file: str) -> str:
    """schema_migrations name: 'seed:' + the file name without '.sql', exactly as the API runner
    records a top-level SEEDS_DIR file (server-interfaces.md 3.2 step 4)."""
    return "seed:" + (SEEDS_ROOT / sql_file).relative_to(SEEDS_ROOT).with_suffix("").as_posix()


MIGRATIONS_TABLE = """CREATE TABLE IF NOT EXISTS schema_migrations (
    name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())"""


def load(database_url: str, seed: dict[str, Any]) -> dict[str, int]:
    """Apply each generated SQL file once (recorded as record_name(file)) and verify the rows."""
    import psycopg

    applied: dict[str, int] = {}
    with psycopg.connect(database_url, autocommit=False) as conn:
        with conn.transaction():
            conn.execute("SELECT pg_advisory_lock(hashtext('schema_migrations'))")
            conn.execute(MIGRATIONS_TABLE)
        try:
            for name in SQL_FILES:
                record = record_name(name)
                with conn.transaction():
                    done = conn.execute("SELECT 1 FROM schema_migrations WHERE name = %s", (record,)).fetchone()
                    if done:
                        applied[name] = 0
                        continue
                    conn.execute((SEEDS_ROOT / name).read_text(encoding="utf-8"))
                    conn.execute("INSERT INTO schema_migrations (name) VALUES (%s)", (record,))
                    applied[name] = 1
        finally:
            with conn.transaction():
                conn.execute("SELECT pg_advisory_unlock(hashtext('schema_migrations'))")
        verify_rows(conn, seed)
    return applied


def verify_rows(conn, seed: dict[str, Any]) -> None:
    """Every seeded id and URL is present, with the tier the type demands."""
    errors = []

    def missing(table: str, column: str, wanted: list[str]) -> None:
        got = {r[0] for r in conn.execute(f"SELECT {column} FROM {table} WHERE {column} = ANY(%s)", (wanted,))}
        for w in wanted:
            if w not in got:
                errors.append(f"{table}: {w} missing after load")

    missing("spend_categories", "id", [c["id"] for c in seed["spend_categories"]])
    missing("issuers", "id", [i["id"] for i in seed["issuers"]])
    missing("card_products", "id", [p["id"] for p in seed["products"]])
    missing("lounge_programmes", "id", [p["id"] for p in seed["lounge_programmes"]])
    missing("sources", "url", [s["url"] for s in seed["sources"]])
    for s in seed["sources"]:
        row = conn.execute("SELECT tier, source_type FROM sources WHERE url = %s", (s["url"],)).fetchone()
        if row and (row[0], row[1]) != (TIER_BY_TYPE[s["source_type"]], s["source_type"]):
            errors.append(f"sources: {s['url']} has tier/type {row}, expected {s['source_type']}")
    if errors:
        raise SeedError(errors)


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------

def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="cmd", required=True)
    sub.add_parser("check")
    sub.add_parser("generate")
    p_load = sub.add_parser("load")
    p_load.add_argument("--database-url", required=True)
    args = parser.parse_args(argv)

    seed = load_seed()
    try:
        rules = validate(seed)
    except SeedError as exc:
        print("catalog seed is invalid:", *exc.errors, sep="\n  ", file=sys.stderr)
        return 1

    if args.cmd == "generate":
        for path, text in expected_outputs(seed, rules).items():
            path.write_text(text, encoding="utf-8")
            print(f"wrote {path.relative_to(REPO)}")
        return 0

    stale = [p for p, text in expected_outputs(seed, rules).items()
             if not p.exists() or p.read_text(encoding="utf-8") != text]
    if stale:
        print("generated files are out of date; run `seedtool.py generate`:",
              *[str(p.relative_to(REPO)) for p in stale], sep="\n  ", file=sys.stderr)
        return 1

    if args.cmd == "check":
        verified = sum(1 for r in rules if r["verified"])
        print(f"ok: {len(seed['issuers'])} issuers, {len(seed['products'])} products, "
              f"{len(seed['sources'])} sources, {len(rules)} rules ({verified} verified)")
        return 0

    try:
        applied = load(args.database_url, seed)
    except SeedError as exc:
        print("load verification failed:", *exc.errors, sep="\n  ", file=sys.stderr)
        return 1
    for name, n in applied.items():
        print(f"{'applied' if n else 'already applied'}: {name}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
