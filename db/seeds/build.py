#!/usr/bin/env python3
"""Regenerate (or check) every seed SQL file at the top level of db/seeds.

    python3 db/seeds/build.py            rewrite the generated files
    python3 db/seeds/build.py --check    exit 1 if any generated file is stale or the inputs clash

Layout (db/seeds/README.md): the hand-edited inputs live in per-topic subdirectories,
and every loader applies only the top-level NNNN_*.sql files, in lexical order:

    01xx  catalog/   -> 0100..0140_catalog_*.sql (incl. 0101 D85, 0102 D86 categories) (catalog/seedtool.py, needs jsonschema)
    02xx  lounges/   -> 0200_lounges.sql, 0210_lounge_seed_documents.sql,
                        0312_moved_source_urls.sql and 0316_lounge_lists.sql, the lists
                        added since (lounges/build_seed.py)
    03xx  templates/, templates-more/banks/, templates-more/cards/
                     -> 0300_sms_senders_templates.sql (this file), and one synthetic sample
                        message per template for the review page, which is built into the API:
                        api/internal/review/template_examples.json
          issuers/   -> 0310_issuer_registry.sql (issuers/registry.py: the issuer registry,
                        checked against the regulator's bank-wise table) and
                        0314_index_sources_update.sql (its later index source changes)
  issuers/sitemaps.json -> 0315_issuer_sitemap_rules.sql (how a bank's sitemap files its cards)
          catalog/   -> 0311_blocked_sources_inactive.sql (the sources catalog_seed.json
                        records as blocked)
          senders/   -> 0313_header_list_senders.sql (senders/seed.py: the headers the
                        operators' list gives to issuers of the registry)

The SMS seed merges the three template libraries into one file. Issuers, senders and
templates that appear in more than one library are emitted once; the copies must agree
or the build fails. Issuers the catalog seed defines are left to the catalog files.
Several templates per sender are normal (template-format.md); only the same template id,
or the same regex for the same event type (sms_templates_pattern_uq), counts as a duplicate.

The registry lists issuers and their card listing pages, never cards (decisions.md P37).
It is validated before anything is written: ids and names of issuers the earlier files
create are kept, every listing URL is on one of its issuer's domains, and every bank in the
regulator's table with cards outstanding is in the registry or skipped with a reason.

Standard library only for the SMS and registry parts. The catalog step runs seedtool.py under
`uv run --with jsonschema` when uv is on PATH; pass --skip-catalog to leave it out.
"""
from __future__ import annotations

import argparse
import json
import shutil
import subprocess
import sys
from pathlib import Path
from typing import Any

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent

sys.path.insert(0, str(HERE / "issuers"))
import registry as issuer_registry  # noqa: E402  (db/seeds/issuers/registry.py)

sys.path.insert(0, str(HERE / "senders"))
import seed as header_senders  # noqa: E402  (db/seeds/senders/seed.py)

SMS_SQL = HERE / "0300_sms_senders_templates.sql"
EXAMPLES_JSON = REPO / "api" / "internal" / "review" / "template_examples.json"
CATALOG_SEED = HERE / "catalog" / "catalog_seed.json"
LOUNGE_SOURCES = HERE / "lounges" / "sources.json"
REGISTRY_SQL = HERE / issuer_registry.REGISTRY_SQL_NAME
BLOCKED_SQL = HERE / issuer_registry.BLOCKED_SQL_NAME
INDEX_UPDATE_SQL = HERE / issuer_registry.INDEX_UPDATE_SQL_NAME
SITEMAP_RULES_SQL = HERE / issuer_registry.SITEMAP_RULES_SQL_NAME
HEADER_SENDERS_SQL = HERE / header_senders.SQL_NAME

