#!/usr/bin/env python3
"""Build the lounge seed SQL from the published lounge lists in this directory.

Inputs:  sources.json (programmes and list metadata) and lists/*.csv (one file per
         published list, one row per listing, transcribed from the source document).
         Lists may belong to programmes and documents that db/seeds/catalog registers
         (sources.json external_programmes, list source_owner "catalog"); the SQL then
         checks that the catalog seed ran first and inserts no sources row for them.
Outputs: ../0200_lounges.sql  rows for lounge_programmes, sources, lounges,
                            lounge_aliases and programme_lounges (db/migrations/0001_init.sql)
         ../0210_lounge_seed_documents.sql  seed_documents rows (db/migrations/0003_owner_review.sql):
                            the sha256 and read time of the document behind each list, which
                            cites a seeded lounge once the owner confirms it
         ../0312_moved_source_urls.sql  moves a sources row from a list's `former_urls` to its
                            `url` (same row, so its id, tier, type and history stay), for
                            databases that applied 0200 before the URL changed
         ../0316_lounge_lists.sql  everything of the programmes and lists marked "seed": "0316",
                            the bank and label of the earlier ones, and the rooms of Axis Bank's
                            Set B moved to a list of their own (migration 0013)
         merged-lounges.csv the merged lounge database, for review

Merging follows docs/specs/catalog-schema.md (lounge) and server-interfaces.md 4.4
(lounges stage): the same lounge across lists is matched by kind, location code,
terminal and normalised name. Where one list holds two different lounges with the
same name in the same terminal, a row's canonical_name column, or the automatic
" (International)" qualifier, keeps them apart (see README.md, "Naming").

Usage:
    python3 build_seed.py          write the outputs
    python3 build_seed.py --check  exit 1 if the outputs on disk are stale

Standard library only, Python 3.15.
"""

from __future__ import annotations

import csv
import io
import json
import re
import sys
import unicodedata
from dataclasses import dataclass, field, replace
from pathlib import Path

HERE = Path(__file__).resolve().parent
# The SQL is written to the top level of db/seeds, where every loader applies it after
# the catalog seed (01xx) and before the SMS seed (03xx); see db/seeds/README.md.
SQL_OUT = HERE.parent / "0200_lounges.sql"
# Which document each list was transcribed from (seed_documents, migration 0003). A separate
# file because the API applies each seed file once: databases that already applied 0200 still
# pick this one up.
DOCS_SQL_OUT = HERE.parent / "0210_lounge_seed_documents.sql"
# A list's document moved to another host (sources.json `former_urls`): the existing sources
# row is given the new URL. A separate file for the same reason; 0200 carries the same
# statements first, so db/seeds/load.sh (which applies every file again) never makes a second row.
MOVED_SQL_OUT = HERE.parent / "0312_moved_source_urls.sql"

# Lists added after 0200 and 0210 had been applied in production (sources.json `seed`). The API
# applies each seed file once, so they are a file of their own; 0200 and 0210 leave them out.
ADDED = "0316"
ADDED_SQL_OUT = HERE.parent / "0316_lounge_lists.sql"
# A scraped listing that put Prayagraj's Zesto lounge at Agartala (IXA); the room is
# ixd-x-zesto-execustive-lounge. The row can only exist where the scraper has run.
WRONG_LOUNGES = ("ixa-t1-zesto-lounge",)
# Rooms 0200 loaded twice, under an old and a new name: {old id: the room that stays}. The lists
# give both one name now, so a fresh database never has the old one.
SAME_ROOMS = {"blr-t1-blr-domestic-lounge": "blr-t1-080-domestic-lounge-east"}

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
    "city", "terminal", "zone", "canonical_name", "inferred", "note",
]
# Values of the `inferred` column: which of the row's fields the source does not state
# (or contradicts), so that we chose them. Location codes are always assigned by us
# (README.md) and are only flagged where the source does not even name the station.
INFERRED_FIELDS = ("location_code", "terminal", "zone", "name")
SOURCE_OWNERS = {"lounges", "catalog"}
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
    return base[:80]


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
    inferred: tuple[str, ...]
    note: str
    alias_terminal: str = ""  # raw_terminal as stored in lounge_aliases (see qualify_aliases)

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
    external: list[dict]
    lists: list[dict]
    lounges: list[Lounge]

    @property
    def external_programmes(self) -> list[str]:
        return [p["id"] for p in self.external]

    @property
    def owned_lists(self) -> list[dict]:
        return [m for m in self.lists if m.get("source_owner", "lounges") == "lounges"]

    @property
    def catalog_urls(self) -> list[str]:
        return sorted({m["url"] for m in self.lists if m.get("source_owner") == "catalog"})

    def part(self, added: bool) -> Dataset:
        """The rows of the first seed (0200, 0210), or of the lists added since (0316). The
        merge is always done over all of them, so both parts agree on every name and id."""
        lists = [m for m in self.lists if is_added(m) == added]
        files = {m["file"] for m in lists}
        lounges = [replace(x, listings=[l for l in x.listings if l.list_file in files])
                   for x in self.lounges]
        return Dataset(programmes=[p for p in self.programmes if is_added(p) == added],
                       external=[] if added else self.external, lists=lists,
                       lounges=[x for x in lounges if x.listings])


