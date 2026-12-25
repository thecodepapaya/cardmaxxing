"""The operators' list of SMS headers: reading it, and what is derived from it.

Used twice: by ``tools/sender-headers/gen.py``, which writes the committed files, and by the
nightly ``headers`` stage (server-interfaces.md 4.4). No model is involved: the class of an
entity comes from its name alone, by the reviewed rules in ``entity_rules.json`` beside this
file, and an issuer's headers from the exact entity names in db/seeds/senders/aliases.json.
No bank or company is named here.

The list is the PDF every operator's header site links (about 968,000 rows: S.No, Header,
Entity Name, Purpose), described in tools/sender-headers/source/README.md. It is read a page
at a time and never held in memory.

Standard library only, and no syntax newer than Python 3.9: gen.py runs with the machine's
``python3``. So this module, and the package's ``__init__``, import nothing of the scraper.
"""

from __future__ import annotations

import json
import mmap
import re
import zlib
from collections.abc import Iterable, Iterator
from dataclasses import dataclass
from datetime import date
from pathlib import Path
from typing import Any

RULES = Path(__file__).resolve().with_name("entity_rules.json")

FINANCIAL, UNCLEAR, OTHER = "financial", "unclear", "other"
PROMOTIONAL = "Promotional"

# template-format.md 5.1 (the normalised id) and phone-data-model.md 8.5 (a business key has a
# letter and no run of 7 or more digits; the server refuses the same keys).
_KEY = re.compile(r"[A-Z0-9]{2,20}\Z")
_LETTER = re.compile(r"[A-Z]")
_LONG_NUMBER = re.compile(r"[0-9]{7}")
# Any header the list may hold, numeric ones included.
_HEADER = re.compile(r"[A-Za-z0-9-]{1,24}\Z")
# The phone packs a key into 64 bits, 37 values a character.
PHONE_KEY_MAX = 12
PHONE_MAGIC = b"CMSH"
PHONE_FORMAT = 1
_PHONE_HEAD = len(PHONE_MAGIC) + 1 + 4 + 4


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
# A page of the list is about 25 KB inflated.
MAX_PAGE_BYTES = 4 * 1024 * 1024


def _unescape(raw: bytes) -> str:
    def one(m: re.Match[bytes]) -> bytes:
        g = m.group(1)
        return bytes([int(g, 8) & 255]) if g[:1].isdigit() else _ESCAPES.get(g, g)

    return (_ESCAPE.sub(one, raw) if b"\\" in raw else raw).decode("latin-1")


def iter_rows(path: Path) -> Iterator[tuple[str, str, str]]:
    """(header, entity, purpose) of every row, as written. The PDF is a plain table: one
    deflated content stream a page, every cell a `BT x y Td (text) Tj`, the column told by x.
    A row starts with its serial number; a long entity name runs on in a second string.
    Raises GenError, possibly after some rows, when the layout is another one."""
    row: list[str] | None = None
    n = -1  # the title row is number 0
    for page in _pages(path):
        for x, text in _TEXT.findall(page):
            column = _COLUMN.get(x)
            if column == 0:
                if row is not None and (checked := _row(path, n, row)):
                    yield checked
                row, n = [_unescape(text), "", "", ""], n + 1
            elif column is not None and row is not None:
                row[column] += _unescape(text)
    if row is None:
        raise GenError(_NOT_THE_LIST.format(path.name))
    if checked := _row(path, n, row):
        yield checked


_NOT_THE_LIST = "{}: not the operators' header list (no S.No, Header, Entity Name, Purpose row)"


def _row(path: Path, n: int, row: list[str]) -> tuple[str, str, str] | None:
    """Row `n` without its serial number; None for the titles. Messages quote nothing of the
    list: it holds names of people."""
    serial, header, entity, purpose = row
    if n == 0:
        if tuple(c.strip() for c in row) != _TITLES:
            raise GenError(_NOT_THE_LIST.format(path.name))
        return None
    if serial.strip() != str(n):
        raise GenError(f"{path.name}: row {n} has another serial number; the layout changed")
    return header, entity, purpose.strip()


