#!/usr/bin/env python3
"""Derive everything the project takes from the operators' list of SMS headers.

    python3 tools/sender-headers/gen.py                  rewrite the derived files
    python3 tools/sender-headers/gen.py --check          exit 1 if a derived file is stale
    python3 tools/sender-headers/gen.py --banks          rewrite the bank-sender part alone, without the list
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
    data/pack/sender_headers.bin
        the data pack's part `sender_headers` (data-pack.md section 2): the headers of
        businesses whose name says that they are no bank, card issuer or payment-account provider
        (a school, a shop, a hospital), for the phone's sender admission (phone-data-model.md
        8.5, "The header-class file"): the bytes `CMSH`, a format version, the list's date, the
        count, then the keys packed 37 values a character, ascending, each as the LEB128
        difference from the one before.
    data/pack/bank_senders.json
        its part `bank_senders`: the headers of issuer_headers.json for the phone's sender
        directory (D104), each under its issuer's id, with the name
        db/seeds/issuers/registry.json gives that issuer, as canonical JSON.

`scraper pack-bundle` then rewrites data/pack/manifest.json.

Reading the list and deriving from it is scraper/scraper/headers/lists.py, shared with the
scraper's nightly `headers` stage, which does the same to the newest list every night (D111);
its entity_rules.json says which class an entity's name gives it. This script adds the
committed files: where they are, their date and their check.

Standard library only. When the list is absent, --check says so,
checks the derived files against each other (check_derived) and passes: the derived files
are the inputs every build uses. No issuer's header may be in the header-class file, whatever
lists the files are of. The bank-sender part is made from issuer_headers.json alone, so it is
compared byte for byte even without the list. `scraper pack-refresh` replaces the two pack parts
with the server's: one of another list date than issuer_headers.json is not compared byte for byte.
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
sys.path.insert(0, str(REPO / "scraper"))

from scraper.headers.lists import (  # noqa: E402, F401 (some for the tests alone)
    FINANCIAL, OTHER, PHONE_KEY_MAX, PROMOTIONAL, RULES, UNCLEAR, GenError, Rules, bank_senders,
    by_key, check_disjoint, check_promotional, collect, date_in_name, entity_name, header_key,
    held_by_issuers, issuer_headers, iter_rows, load_rules, other_keys, pack, promotional_only,
    read_phone_asset, render_bank_part, render_phone_asset,
)

SOURCE = HERE / "source" / "header-list.pdf"
SOURCE_URL = "https://www.ucc-bsnl.co.in/header_link_doc/"
ALIASES = REPO / "db" / "seeds" / "senders" / "aliases.json"
ISSUER_HEADERS = REPO / "db" / "seeds" / "senders" / "issuer_headers.json"
PACK_DIR = REPO / "data" / "pack"
PACK_HEADERS = PACK_DIR / "sender_headers.bin"
PACK_BANKS = PACK_DIR / "bank_senders.json"
PACK_CATALOG = PACK_DIR / "catalog.json"
ISSUER_REGISTRY = REPO / "db" / "seeds" / "issuers" / "registry.json"
# The sender registries the seeds are built from (db/seeds/build.py, LIBRARIES).
SEEDED_SENDERS = tuple(REPO / "db" / "seeds" / d / "senders.json"
                       for d in ("templates", "templates-more/banks", "templates-more/cards"))


def download(url: str = SOURCE_URL, to: Path = SOURCE) -> str | None:
    """Fetches the list. Returns its date (YYYY-MM-DD) when the answer's file name carries one
    (`DLT_HEADERS_25-12-2026.pdf`)."""
    request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0 (sender-headers)"})
    with urllib.request.urlopen(request, timeout=120) as response:  # noqa: S310 (a fixed https URL)
        as_on = date_in_name(response.headers.get("Content-Disposition") or "")
        data = response.read()
    if not data.startswith(b"%PDF"):
        raise GenError(f"{url} did not answer with a PDF")
    to.parent.mkdir(parents=True, exist_ok=True)
    to.write_bytes(data)
    return as_on


def seeded_keys(paths: Iterable[Path] = SEEDED_SENDERS) -> set[str]:
    """The sender ids of the seed libraries' registries."""
    return {s["id"] for p in paths for s in json.loads(p.read_text(encoding="utf-8"))["senders"]}


def render_issuer_headers(headers: dict[str, dict[str, list[str]]], source: dict[str, Any]) -> str:
    doc = {
        "format": 1,
        "generated_by": "tools/sender-headers/gen.py; do not edit",
        "source": source,
        "issuers": headers,
    }
    return json.dumps(doc, indent=1, ensure_ascii=True) + "\n"


def seeded_senders(paths: Iterable[Path] = SEEDED_SENDERS) -> list[dict[str, Any]]:
    return [s for p in paths for s in json.loads(p.read_text(encoding="utf-8"))["senders"]]


