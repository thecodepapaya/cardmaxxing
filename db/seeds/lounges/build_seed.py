#!/usr/bin/env python3
"""Build the lounge seed SQL from the published lounge lists in this directory.

Inputs:  sources.json (programmes and list metadata) and lists/*.csv (one file per
         published list, one row per listing, transcribed from the source document).
Outputs: lounges_seed.sql   rows for lounge_programmes, sources, lounges,
                            lounge_aliases and programme_lounges (db/migrations/0001_init.sql)
         merged-lounges.csv the merged lounge database, for review

Merging follows docs/specs/catalog-schema.md (lounge) and server-interfaces.md 4.4
(lounges stage): the same lounge across lists is matched by kind, location code,
terminal and normalised name. Where one list holds two different lounges with the
same name in the same terminal, a row's canonical_name column, or the automatic
" (International)" qualifier, keeps them apart (see README.md, "Naming").

Usage:
    python3 build_seed.py          write the outputs
    python3 build_seed.py --check  exit 1 if the outputs on disk are stale

Standard library only, Python 3.12.
"""

from __future__ import annotations

import csv
import io
import json
import re
import sys
import unicodedata
from dataclasses import dataclass, field
from pathlib import Path

HERE = Path(__file__).resolve().parent

ID_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{0,79}$")
LOCATION_RE = re.compile(r"^[A-Z]{2,5}$")
TERMINAL_RE = re.compile(r"^[A-Z0-9]{1,8}$")
NORMALISED_RE = re.compile(r"^[a-z0-9]+( [a-z0-9]+)*$")
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
SHA_RE = re.compile(r"^[0-9a-f]{64}$")

OPERATORS = {"visa", "mastercard", "rupay", "amex", "diners", "aggregator", "issuer"}
SOURCE_TYPES = {
    "issuer_document": 1,
    "issuer_page": 2,
    "network_page": 3,
    "lounge_programme_page": 3,
}
COLUMNS = [
    "ref", "raw_name", "raw_terminal", "kind", "location_code", "location_name",
    "city", "terminal", "zone", "canonical_name", "note",
]
INTERNATIONAL_SUFFIX = " (International)"


class SeedError(Exception):
    """The input data breaks a rule; the message says which file and row."""


def normalise_lounge_name(name: str) -> str:
    """server-interfaces.md 4.4: NFKD, drop non-ASCII marks, lowercase, '&' -> 'and',
    every run of non-alphanumeric characters -> one space, strip."""
    decomposed = unicodedata.normalize("NFKD", name)
    no_marks = "".join(c for c in decomposed if not unicodedata.combining(c))
    lowered = no_marks.lower().replace("&", " and ")
    return re.sub(r"[^a-z0-9]+", " ", lowered).strip()


def lounge_id(location_code: str, terminal: str | None, normalised_name: str) -> str:
    """server-interfaces.md 4.4: <code lower>-<terminal lower or x>-<name with ->, max 80."""
    base = f"{location_code.lower()}-{(terminal or 'x').lower()}-{normalised_name.replace(' ', '-')}"
    return base[:80].rstrip("-")


@dataclass
class Listing:
    list_file: str
    programme_id: str
    source_url: str
    effective_from: str | None
    ref: str
    raw_name: str
    raw_terminal: str
    kind: str
    location_code: str
    location_name: str
    city: str
    terminal: str | None
    zone: str | None
    canonical_name: str
    note: str

    def where(self) -> str:
        return f"{self.list_file} row {self.ref!r}"


@dataclass
class Lounge:
    id: str
    kind: str
    location_code: str
    location_name: str
    city: str
    terminal: str | None
    zone: str | None
    name: str
    normalised_name: str
    listings: list[Listing] = field(default_factory=list)

    @property
    def programme_ids(self) -> list[str]:
        return sorted({l.programme_id for l in self.listings})


@dataclass
class Dataset:
    programmes: list[dict]
    lists: list[dict]
    lounges: list[Lounge]


# ---------------------------------------------------------------------------
# Loading and validation
# ---------------------------------------------------------------------------

