#!/usr/bin/env python3
"""Derive everything the project takes from the operators' list of SMS headers.

    python3 tools/sender-headers/gen.py                  rewrite the derived files
    python3 tools/sender-headers/gen.py --check          exit 1 if a derived file is stale
    python3 tools/sender-headers/gen.py --banks          rewrite the bank-sender files alone, without the list
    python3 tools/sender-headers/gen.py --stats          print the counts and write nothing
    python3 tools/sender-headers/gen.py --download       fetch the list first (76 MB)
    python3 tools/sender-headers/gen.py --as-on DATE     the list's date (YYYY-MM-DD), for a new list
    python3 tools/sender-headers/gen.py --source PATH    read the list from PATH

Source (source/README.md): "List of Headers associated with Principal Entities Registered in
DLT", the PDF every operator's header site links (about 968,000 rows: S.No, Header, Entity
Name, Purpose). It is NOT in the repository: it is 76 MB and names every registered business,
sole traders under their own names among them. Its default place is
tools/sender-headers/source/header-list.pdf, which git ignores.

Derived, all checked in, none with a name from the list:

    db/seeds/senders/issuer_headers.json
        the headers of the entities db/seeds/senders/aliases.json names as issuers of the
        registry; db/seeds/build.py turns it into 0313_header_list_senders.sql.
    app/core-parsing/src/main/resources/sender-headers.bin
        the headers of businesses whose name says that they are no bank, card issuer or
        payment-account provider (a school, a shop, a hospital), for the phone's sender admission (phone-data-model.md 8.5, "The header-class file"): the bytes
        `CMSH`, a format version, the list's date, the count, then the keys packed 37 values
        a character, ascending, each as the LEB128 difference from the one before. The file
        describes itself, so the same bytes can later come from a server.
    app/core-parsing/src/main/resources/bank-senders.bin
        the headers of issuer_headers.json for the phone's sender directory (D104;
        phone-data-model.md 8.5, "The bank-sender file"), each under its issuer's id, with the
        name db/seeds/issuers/registry.json gives that issuer: the bytes `CMBS`, a format
        version, the list's date, the counts, then per issuer its id, name and packed keys.

And the same two for the data pack (data-pack.md section 2; `scraper pack-bundle` then
rewrites data/pack/manifest.json):

    data/pack/bank_senders.json
        part `bank_senders`: what bank-senders.bin holds, as canonical JSON.
    data/pack/sender_headers.bin
        part `sender_headers`: the bytes of sender-headers.bin.

Everything here is importable (read_rows, by_key, Rules, other_keys, issuer_headers,
render_phone_asset, read_phone_asset, bank_senders, render_bank_asset, read_bank_asset,
render_bank_part): a scheduled job can reuse it unchanged.

The class of an entity comes from its name alone, by the reviewed rules in entity_rules.json.
No bank or company is named in this script.

Standard library only (re and zlib read the PDF). When the list is absent, --check says so,
checks the derived files against each other (check_derived) and passes: the derived files
are the inputs every build uses. The bank-sender files are made from issuer_headers.json alone,
so they are compared byte for byte even then, and so are the two header-class files with each
other.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
import urllib.request
import zlib
from pathlib import Path
from typing import Any, Iterable

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
SOURCE = HERE / "source" / "header-list.pdf"
SOURCE_URL = "https://www.ucc-bsnl.co.in/header_link_doc/"
RULES = HERE / "entity_rules.json"
ALIASES = REPO / "db" / "seeds" / "senders" / "aliases.json"
ISSUER_HEADERS = REPO / "db" / "seeds" / "senders" / "issuer_headers.json"
PHONE_ASSET = REPO / "app" / "core-parsing" / "src" / "main" / "resources" / "sender-headers.bin"
BANK_ASSET = PHONE_ASSET.with_name("bank-senders.bin")
PACK_DIR = REPO / "data" / "pack"
PACK_HEADERS = PACK_DIR / "sender_headers.bin"
PACK_BANKS = PACK_DIR / "bank_senders.json"
ISSUER_REGISTRY = REPO / "db" / "seeds" / "issuers" / "registry.json"
# The sender registries the seeds are built from (db/seeds/build.py, LIBRARIES).
SEEDED_SENDERS = tuple(REPO / "db" / "seeds" / d / "senders.json"
                       for d in ("templates", "templates-more/banks", "templates-more/cards"))

FINANCIAL, UNCLEAR, OTHER = "financial", "unclear", "other"
PROMOTIONAL = "Promotional"

# template-format.md 5.1 (the normalised id) and phone-data-model.md 8.5 (a business key has a
# letter and no run of 7 or more digits; the server refuses the same keys).
_KEY = re.compile(r"[A-Z0-9]{2,20}\Z")
_LETTER = re.compile(r"[A-Z]")
_LONG_NUMBER = re.compile(r"[0-9]{7}")
# The phone packs a key into 64 bits, 37 values a character.
PHONE_KEY_MAX = 12
PHONE_MAGIC = b"CMSH"
PHONE_FORMAT = 1
_PHONE_HEAD = len(PHONE_MAGIC) + 1 + 4 + 4
BANK_MAGIC = b"CMBS"
BANK_FORMAT = 1
_BANK_HEAD = len(BANK_MAGIC) + 1 + 4 + 2 + 4


class GenError(Exception):
    pass


# ---------------------------------------------------------------- the list

_STREAM = re.compile(rb"<<([^<>]*?)>>\s*stream\r?\n")
_LENGTH = re.compile(rb"/Length (\d+)")
_TEXT = re.compile(rb"BT ([0-9.]+) [0-9.]+ Td \(((?:\\.|[^\\()])*)\) Tj")
_ESCAPE = re.compile(rb"\\([0-7]{1,3}|.)", re.S)
_ESCAPES = {b"n": b"\n", b"r": b"\r", b"t": b"\t", b"b": b"\b", b"f": b"\f"}
# The x position of each column's text on every page.
_COLUMN = {b"28.35": 0, b"73.23": 1, b"207.88": 2, b"387.40": 3}
_TITLES = ("S.No", "Header", "Entity Name", "Purpose")


def _unescape(raw: bytes) -> str:
    def one(m: re.Match[bytes]) -> bytes:
        g = m.group(1)
        return bytes([int(g, 8) & 255]) if g[:1].isdigit() else _ESCAPES.get(g, g)
    return (_ESCAPE.sub(one, raw) if b"\\" in raw else raw).decode("latin-1")


def read_rows(path: Path) -> list[tuple[str, str, str]]:
    """(header, entity, purpose) of every row, as written. The PDF is a plain table: one
    deflated content stream a page, every cell a `BT x y Td (text) Tj`, the column told by x.
    A row starts with its serial number; a long entity name runs on in a second string."""
    data = path.read_bytes()
    rows: list[list[str]] = []
    for m in _STREAM.finditer(data):
        length = _LENGTH.search(m.group(1))
        if b"FlateDecode" not in m.group(1) or length is None:
            continue
        try:
            page = zlib.decompress(data[m.end():m.end() + int(length.group(1))])
        except zlib.error:
            continue
        for x, text in _TEXT.findall(page):
            column = _COLUMN.get(x)
            if column == 0:
                rows.append([_unescape(text), "", "", ""])
            elif column is not None and rows:
                rows[-1][column] += _unescape(text)
    if not rows or tuple(c.strip() for c in rows[0]) != _TITLES:
        raise GenError(f"{path.name}: not the operators' header list (no S.No, Header, Entity Name, Purpose row)")
    out: list[tuple[str, str, str]] = []
    for n, (serial, header, entity, purpose) in enumerate(rows[1:], start=1):
        if serial.strip() != str(n):
            raise GenError(f"{path.name}: row {n} has serial number {serial.strip()!r}; the layout changed")
        out.append((header, entity, purpose.strip()))
    return out


def download(url: str = SOURCE_URL, to: Path = SOURCE) -> str | None:
    """Fetches the list. Returns its date (YYYY-MM-DD) when the answer's file name carries one
    (`DLT_HEADERS_25-12-2026.pdf`)."""
    request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 (sender-headers)"})
    with urllib.request.urlopen(request, timeout=120) as response:  # noqa: S310 (a fixed https URL)
        named = re.search(r"(\d\d)-(\d\d)-(\d{4})", response.headers.get("Content-Disposition") or "")
        data = response.read()
    if not data.startswith(b"%PDF"):
        raise GenError(f"{url} did not answer with a PDF")
    to.parent.mkdir(parents=True, exist_ok=True)
    to.write_bytes(data)
    return f"{named.group(3)}-{named.group(2)}-{named.group(1)}" if named else None


# ---------------------------------------------------------------- names and keys

def entity_name(raw: str) -> str:
    """Upper case, runs of white space folded: the form aliases.json and the rules use."""
    return re.sub(r"\s+", " ", raw).strip().upper()


def header_key(raw: str) -> str | None:
    """The normalised sender id of a list header, or None when it is none (too short, a space
    inside) or no business key (no letter, or a run of 7 or more digits)."""
    key = raw.strip().upper().replace("-", "")
    if not _KEY.match(key) or not _LETTER.search(key) or _LONG_NUMBER.search(key):
        return None
    return key


class Rules:
    def __init__(self, doc: dict[str, Any]):
        if doc.get("format") != 1:
            raise GenError("entity_rules.json: unknown format")
        self.financial = [re.compile(p) for p in doc["financial"]["patterns"]]
        self.unclear = [re.compile(p) for p in doc["unclear"]["patterns"]]
        self.other = [re.compile(p) for p in doc["other"]["patterns"]]
        self.min_letters = int(doc["unclear"]["min_letters"])
        self.single_word = bool(doc["unclear"].get("single_word"))
        self.overrides: dict[str, str] = {}
        for name, o in doc["overrides"]["entities"].items():
            if name != entity_name(name):
                raise GenError(f"entity_rules.json: override {name!r} is not upper case with single spaces")
            if o.get("class") not in (FINANCIAL, UNCLEAR, OTHER) or not str(o.get("reason", "")).strip():
                raise GenError(f"entity_rules.json: override {name!r} needs a class and a reason")
            self.overrides[name] = o["class"]

    def classify(self, name: str) -> str:
        """The class of an entity by its name (as entity_name gives it)."""
        if name in self.overrides:
            return self.overrides[name]
        if any(p.search(name) for p in self.financial):
            return FINANCIAL
        if sum(c.isalpha() for c in name) < self.min_letters or (self.single_word and " " not in name):
            return UNCLEAR
        if any(p.search(name) for p in self.unclear):
            return UNCLEAR
        # Never by default: the phone reads no message of an "other" header, so the name has to say so.
        return OTHER if any(p.search(name) for p in self.other) else UNCLEAR


def load_rules(path: Path = RULES) -> Rules:
    return Rules(json.loads(path.read_text(encoding="utf-8")))


# ---------------------------------------------------------------- derivation

def by_key(rows: Iterable[tuple[str, str, str]]) -> dict[str, set[str]]:
    """Normalised key -> the entities the list gives it to. Mostly one; more where the list
    has the header in two spellings (it is case-sensitive, a sender id is not) or the entity's
    name in two."""
    out: dict[str, set[str]] = {}
    for header, entity, _ in rows:
        key = header_key(header)
        if key is not None:
            out.setdefault(key, set()).add(entity_name(entity))
    return out


def promotional_only(rows: Iterable[tuple[str, str, str]]) -> set[str]:
    """Business keys the list registers for promotional messages alone. The regulations give
    promotional messages numeric headers, which are no business keys, so this is expected to
    be empty; derive() fails when it is not, because the phone has no rule for such a key."""
    purposes: dict[str, set[str]] = {}
    for header, _, purpose in rows:
        key = header_key(header)
        if key is not None:
            purposes.setdefault(key, set()).add(purpose)
    return {k for k, p in purposes.items() if p == {PROMOTIONAL}}


def other_keys(keys: dict[str, set[str]], rules: Rules, seeded: Iterable[str] = ()) -> list[str]:
    """The keys of businesses that are no bank: every entity of the key is classed "other".
    Left out: a key any of whose entities is financial or unclear, one too long for the
    phone's packing, and one the project's own sender registry seeds for an issuer
    (`seeded`): there the name misleads. Sorted."""
    seeded = set(seeded)
    return sorted(key for key, entities in keys.items()
                  if len(key) <= PHONE_KEY_MAX and key not in seeded
                  and all(rules.classify(e) == OTHER for e in entities))


def seeded_keys(paths: Iterable[Path] = SEEDED_SENDERS) -> set[str]:
    """The sender ids of the seed libraries' registries."""
    return {s["id"] for p in paths for s in json.loads(p.read_text(encoding="utf-8"))["senders"]}