# Template libraries in load order: (label, sender registry, template files glob).
LIBRARIES = [
    ("templates", HERE / "templates" / "senders.json", HERE / "templates" / "library"),
    ("templates-more/banks", HERE / "templates-more" / "banks" / "senders.json",
     HERE / "templates-more" / "banks" / "templates"),
    ("templates-more/cards", HERE / "templates-more" / "cards" / "senders.json",
     HERE / "templates-more" / "cards" / "templates"),
]

TEMPLATE_COLUMNS = ("id, format_version, senders, event_type, rail, funding_source, pattern, "
                    "fields, priority, status, origin, description")


class BuildError(Exception):
    def __init__(self, errors: list[str]):
        super().__init__("\n".join(errors))
        self.errors = errors


def q(v: Any) -> str:
    """SQL literal for a standard-conforming string (backslashes literal)."""
    if v is None:
        return "NULL"
    return "'" + str(v).replace("'", "''") + "'"


def _templates_in(path: Path) -> list[dict[str, Any]]:
    doc = json.loads(path.read_text(encoding="utf-8"))
    return doc["templates"] if isinstance(doc, dict) else doc


def merge(libraries=LIBRARIES, catalog_seed: Path = CATALOG_SEED) -> dict[str, Any]:
    """Merge the libraries. Returns issuers (not in the catalog), senders, templates, and
    a list of (kind, id, kept_from, dropped_from) duplicates that were folded."""
    errors: list[str] = []
    dupes: list[tuple[str, str, str, str]] = []
    catalog_issuers: dict[str, dict[str, Any]] = {}
    if catalog_seed.exists():
        for i in json.loads(catalog_seed.read_text(encoding="utf-8"))["issuers"]:
            catalog_issuers[i["id"]] = i

    issuers: dict[str, tuple[str, dict[str, Any]]] = {}
    senders: dict[str, tuple[str, dict[str, Any]]] = {}
    templates: dict[str, tuple[str, dict[str, Any]]] = {}
    by_pattern: dict[tuple[str, str], str] = {}

    def same_issuer(a: dict[str, Any], b: dict[str, Any]) -> bool:
        if (a["name"], a.get("short_name")) != (b["name"], b.get("short_name")):
            return False
        wa, wb = a.get("website"), b.get("website")
        return wa is None or wb is None or wa == wb

    for label, registry_path, template_dir in libraries:
        reg = json.loads(registry_path.read_text(encoding="utf-8"))
        for i in reg["issuers"]:
            iid = i["id"]
            if iid in catalog_issuers:
                if not same_issuer(i, catalog_issuers[iid]):
                    errors.append(f"{label}: issuer {iid} differs from the catalog seed")
                else:
                    dupes.append(("issuer", iid, "catalog", label))
                continue
            for cid, c in catalog_issuers.items():
                if i["name"].lower() in (c["name"].lower(), (c.get("short_name") or "").lower()):
                    errors.append(f"{label}: issuer {iid} is the catalog issuer {cid} under another id")
            if iid in issuers:
                first, prev = issuers[iid]
                if not same_issuer(i, prev):
                    errors.append(f"{label}: issuer {iid} differs from {first}")
                    continue
                if prev.get("website") is None and i.get("website") is not None:
                    issuers[iid] = (first, {**prev, "website": i["website"]})
                dupes.append(("issuer", iid, first, label))
                continue
            for oid, (first, o) in issuers.items():
                if o["name"].lower() == i["name"].lower():
                    errors.append(f"{label}: issuer {iid} has the name of {oid} from {first}")
            issuers[iid] = (label, i)

        for s in reg["senders"]:
            sid = s["id"]
            if sid in senders:
                first, prev = senders[sid]
                if (prev["issuer_id"], prev["display_name"], prev["kind"]) != (
                        s["issuer_id"], s["display_name"], s["kind"]):
                    errors.append(f"{label}: sender {sid} differs from {first}")
                else:
                    dupes.append(("sender", sid, first, label))
                continue
            if s["issuer_id"] not in issuers and s["issuer_id"] not in catalog_issuers:
                errors.append(f"{label}: sender {sid} names unknown issuer {s['issuer_id']}")
            senders[sid] = (label, s)

        # Within a library, templates load in the order of their `version` key (the order the
        # library's own checker used), so the trigger assigns database versions in that order.
        lib_templates = [(f, t) for f in sorted(template_dir.glob("*.json")) for t in _templates_in(f)]
        lib_templates.sort(key=lambda ft: ft[1].get("version", 0))
        for f, t in lib_templates:
            tid = t["id"]
            key = (t["event_type"], t["pattern"])
            where = f"{label}/{f.name}"
            for snd in t["senders"]:
                if snd not in senders:
                    errors.append(f"{where}: template {tid} names unknown sender {snd}")
            other = templates.get(tid) or (templates[by_pattern[key]] if key in by_pattern else None)
            if other is not None:
                first, prev = other
                a = {k: v for k, v in prev.items() if k not in ("senders", "version")}
                b = {k: v for k, v in t.items() if k not in ("senders", "version")}
                if a != b:
                    errors.append(f"{where}: template {tid} clashes with {prev['id']} from {first} "
                                  "(same id, or same event type and pattern)")
                    continue
                merged = prev["senders"] + [x for x in t["senders"] if x not in prev["senders"]]
                templates[prev["id"]] = (first, {**prev, "senders": merged})
                dupes.append(("template", tid, first, where))
                continue
            templates[tid] = (where, t)
            by_pattern[key] = tid
    if errors:
        raise BuildError(errors)
    return {
        "issuers": [v for _, v in issuers.values()],
        "senders": [v for _, v in senders.values()],
        "templates": [(src, t) for src, t in templates.values()],
        "issuer_names": {**{k: v["name"] for k, v in catalog_issuers.items()},
                         **{k: v["name"] for k, (_, v) in issuers.items()}},
        "catalog_issuers_used": sorted({s["issuer_id"] for _, s in senders.values()
                                        if s["issuer_id"] in catalog_issuers}),
        "duplicates": dupes,
    }