def issuer_names(path: Path = ISSUER_REGISTRY) -> dict[str, str]:
    """issuer id -> the name the seeds give a phone for it (the short name, as issuers.short_name)."""
    return {i["id"]: i.get("short_name") or i["name"] for i in json.loads(path.read_text(encoding="utf-8"))["issuers"]}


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
    listing = collect(iter_rows(source))
    sha256 = hashlib.sha256(source.read_bytes()).hexdigest()
    as_on = list_date(sha256, as_on)
    keys = listing.keys
    check_promotional(listing)
    rules = load_rules(rules_path)
    gone = sorted(set(rules.overrides) - {e for entities in keys.values() for e in entities})
    if gone:
        raise GenError(f"entity_rules.json: the list has no entity {gone[0]!r}; drop or correct the override")
    aliases = json.loads(aliases_path.read_text(encoding="utf-8"))
    issuers = issuer_headers(keys, aliases)
    # A header an issuer holds, alone or with others, is never in the phone's file, whatever the
    # rules make of the names.
    banks = held_by_issuers(keys, issuers) | set(seeded_keys() if seeded is None else seeded)
    phone_asset = render_phone_asset(other_keys(keys, rules, banks), as_on)
    banks_of = bank_senders(issuers, issuer_names() if names is None else names, seeded_senders())
    check_disjoint(banks_of, phone_asset)
    return {
        ISSUER_HEADERS: render_issuer_headers(issuers, source_info(sha256, listing.rows, as_on)),
        PACK_HEADERS: phone_asset,
        PACK_BANKS: render_bank_part(banks_of, as_on),
    }


def is_recorded(source: Path, recorded: Path = ISSUER_HEADERS) -> bool:
    """Whether `source` is the list issuer_headers.json was made from."""
    src = json.loads(recorded.read_text(encoding="utf-8")).get("source", {})
    return src.get("sha256") == hashlib.sha256(source.read_bytes()).hexdigest()


def of_another_list(issuers_at: Path = ISSUER_HEADERS, asset_at: Path = PACK_HEADERS,
                    banks_at: Path = PACK_BANKS) -> set[Path]:
    """The pack's sender parts that are not of the list issuer_headers.json is of. `scraper
    pack-refresh` brings such parts: the server makes them from a newer list (D111). They cannot
    equal what this script writes; every other check still holds for them."""
    as_on = json.loads(issuers_at.read_text(encoding="utf-8"))["source"]["as_on"]
    dates = {asset_at: read_phone_asset(asset_at.read_bytes())[0],
             banks_at: json.loads(banks_at.read_bytes())["as_on"]}
    return {path for path, date in dates.items() if date != as_on}


def check_derived(issuers_at: Path = ISSUER_HEADERS, asset_at: Path = PACK_HEADERS,
                  seeded: Iterable[str] | None = None, banks_at: Path = PACK_BANKS,
                  names: dict[str, str] | None = None, catalog_at: Path = PACK_CATALOG) -> None:
    """What can be checked without the list. Whatever lists the files are of: they are readable,
    and no header of an issuer (issuer_headers.json, the seeds, the bank-sender part, the bundled
    catalog) is in the header-class file, which the phone refuses senders by. The bank-sender part
    is what issuer_headers.json gives, unless it is of another list (of_another_list)."""
    _, values = read_phone_asset(asset_at.read_bytes())
    packed = set(values)
    doc = json.loads(issuers_at.read_text(encoding="utf-8"))
    held_by = {
        issuers_at.name: {h for e in doc["issuers"].values() for h in e["headers"]},
        "the seeds": set(seeded_keys() if seeded is None else seeded),
        banks_at.name: {h for i in json.loads(banks_at.read_bytes())["issuers"] for h in i["headers"]},
        catalog_at.name: {s["key"] for s in json.loads(catalog_at.read_bytes())["senders"]},
    }
    for where, held in held_by.items():
        wrong = sorted(k for k in held if len(k) <= PHONE_KEY_MAX and pack(k) in packed)
        if wrong:
            raise GenError(f"{asset_at.name} holds {len(wrong)} headers of issuers ({where}): {wrong[:5]}")
    if banks_at in of_another_list(issuers_at, asset_at, banks_at):
        return
    banks = bank_senders(doc["issuers"], issuer_names() if names is None else names, seeded_senders())
    if banks_at.read_bytes() != render_bank_part(banks, doc["source"]["as_on"]):
        raise GenError(f"{banks_at.name} is not what {issuers_at.name}, the issuer registry and the seeded "
                       "senders give; run python3 tools/sender-headers/gen.py --banks")