def issuer_headers(keys: dict[str, set[str]], aliases: dict[str, Any]) -> dict[str, dict[str, list[str]]]:
    """issuer id -> its entities and their headers. A header counts when every entity the list
    gives it to is one of that issuer's; one shared with anybody else is left out, and so is one
    `not_the_issuers` names (the issuer holds it for another company). Raises when an alias names
    an entity the list does not have, one entity is named for two issuers, or `not_the_issuers`
    names a header no issuer holds."""
    if aliases.get("format") != 1:
        raise GenError("aliases.json: unknown format")
    known = {e for entities in keys.values() for e in entities}
    owner: dict[str, str] = {}
    errors: list[str] = []
    for issuer, names in aliases["issuers"].items():
        if not names:
            errors.append(f"aliases.json: {issuer} names no entity (move it to unmatched)")
        for name in names:
            if name != entity_name(name):
                errors.append(f"aliases.json: {issuer}: {name!r} is not upper case with single spaces")
            elif name not in known:
                errors.append(f"aliases.json: {issuer}: no entity {name!r} in the list")
            elif name in owner:
                errors.append(f"aliases.json: {name!r} is named for {owner[name]} and {issuer}")
            else:
                owner[name] = issuer
    for issuer in aliases.get("unmatched", {}):
        if issuer in aliases["issuers"]:
            errors.append(f"aliases.json: {issuer} is both matched and unmatched")
    if errors:
        raise GenError("\n".join(errors))
    out = {issuer: {"entities": list(names), "headers": []} for issuer, names in aliases["issuers"].items()}
    excluded = aliases.get("not_the_issuers", {})
    unused = set(excluded)
    for key in sorted(keys):
        issuers = {owner.get(e) for e in keys[key]}
        if len(issuers) != 1 or None in issuers:
            continue
        if key in excluded:
            unused.discard(key)
        else:
            out[issuers.pop()]["headers"].append(key)
    if unused:
        raise GenError(f"aliases.json: not_the_issuers: no issuer holds {sorted(unused)}")
    return out