def render_sms_sql(m: dict[str, Any]) -> str:
    out: list[str] = []
    w = out.append
    w("-- SMS sender registry and curated SMS templates, all libraries in one file.\n")
    w("-- GENERATED by db/seeds/build.py from templates/senders.json + templates/library/*.json,\n")
    w("-- templates-more/banks/{senders.json,templates/*.json} and\n")
    w("-- templates-more/cards/{senders.json,templates/*.json}. Do not edit by hand: edit the JSON,\n")
    w("-- then run `python3 db/seeds/build.py`.\n")
    w("--\n")
    w("-- Loads after the catalog seed (01xx), whose issuers it reuses. Each issuer, sender and\n")
    w("-- template is listed once even where libraries share it. Idempotent: every insert skips\n")
    w("-- rows that already exist, so a second load changes nothing. sms_templates.version is\n")
    w("-- assigned by the sms_templates_versioning trigger; a template that exists is filtered out\n")
    w("-- before the insert, so a re-run does not fire the trigger or draw a version either.\n")
    w("-- No personal data.\n\n")
    w("-- Patterns below are standard strings (backslashes literal). On is the server default;\n")
    w("-- set it so the file also holds under a client that changed it.\n")
    w("SET standard_conforming_strings = on;\n\n")
    if m["catalog_issuers_used"]:
        ids = ", ".join(q(i) for i in m["catalog_issuers_used"])
        w("-- Needs the catalog seed (0110_catalog_issuers.sql) first: senders below use its issuers.\n")
        w("DO $$\nBEGIN\n")
        w(f"    IF (SELECT count(*) FROM issuers WHERE id IN ({ids})) <> {len(m['catalog_issuers_used'])} THEN\n")
        w("        RAISE EXCEPTION 'sms seed: apply the catalog seed (0110_catalog_issuers.sql) first';\n")
        w("    END IF;\nEND\n$$;\n\n")

    w("-- Issuers not in the catalog seed. Skipped when an issuer with the same id, or with this\n")
    w("-- name as its name or short name, already exists (an earlier seed under another id wins).\n")
    w("INSERT INTO issuers (id, name, short_name, website)\nSELECT v.id, v.name, v.short_name, v.website\n  FROM (VALUES\n")
    rows = [f"    ({q(i['id'])}, {q(i['name'])}, {q(i.get('short_name'))}, {q(i.get('website'))}::text)"
            for i in m["issuers"]]
    w(",\n".join(rows) + "\n")
    w("  ) AS v(id, name, short_name, website)\n")
    w(" WHERE NOT EXISTS (SELECT 1 FROM issuers i\n")
    w("                    WHERE i.id = v.id OR lower(i.name) = lower(v.name) OR lower(i.short_name) = lower(v.name))\n")
    w("ON CONFLICT DO NOTHING;\n\n")

    w("-- A sender's issuer resolves by id first, then by name, then by short name.\n")
    w("INSERT INTO senders (id, issuer_id, display_name, kind)\nSELECT v.id,\n")
    w("       (SELECT i.id FROM issuers i\n")
    w("         WHERE i.id = v.issuer_id OR lower(i.name) = lower(v.issuer_name) OR lower(i.short_name) = lower(v.issuer_name)\n")
    w("         ORDER BY (i.id = v.issuer_id) DESC, (lower(i.name) = lower(v.issuer_name)) DESC, i.id LIMIT 1),\n")
    w("       v.display_name, v.kind\n  FROM (VALUES\n")
    rows = [f"    ({q(s['id'])}, {q(s['issuer_id'])}, {q(m['issuer_names'][s['issuer_id']])}, "
            f"{q(s['display_name'])}, {q(s['kind'])})" for s in m["senders"]]
    w(",\n".join(rows) + "\n")
    w("  ) AS v(id, issuer_id, issuer_name, display_name, kind)\n")
    w("ON CONFLICT (id) DO NOTHING;\n")

    current = None
    for src, t in m["templates"]:
        if src != current:
            w(f"\n-- {src}\n")
            current = src
        fields = json.dumps(t["fields"], sort_keys=True, separators=(",", ":"), ensure_ascii=False)
        senders = ", ".join(q(s) for s in t["senders"])
        w(f"INSERT INTO sms_templates ({TEMPLATE_COLUMNS})\n")
        w(f"SELECT {q(t['id'])}, {int(t['format_version'])}, ARRAY[{senders}]::text[], {q(t['event_type'])}, "
          f"{q(t.get('rail'))}, {q(t['funding_source'])},\n")
        w(f"       {q(t['pattern'])},\n")
        w(f"       {q(fields)}::jsonb, {int(t['priority'])}, {q(t['status'])}, {q(t['origin'])},\n")
        w(f"       {q(t.get('description'))}\n")
        w(f" WHERE NOT EXISTS (SELECT 1 FROM sms_templates WHERE id = {q(t['id'])}\n")
        w(f"                   OR (event_type = {q(t['event_type'])} AND md5(pattern) = md5({q(t['pattern'])})))\n")
        w("ON CONFLICT DO NOTHING;\n")
    return "".join(out)