def is_added(entry: dict) -> bool:
    return entry.get("seed") == ADDED


# ---------------------------------------------------------------------------
# Loading and validation
# ---------------------------------------------------------------------------

def load_sources(base: Path) -> tuple[list[dict], list[dict], list[dict]]:
    doc = json.loads((base / "sources.json").read_text(encoding="utf-8"))
    programmes, lists = doc["programmes"], doc["lists"]
    external = doc.get("external_programmes", [])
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
    for p in external:
        if not ID_RE.match(p["id"]) or p["id"] in seen_ids:
            raise SeedError(f"external programme {p['id']!r}: bad or duplicate id")
        seen_ids.add(p["id"])
    for p in [*programmes, *external]:
        if p.get("issuer") is not None and not ID_RE.match(p["issuer"]):
            raise SeedError(f"programme {p['id']}: bad issuer {p['issuer']!r}")
        if p.get("label") is not None and not p["label"].strip():
            raise SeedError(f"programme {p['id']}: an empty label")
    for x in [*programmes, *external, *lists]:
        if x.get("seed") not in (None, ADDED):
            raise SeedError(f"{x.get('file') or x['id']}: seed must be {ADDED} or absent")
    new = {p["id"] for p in programmes if is_added(p)}
    late = False
    for l in lists:
        late = late or is_added(l)
        if late and not is_added(l):
            raise SeedError(f"{l['file']}: lists of seed {ADDED} go last, or they would change "
                            "the names of rooms already loaded")
        if l.get("programme_id") in new and not is_added(l):
            raise SeedError(f"{l['file']}: its programme is only added by seed {ADDED}")
        if l.get("split_from") is not None and (
                not is_added(l) or l["split_from"] not in seen_ids or l["split_from"] in new):
            raise SeedError(f"{l['file']}: split_from must name an earlier programme")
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
        if l.get("source_owner", "lounges") not in SOURCE_OWNERS:
            raise SeedError(f"{where}: source_owner must be lounges or catalog")
        former = l.get("former_urls", [])
        if not isinstance(former, list) or any(
                not isinstance(u, str) or not re.match(r"^https?://", u) for u in former):
            raise SeedError(f"{where}: former_urls must be a list of http(s) URLs")
        if former and l.get("source_owner", "lounges") != "lounges":
            raise SeedError(f"{where}: former_urls is for a source this seed owns")
    current = {l["url"] for l in lists}
    former_of: dict[str, str] = {}
    for l in lists:
        for u in l.get("former_urls", []):
            if u in current or former_of.setdefault(u, l["url"]) != l["url"]:
                raise SeedError(f"{u}: a former URL must not be a current URL or belong to two documents")
    by_url: dict[str, set] = {}
    for l in lists:
        by_url.setdefault(l["url"], set()).add(l.get("source_owner", "lounges"))
    for url, owners in by_url.items():
        if len(owners) > 1:
            raise SeedError(f"{url}: lists of one document must have one source_owner")
    read: dict[str, tuple[str, str]] = {}
    for l in lists:
        seen = read.setdefault(l["url"], (l["document_sha256"], l["retrieved_on"]))
        if seen != (l["document_sha256"], l["retrieved_on"]):
            raise SeedError(f"{l['url']}: lists of one document must agree on document_sha256 and retrieved_on")
    return programmes, external, lists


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
        inferred=tuple(x.strip() for x in row["inferred"].split(";") if x.strip()),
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
    bad = [x for x in l.inferred if x not in INFERRED_FIELDS]
    if bad or len(set(l.inferred)) != len(l.inferred):
        raise SeedError(f"{l.where()}: inferred must be a ';' list of {', '.join(INFERRED_FIELDS)}")
    if l.inferred and not l.note:
        raise SeedError(f"{l.where()}: an inferred field needs a note saying where it came from")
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
    qualify_aliases(lounges)
    return lounges