def render_issuer_headers(headers: dict[str, dict[str, list[str]]], source: dict[str, Any]) -> str:
    doc = {
        "format": 1,
        "generated_by": "tools/sender-headers/gen.py; do not edit",
        "source": source,
        "issuers": headers,
    }
    return json.dumps(doc, indent=1, ensure_ascii=True) + "\n"


def pack(key: str) -> int:
    """37 values a character (none, 0-9, A-Z), so keys of different lengths never collide."""
    v = 0
    for c in key:
        v = v * 37 + (ord(c) - 47 if c <= "9" else ord(c) - 54)
    return v


def _leb128(n: int) -> bytes:
    out = bytearray()
    while n >= 128:
        out.append(n & 127 | 128)
        n >>= 7
    out.append(n)
    return bytes(out)


def _differences(values: Iterable[int]) -> bytes:
    """Ascending numbers, each as the LEB128 difference from the one before."""
    out, prev = bytearray(), 0
    for v in values:
        out += _leb128(v - prev)
        prev = v
    return bytes(out)


def render_phone_asset(keys: Iterable[str], as_on: str) -> bytes:
    """`CMSH`, format version (1 byte), list date as the number YYYYMMDD and key count (4 bytes
    each, big-endian), then the packed keys, ascending, as LEB128 differences."""
    values = sorted({pack(k) for k in keys})
    out = bytearray(PHONE_MAGIC)
    out.append(PHONE_FORMAT)
    out += int(as_on.replace("-", "")).to_bytes(4, "big")
    out += len(values).to_bytes(4, "big")
    return bytes(out + _differences(values))