def render_examples(m: dict[str, Any], libraries=LIBRARIES) -> str:
    """The first sample message of every seeded template, by template id. A seeded row has no
    scrubbed_sample of its own (the column cannot change after the insert), so the review
    page shows this one. The samples are synthetic."""
    first: dict[str, dict[str, str]] = {}
    for _, registry_path, _ in libraries:
        for f in sorted((registry_path.parent / "samples").glob("*.json")):
            doc = json.loads(f.read_text(encoding="utf-8"))
            for s in doc["samples"] if isinstance(doc, dict) else doc:
                if s.get("template_id"):
                    first.setdefault(s["template_id"], {"received_at": s["received_at"], "sms": s["sms"]})
    ids = sorted(t["id"] for _, t in m["templates"])
    missing = [f"template {i} has no sample message" for i in ids if i not in first]
    if missing:
        raise BuildError(missing)
    return json.dumps({i: first[i] for i in ids}, ensure_ascii=False, indent=1) + "\n"


def build_sms(check: bool) -> list[str]:
    """Returns the names of stale files (check) or writes them."""
    m = merge()
    stale = []
    for path, text in ((SMS_SQL, render_sms_sql(m)), (EXAMPLES_JSON, render_examples(m))):
        if not check:
            path.write_text(text, encoding="utf-8")
        elif not path.exists() or path.read_text(encoding="utf-8") != text:
            stale.append(path.name)
    return stale