def stats(source: Path = SOURCE) -> str:
    purposes: dict[str, int] = {}

    def counted() -> Iterable[tuple[str, str, str]]:
        for row in iter_rows(source):
            purposes[row[2]] = purposes.get(row[2], 0) + 1
            yield row

    listing = collect(counted())
    keys = listing.keys
    rules = load_rules()
    entities = {e for v in keys.values() for e in v}
    by_class = {c: sum(1 for e in entities if rules.classify(e) == c) for c in (FINANCIAL, UNCLEAR, OTHER)}
    key_class = {c: 0 for c in (FINANCIAL, UNCLEAR, OTHER, "mixed")}
    for v in keys.values():
        classes = {rules.classify(e) for e in v}
        key_class[classes.pop() if len(classes) == 1 else "mixed"] += 1
    seeded = issuer_headers(keys, json.loads(ALIASES.read_text(encoding="utf-8")))
    other = other_keys(keys, rules, seeded_keys() | held_by_issuers(keys, seeded))
    asset = render_phone_asset(other, "2000-01-01")
    banks = bank_senders(seeded, issuer_names(), seeded_senders())
    bank_part = render_bank_part(banks, "2000-01-01")
    return "\n".join([
        f"rows {listing.rows}, promotional {purposes.get(PROMOTIONAL, 0)}, "
        f"business keys {len(keys)}, of them promotional only {len(listing.promotional_only)}",
        f"entities {len(entities)}: " + ", ".join(f"{c} {n}" for c, n in by_class.items()),
        "keys: " + ", ".join(f"{c} {n}" for c, n in key_class.items()),
        f"phone file: {len(other)} keys, {len(asset)} bytes, {len(zlib.compress(asset, 9))} deflated",
        f"bank-sender file: {sum(len(h) for _, _, h in banks)} headers of {len(banks)} issuers, "
        f"{len(bank_part)} bytes, {len(zlib.compress(bank_part, 9))} deflated",
        f"issuers matched {len(seeded)}, headers {sum(len(v['headers']) for v in seeded.values())}",
    ])


def _read(path: Path) -> str | bytes:
    return path.read_bytes() if path.suffix == ".bin" or path == PACK_BANKS else path.read_text(encoding="utf-8")


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", action="store_true", help="fail if a derived file is stale")
    ap.add_argument("--banks", action="store_true",
                    help="rewrite the bank-sender part from issuer_headers.json; needs no list (an issuer's name changed)")
    ap.add_argument("--stats", action="store_true", help="print the counts and write nothing")
    ap.add_argument("--download", action="store_true", help=f"fetch the list from {SOURCE_URL} first")
    ap.add_argument("--as-on", help="the list's date, YYYY-MM-DD (needed once for a new list)")
    ap.add_argument("--source", type=Path, default=SOURCE, help="the list (default: source/header-list.pdf)")
    args = ap.parse_args(argv)
    outputs_at = (ISSUER_HEADERS, PACK_HEADERS, PACK_BANKS)
    try:
        if args.banks:
            doc = json.loads(ISSUER_HEADERS.read_text(encoding="utf-8"))
            banks = bank_senders(doc["issuers"], issuer_names(), seeded_senders())
            check_disjoint(banks, PACK_HEADERS.read_bytes())
            content = render_bank_part(banks, doc["source"]["as_on"])
            name = PACK_BANKS.relative_to(REPO)
            if not args.check:
                PACK_BANKS.write_bytes(content)
            elif not PACK_BANKS.exists() or PACK_BANKS.read_bytes() != content:
                raise GenError(f"stale: {name}; run python3 tools/sender-headers/gen.py --banks")
            print(f"gen.py: {'checked' if args.check else 'wrote'} {name}")
            return 0
        as_on = args.as_on
        if args.download:
            as_on = download(to=args.source) or as_on
        missing = [str(p.relative_to(REPO)) for p in outputs_at if not p.exists()]
        if args.check and not missing:
            check_derived()
        if not args.source.exists():
            if args.check and not missing:
                print(f"gen.py: {args.source.name} is absent (it is not in the repository); the derived "
                      "files agree with each other and were not compared with the list")
                return 0
            print(f"gen.py: {args.source} is missing; pass --download or --source"
                  + (f"; so are {', '.join(missing)}" if missing else ""), file=sys.stderr)
            return 1
        if args.stats:
            print(stats(args.source))
            return 0
        if args.check and not missing and as_on is None and not is_recorded(args.source):
            print(f"gen.py: {args.source.name} is not the list the derived files were made from; they "
                  "agree with each other and were not compared with it")
            return 0
        outputs = derive(args.source, as_on=as_on)
    except GenError as e:
        print(f"gen.py: {e}", file=sys.stderr)
        return 1
    skipped = of_another_list() if args.check and not missing else set()
    for path in skipped:
        del outputs[path]
    stale = [p for p, content in outputs.items() if not p.exists() or _read(p) != content]
    if args.check:
        if stale:
            print("gen.py: stale: " + ", ".join(str(p.relative_to(REPO)) for p in stale)
                  + "; run python3 tools/sender-headers/gen.py", file=sys.stderr)
            return 1
        print("gen.py: derived files up to date" + "".join(
            f"; {p.name} is of another list and was not compared with this one" for p in sorted(skipped)))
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