def read_phone_asset(data: bytes) -> tuple[str, list[int]]:
    """The list date and the packed keys of a file, for --check without the list and the tests."""
    if not data.startswith(PHONE_MAGIC) or len(data) < _PHONE_HEAD or data[len(PHONE_MAGIC)] != PHONE_FORMAT:
        raise GenError("not a sender-headers file of format 1")
    at = len(PHONE_MAGIC) + 1
    date = str(int.from_bytes(data[at:at + 4], "big"))
    count = int.from_bytes(data[at + 4:at + 8], "big")
    at = _PHONE_HEAD
    out, v = [], 0
    while at < len(data):
        d = shift = 0
        while True:
            if at >= len(data):
                raise GenError("sender-headers file: cut short")
            b = data[at]
            at += 1
            d |= (b & 127) << shift
            shift += 7
            if b < 128:
                break
        v += d
        out.append(v)
    if len(out) != count:
        raise GenError("sender-headers file: the count does not match")
    return f"{date[:4]}-{date[4:6]}-{date[6:]}", out


def unpack(value: int) -> str:
    """The key pack() made the number from."""
    out = ""
    while value:
        value, d = divmod(value, 37)
        if d == 0:
            raise GenError("a packed key with an empty character")
        out = (chr(d + 47) if d <= 10 else chr(d + 54)) + out
    return out