def registry_outputs(m: dict[str, Any] | None = None, *, registry_json: Path = issuer_registry.REGISTRY_JSON,
                     rbi_csv: Path = issuer_registry.RBI_CSV, catalog_seed: Path = CATALOG_SEED,
                     lounge_sources: Path = LOUNGE_SOURCES,
                     sitemaps_json: Path = issuer_registry.SITEMAPS_JSON) -> dict[str, str]:
    """The text of 0310, 0311, 0314 and 0315, by file name. Raises BuildError when the registry is
    wrong: checked against the issuers and source URLs the earlier seed files create, and
    against the regulator's table. `m` is merge()'s result (computed when not given)."""
    registry = issuer_registry.load_registry(registry_json)
    rbi_rows = issuer_registry.load_rbi(rbi_csv)
    catalog = json.loads(catalog_seed.read_text(encoding="utf-8")) if catalog_seed.exists() else {}
    if m is None:
        m = merge(catalog_seed=catalog_seed)
    existing = {i["id"]: i for i in catalog.get("issuers", [])}
    existing.update({i["id"]: i for i in m["issuers"]})
    seeded_urls = {s["url"] for s in catalog.get("sources", [])}
    if lounge_sources.exists():
        seeded_urls |= {x["url"] for x in json.loads(lounge_sources.read_text(encoding="utf-8")).get("lists", [])
                        if x.get("url")}
    errors = issuer_registry.validate(registry, rbi_rows, existing_issuers=existing, seeded_urls=seeded_urls)
    sitemap_rules = issuer_registry.load_sitemap_rules(sitemaps_json)
    errors += issuer_registry.validate_sitemap_rules(sitemap_rules, registry)
    # Every issuer an earlier file creates must be in the registry, or discover never reaches it.
    listed = {i.get("id") for i in registry.get("issuers", [])}
    errors += [f"issuer {iid} is created by an earlier seed file but is not in the registry"
               for iid in sorted(set(existing) - listed)]
    if errors:
        raise BuildError(errors)
    return {
        REGISTRY_SQL.name: issuer_registry.render_registry_sql(registry, rbi_rows),
        BLOCKED_SQL.name: issuer_registry.render_blocked_sql(issuer_registry.blocked_seed_urls(catalog)),
        INDEX_UPDATE_SQL.name: issuer_registry.render_index_update_sql(registry),
        SITEMAP_RULES_SQL.name: issuer_registry.render_sitemap_rules_sql(sitemap_rules),
    }


def build_registry(check: bool) -> list[str]:
    """Returns the names of stale files (check) or writes them."""
    stale = []
    for name, text in registry_outputs().items():
        path = HERE / name
        if check:
            if not path.exists() or path.read_text(encoding="utf-8") != text:
                stale.append(name)
        else:
            path.write_text(text, encoding="utf-8")
    return stale


def header_senders_sql(*, aliases_json: Path = header_senders.ALIASES_JSON,
                     headers_json: Path = header_senders.HEADERS_JSON,
                     registry_json: Path = issuer_registry.REGISTRY_JSON) -> str:
    """The text of 0313. Raises BuildError when the alias table and the derived headers
    disagree with each other or with the issuer registry."""
    aliases, headers = header_senders.load(aliases_json, headers_json)
    issuers = {i["id"]: i for i in issuer_registry.load_registry(registry_json).get("issuers", [])}
    errors = header_senders.validate(aliases, headers, issuers)
    if errors:
        raise BuildError(errors)
    return header_senders.render_sql(headers, issuers)