def load_sources(base: Path) -> tuple[list[dict], list[dict]]:
    doc = json.loads((base / "sources.json").read_text(encoding="utf-8"))
    programmes, lists = doc["programmes"], doc["lists"]
    seen_ids, seen_names = set(), set()
    for p in programmes:
        if not ID_RE.match(p["id"]):
            raise SeedError(f"programme id {p['id']!r} does not match the id pattern")
        if p["operator"] not in OPERATORS:
            raise SeedError(f"programme {p['id']}: unknown operator {p['operator']!r}")
        if p.get("website") is not None and not re.match(r"^https?://", p["website"]):
            raise SeedError(f"programme {p['id']}: website must be http(s)")
        if p["id"] in seen_ids or p["name"] in seen_names:
            raise SeedError(f"programme {p['id']}: duplicate id or name")
        seen_ids.add(p["id"])
        seen_names.add(p["name"])
    for l in lists:
        where = l.get("file", "?")
        if l["programme_id"] not in seen_ids:
            raise SeedError(f"{where}: unknown programme {l['programme_id']!r}")
        if l["source_type"] not in SOURCE_TYPES:
            raise SeedError(f"{where}: unknown source_type {l['source_type']!r}")
        if l["format"] not in {"pdf", "html"}:
            raise SeedError(f"{where}: format must be pdf or html")
        if not re.match(r"^https?://", l["url"]):
            raise SeedError(f"{where}: url must be http(s)")
        if not DATE_RE.match(l["retrieved_on"]):
            raise SeedError(f"{where}: retrieved_on must be YYYY-MM-DD")
        if l["effective_from"] is not None and not DATE_RE.match(l["effective_from"]):
            raise SeedError(f"{where}: effective_from must be YYYY-MM-DD or null")
        if not SHA_RE.match(l["document_sha256"]):
            raise SeedError(f"{where}: document_sha256 must be 64 lower-case hex characters")
        if l["verification"] not in {"primary", "unverified"}:
            raise SeedError(f"{where}: verification must be primary or unverified")
    return programmes, lists


def load_listings(base: Path, lists: list[dict]) -> list[Listing]:
    listings: list[Listing] = []
    for meta in lists:
        path = base / meta["file"]
        with path.open(encoding="utf-8", newline="") as fh:
            reader = csv.DictReader(fh)
            if reader.fieldnames != COLUMNS:
                raise SeedError(f"{meta['file']}: header must be {','.join(COLUMNS)}")
            for row in reader:
                listings.append(parse_row(meta, row))
    return listings


def parse_row(meta: dict, row: dict) -> Listing:
    l = Listing(
        list_file=meta["file"],
        programme_id=meta["programme_id"],
        source_url=meta["url"],
        effective_from=meta["effective_from"],
        ref=row["ref"].strip(),
        raw_name=row["raw_name"].strip(),
        raw_terminal=row["raw_terminal"].strip(),
        kind=row["kind"].strip(),
        location_code=row["location_code"].strip(),
        location_name=row["location_name"].strip(),
        city=row["city"].strip(),
        terminal=row["terminal"].strip() or None,
        zone=row["zone"].strip() or None,
        canonical_name=(row["canonical_name"].strip() or row["raw_name"].strip()),
        note=row["note"].strip(),
    )
    if not l.ref or not l.raw_name or not l.location_name or not l.city:
        raise SeedError(f"{l.where()}: ref, raw_name, location_name and city are required")
    if l.kind not in {"airport", "railway"}:
        raise SeedError(f"{l.where()}: kind must be airport or railway")
    if not LOCATION_RE.match(l.location_code):
        raise SeedError(f"{l.where()}: location_code {l.location_code!r} must be 2 to 5 capitals")
    if l.terminal is not None and not TERMINAL_RE.match(l.terminal):
        raise SeedError(f"{l.where()}: terminal {l.terminal!r} must match [A-Z0-9]{{1,8}}")
    # catalog-schema.md cross-reference rule 8: zone is null exactly for railway lounges.
    if l.kind == "airport" and l.zone not in {"domestic", "international"}:
        raise SeedError(f"{l.where()}: an airport listing needs zone domestic or international")
    if l.kind == "railway" and l.zone is not None:
        raise SeedError(f"{l.where()}: a railway listing must have no zone")
    if not NORMALISED_RE.match(normalise_lounge_name(l.raw_name)):
        raise SeedError(f"{l.where()}: raw_name normalises to nothing")
    return l


# ---------------------------------------------------------------------------
# Merging
# ---------------------------------------------------------------------------

def apply_international_suffix(listings: list[Listing]) -> None:
    """Lounge identity has no zone (0001_init.sql lounges_identity_uq), so a domestic and
    an international lounge with the same name in the same terminal would merge. Where
    the dataset has both, the international one is named '<name> (International)'."""
    zones: dict[tuple, set[str]] = {}
    for l in listings:
        if l.kind == "airport":
            key = (l.location_code, l.terminal, normalise_lounge_name(l.canonical_name))
            zones.setdefault(key, set()).add(l.zone)
    for l in listings:
        if l.kind != "airport" or l.zone != "international":
            continue
        key = (l.location_code, l.terminal, normalise_lounge_name(l.canonical_name))
        if len(zones[key]) > 1:
            l.canonical_name += INTERNATIONAL_SUFFIX