def alias_match_method(lounge: Lounge, l: Listing) -> str:
    if l.raw_name == lounge.name:
        return "exact"
    if normalise_lounge_name(l.raw_name) == lounge.normalised_name:
        return "normalised"
    return "manual"


def qualify_aliases(lounges: list[Lounge]) -> None:
    """Set each listing's alias_terminal, the raw_terminal stored in lounge_aliases.

    It is the source's own terminal text. lounge_aliases_identity_uq is (programme,
    location code, raw terminal, normalised name), and the lounges stage looks aliases
    up by that key before it compares names, without looking at zone. Where several
    listings of one programme share the key (a domestic and an international lounge of
    one name in one terminal, or two outlets of one name), none of them may keep the
    bare key: the alias would be unique-constraint violation or would route the other
    listing to the wrong lounge. Those aliases are qualified, with the zone when that
    tells them apart, else with the row's ref. The alias names still reach the stage's
    name comparison, which checks zone, so the listings still match."""
    groups: dict[tuple, list[Listing]] = {}
    for lounge in lounges:
        for l in lounge.listings:
            key = (l.programme_id, l.location_code, l.raw_terminal, normalise_lounge_name(l.raw_name))
            groups.setdefault(key, []).append(l)
    for members in groups.values():
        if len(members) == 1:
            members[0].alias_terminal = members[0].raw_terminal
            continue
        zones = [m.zone for m in members]
        by_zone = len(set(zones)) == len(zones) and None not in zones
        for m in members:
            tag = m.zone if by_zone else f"ref {m.ref}"
            m.alias_terminal = f"{m.raw_terminal} | {tag}" if m.raw_terminal else f"| {tag}"
    seen: dict[tuple, str] = {}
    for lounge in lounges:
        for l in lounge.listings:
            key = (l.programme_id, l.location_code, l.alias_terminal, normalise_lounge_name(l.raw_name))
            if key in seen:
                raise SeedError(f"{l.where()}: alias key {key} already used by {seen[key]}")
            seen[key] = l.where()


def build(base: Path = HERE) -> Dataset:
    programmes, external, lists = load_sources(base)
    listings = load_listings(base, lists)
    lounges = merge(listings, [m["file"] for m in lists])
    return Dataset(programmes=programmes, external=external, lists=lists,
                   lounges=lounges)


# ---------------------------------------------------------------------------
# Rendering
# ---------------------------------------------------------------------------

def q(value: str | None) -> str:
    if value is None:
        return "NULL"
    return "'" + value.replace("'", "''") + "'"


def qdate(value: str | None) -> str:
    return "NULL" if value is None else f"DATE {q(value)}"


def moved_urls(lists: list[dict]) -> list[tuple[str, str]]:
    """(former URL, current URL) of every document that moved, in list order, once each."""
    seen: dict[tuple[str, str], None] = {}
    for m in lists:
        for old in m.get("former_urls", []):
            seen.setdefault((old, m["url"]), None)
    return list(seen)


