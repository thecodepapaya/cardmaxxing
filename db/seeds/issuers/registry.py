#!/usr/bin/env python3
"""The issuer registry: read it, check it, and write the three seed files it feeds.

    registry.json + rbi_bankwise.csv  ->  ../0310_issuer_registry.sql
    registry.json                     ->  ../0314_index_sources_update.sql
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
INDEX_UPDATE_SQL_NAME = "0314_index_sources_update.sql"
SITEMAPS_JSON = HERE / "sitemaps.json"
SITEMAP_RULES_SQL_NAME = "0315_issuer_sitemap_rules.sql"

# issuers.issuer_type (db/migrations/0006_discovery.sql).
ISSUER_TYPES = ("public", "private", "foreign", "small_finance", "payments", "nbfc", "cooperative", "rrb")
COVERS = ("credit", "debit", "cards")
MAX_INDEX_SOURCES = 3
# What a site answers when it refuses the scraper (check_urls.py classify): it says nothing
# about whether the address is right, so such a page may be verified by `confirmed_by`.
# A dead host, a 404 or another site's page is an answer about the address, never a refusal.
REFUSAL_RESULT = re.compile(r"^(refused \((bot challenge|401|403|429|503)\)|no answer|redirect loop)$")
GONE_STATUS = (404, 410)
# confirmed_by names its evidence and the day it was seen.
DATED = re.compile(r"\b20\d\d-\d\d-\d\d\b")
# The start of an inactive source's description; 0314 turns on only rows that still carry it.
NOT_FETCHED = "[not fetched on "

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
    former_seen: list[tuple[str, str]] = []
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
                if not REFUSAL_RESULT.match(s.get("result") or "") or s.get("http_status") in GONE_STATUS:
                    errors.append(f"{where}: {url}: verified needs http_status 200 and result ok, "
                                  "or a refusal and confirmed_by")
                elif not isinstance(s.get("confirmed_by"), str) or not DATED.search(s["confirmed_by"]):
                    errors.append(f"{where}: {url}: verified but the site refused: confirmed_by must say "
                                  "what shows this is the right page, and on which day (YYYY-MM-DD)")
            former = s.get("former_urls", [])
            if not isinstance(former, list) or any(
                    not isinstance(u, str) or not u.startswith("https://") for u in former):
                errors.append(f"{where}: {url}: former_urls must be a list of https URLs")
                former = []
            former_seen.extend((u, where) for u in former)

    for n, (u, where) in enumerate(former_seen):
        if u in seen_urls or u in seeded_urls or u in {x for x, _ in former_seen[:n]}:
            errors.append(f"{where}: former URL {u} is still in use or listed twice")
    errors.extend(check_rbi(registry, rbi_rows))
    return errors


# --- SQL ------------------------------------------------------------------------------------


def source_description(issuer: dict[str, Any], source: dict[str, Any]) -> str:
    what = {"credit": "credit card", "debit": "debit card", "cards": "card"}[source["covers"]]
    text = f"{issuer['short_name']} {what} listing page (index source)"
    if not source["verified"]:
        text = f"{NOT_FETCHED}{source['checked_on']}: {source['result']}] {text}"
    return text


def render_moves(registry: dict[str, Any]) -> str:
    """One UPDATE per former address, as 0312 does for the lounge lists: the row keeps its id,
    and nothing happens when the old row is absent or the new address already has one."""
    return "".join(
        f"UPDATE sources\n   SET url = {q(s['url'])}\n WHERE url = {q(old)}\n"
        f"   AND NOT EXISTS (SELECT 1 FROM sources n WHERE n.url = {q(s['url'])});\n"
        for i in registry["issuers"] for s in i.get("index_sources", []) for old in s.get("former_urls", []))


def index_source_rows(registry: dict[str, Any]) -> list[str]:
    """The VALUES rows (ord, url, issuer_id, description, active) of every index source."""
    pairs = [(i, s) for i in registry["issuers"] for s in i.get("index_sources", [])]
    return [f"    ({n}, {q(s['url'])}, {q(i['id'])}, {q(source_description(i, s))}, "
            f"{'true' if s['verified'] else 'false'})" for n, (i, s) in enumerate(pairs, 1)]


def render_index_insert(src_rows: list[str]) -> str:
    return ("INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id, description, role, active)\n"
            "SELECT v.url, 2, 'issuer_page', 'html', 'weekly', v.issuer_id, v.description, 'index', v.active\n"
            "  FROM (VALUES\n" + ",\n".join(src_rows) + "\n"
            "  ) AS v(ord, url, issuer_id, description, active)\n"
            "  JOIN issuers i ON i.id = v.issuer_id\n"
            " WHERE NOT EXISTS (SELECT 1 FROM sources s WHERE s.url = v.url)\n"
            " ORDER BY v.ord\n"
            "ON CONFLICT (url) DO NOTHING;\n")


def render_index_update_sql(registry: dict[str, Any]) -> str:
    """0314: what 0310 gained after databases had applied it."""
    out: list[str] = []
    w = out.append
    w("-- Index sources for databases that applied 0310 before the registry changed: moved\n")
    w("-- addresses, added pages, and pages seeded inactive whose address is now established.\n")
    w("-- GENERATED by db/seeds/build.py (issuers/registry.py) from issuers/registry.json.\n")
    w("-- Do not edit by hand: edit the JSON, then run `python3 db/seeds/build.py`.\n")
    w("--\n")
    w("-- Idempotent, and it never overrules a later decision: a source is turned on only while\n")
    w("-- its description still starts with the mark 0310 gave it when it was seeded inactive, and\n")
    w("-- turning it on removes the mark; and only if it was never fetched, so one turned on by\n")
    w("-- hand (which keeps the mark) and then blocked stays off too.\n")
    w("-- On a fresh database 0310 has done all of this and nothing here changes a row.\n\n")
    w("SET standard_conforming_strings = on;\n\n")
    w("-- Moved: the row keeps its id.\n")
    w(render_moves(registry) or "-- No index source has moved.\n")
    src_rows = index_source_rows(registry)
    if not src_rows:
        return "".join(out)
    w("\n-- Added: existing URLs are filtered out first, so a re-run draws no sources.id.\n")
    w(render_index_insert(src_rows))
    active = [f"    ({q(s['url'])}, {q(source_description(i, s))})"
              for i in registry["issuers"] for s in i.get("index_sources", []) if s["verified"]]
    if active:
        w("\n-- Turned on.\n")
        w("UPDATE sources s\n   SET active = true,\n       description = v.description\n  FROM (VALUES\n")
        w(",\n".join(active) + "\n")
        w("  ) AS v(url, description)\n WHERE s.url = v.url\n   AND s.role = 'index'\n   AND NOT s.active\n")
        w(f"   AND s.description LIKE {q(NOT_FETCHED + '%')}\n")
        w("   AND s.fetch_state = 'ok'\n   AND s.consecutive_errors = 0\n   AND s.last_fetched_at IS NULL;\n")
    return "".join(out)


def load_sitemap_rules(path: Path = SITEMAPS_JSON) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


SITEMAP_RULE_KEYS = {"why", "sitemaps", "include", "exclude", "off"}
SITEMAP_PATH_RE = re.compile(r"^(/[a-z0-9._*-]+)+$")


def validate_sitemap_rules(doc: dict[str, Any], registry: dict[str, Any]) -> list[str]:
    """sitemaps.json against the registry: known issuers, their own hosts, paths the
    scraper can match (lower case, * within a segment, ** only at the end)."""
    issuers = {i["id"]: i for i in registry.get("issuers", [])}
    if doc.get("format") != 1 or not isinstance(doc.get("issuers"), dict):
        return ["sitemaps.json: format must be 1 and issuers an object"]
    errors: list[str] = []

    def path(where: str, value: Any) -> None:
        if not isinstance(value, str) or not SITEMAP_PATH_RE.match(value) or "**" in value.removesuffix("/**"):
            errors.append(f"{where}: {value!r} is not a path pattern")

    for iid, rules in doc["issuers"].items():
        at = f"sitemaps.json: {iid}"
        if iid not in issuers:
            errors.append(f"{at}: no such issuer in registry.json")
            continue
        if unknown := set(rules) - SITEMAP_RULE_KEYS:
            errors.append(f"{at}: unknown keys {sorted(unknown)}")
        if not rules.get("why"):
            errors.append(f"{at}: why is missing")
        if not set(rules) - {"why"}:
            errors.append(f"{at}: no rule")
        if "off" in rules and (not rules["off"] or not isinstance(rules["off"], str) or set(rules) - {"why", "off"}):
            errors.append(f"{at}: off is a reason, and stands alone")
        for url in rules.get("sitemaps", []):
            if not url.startswith("https://") or _host(url) not in issuers[iid]["domains"]:
                errors.append(f"{at}: {url} is not an https address on the issuer's domains")
        for rule in rules.get("include", []):
            path(f"{at}: include", rule.get("path"))
            if set(rule) - {"path", "kind"} or rule.get("kind") not in (None, "credit", "debit"):
                errors.append(f"{at}: include {rule!r}: kind is credit or debit")
        for pattern in rules.get("exclude", []):
            path(f"{at}: exclude", pattern)
    return errors


def render_sitemap_rules_sql(doc: dict[str, Any]) -> str:
    """0315: what each bank's sitemap files differently, into issuer_sitemaps.rules."""
    out = [
        "-- What a bank's sitemap files differently from the scraper's generic path rules.\n",
        "-- GENERATED by db/seeds/build.py (issuers/registry.py) from issuers/sitemaps.json.\n",
        "-- Do not edit by hand: edit the JSON, then run `python3 db/seeds/build.py`.\n",
        "--\n",
        "-- Needs migration 0008_sitemaps.sql and 0310 (the issuers). Idempotent: only rules that\n",
        "-- differ are written, and how the last walk went (written by fetch) is left alone.\n",
        "-- How a site files its pages; no card. No personal data.\n\n",
        "SET standard_conforming_strings = on;\n\n",
    ]
    rows = [
        "    ({}, {}::jsonb)".format(
            q(iid), q(json.dumps({k: v for k, v in rules.items() if k != "why"}, sort_keys=True))
        )
        for iid, rules in sorted(doc["issuers"].items())
    ]
    if not rows:
        return "".join([*out, "-- No bank needs a rule.\n"])
    out.append("INSERT INTO issuer_sitemaps (issuer_id, rules) VALUES\n" + ",\n".join(rows) + "\n")
    out.append("ON CONFLICT (issuer_id) DO UPDATE SET rules = excluded.rules\n")
    out.append(" WHERE issuer_sitemaps.rules IS DISTINCT FROM excluded.rules;\n")
    return "".join(out)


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
    w("-- An index source whose address is not established is inserted inactive.\n")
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
    w("-- sources.id. active = false: the right page is not established (registry.json has what\n")
    w("-- answered). A database that applied this file earlier gets later changes from 0314.\n")
    moves = render_moves(registry)
    if moves:
        w("-- Pages that moved keep their row (also 0314), so a full reload makes no second one.\n")
        w(moves + "\n")
    src_rows = index_source_rows(registry)
    if src_rows:
        w(render_index_insert(src_rows))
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