def merge(listings: list[Listing], list_order: list[str]) -> list[Lounge]:
    apply_international_suffix(listings)
    rank = {f: i for i, f in enumerate(list_order)}
    by_key: dict[tuple, Lounge] = {}
    # Earlier lists in sources.json win the display fields (name, location_name, city).
    for l in sorted(listings, key=lambda x: rank[x.list_file]):
        norm = normalise_lounge_name(l.canonical_name)
        key = (l.kind, l.location_code, l.terminal or "", norm)
        lounge = by_key.get(key)
        if lounge is None:
            lounge = Lounge(
                id=lounge_id(l.location_code, l.terminal, norm),
                kind=l.kind,
                location_code=l.location_code,
                location_name=l.location_name,
                city=l.city,
                terminal=l.terminal,
                zone=l.zone,
                name=l.canonical_name,
                normalised_name=norm,
            )
            by_key[key] = lounge
        elif lounge.zone != l.zone:
            raise SeedError(
                f"{l.where()}: matches lounge {lounge.id} but its zone {l.zone} "
                f"differs from {lounge.zone}")
        for other in lounge.listings:
            if other.list_file == l.list_file:
                raise SeedError(
                    f"{l.where()} and row {other.ref!r} of the same list both match lounge "
                    f"{lounge.id}; give one a canonical_name")
        lounge.listings.append(l)
    lounges = sorted(by_key.values(), key=lambda x: x.id)
    ids = [x.id for x in lounges]
    if len(set(ids)) != len(ids):
        raise SeedError("two lounges produced the same id")
    check_aliases(lounges)
    return lounges


def alias_match_method(lounge: Lounge, l: Listing) -> str:
    if l.raw_name == lounge.name:
        return "exact"
    if normalise_lounge_name(l.raw_name) == lounge.normalised_name:
        return "normalised"
    return "manual"


def check_aliases(lounges: list[Lounge]) -> None:
    """Mirror of lounge_aliases_identity_uq."""
    seen: dict[tuple, str] = {}
    for lounge in lounges:
        for l in lounge.listings:
            key = (l.programme_id, l.location_code, l.raw_terminal, normalise_lounge_name(l.raw_name))
            if key in seen:
                raise SeedError(f"{l.where()}: alias key {key} already used by {seen[key]}")
            seen[key] = l.where()


def build(base: Path = HERE) -> Dataset:
    programmes, lists = load_sources(base)
    listings = load_listings(base, lists)
    lounges = merge(listings, [m["file"] for m in lists])
    return Dataset(programmes=programmes, lists=lists, lounges=lounges)


# ---------------------------------------------------------------------------
# Rendering
# ---------------------------------------------------------------------------

def q(value: str | None) -> str:
    if value is None:
        return "NULL"
    return "'" + value.replace("'", "''") + "'"


def qdate(value: str | None) -> str:
    return "NULL" if value is None else f"DATE {q(value)}"