def render_moves(moves: list[tuple[str, str]]) -> str:
    """One UPDATE per move. The row keeps its id, so its fetches, documents, facts, aliases
    and seed document stay attached. Nothing happens when the old row is absent, or when a
    row with the new URL already exists (sources.url is unique)."""
    return "".join(
        f"UPDATE sources\n   SET url = {q(new)}\n WHERE url = {q(old)}\n"
        f"   AND NOT EXISTS (SELECT 1 FROM sources n WHERE n.url = {q(new)});\n"
        for old, new in moves)


def render_moved_sql(ds: Dataset) -> str:
    out = io.StringIO()
    w = out.write
    w("-- Source documents that moved to another host: the existing sources row gets the new URL.\n")
    w("-- GENERATED by db/seeds/lounges/build_seed.py from sources.json (former_urls).\n")
    w("-- Do not edit by hand; edit the inputs and re-run the script.\n")
    w("--\n")
    w("-- Why: the scraper follows a redirect only on the URL's own host or to the issuer's\n")
    w("-- domains (server-interfaces.md 4.4, fetch). A source without an issuer whose host now\n")
    w("-- answers with a redirect to another host is skipped every night. The row keeps its id,\n")
    w("-- tier, type, cadence and state, so its fetches, documents, facts and seed document stay.\n")
    w("-- A new file, because 0200 has already been applied in production; 0200 starts with the\n")
    w("-- same statements. Idempotent: no row with the old URL, or a row with the new one, changes\n")
    w("-- nothing.\n\n")
    w("SET standard_conforming_strings = on;\n\n")
    moves = moved_urls(ds.lists)
    w(render_moves(moves) if moves else "-- No source document has moved.\n")
    return out.getvalue()


def render_sql(ds: Dataset) -> str:
    ds = ds.part(added=False)
    out = io.StringIO()
    w = out.write
    w("-- Lounge seed: programmes, source lists and the merged lounge database.\n")
    w("-- GENERATED by db/seeds/lounges/build_seed.py from sources.json and lists/*.csv.\n")
    w("-- Do not edit by hand; edit the inputs and re-run the script.\n")
    w("--\n")
    w("-- Safe to apply more than once: every insert skips rows that already exist.\n")
    w("-- Contains no BEGIN/COMMIT; the API's migration runner and db/seeds/load.sh each wrap it\n")
    w("-- in one transaction. No personal data.\n")
    w("--\n")
    w("-- Seeded lounges are a matching baseline, not catalog content on their own: every\n")
    w("-- programme_lounges row here has fact_id NULL, and the snapshot leaves out a row with\n")
    w("-- neither a published fact nor an owner confirmation (server-interfaces.md 4.4). They\n")
    w("-- reach phones when the owner confirms them on the review page (cited from\n")
    w("-- 0210_lounge_seed_documents.sql), or when the scraper publishes lounge_listing facts\n")
    w("-- from the sources below and the lounges stage attaches them to these rows.\n\n")
    moves = moved_urls(ds.lists)
    if moves:
        w("-- Documents that moved to another host keep their sources row (also 0312, for\n")
        w("-- databases that applied this file before the move).\n")
        w(render_moves(moves) + "\n")
    if ds.external_programmes or ds.catalog_urls:
        ids = ", ".join(q(x) for x in ds.external_programmes)
        urls = ",\n        ".join(q(u) for u in ds.catalog_urls)
        w("-- Needs db/seeds/catalog applied first: its lounge programmes and source documents.\n")
        w("DO $$\nBEGIN\n")
        w(f"    IF (SELECT count(*) FROM lounge_programmes WHERE id IN ({ids})) <> {len(ds.external_programmes)}\n")
        w(f"       OR (SELECT count(*) FROM sources WHERE url IN (\n        {urls})) <> {len(ds.catalog_urls)} THEN\n")
        w("        RAISE EXCEPTION 'lounge seed: apply db/seeds/catalog first (lounge programmes or sources missing)';\n")
        w("    END IF;\nEND\n$$;\n\n")

    w("-- Lounge programmes\n")
    w("INSERT INTO lounge_programmes (id, name, operator, website) VALUES\n")
    w(",\n".join(
        f"    ({q(p['id'])}, {q(p['name'])}, {q(p['operator'])}, {q(p.get('website'))})"
        for p in ds.programmes))
    w("\nON CONFLICT DO NOTHING;\n\n")

    w(render_rows(ds))
    return out.getvalue()