def _pages(path: Path) -> Iterator[bytes]:
    with path.open("rb") as f:
        try:
            data = mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ)
        except ValueError as exc:  # an empty file
            raise GenError(_NOT_THE_LIST.format(path.name)) from exc
        with data:
            at = 0
            while m := _STREAM.search(data, at):
                length = _LENGTH.search(m.group(1))
                at = m.end()
                if b"FlateDecode" not in m.group(1) or length is None:
                    continue
                stream = data[at : at + int(length.group(1))]
                at += len(stream)
                inflate = zlib.decompressobj()
                try:
                    page = inflate.decompress(stream, MAX_PAGE_BYTES)
                except zlib.error:
                    continue
                if inflate.unconsumed_tail:
                    raise GenError(f"{path.name}: a page of more than {MAX_PAGE_BYTES} bytes")
                yield page


def date_in_name(name: str) -> str | None:
    """The list's date (YYYY-MM-DD) from the name the site gives the file
    (`DLT_HEADERS_25-12-2026.pdf`); the PDF itself does not carry one."""
    if m := re.search(r"(?<!\d)(\d\d)-(\d\d)-(\d{4})(?!\d)", name):
        try:
            return date(int(m.group(3)), int(m.group(2)), int(m.group(1))).isoformat()
        except ValueError:
            return None
    return None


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
                raise GenError(
                    f"entity_rules.json: override {name!r} is not upper case with single spaces"
                )
            if (
                o.get("class") not in (FINANCIAL, UNCLEAR, OTHER)
                or not str(o.get("reason", "")).strip()
            ):
                raise GenError(f"entity_rules.json: override {name!r} needs a class and a reason")
            self.overrides[name] = o["class"]

    def classify(self, name: str) -> str:
        """The class of an entity by its name (as entity_name gives it)."""
        if name in self.overrides:
            return self.overrides[name]
        if any(p.search(name) for p in self.financial):
            return FINANCIAL
        if sum(c.isalpha() for c in name) < self.min_letters or (
            self.single_word and " " not in name
        ):
            return UNCLEAR
        if any(p.search(name) for p in self.unclear):
            return UNCLEAR
        # Never by default: the phone reads no message of an "other" header, so the name has to say so.
        return OTHER if any(p.search(name) for p in self.other) else UNCLEAR


def load_rules(path: Path = RULES) -> Rules:
    return Rules(json.loads(path.read_text(encoding="utf-8")))


# ---------------------------------------------------------------- derivation


@dataclass(frozen=True)
class Listing:
    """What the derivation needs of a list, without its rows."""

    rows: int
    malformed: int  # rows whose header is no sender id at all: a changed layout shows here
    # Normalised key -> the entities the list gives it to. Mostly one; more where the list has
    # the header in two spellings (it is case-sensitive, a sender id is not) or the entity's
    # name in two.
    keys: dict[str, frozenset[str]]
    # Business keys registered for promotional messages alone. The regulations give those
    # numeric headers, which are no business keys, so this is expected to be empty; the phone
    # has no rule for such a key.
    promotional_only: frozenset[str]


def collect(rows: Iterable[tuple[str, str, str]]) -> Listing:
    count = malformed = 0
    keys: dict[str, frozenset[str]] = {}
    promotional: set[str] = set()
    alone: dict[str, frozenset[str]] = {}  # one set an entity, shared by all of its keys
    for header, entity, purpose in rows:
        count += 1
        key = header_key(header)
        if key is None:
            malformed += not _HEADER.match(header.strip())
            continue
        name = entity_name(entity)
        held = keys.get(key)
        if purpose != PROMOTIONAL:
            promotional.discard(key)
        elif held is None:
            promotional.add(key)
        if held is None:
            keys[key] = alone.setdefault(name, frozenset((name,)))
        elif name not in held:
            keys[key] = held | {name}
    return Listing(count, malformed, keys, frozenset(promotional))


def by_key(rows: Iterable[tuple[str, str, str]]) -> dict[str, frozenset[str]]:
    return collect(rows).keys


def promotional_only(rows: Iterable[tuple[str, str, str]]) -> frozenset[str]:
    return collect(rows).promotional_only


def check_promotional(listing: Listing) -> None:
    if promo := sorted(listing.promotional_only):
        raise GenError(
            f"{len(promo)} business headers are registered as promotional only (for example "
            f"{promo[:5]}); the phone needs a rule for them (phone-data-model.md 8.5)"
        )