def seeded_senders(paths: Iterable[Path] = SEEDED_SENDERS) -> list[dict[str, Any]]:
    return [s for p in paths for s in json.loads(p.read_text(encoding="utf-8"))["senders"]]


def issuer_names(path: Path = ISSUER_REGISTRY) -> dict[str, str]:
    """issuer id -> the name the seeds give a phone for it (the short name, as issuers.short_name)."""
    return {i["id"]: i.get("short_name") or i["name"] for i in json.loads(path.read_text(encoding="utf-8"))["issuers"]}


def bank_senders(issuers: dict[str, dict[str, list[str]]], names: dict[str, str],
                 seeded: Iterable[dict[str, Any]]) -> list[tuple[str, str, list[str]]]:
    """(issuer id, name, headers) by issuer id: what the phone's bank-sender file holds. Left out:
    a header the seeds call promotional (the bank's offers: only a catalog can tell the phone to
    refuse it), one too long for the phone's packing, and an issuer with no header. Raises when an
    issuer has no name, a header is no business key, two issuers have it, or the seeds give it to
    another issuer."""
    by_seed = {s["id"]: s for s in seeded}
    owner: dict[str, str] = {}
    out = []
    for issuer in sorted(issuers):
        if issuer not in names:
            raise GenError(f"{issuer} is not an issuer of the registry")
        headers = []
        for key in sorted(issuers[issuer]["headers"]):
            seed = by_seed.get(key)
            if header_key(key) != key:
                raise GenError(f"{issuer}: {key!r} is no business sender key")
            if key in owner:
                raise GenError(f"{key} is given to {owner[key]} and {issuer}")
            if seed is not None and seed["issuer_id"] != issuer:
                raise GenError(f"{key}: the list gives it to {issuer}, the seeds to {seed['issuer_id']}")
            owner[key] = issuer
            if len(key) <= PHONE_KEY_MAX and (seed is None or seed["kind"] != "promotional"):
                headers.append(key)
        if headers:
            out.append((issuer, names[issuer], headers))
    return out


def render_bank_asset(banks: list[tuple[str, str, list[str]]], as_on: str) -> bytes:
    """`CMBS`, format version (1 byte), list date as the number YYYYMMDD (4 bytes), issuer count (2)
    and header count (4), big-endian. Then per issuer: its id and its name, each a length byte and
    that many bytes of UTF-8, its number of headers as LEB128, and its packed keys as in the
    header-class file, the first difference counted from 0 again."""
    out = bytearray(BANK_MAGIC)
    out.append(BANK_FORMAT)
    out += int(as_on.replace("-", "")).to_bytes(4, "big")
    out += len(banks).to_bytes(2, "big")
    out += sum(len(headers) for _, _, headers in banks).to_bytes(4, "big")
    for issuer, name, headers in banks:
        for text in (issuer.encode("utf-8"), name.encode("utf-8")):
            if not 0 < len(text) < 256:
                raise GenError(f"{issuer}: an id or a name of {len(text)} bytes")
            out.append(len(text))
            out += text
        out += _leb128(len(headers))
        out += _differences(sorted(pack(k) for k in headers))
    return bytes(out)