def render_rows(ds: Dataset, known: set[str] | None = None) -> str:
    """The inserts both seeds share: source documents, lounges, aliases, access rows. `known`
    are the rooms an earlier file has inserted."""
    out = io.StringIO()
    w = out.write
    w("-- Source documents (one row per URL; fetch fills last_* on its first run)\n")
    by_url: dict[str, dict] = {}
    for m in ds.owned_lists:
        by_url.setdefault(m["url"], m)
    rows = []
    for url, m in by_url.items():
        titles = "; ".join(x["title"] for x in ds.lists if x["url"] == url)
        desc = (f"{titles}. Read {m['retrieved_on']}, sha256 {m['document_sha256']}, "
                f"{m['verification']}. Seeded by db/seeds/lounges.")
        rows.append(
            f"    ({q(url)}, {SOURCE_TYPES[m['source_type']]}, {q(m['source_type'])}, "
            f"{q(m['format'])}, 'weekly', {q(m['programme_id'])}, {q(desc)})")
    # Rows that exist are filtered out before the insert, not left to ON CONFLICT, so a
    # re-run does not draw identity values (sources.id, lounge_aliases.id) either.
    w("INSERT INTO sources (url, tier, source_type, format, cadence, programme_id, description)\n")
    w("SELECT v.url, v.tier, v.source_type, v.format, v.cadence, v.programme_id, v.description\n")
    w("FROM (VALUES\n")
    w(",\n".join(rows))
    w("\n) AS v(url, tier, source_type, format, cadence, programme_id, description)\n")
    w("WHERE NOT EXISTS (SELECT 1 FROM sources s WHERE s.url = v.url)\n")
    w("ON CONFLICT DO NOTHING;\n\n")

    w("-- Merged lounges%s\n" % ("" if known is None else ": the rooms no earlier list names"))
    w("INSERT INTO lounges (id, kind, location_code, location_name, city, country, terminal, zone, name, normalised_name) VALUES\n")
    w(",\n".join(
        f"    ({q(x.id)}, {q(x.kind)}, {q(x.location_code)}, {q(x.location_name)}, {q(x.city)}, 'IN', "
        f"{q(x.terminal)}, {q(x.zone)}, {q(x.name)}, {q(x.normalised_name)})"
        for x in ds.lounges if known is None or x.id not in known))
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
                f"{q(l.location_code)}, {q(l.alias_terminal or None)}, {q(normalise_lounge_name(l.raw_name))}, "
                f"{q(alias_match_method(x, l))})")
    w(",\n".join(alias_rows))
    w("\n) AS v(lounge_id, programme_id, url, raw_name, location_code, raw_terminal, normalised_name, match_method)\n")
    w("JOIN sources s ON s.url = v.url\n")
    w("WHERE NOT EXISTS (\n")
    w("    SELECT 1 FROM lounge_aliases a\n")
    w("    WHERE coalesce(a.programme_id, '') = coalesce(v.programme_id, '') AND a.location_code = v.location_code\n")
    w("      AND coalesce(a.raw_terminal, '') = coalesce(v.raw_terminal, '') AND a.normalised_name = v.normalised_name)\n")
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


def render_documents_sql(ds: Dataset) -> str:
    ds = ds.part(added=False)
    out = io.StringIO()
    w = out.write
    w("-- Seed documents: which document each seeded lounge list was transcribed from.\n")
    w("-- GENERATED by db/seeds/lounges/build_seed.py from sources.json.\n")
    w("-- Do not edit by hand; edit the inputs and re-run the script.\n")
    w("--\n")
    w("-- Safe to apply more than once: rows that exist are skipped. Needs migration 0003 and the\n")
    w("-- sources rows of 0140 (catalog) and 0200 (lounges). No personal data.\n")
    w("--\n")
    w("-- The sha256 is that of the bytes read when the list was transcribed, on the date given.\n")
    w("-- The scraper never stored those bytes. A seeded programme_lounges row the owner confirms\n")
    w("-- on the review page is cited from this record, with the alias's raw name as the quote\n")
    w("-- (server-interfaces.md 4.4, snapshot). Unconfirmed rows are never published.\n\n")
    w(render_document_rows(ds.lists))
    return out.getvalue()


