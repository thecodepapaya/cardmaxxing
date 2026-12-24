#!/usr/bin/env python3
"""The issuer registry: read it, check it, and write the two seed files it feeds.

    registry.json + rbi_bankwise.csv  ->  ../0310_issuer_registry.sql
    ../catalog/catalog_seed.json      ->  ../0311_blocked_sources_inactive.sql

Run through `python3 db/seeds/build.py` (or `--check`); this module has no command line of
its own. Standard library only.

The registry lists issuers, never cards (decisions.md P37, server-interfaces.md 4.4
discover "Inputs"). Each issuer has the host names it publishes on and one to three listing
pages ("index sources"); the scraper's discover stage finds the cards on those pages.
Nothing here names a card, and no code names a bank: the banks are rows of registry.json.
"""
from __future__ import annotations

import bisect
import csv
import json
import re
from pathlib import Path
from typing import Any
from urllib.parse import urlsplit

HERE = Path(__file__).resolve().parent
REGISTRY_JSON = HERE / "registry.json"
RBI_CSV = HERE / "rbi_bankwise.csv"
REGISTRY_SQL_NAME = "0310_issuer_registry.sql"
BLOCKED_SQL_NAME = "0311_blocked_sources_inactive.sql"

# issuers.issuer_type (db/migrations/0006_discovery.sql).
ISSUER_TYPES = ("public", "private", "foreign", "small_finance", "payments", "nbfc", "cooperative", "rrb")
COVERS = ("credit", "debit", "cards")
MAX_INDEX_SOURCES = 3

ID_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{0,79}$")
HOST_RE = re.compile(r"^[a-z0-9]([a-z0-9.-]*[a-z0-9])?$")
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")


def q(v: Any) -> str:
    """SQL literal for a standard-conforming string."""
    if v is None:
        return "NULL"
    return "'" + str(v).replace("'", "''") + "'"


# --- inputs -------------------------------------------------------------------------------


def load_registry(path: Path = REGISTRY_JSON) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


def load_rbi(path: Path = RBI_CSV) -> list[dict[str, Any]]:
    """Rows of the regulator's bank-wise table: bank, bank_group, credit_cards, debit_cards.

    Lines starting with `#` carry the source URL and month and are skipped. A count is kept
    as the regulator printed it; one row of the August 2026 table has a decimal, so counts
    are read as numbers and rounded down.
    """
    lines = [ln for ln in path.read_text(encoding="utf-8").splitlines() if ln and not ln.startswith("#")]
    rows = []
    for r in csv.DictReader(lines):
        rows.append({"bank": r["bank"].strip(), "bank_group": r["bank_group"].strip(),
                     "credit_cards": int(float(r["credit_cards"])), "debit_cards": int(float(r["debit_cards"]))})
    return rows


def cards_outstanding(row: dict[str, Any]) -> int:
    return row["credit_cards"] + row["debit_cards"]


# --- the regulator check --------------------------------------------------------------------


def check_rbi(registry: dict[str, Any], rbi_rows: list[dict[str, Any]]) -> list[str]:
    """Every bank in the regulator's table with cards outstanding is in the registry (an
    issuer's `rbi_name`) or in `skipped` with a reason. Also the reverse, so a renamed or
    mistyped bank is noticed: every name the registry uses is a row of the table."""
    errors: list[str] = []
    table = {r["bank"]: r for r in rbi_rows}
    if len(table) != len(rbi_rows):
        errors.append("the regulator's table lists a bank twice")

    listed: dict[str, str] = {}
    for i in registry.get("issuers", []):
        name = i.get("rbi_name")
        if name is None:
            continue
        if name in listed:
            errors.append(f"issuers {listed[name]} and {i.get('id')} both claim the table row {name!r}")
        listed[name] = i.get("id", "?")
    skipped: dict[str, str] = {}
    for s in registry.get("skipped", []):
        name, reason = s.get("rbi_name"), s.get("reason")
        if not name:
            errors.append("a skipped entry has no rbi_name")
            continue
        if not isinstance(reason, str) or not reason.strip():
            errors.append(f"skipped bank {name!r} has no reason")
        if name in skipped:
            errors.append(f"bank {name!r} is skipped twice")
        skipped[name] = reason or ""

    for name in sorted(set(listed) & set(skipped)):
        errors.append(f"bank {name!r} is both in the registry ({listed[name]}) and skipped")
    for name in sorted((set(listed) | set(skipped)) - set(table)):
        errors.append(f"{name!r} is not a bank in the regulator's table (renamed, merged or mistyped?)")
    for i in registry.get("issuers", []):
        under = i.get("counted_under")
        if under is not None and under not in table:
            errors.append(f"issuer {i.get('id')}: counted_under {under!r} is not a bank in the regulator's table")
    for row in rbi_rows:
        if cards_outstanding(row) > 0 and row["bank"] not in listed and row["bank"] not in skipped:
            errors.append(f"{row['bank']!r} has {cards_outstanding(row):,} cards outstanding in the regulator's "
                          "table but is neither in the registry nor in its skipped list")
    return errors