def read_bank_asset(data: bytes) -> tuple[str, list[tuple[str, str, list[str]]]]:
    """The list date and (issuer id, name, headers) of a file, for --check and the tests."""
    if not data.startswith(BANK_MAGIC) or len(data) < _BANK_HEAD or data[len(BANK_MAGIC)] != BANK_FORMAT:
        raise GenError("not a bank-senders file of format 1")
    at = len(BANK_MAGIC) + 1
    date = str(int.from_bytes(data[at:at + 4], "big"))
    issuers, total = int.from_bytes(data[at + 4:at + 6], "big"), int.from_bytes(data[at + 6:at + 10], "big")
    at = _BANK_HEAD

    def take(n: int) -> bytes:
        nonlocal at
        if at + n > len(data):
            raise GenError("bank-senders file: cut short")
        at += n
        return data[at - n:at]

    def number() -> int:
        n = shift = 0
        while True:
            b = take(1)[0]
            n |= (b & 127) << shift
            shift += 7
            if b < 128:
                return n

    out = []
    for _ in range(issuers):
        issuer, name = take(take(1)[0]).decode("utf-8"), take(take(1)[0]).decode("utf-8")
        headers, value = [], 0
        for _ in range(number()):
            value += number()
            headers.append(unpack(value))
        out.append((issuer, name, sorted(headers)))
    if at != len(data) or sum(len(h) for _, _, h in out) != total:
        raise GenError("bank-senders file: the count does not match")
    return f"{date[:4]}-{date[4:6]}-{date[6:]}", out