def render_document_rows(lists: list[dict]) -> str:
    out = io.StringIO()
    w = out.write
    by_url: dict[str, dict] = {}
    for m in lists:
        by_url.setdefault(m["url"], m)
    rows = [
        f"    ({q(url)}, {q(m['document_sha256'])}, TIMESTAMPTZ {q(m['retrieved_on'] + ' 00:00:00+05:30')})"
        for url, m in sorted(by_url.items())
    ]
    w("INSERT INTO seed_documents (source_id, document_sha256, retrieved_at)\n")
    w("SELECT s.id, v.document_sha256, v.retrieved_at\n")
    w("FROM (VALUES\n")
    w(",\n".join(rows))
    w("\n) AS v(url, document_sha256, retrieved_at)\n")
    w("JOIN sources s ON s.url = v.url\n")
    w("WHERE NOT EXISTS (SELECT 1 FROM seed_documents d WHERE d.source_id = s.id)\n")
    w("ON CONFLICT DO NOTHING;\n")
    return out.getvalue()


def split_rooms(ds: Dataset) -> list[tuple[str, str, list[str]]]:
    """(old programme, new programme, rooms) of every list that used to be loaded as part of
    another one: the rooms the old programme no longer lists."""
    moves = []
    for m in ds.lists:
        if m.get("split_from"):
            rooms = [x.id for x in ds.lounges
                     if m["programme_id"] in x.programme_ids and m["split_from"] not in x.programme_ids]
            moves.append((m["split_from"], m["programme_id"], rooms))
    return moves