# --- size rank ------------------------------------------------------------------------------


def size_ranks(registry: dict[str, Any], rbi_rows: list[dict[str, Any]]) -> dict[str, int]:
    """issuers.size_rank, 0 to 9, for every issuer in the registry.

    The rank is the decile of the issuer's cards outstanding among the banks of the table
    that have any. An issuer with its own row counts its credit and debit cards. A card
    company whose cards the table reports under its parent bank (`counted_under`) counts
    that row's credit cards. An issuer the table does not know gets 0. The number only
    orders work (server-interfaces.md 4.4, extract); it is never shown.
    """
    table = {r["bank"]: r for r in rbi_rows}
    totals = sorted(cards_outstanding(r) for r in rbi_rows if cards_outstanding(r) > 0)
    out: dict[str, int] = {}
    for i in registry["issuers"]:
        count = 0
        if i.get("rbi_name") in table:
            count = cards_outstanding(table[i["rbi_name"]])
        elif i.get("counted_under") in table:
            count = table[i["counted_under"]]["credit_cards"]
        if count <= 0 or not totals:
            out[i["id"]] = 0
        else:
            out[i["id"]] = min(9, 10 * bisect.bisect_left(totals, count) // len(totals))
    return out


# --- validation -----------------------------------------------------------------------------


def _host(url: str) -> str | None:
    try:
        return urlsplit(url).hostname
    except ValueError:
        return None


def validate(registry: dict[str, Any], rbi_rows: list[dict[str, Any]], *,
             existing_issuers: dict[str, dict[str, Any]] | None = None,
             seeded_urls: set[str] | None = None) -> list[str]:
    """Everything wrong with the registry. `existing_issuers` are the issuer rows earlier
    seed files create (their ids, names and short names are permanent); `seeded_urls` are
    the source URLs earlier seed files insert."""
    errors: list[str] = []
    existing_issuers = existing_issuers or {}
    seeded_urls = seeded_urls or set()
    if registry.get("format") != 1:
        errors.append("registry format must be 1")
    seen_ids: set[str] = set()
    seen_names: dict[str, str] = {}
    seen_urls: dict[str, str] = {}
    existing_names = {e["name"].lower(): eid for eid, e in existing_issuers.items()}

    for i in registry.get("issuers", []):
        iid = i.get("id")
        where = f"issuer {iid}"
        if not isinstance(iid, str) or not ID_RE.match(iid):
            errors.append(f"{where}: id must match {ID_RE.pattern}")
            continue
        if iid in seen_ids:
            errors.append(f"{where}: listed twice")
        seen_ids.add(iid)
        name, short = i.get("name"), i.get("short_name")
        if not isinstance(name, str) or not name.strip():
            errors.append(f"{where}: name is required")
            continue
        if name.lower() in seen_names:
            errors.append(f"{where}: has the name of {seen_names[name.lower()]}")
        seen_names[name.lower()] = iid
        if not isinstance(short, str) or not 1 <= len(short) <= 24:
            errors.append(f"{where}: short_name must be 1 to 24 characters")
        website = i.get("website")
        if not isinstance(website, str) or not website.startswith("https://") or website.endswith("/"):
            errors.append(f"{where}: website must be an https URL with no trailing slash")
            website = None

        prev = existing_issuers.get(iid)
        if prev is not None:
            # Ids are permanent and earlier seed files own these rows; 0310 only fills columns.
            if (prev["name"], prev.get("short_name")) != (name, short):
                errors.append(f"{where}: name or short_name differs from the row an earlier seed creates "
                              f"({prev['name']!r}, {prev.get('short_name')!r})")
            if prev.get("website") and website and prev["website"] != website:
                errors.append(f"{where}: website differs from the earlier seed's {prev['website']!r}")
        elif name.lower() in existing_names:
            errors.append(f"{where}: is the earlier seed's issuer {existing_names[name.lower()]} under another id")

        itype = i.get("issuer_type")
        sources = i.get("index_sources", [])
        if itype is None:
            if sources:
                errors.append(f"{where}: an entry with no issuer_type (not an issuer) cannot have index sources")
        elif itype not in ISSUER_TYPES:
            errors.append(f"{where}: issuer_type {itype!r} is not one of {', '.join(ISSUER_TYPES)}")

        domains = i.get("domains", [])
        if not isinstance(domains, list) or any(not isinstance(d, str) or not HOST_RE.match(d) for d in domains):
            errors.append(f"{where}: domains must be lower-case host names")
            domains = []
        if len(set(domains)) != len(domains):
            errors.append(f"{where}: a domain is listed twice")
        if domains and website and _host(website) not in domains:
            errors.append(f"{where}: the website's host is not in domains")

        if not sources:
            if not isinstance(i.get("no_index_reason"), str) or not i["no_index_reason"].strip():
                errors.append(f"{where}: needs one to {MAX_INDEX_SOURCES} index sources, or a no_index_reason")
        elif len(sources) > MAX_INDEX_SOURCES:
            errors.append(f"{where}: more than {MAX_INDEX_SOURCES} index sources")
        for s in sources:
            url = s.get("url")
            if not isinstance(url, str) or not url.startswith("https://"):
                errors.append(f"{where}: index source url must be https: {url!r}")
                continue
            if _host(url) not in domains:
                errors.append(f"{where}: {url} is not on one of the issuer's domains")
            if url in seen_urls:
                errors.append(f"{where}: {url} is also an index source of {seen_urls[url]}")
            seen_urls[url] = iid
            if url in seeded_urls:
                errors.append(f"{where}: {url} is already a source in an earlier seed file")
            if s.get("covers") not in COVERS:
                errors.append(f"{where}: {url}: covers must be one of {', '.join(COVERS)}")
            if not isinstance(s.get("found_via"), str) or not s["found_via"].strip():
                errors.append(f"{where}: {url}: found_via is required")
            if not isinstance(s.get("checked_on"), str) or not DATE_RE.match(s["checked_on"]):
                errors.append(f"{where}: {url}: checked_on must be a date")
            if not isinstance(s.get("result"), str) or not s["result"]:
                errors.append(f"{where}: {url}: result is required")
            verified = s.get("verified")
            if not isinstance(verified, bool):
                errors.append(f"{where}: {url}: verified must be true or false")
            elif verified and (s.get("http_status") != 200 or s.get("result") != "ok"):
                errors.append(f"{where}: {url}: verified needs http_status 200 and result ok")

    errors.extend(check_rbi(registry, rbi_rows))
    return errors


# --- SQL ------------------------------------------------------------------------------------


def source_description(issuer: dict[str, Any], source: dict[str, Any]) -> str:
    what = {"credit": "credit card", "debit": "debit card", "cards": "card"}[source["covers"]]
    text = f"{issuer['short_name']} {what} listing page (index source)"
    if not source["verified"]:
        text = f"[not fetched on {source['checked_on']}: {source['result']}] {text}"
    return text


def render_registry_sql(registry: dict[str, Any], rbi_rows: list[dict[str, Any]]) -> str:
    ranks = size_ranks(registry, rbi_rows)
    issuers = registry["issuers"]
    out: list[str] = []
    w = out.append
    w("-- Issuer registry: what kind of institution each issuer is, the hosts it publishes on, its\n")
    w("-- size rank, and its card listing pages (index sources). No card and no card source.\n")
    w("-- GENERATED by db/seeds/build.py (issuers/registry.py) from issuers/registry.json and\n")
    w("-- issuers/rbi_bankwise.csv. Do not edit by hand: edit the JSON, then run\n")
    w("-- `python3 db/seeds/build.py`.\n")
    w("--\n")
    w("-- A new file, after 0300 (which creates most of the issuer rows), because a seed file a\n")
    w("-- database has applied never runs there again (server-interfaces.md 3.2, 6). Idempotent:\n")
    w("-- a second load changes no row, touches no updated_at and draws no sources.id.\n")
    w("-- An index source that could not be fetched when it was added is inserted inactive.\n")
    w("-- Public registry data only. No personal data.\n\n")
    w("SET standard_conforming_strings = on;\n\n")
    w("-- Needs migration 0006_discovery.sql (issuers.issuer_type, sources.role).\n")
    w("DO $$\nBEGIN\n")
    w("    IF NOT EXISTS (SELECT 1 FROM information_schema.columns\n")
    w("                    WHERE table_schema = current_schema() AND table_name = 'issuers'\n")
    w("                      AND column_name = 'issuer_type') THEN\n")
    w("        RAISE EXCEPTION 'issuer registry seed: apply migration 0006_discovery.sql first';\n")
    w("    END IF;\nEND\n$$;\n\n")

    w("-- Issuers not yet present are inserted (skipped when the id, or the name under another id,\n")
    w("-- exists). Issuers already present keep their id, name and short name; they get\n")
    w("-- issuer_type, domains and size_rank, and a website only where they have none. The UPDATE\n")
    w("-- skips rows that already hold these values, so it does not touch updated_at.\n")
    w("WITH v (id, name, short_name, website, issuer_type, domains, size_rank) AS (\n")
    w("    SELECT r.id, r.name, r.short_name, r.website, r.issuer_type, r.domains::text[], r.size_rank::smallint\n")
    w("      FROM (VALUES\n")
    rows = []
    for i in issuers:
        domains = "{" + ",".join(i["domains"]) + "}"
        rows.append(f"        ({q(i['id'])}, {q(i['name'])}, {q(i['short_name'])}, {q(i['website'])}, "
                    f"{q(i['issuer_type'])}, {q(domains)}, {ranks[i['id']]})")
    w(",\n".join(rows) + "\n")
    w("      ) AS r(id, name, short_name, website, issuer_type, domains, size_rank)\n")
    w("), added AS (\n")
    w("    INSERT INTO issuers (id, name, short_name, website, issuer_type, domains, size_rank)\n")
    w("    SELECT v.id, v.name, v.short_name, v.website, v.issuer_type, v.domains, v.size_rank\n")
    w("      FROM v\n")
    w("     WHERE NOT EXISTS (SELECT 1 FROM issuers i WHERE i.id = v.id OR lower(i.name) = lower(v.name))\n")
    w("    ON CONFLICT DO NOTHING\n")
    w("    RETURNING id\n")
    w(")\n")
    w("UPDATE issuers i\n")
    w("   SET issuer_type = v.issuer_type,\n")
    w("       domains = v.domains,\n")
    w("       size_rank = v.size_rank,\n")
    w("       website = COALESCE(i.website, v.website)\n")
    w("  FROM v\n")
    w(" WHERE i.id = v.id\n")
    w("   AND (i.issuer_type IS DISTINCT FROM v.issuer_type\n")
    w("        OR i.domains IS DISTINCT FROM v.domains\n")
    w("        OR i.size_rank IS DISTINCT FROM v.size_rank\n")
    w("        OR (i.website IS NULL AND v.website IS NOT NULL));\n\n")

    w("-- Index sources: the issuers' own card listing pages (issuer_page, tier 2, role index,\n")
    w("-- weekly). Existing URLs are filtered out before the insert, so a re-run draws no\n")
    w("-- sources.id. active = false: the page did not answer the scraper's user agent when it\n")
    w("-- was added (registry.json has the result); the owner turns it on after checking it.\n")
    src_rows = []
    n = 0
    for i in issuers:
        for s in i.get("index_sources", []):
            n += 1
            src_rows.append(f"    ({n}, {q(s['url'])}, {q(i['id'])}, {q(source_description(i, s))}, "
                            f"{'true' if s['verified'] else 'false'})")
    if src_rows:
        w("INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id, description, role, active)\n")
        w("SELECT v.url, 2, 'issuer_page', 'html', 'weekly', v.issuer_id, v.description, 'index', v.active\n")
        w("  FROM (VALUES\n")
        w(",\n".join(src_rows) + "\n")
        w("  ) AS v(ord, url, issuer_id, description, active)\n")
        w("  JOIN issuers i ON i.id = v.issuer_id\n")
        w(" WHERE NOT EXISTS (SELECT 1 FROM sources s WHERE s.url = v.url)\n")
        w(" ORDER BY v.ord\n")
        w("ON CONFLICT (url) DO NOTHING;\n")
    return "".join(out)


def blocked_seed_urls(catalog_seed: dict[str, Any]) -> list[str]:
    """The URLs the hand-typed source seed records as blocked (`url_status`), in its order."""
    return [s["url"] for s in catalog_seed.get("sources", []) if s.get("url_status") == "blocked"]


def render_blocked_sql(urls: list[str]) -> str:
    out: list[str] = []
    w = out.append
    w("-- The hand-typed sources that refused automated fetches when they were researched\n")
    w("-- (catalog/catalog_seed.json, url_status blocked) become inactive and blocked, so the\n")
    w("-- scraper stops requesting them every night. They were refused on a developer's\n")
    w("-- machine, so a source this database has a document of (last_sha256) is left on: it\n")
    w("-- answers here. How the owner turns one on again: deploy/README.md.\n")
    w("-- GENERATED by db/seeds/build.py (issuers/registry.py) from catalog/catalog_seed.json.\n")
    w("-- Do not edit by hand. A new file, because 0140 has already been applied in production.\n")
    w("-- Idempotent: a row already inactive and blocked is not touched.\n\n")
    w("SET standard_conforming_strings = on;\n\n")
    if not urls:
        w("-- No source is recorded as blocked.\n")
        return "".join(out)
    w("UPDATE sources\n   SET active = false,\n       fetch_state = 'blocked'\n WHERE url IN (\n")
    w(",\n".join(f"    {q(u)}" for u in urls) + "\n")
    w(" )\n   AND last_sha256 IS NULL\n   AND (active OR fetch_state <> 'blocked');\n")
    return "".join(out)