def build_header_senders(check: bool) -> list[str]:
    """Returns the names of stale files (check) or writes them."""
    text = header_senders_sql()
    if check:
        if not HEADER_SENDERS_SQL.exists() or HEADER_SENDERS_SQL.read_text(encoding="utf-8") != text:
            return [HEADER_SENDERS_SQL.name]
        return []
    HEADER_SENDERS_SQL.write_text(text, encoding="utf-8")
    return []


def run(cmd: list[str]) -> int:
    print("+", " ".join(cmd), flush=True)
    return subprocess.call(cmd, cwd=REPO)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", action="store_true", help="fail if a generated file is stale")
    ap.add_argument("--skip-catalog", action="store_true", help="leave out catalog/seedtool.py (needs uv)")
    args = ap.parse_args(argv)
    failed = False

    if not args.skip_catalog:
        uv = shutil.which("uv")
        if uv is None:
            print("build.py: uv not on PATH; run with --skip-catalog or install uv", file=sys.stderr)
            return 2
        failed |= run([uv, "run", "-q", "--no-project", "--python", "3.15", "--with", "jsonschema",
                       "python", "-I", str(HERE / "catalog" / "seedtool.py"),
                       "check" if args.check else "generate"]) != 0
    cmd = [sys.executable, "-I", str(HERE / "lounges" / "build_seed.py")]
    failed |= run(cmd + (["--check"] if args.check else [])) != 0

    try:
        stale = build_sms(args.check)
    except BuildError as e:
        print("build.py: the template libraries clash:", *e.errors, sep="\n  ", file=sys.stderr)
        return 1
    if stale:
        print(f"build.py: stale: {', '.join(stale)}; run python3 db/seeds/build.py", file=sys.stderr)
        failed = True
    elif args.check:
        print(f"build.py: {SMS_SQL.name}, {EXAMPLES_JSON.name} up to date")
    else:
        print(f"build.py: wrote {SMS_SQL.name}, {EXAMPLES_JSON.name}")

    names = f"{REGISTRY_SQL.name}, {BLOCKED_SQL.name}, {INDEX_UPDATE_SQL.name}, {SITEMAP_RULES_SQL.name}"
    try:
        stale = build_registry(args.check)
    except BuildError as e:
        print("build.py: the issuer registry is wrong:", *e.errors, sep="\n  ", file=sys.stderr)
        return 1
    if stale:
        print(f"build.py: stale: {', '.join(stale)}; run python3 db/seeds/build.py", file=sys.stderr)
        failed = True
    elif args.check:
        print(f"build.py: {names} up to date")
    else:
        print(f"build.py: wrote {names}")

    try:
        stale = build_header_senders(args.check)
    except BuildError as e:
        print("build.py: the header list's senders are wrong:", *e.errors, sep="\n  ", file=sys.stderr)
        return 1
    if stale:
        print(f"build.py: stale: {', '.join(stale)}; run python3 db/seeds/build.py", file=sys.stderr)
        failed = True
    elif args.check:
        print(f"build.py: {HEADER_SENDERS_SQL.name} up to date")
    else:
        print(f"build.py: wrote {HEADER_SENDERS_SQL.name}")

    # Loaders (the API, its image, load.sh, spec-check, tests/e2e) apply only top-level
    # NNNN_*.sql files. SQL anywhere else would never be applied, or applied by some only.
    stray = sorted(str(p.relative_to(HERE)) for p in HERE.rglob("*.sql")
                   if p.parent != HERE or not p.name[:4].isdigit())
    if stray:
        print("build.py: SQL files outside the top-level NNNN_*.sql set (loaders would disagree on them):",
              *stray, sep="\n  ", file=sys.stderr)
        failed = True
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