def render_sql(ds: Dataset) -> str:
    out = io.StringIO()
    w = out.write
    w("-- Lounge seed: programmes, source lists and the merged lounge database.\n")
    w("-- GENERATED by db/seeds/lounges/build_seed.py from sources.json and lists/*.csv.\n")
    w("-- Do not edit by hand; edit the inputs and re-run the script.\n")
    w("--\n")
    w("-- Safe to apply more than once: every insert skips rows that already exist.\n")
    w("-- Contains no BEGIN/COMMIT; the API's migration runner and load.sh each wrap it\n")
    w("-- in one transaction. No personal data.\n\n")

    w("-- Lounge programmes\n")
    w("INSERT INTO lounge_programmes (id, name, operator, website) VALUES\n")
    w(",\n".join(
        f"    ({q(p['id'])}, {q(p['name'])}, {q(p['operator'])}, {q(p.get('website'))})"
        for p in ds.programmes))
    w("\nON CONFLICT DO NOTHING;\n\n")

    w("-- Source documents (one row per URL; fetch fills last_* on its first run)\n")
    by_url: dict[str, dict] = {}
    for m in ds.lists:
        by_url.setdefault(m["url"], m)
    rows = []
    for url, m in by_url.items():
        titles = "; ".join(x["title"] for x in ds.lists if x["url"] == url)
        desc = (f"{titles}. Read {m['retrieved_on']}, sha256 {m['document_sha256']}, "
                f"{m['verification']}. Seeded by db/seeds/lounges.")
        rows.append(
            f"    ({q(url)}, {SOURCE_TYPES[m['source_type']]}, {q(m['source_type'])}, "
            f"{q(m['format'])}, 'weekly', {q(m['programme_id'])}, {q(desc)})")
    w("INSERT INTO sources (url, tier, source_type, format, cadence, programme_id, description) VALUES\n")
    w(",\n".join(rows))
    w("\nON CONFLICT DO NOTHING;\n\n")

    w("-- Merged lounges\n")
    w("INSERT INTO lounges (id, kind, location_code, location_name, city, country, terminal, zone, name, normalised_name) VALUES\n")
    w(",\n".join(
        f"    ({q(x.id)}, {q(x.kind)}, {q(x.location_code)}, {q(x.location_name)}, {q(x.city)}, 'IN', "
        f"{q(x.terminal)}, {q(x.zone)}, {q(x.name)}, {q(x.normalised_name)})"
        for x in ds.lounges))
    w("\nON CONFLICT DO NOTHING;\n\n")

    w("-- How each provider listing maps onto a merged lounge\n")
    w("INSERT INTO lounge_aliases (lounge_id, programme_id, source_id, raw_name, location_code, raw_terminal, normalised_name, match_method)\n")
    w("SELECT v.lounge_id, v.programme_id, s.id, v.raw_name, v.location_code, v.raw_terminal, v.normalised_name, v.match_method\n")
    w("FROM (VALUES\n")
    alias_rows = []
    for x in ds.lounges:
        for l in sorted(x.listings, key=lambda y: (y.list_file, y.ref)):
            alias_rows.append(
                f"    ({q(x.id)}, {q(l.programme_id)}, {q(l.source_url)}, {q(l.raw_name)}, "
                f"{q(l.location_code)}, {q(l.raw_terminal)}, {q(normalise_lounge_name(l.raw_name))}, "
                f"{q(alias_match_method(x, l))})")
    w(",\n".join(alias_rows))
    w("\n) AS v(lounge_id, programme_id, url, raw_name, location_code, raw_terminal, normalised_name, match_method)\n")
    w("JOIN sources s ON s.url = v.url\n")
    w("ON CONFLICT DO NOTHING;\n\n")

    w("-- Which programme admits which lounge. NULL effective_from = undated list.\n")
    w("INSERT INTO programme_lounges (programme_id, lounge_id, effective_from, effective_to)\n")
    w("SELECT v.programme_id, v.lounge_id, v.effective_from, NULL\n")
    w("FROM (VALUES\n")
    pl = sorted({(l.programme_id, x.id, l.effective_from) for x in ds.lounges for l in x.listings},
                key=lambda t: (t[0], t[1]))
    w(",\n".join(f"    ({q(p)}, {q(lid)}, {qdate(ef)})" for p, lid, ef in pl))
    w("\n) AS v(programme_id, lounge_id, effective_from)\n")
    w("WHERE NOT EXISTS (\n")
    w("    SELECT 1 FROM programme_lounges p\n")
    w("    WHERE p.programme_id = v.programme_id AND p.lounge_id = v.lounge_id);\n")
    return out.getvalue()


def render_csv(ds: Dataset) -> str:
    out = io.StringIO()
    w = csv.writer(out, lineterminator="\n")
    w.writerow(["id", "kind", "location_code", "location_name", "city", "terminal", "zone",
                "name", "normalised_name", "programme_ids", "listed_as"])
    for x in ds.lounges:
        listed = sorted({f"{l.programme_id}: {l.raw_name}" for l in x.listings})
        w.writerow([x.id, x.kind, x.location_code, x.location_name, x.city, x.terminal or "",
                    x.zone or "", x.name, x.normalised_name, " ".join(x.programme_ids),
                    " | ".join(listed)])
    return out.getvalue()


def main(argv: list[str]) -> int:
    check = "--check" in argv[1:]
    try:
        ds = build()
    except SeedError as e:
        print(f"build_seed: {e}", file=sys.stderr)
        return 2
    outputs = {
        HERE / "lounges_seed.sql": render_sql(ds),
        HERE / "merged-lounges.csv": render_csv(ds),
    }
    stale = [p.name for p, text in outputs.items()
             if not p.exists() or p.read_text(encoding="utf-8") != text]
    if check:
        if stale:
            print(f"build_seed: stale outputs: {', '.join(stale)}; run build_seed.py", file=sys.stderr)
            return 1
        print(f"build_seed: up to date ({len(ds.lounges)} lounges)")
        return 0
    for p, text in outputs.items():
        p.write_text(text, encoding="utf-8")
    n_alias = sum(len(x.listings) for x in ds.lounges)
    print(f"build_seed: {len(ds.programmes)} programmes, {len(ds.lounges)} lounges, {n_alias} aliases")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