def render_bank_part(banks: list[tuple[str, str, list[str]]], as_on: str) -> bytes:
    """The data pack's part `bank_senders`, format 1 (data-pack.md 2): canonical JSON, so no
    white space, keys sorted and no newline at the end. Issuers by id, headers ascending."""
    doc = {"as_on": as_on, "format": 1,
           "issuers": [{"headers": sorted(headers), "id": issuer, "name": name}
                       for issuer, name, headers in sorted(banks)]}
    return json.dumps(doc, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


def check_disjoint(bank_asset: bytes, phone_asset: bytes) -> None:
    """No header is in both of the phone's files: it would be a bank's and a business's that is none."""
    other = set(read_phone_asset(phone_asset)[1])
    both = sorted(k for _, _, headers in read_bank_asset(bank_asset)[1] for k in headers if pack(k) in other)
    if both:
        raise GenError(f"{BANK_ASSET.name} and {PHONE_ASSET.name} both hold {both[:5]}")


_DATE = re.compile(r"\d{4}-\d\d-\d\d\Z")


def list_date(sha256: str, given: str | None, recorded: Path = ISSUER_HEADERS) -> str:
    """The date the list is "as on". The PDF does not carry it (the page that links it and the
    download's file name do), so it is given once and then kept in issuer_headers.json for as
    long as the list has the same bytes."""
    if given is not None:
        if not _DATE.match(given):
            raise GenError("--as-on wants YYYY-MM-DD")
        return given
    if recorded.exists():
        src = json.loads(recorded.read_text(encoding="utf-8")).get("source", {})
        if src.get("sha256") == sha256 and _DATE.match(str(src.get("as_on", ""))):
            return src["as_on"]
    raise GenError("this is a list the derived files were not made from: pass --as-on YYYY-MM-DD "
                   "(the date in the link to it, \"as on ...\")")


def source_info(sha256: str, rows: int, as_on: str) -> dict[str, Any]:
    return {"publisher": "access providers' DLT header sites, linked from TRAI's header portal",
            "title": "List of Headers associated with Principal Entities Registered in DLT",
            "url": SOURCE_URL, "as_on": as_on, "sha256": sha256, "rows": rows}


def derive(source: Path = SOURCE, rules_path: Path = RULES, aliases_path: Path = ALIASES,
           seeded: Iterable[str] | None = None, as_on: str | None = None,
           names: dict[str, str] | None = None) -> dict[Path, str | bytes]:
    """The content of every derived file, by path."""
    rows = read_rows(source)
    sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
    as_on = list_date(sha256, as_on)
    keys = by_key(rows)
    promo = promotional_only(rows)
    if promo:
        raise GenError(f"{len(promo)} business headers are registered as promotional only "
                       f"(for example {sorted(promo)[:5]}); the phone needs a rule for them (phone-data-model.md 8.5)")
    rules = load_rules(rules_path)
    gone = sorted(set(rules.overrides) - {e for entities in keys.values() for e in entities})
    if gone:
        raise GenError(f"entity_rules.json: the list has no entity {gone[0]!r}; drop or correct the override")
    aliases = json.loads(aliases_path.read_text(encoding="utf-8"))
    issuers = issuer_headers(keys, aliases)
    # A header an issuer holds, alone or with others, is never in the phone's file, whatever the
    # rules make of the names.
    named = {n for e in issuers.values() for n in e["entities"]}
    banks = {k for k, entities in keys.items() if entities & named} | set(seeded_keys() if seeded is None else seeded)
    phone_asset = render_phone_asset(other_keys(keys, rules, banks), as_on)
    banks_of = bank_senders(issuers, issuer_names() if names is None else names, seeded_senders())
    bank_asset = render_bank_asset(banks_of, as_on)
    check_disjoint(bank_asset, phone_asset)
    return {
        ISSUER_HEADERS: render_issuer_headers(issuers, source_info(sha256, len(rows), as_on)),
        PHONE_ASSET: phone_asset,
        BANK_ASSET: bank_asset,
        PACK_HEADERS: phone_asset,
        PACK_BANKS: render_bank_part(banks_of, as_on),
    }


def check_derived(issuers_at: Path = ISSUER_HEADERS, asset_at: Path = PHONE_ASSET,
                  seeded: Iterable[str] | None = None, banks_at: Path = BANK_ASSET,
                  names: dict[str, str] | None = None, pack_dir: Path | None = None) -> None:
    """What can be checked without the list: the derived files are readable, were made from the
    same list (one date), no header seeded for an issuer is in the header-class file, no header is
    in both of the phone's files, and the bank-sender file is what issuer_headers.json gives. With
    `pack_dir`, the data pack's two sender parts say the same as the app's two files."""
    date, values = read_phone_asset(asset_at.read_bytes())
    doc = json.loads(issuers_at.read_text(encoding="utf-8"))
    as_on = str(doc.get("source", {}).get("as_on", ""))
    if as_on != date:
        raise GenError(f"{asset_at.name} is of the list as on {date}, {issuers_at.name} of {as_on}")
    packed = set(values)
    banks = {h for e in doc["issuers"].values() for h in e["headers"]} | set(seeded_keys() if seeded is None else seeded)
    wrong = sorted(k for k in banks if len(k) <= PHONE_KEY_MAX and pack(k) in packed)
    if wrong:
        raise GenError(f"{asset_at.name} holds headers seeded for an issuer: {wrong[:5]}")
    bank_asset = banks_at.read_bytes()
    check_disjoint(bank_asset, asset_at.read_bytes())
    want = bank_senders(doc["issuers"], issuer_names() if names is None else names, seeded_senders())
    if bank_asset != render_bank_asset(want, as_on):
        raise GenError(f"{banks_at.name} is not what {issuers_at.name}, the issuer registry and the seeded "
                       "senders give; run python3 tools/sender-headers/gen.py --banks")
    if pack_dir is None:
        return
    headers_part, banks_part = pack_dir / PACK_HEADERS.name, pack_dir / PACK_BANKS.name
    if not headers_part.exists() or headers_part.read_bytes() != asset_at.read_bytes():
        raise GenError(f"{headers_part.name} of the data pack is not {asset_at.name}; "
                       "run python3 tools/sender-headers/gen.py --banks")
    if not banks_part.exists() or banks_part.read_bytes() != render_bank_part(want, as_on):
        raise GenError(f"{banks_part.name} of the data pack is stale; run python3 tools/sender-headers/gen.py --banks")


def stats(source: Path = SOURCE) -> str:
    rows = read_rows(source)
    keys = by_key(rows)
    rules = load_rules()
    entities = {e for v in keys.values() for e in v}
    by_class = {c: sum(1 for e in entities if rules.classify(e) == c) for c in (FINANCIAL, UNCLEAR, OTHER)}
    key_class = {c: 0 for c in (FINANCIAL, UNCLEAR, OTHER, "mixed")}
    for v in keys.values():
        classes = {rules.classify(e) for e in v}
        key_class[classes.pop() if len(classes) == 1 else "mixed"] += 1
    seeded = issuer_headers(keys, json.loads(ALIASES.read_text(encoding="utf-8")))
    named = {n for e in seeded.values() for n in e["entities"]}
    other = other_keys(keys, rules, seeded_keys() | {k for k, entities in keys.items() if entities & named})
    asset = render_phone_asset(other, "2000-01-01")
    banks = bank_senders(seeded, issuer_names(), seeded_senders())
    bank_asset = render_bank_asset(banks, "2000-01-01")
    return "\n".join([
        f"rows {len(rows)}, promotional {sum(1 for r in rows if r[2] == PROMOTIONAL)}, "
        f"business keys {len(keys)}, of them promotional only {len(promotional_only(rows))}",
        f"entities {len(entities)}: " + ", ".join(f"{c} {n}" for c, n in by_class.items()),
        "keys: " + ", ".join(f"{c} {n}" for c, n in key_class.items()),
        f"phone file: {len(other)} keys, {len(asset)} bytes, {len(zlib.compress(asset, 9))} deflated",
        f"bank-sender file: {sum(len(h) for _, _, h in banks)} headers of {len(banks)} issuers, "
        f"{len(bank_asset)} bytes, {len(zlib.compress(bank_asset, 9))} deflated",
        f"issuers matched {len(seeded)}, headers {sum(len(v['headers']) for v in seeded.values())}",
    ])


def _read(path: Path) -> str | bytes:
    return path.read_bytes() if path.suffix == ".bin" or path == PACK_BANKS else path.read_text(encoding="utf-8")


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", action="store_true", help="fail if a derived file is stale")
    ap.add_argument("--banks", action="store_true",
                    help="rewrite the bank-sender files from issuer_headers.json, and the pack's copy of the "
                         "header-class file; needs no list (an issuer's name changed)")
    ap.add_argument("--stats", action="store_true", help="print the counts and write nothing")
    ap.add_argument("--download", action="store_true", help=f"fetch the list from {SOURCE_URL} first")
    ap.add_argument("--as-on", help="the list's date, YYYY-MM-DD (needed once for a new list)")
    ap.add_argument("--source", type=Path, default=SOURCE, help="the list (default: source/header-list.pdf)")
    args = ap.parse_args(argv)
    outputs_at = (ISSUER_HEADERS, PHONE_ASSET, BANK_ASSET, PACK_HEADERS, PACK_BANKS)
    try:
        if args.banks:
            doc = json.loads(ISSUER_HEADERS.read_text(encoding="utf-8"))
            banks = bank_senders(doc["issuers"], issuer_names(), seeded_senders())
            asset = render_bank_asset(banks, doc["source"]["as_on"])
            check_disjoint(asset, PHONE_ASSET.read_bytes())
            made = {BANK_ASSET: asset, PACK_BANKS: render_bank_part(banks, doc["source"]["as_on"]),
                    PACK_HEADERS: PHONE_ASSET.read_bytes()}
            old = [str(p.relative_to(REPO)) for p, content in made.items()
                   if not p.exists() or p.read_bytes() != content]
            if args.check and old:
                raise GenError(f"stale: {', '.join(old)}; run python3 tools/sender-headers/gen.py --banks")
            if not args.check:
                for path, content in made.items():
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(content)
            print(f"gen.py: {'checked' if args.check else 'wrote'} "
                  + ", ".join(str(p.relative_to(REPO)) for p in made))
            return 0
        as_on = args.as_on
        if args.download:
            as_on = download(to=args.source) or as_on
        if not args.source.exists():
            missing = [str(p.relative_to(REPO)) for p in outputs_at if not p.exists()]
            if args.check and not missing:
                check_derived(pack_dir=PACK_DIR)
                print(f"gen.py: {args.source.name} is absent (it is not in the repository); the derived "
                      "files agree with each other and were not compared with the list")
                return 0
            print(f"gen.py: {args.source} is missing; pass --download or --source"
                  + (f"; so are {', '.join(missing)}" if missing else ""), file=sys.stderr)
            return 1
        if args.stats:
            print(stats(args.source))
            return 0
        outputs = derive(args.source, as_on=as_on)
    except GenError as e:
        print(f"gen.py: {e}", file=sys.stderr)
        return 1
    stale = [p for p, content in outputs.items() if not p.exists() or _read(p) != content]
    if args.check:
        if stale:
            print("gen.py: stale: " + ", ".join(str(p.relative_to(REPO)) for p in stale)
                  + "; run python3 tools/sender-headers/gen.py", file=sys.stderr)
            return 1
        print("gen.py: derived files up to date")
        return 0
    for p, content in outputs.items():
        p.parent.mkdir(parents=True, exist_ok=True)
        if isinstance(content, bytes):
            p.write_bytes(content)
        else:
            p.write_text(content, encoding="utf-8")
    print("gen.py: wrote " + ", ".join(str(p.relative_to(REPO)) for p in outputs))
    return 0


if __name__ == "__main__":
    sys.exit(main())