def other_keys(
    keys: dict[str, frozenset[str]], rules: Rules, seeded: Iterable[str] = ()
) -> list[str]:
    """The keys of businesses that are no bank: every entity of the key is classed "other".
    Left out: a key any of whose entities is financial or unclear, one too long for the
    phone's packing, and one the project's own sender registry seeds for an issuer
    (`seeded`): there the name misleads. Sorted."""
    seeded = set(seeded)
    return sorted(
        key
        for key, entities in keys.items()
        if len(key) <= PHONE_KEY_MAX
        and key not in seeded
        and all(rules.classify(e) == OTHER for e in entities)
    )


def issuer_headers(
    keys: dict[str, frozenset[str]], aliases: dict[str, Any], *, strict: bool = True
) -> dict[str, dict[str, list[str]]]:
    """issuer id -> its entities and their headers. A header counts when every entity the list
    gives it to is one of that issuer's; one shared with anybody else is left out, and so is one
    `not_the_issuers` names (the issuer holds it for another company). Raises when an alias names
    an entity the list does not have, one entity is named for two issuers, or `not_the_issuers`
    names a header no issuer holds. Not `strict` (the nightly stage), an entity or a header the
    list no longer has is no error: the stage's own checks say how much may go."""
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
                errors.append(
                    f"aliases.json: {issuer}: {name!r} is not upper case with single spaces"
                )
            elif strict and name not in known:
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
    out = {
        issuer: {"entities": list(names), "headers": []}
        for issuer, names in aliases["issuers"].items()
    }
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
    if strict and unused:
        raise GenError(f"aliases.json: not_the_issuers: no issuer holds {sorted(unused)}")
    return out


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
    if (
        not data.startswith(PHONE_MAGIC)
        or len(data) < _PHONE_HEAD
        or data[len(PHONE_MAGIC)] != PHONE_FORMAT
    ):
        raise GenError("not a sender-headers file of format 1")
    at = len(PHONE_MAGIC) + 1
    date = str(int.from_bytes(data[at : at + 4], "big"))
    count = int.from_bytes(data[at + 4 : at + 8], "big")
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


def bank_senders(
    issuers: dict[str, dict[str, list[str]]],
    names: dict[str, str],
    seeded: Iterable[dict[str, Any]],
) -> list[tuple[str, str, list[str]]]:
    """(issuer id, name, headers) by issuer id: what the bank-sender part holds. Left out:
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
                raise GenError(
                    f"{key}: the list gives it to {issuer}, the seeds to {seed['issuer_id']}"
                )
            owner[key] = issuer
            if len(key) <= PHONE_KEY_MAX and (seed is None or seed["kind"] != "promotional"):
                headers.append(key)
        if headers:
            out.append((issuer, names[issuer], headers))
    return out


def render_bank_part(banks: list[tuple[str, str, list[str]]], as_on: str) -> bytes:
    """The data pack's part `bank_senders`, format 1 (data-pack.md 2): canonical JSON, so no
    white space, keys sorted and no newline at the end. Issuers by id, headers ascending."""
    doc = {
        "as_on": as_on,
        "format": 1,
        "issuers": [
            {"headers": sorted(headers), "id": issuer, "name": name}
            for issuer, name, headers in sorted(banks)
        ],
    }
    return json.dumps(doc, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode(
        "utf-8"
    )


def held_by_issuers(
    keys: dict[str, frozenset[str]], issuers: dict[str, dict[str, list[str]]]
) -> set[str]:
    """Every key one of the issuers' entities holds, alone or with others: never in the
    phone's header-class file, whatever the rules make of the names."""
    named = {n for e in issuers.values() for n in e["entities"]}
    return {k for k, entities in keys.items() if entities & named}


def check_disjoint(banks: list[tuple[str, str, list[str]]], phone_asset: bytes) -> None:
    """No header is in both parts: it would be a bank's and a business's that is none."""
    other = set(read_phone_asset(phone_asset)[1])
    both = sorted(k for _, _, headers in banks for k in headers if pack(k) in other)
    if both:
        raise GenError(f"bank_senders and sender_headers both hold {both[:5]}")