def render_added_sql(ds: Dataset) -> str:
    new = ds.part(added=True)
    out = io.StringIO()
    w = out.write
    w("-- Lounge lists added after the first lounge seed (0200, 0210).\n")
    w("-- GENERATED by db/seeds/lounges/build_seed.py from sources.json (seed 0316) and lists/*.csv.\n")
    w("-- Do not edit by hand; edit the inputs and re-run the script.\n")
    w("--\n")
    w("-- A file of its own because the API applies each seed file once, and 0200 has already run\n")
    w("-- in production. Needs migration 0013. Safe to apply more than once: every statement skips\n")
    w("-- what is there already, and none changes an owner's decision. No personal data.\n\n")
    w("SET standard_conforming_strings = on;\n\n")

    w("-- Lounge programmes\n")
    w("INSERT INTO lounge_programmes (id, name, operator, website, issuer_id, label) VALUES\n")
    w(",\n".join(
        f"    ({q(p['id'])}, {q(p['name'])}, {q(p['operator'])}, {q(p.get('website'))}, "
        f"{q(p.get('issuer'))}, {q(p.get('label'))})" for p in new.programmes))
    w("\nON CONFLICT DO NOTHING;\n\n")

    w("-- The bank and the label of the programmes loaded before migration 0013 had the columns\n")
    w("UPDATE lounge_programmes p\n   SET issuer_id = v.issuer_id, label = v.label\n  FROM (VALUES\n")
    w(",\n".join(f"    ({q(p['id'])}, {q(p.get('issuer'))}, {q(p.get('label'))})"
                 for p in [*ds.programmes, *ds.external]
                 if not is_added(p) and (p.get("issuer") or p.get("label"))))
    w("\n) AS v(id, issuer_id, label)\n WHERE p.id = v.id AND p.issuer_id IS NULL AND p.label IS NULL;\n\n")

    for old, prog, rooms in split_rooms(ds):
        ids = ",\n        ".join(q(x) for x in rooms)
        w(f"-- {old} was loaded with the rooms of both sets. Those only in {prog}\n")
        w("-- move there, each row with its decision and fact. A no-op where 0200 is this version.\n")
        w(f"UPDATE programme_lounges p\n   SET programme_id = {q(prog)}\n WHERE p.programme_id = {q(old)}\n")
        w(f"   AND p.lounge_id IN (\n        {ids})\n")
        w("   AND NOT EXISTS (SELECT 1 FROM programme_lounges n\n")
        w(f"                    WHERE n.programme_id = {q(prog)} AND n.lounge_id = p.lounge_id);\n")
        w(f"UPDATE lounge_aliases a\n   SET programme_id = {q(prog)}\n WHERE a.programme_id = {q(old)}\n")
        w(f"   AND a.lounge_id IN (\n        {ids})\n")
        w("   AND NOT EXISTS (SELECT 1 FROM lounge_aliases n\n")
        w(f"                    WHERE n.programme_id = {q(prog)} AND n.location_code = a.location_code\n")
        w("                      AND coalesce(n.raw_terminal, '') = coalesce(a.raw_terminal, '')\n")
        w("                      AND n.normalised_name = a.normalised_name);\n\n")

    for old, kept in SAME_ROOMS.items():
        w(f"-- {old} is {kept} under its old name. Its lists, names and exceptions move there,\n")
        w("-- each row with its decision and fact, and it closes. A no-op where 0200 is this version.\n")
        w(f"UPDATE programme_lounges p\n   SET lounge_id = {q(kept)}\n WHERE p.lounge_id = {q(old)}\n")
        w("   AND NOT EXISTS (SELECT 1 FROM programme_lounges n\n")
        w(f"                    WHERE n.programme_id = p.programme_id AND n.lounge_id = {q(kept)});\n")
        w(f"UPDATE lounge_aliases\n   SET lounge_id = {q(kept)}, match_method = 'manual'\n WHERE lounge_id = {q(old)};\n")
        w(f"UPDATE card_programmes\n   SET except_lounges = array_replace(except_lounges, {q(old)}, {q(kept)})\n")
        w(f" WHERE {q(old)} = ANY (except_lounges);\n")
        w(f"UPDATE lounges SET status = 'closed' WHERE id = {q(old)} AND status <> 'closed';\n\n")

    w(render_rows(new, {x.id for x in ds.part(added=False).lounges}))
    w("\n-- The document behind each list (as 0210 for the first ones)\n")
    known = {m["url"] for m in ds.lists if not is_added(m)}
    w(render_document_rows([m for m in new.lists if m["url"] not in known]))
    w("\n-- A room the scraper made at the wrong airport: Prayagraj's lounge read as Agartala's\n")
    w("UPDATE lounges SET status = 'closed'\n")
    w(f" WHERE id IN ({', '.join(q(x) for x in WRONG_LOUNGES)}) AND status <> 'closed';\n")
    return out.getvalue()


def render_csv(ds: Dataset) -> str:
    out = io.StringIO()
    w = csv.writer(out, lineterminator="\n")
    w.writerow(["id", "kind", "location_code", "location_name", "city", "terminal", "zone",
                "name", "normalised_name", "programme_ids", "listed_as", "inferred"])
    for x in ds.lounges:
        listed = sorted({f"{l.programme_id}: {l.raw_name}" for l in x.listings})
        inferred = sorted({f"{l.programme_id} {l.ref}: {';'.join(l.inferred)}"
                           for l in x.listings if l.inferred})
        w.writerow([x.id, x.kind, x.location_code, x.location_name, x.city, x.terminal or "",
                    x.zone or "", x.name, x.normalised_name, " ".join(x.programme_ids),
                    " | ".join(listed), " | ".join(inferred)])
    return out.getvalue()


def main(argv: list[str]) -> int:
    check = "--check" in argv[1:]
    try:
        ds = build()
    except SeedError as e:
        print(f"build_seed: {e}", file=sys.stderr)
        return 2
    outputs = {
        SQL_OUT: render_sql(ds),
        DOCS_SQL_OUT: render_documents_sql(ds),
        MOVED_SQL_OUT: render_moved_sql(ds),
        ADDED_SQL_OUT: render_added_sql(ds),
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
