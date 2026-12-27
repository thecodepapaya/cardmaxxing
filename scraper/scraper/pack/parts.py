"""What each part may hold (data-pack.md section 2), and the rules
across them. This is the writer's check: it refuses what must not be signed, which
includes what the app of the snapshot in `released/` would refuse (`compat.py`).

The schemas in `schemas/` are copies of the ones in docs/specs (the scraper image has
no docs tree); a test keeps them identical. The catalog is checked by the scraper's
own schema copy and cross-reference rules (`scraper.publish.validate`).
"""

from __future__ import annotations

import itertools
import re
from collections.abc import Mapping
from datetime import date, datetime
from functools import cache
from importlib import resources
from typing import Any

from referencing import Registry
from referencing.jsonschema import DRAFT202012

from scraper.pack.canonical import PackError, canonical, load
from scraper.pack.compat import released_pack_problems, released_problems
from scraper.pack.fx_rates import read_table
from scraper.pack.manifest import FORMATS, HEADERS_MAGIC, PARTS, check_sizes, part_format
from scraper.pack.released.reader import Validator
from scraper.publish.validate import catalog_schema, crossref_problems

# The parts a generator writes: their bytes are canonical JSON. The other JSON parts
# are shipped as committed.
CANONICAL_PARTS = frozenset({"bank_senders", "catalog", "fx_rates", "lounges", "templates"})
# The phone holds these catalog numbers in 32 bits.
INT32_KEYS = frozenset({"page", "points", "quota"})
# Each names one way the money went, or says that a payment was not made.
PARSE_MONEY = ("money_out", "money_in", "money_back", "back_nouns")
PARSE_WALLET_MONEY = ("wallet_out", "wallet_in", "wallet_back")
PARSE_NOT_MADE = (
    "failed",
    "scheduled",
    "initiated_words",
    "not_made",
    "wallet_failed",
    "wallet_pending",
)
# Above the packed key of twelve Z, the longest header.
KEY_LIMIT = 37**12


def _schema(name: str) -> dict[str, Any]:
    return load(resources.files("scraper.pack").joinpath("schemas", name).read_bytes())


@cache
def _validator(part: str) -> Any:
    if part == "catalog":
        return Validator(catalog_schema())
    if part == "scrub_rules":
        return Validator(_schema("scrub-check.schema.json"))
    if part == "lounges":
        return Validator(_schema("lounges.schema.json"))
    manifest, template = _schema("manifest.schema.json"), _schema("template.schema.json")
    # Without "$schema": with it a "$ref" into the document goes on with the stock validator
    # of that draft, and its reading of `$` would no longer apply.
    registry = Registry().with_resources(
        (s["$id"], DRAFT202012.create_resource({k: v for k, v in s.items() if k != "$schema"}))
        for s in (manifest, template)
    )
    return Validator({"$ref": f"{manifest['$id']}#/$defs/{part}"}, registry=registry)


def _schema_problems(part: str, doc: Any) -> list[str]:
    out = []
    for err in _validator(part).iter_errors(doc):
        path = "/".join(str(p) for p in err.absolute_path) or "(root)"
        out.append(f"schema: {path}: {err.message[:200]}")
        if len(out) == 20:
            break
    return out


def _ascending(values: list[str], what: str) -> list[str]:
    for a, b in itertools.pairwise(values):
        if a >= b:
            return [f"{what} are not ascending and unique at {b!r}"]
    return []


def _bank_senders(doc: dict[str, Any]) -> list[str]:
    problems = _ascending([i["id"] for i in doc["issuers"]], "issuer ids")
    try:
        date.fromisoformat(doc["as_on"])
    except ValueError:
        problems.append(f"as_on {doc['as_on']} is not a day")
    seen: set[str] = set()
    for issuer in doc["issuers"]:
        problems += _ascending(issuer["headers"], f"headers of {issuer['id']}")
        both = seen & set(issuer["headers"])
        if both:
            problems.append(f"headers {sorted(both)[:5]} are in two issuers")
        seen |= set(issuer["headers"])
    return problems


def _catalog(doc: dict[str, Any]) -> list[str]:
    """What the phone's reader refuses and neither the schema nor section 3 says: days and
    times that do not exist, numbers over 32 bits, ranges that end before they start, lists
    of codes out of order."""
    problems: list[str] = []

    def walk(value: Any, key: str, path: str) -> None:
        if isinstance(value, dict):
            start, end = value.get("effective_from"), value.get("effective_to")
            if isinstance(start, str) and isinstance(end, str) and end < start:
                problems.append(f"{path}: ends before it starts")
            lists = [k for k in ("mcc", "mcc_include", "mcc_exclude") if k in value]
            for k in (*lists, *(["categories"] if "mcc" in value else [])):
                problems.extend(_ascending(value[k], f"{path}/{k}"))
            for code in (c for k in lists for c in value[k]):
                if code[:4] > code[-4:]:
                    problems.append(f"{path}: range {code} runs backwards")
            for k, v in value.items():
                if k not in ("before", "after"):  # free-form, in the changelog
                    walk(v, k, f"{path}/{k}")
        elif isinstance(value, list):
            for i, v in enumerate(value):
                walk(v, key, f"{path}/{i}")
        elif key.startswith("effective_") or key.endswith("_at"):
            try:
                if value is not None:
                    datetime(*(int(n) for n in re.findall("[0-9]+", value)[:6]))
            except ValueError:
                problems.append(f"{path}: {value} does not exist")
        elif key in INT32_KEYS and isinstance(value, int) and value >= 2**31:
            problems.append(f"{path}: {value} is over 32 bits")

    walk(doc, "", "")
    return problems or crossref_problems(doc)


def _templates(doc: dict[str, Any]) -> list[str]:
    ids = [t["id"] for t in doc["active"]]
    problems = _ascending(ids, "active ids") + _ascending(doc["withdrawn"], "withdrawn ids")
    both = set(ids) & set(doc["withdrawn"])
    if both:
        problems.append(f"both active and withdrawn: {sorted(both)[:5]}")
    return problems


def _lounges(doc: dict[str, Any]) -> list[str]:
    """lounges-and-benefits.md section 3. A programme no lounge names may still be named
    by a card link: _cross_problems looks at that."""
    problems = _ascending([d["id"] for d in doc["documents"]], "document ids")
    problems += _ascending([p["id"] for p in doc["programmes"]], "programme ids")
    problems += _ascending([x["id"] for x in doc["lounges"]], "lounge ids")
    # A kind is lower case letters and a code upper case ones, so the text orders the pair.
    problems += _ascending([f"{p['kind']} {p['code']}" for p in doc["places"]], "places")
    for d in doc["documents"]:
        try:
            date.fromisoformat(d["read_on"])
        except ValueError:
            problems.append(f"document {d['id']}: read_on {d['read_on']} is not a day")
    access = [a for x in doc["lounges"] for a in x["access"]]
    for x in doc["lounges"]:
        problems += _ascending([a["programme"] for a in x["access"]], f"access of {x['id']}")
    held = {
        "documents": ({d["id"] for d in doc["documents"]}, {a["document"] for a in access}),
        "places": (
            {f"{p['kind']} {p['code']}" for p in doc["places"]},
            {f"{x['kind']} {x['place']}" for x in doc["lounges"]},
        ),
        "programmes": ({p["id"] for p in doc["programmes"]}, {a["programme"] for a in access}),
    }
    for what, (have, named) in held.items():
        if named - have:
            problems.append(f"{what} named and not there: {sorted(named - have)[:5]}")
        if what != "programmes" and have - named:
            problems.append(f"{what} no lounge names: {sorted(have - named)[:5]}")
    return problems


def _mcc(doc: dict[str, Any]) -> list[str]:
    problems = _ascending([c["code"] for c in doc["codes"]], "codes")
    problems += _ascending([r["from"] for r in doc["ranges"]], "ranges")
    end = ""
    for r in doc["ranges"]:
        if r["to"] < r["from"]:
            problems.append(f"range {r['from']}-{r['to']} runs backwards")
        if r["from"] <= end:
            problems.append(f"range {r['from']}-{r['to']} overlaps the one before")
        end = max(end, r["to"])
    for entry in (*doc["codes"], *doc["ranges"]):
        if entry["main"] and entry["category"] is None:
            problems.append(f"{entry.get('code', entry.get('from'))} is main without a category")
    category_of = {c["code"]: c["category"] for c in doc["codes"]}
    for category, core in doc.get("core", {}).items():
        problems += _ascending(core, f"core codes of {category}")
        other = [c for c in core if category_of.get(c) != category]
        if other:
            problems.append(f"core codes of {category} are not codes of that category: {other}")
    return problems


def _fx_rates(doc: dict[str, Any]) -> list[str]:
    try:
        read_table(doc)
    except PackError as exc:
        return [str(exc)]
    return []


def _wallets(doc: dict[str, Any]) -> list[str]:
    """data-pack.md section 16. A message is one provider's when it prints a phrase of that
    provider alone, so a phrase inside another provider's could never tell the two apart."""
    providers = doc["providers"]
    problems = _ascending([p["id"] for p in providers], "provider ids")
    for p in providers:
        problems += _ascending(p["headers"], f"headers of {p['id']}")
        problems += _ascending(p["phrases"], f"phrases of {p['id']}")
    for a, b in itertools.permutations(providers, 2):
        for phrase in a["phrases"]:
            if any(f" {phrase} " in f" {other} " for other in b["phrases"]):
                problems.append(f"phrase {phrase!r} of {a['id']} is in one of {b['id']}")
    return problems


def _parse_rules(doc: dict[str, Any]) -> list[str]:
    """data-pack.md section 17: words that say which way the money went say it one way only,
    and never that a payment was not made. The schema has the rest."""
    lists = {name: set(words) for name, words in doc["lists"].items()}
    problems = []
    for group in (PARSE_MONEY, PARSE_WALLET_MONEY):
        pairs = [*itertools.combinations(group, 2), *itertools.product(group, PARSE_NOT_MADE)]
        for a, b in pairs:
            if both := lists[a] & lists[b]:
                problems.append(f"{sorted(both)[:5]} are in {a} and in {b}")
    return problems


def _scrub_rules(doc: dict[str, Any]) -> list[str]:
    problems = []
    ids = [r["id"] for r in doc["rules"]]
    if len(ids) != len(set(ids)):
        problems.append("a rule id is used twice")
    for rule in doc["rules"]:
        if "pattern" in rule:
            try:
                re.compile(rule["pattern"])
            except re.error as exc:
                problems.append(f"rule {rule['id']}: pattern does not compile: {exc}")
        for item in rule.get("code_points", ()):
            ends = [int(n, 16) for n in re.findall("[0-9A-F]{4,6}", item)]
            if ends[0] > ends[-1] or ends[-1] > 0x10FFFF:
                problems.append(f"rule {rule['id']}: bad code points {item}")
    return problems


def read_header_keys(content: bytes) -> list[int]:
    """The packed keys of a header-class file (phone-data-model.md 8.5), ascending."""
    head = len(HEADERS_MAGIC) + 9
    if len(content) < head or not content.startswith(HEADERS_MAGIC) or content[4] != 1:
        raise PackError("part", "sender_headers: not a header-class file of format 1")
    day, count = int.from_bytes(content[5:9], "big"), int.from_bytes(content[9:13], "big")
    try:
        if date(day // 10000, day // 100 % 100, day % 100).year < 2000:
            raise ValueError
    except (ValueError, OverflowError) as exc:
        raise PackError("part", f"sender_headers: {day} is not a list date") from exc
    keys: list[int] = []
    value = delta = shift = 0
    for byte in content[head:]:
        delta |= (byte & 127) << shift
        if byte & 128:
            shift += 7
            if shift > 63:
                raise PackError("part", "sender_headers: a number is too long")
            continue
        if byte == 0:
            why = "a number has a needless last byte" if shift else "keys are not ascending"
            raise PackError("part", f"sender_headers: {why}")
        value += delta
        if value >= KEY_LIMIT:
            raise PackError("part", "sender_headers: a key is longer than 12 characters")
        keys.append(value)
        delta = shift = 0
    if shift or delta or len(keys) != count:
        raise PackError("part", "sender_headers: cut short, or the count does not match")
    return keys


def pack_key(key: str) -> int:
    """A header as the header-class file holds it: 37 values a character."""
    value = 0
    for c in key:
        value = value * 37 + (ord(c) - 47 if c <= "9" else ord(c) - 54)
    return value


_RULES = {
    "bank_senders": _bank_senders,
    "catalog": _catalog,
    "fx_rates": _fx_rates,
    "lounges": _lounges,
    "mcc": _mcc,
    "parse_rules": _parse_rules,
    "scrub_rules": _scrub_rules,
    "templates": _templates,
    "wallets": _wallets,
}


def check_part(name: str, content: bytes) -> Any:
    """Check one part alone; returns it parsed (`sender_headers`: the packed keys)."""
    if len(content) > PARTS[name][2]:
        raise PackError("too_large", f"{name}: {len(content)} bytes, limit {PARTS[name][2]}")
    number = part_format(name, content)
    if number not in FORMATS[name]:
        raise PackError("part", f"{name}: unknown format")
    if name == "sender_headers":
        doc, problems = read_header_keys(content), []
    else:
        doc = load(content)
        problems = _schema_problems(name, doc)
    if not problems and name in _RULES:
        problems = _RULES[name](doc)
    if not problems:
        found = released_problems(name, number, content)
        problems = [f"a released app refuses it: {p}" for p in found]
    if not problems and name in CANONICAL_PARTS and canonical(doc) != content:
        problems = ["not in canonical form"]
    if problems:
        raise PackError("part", f"{name}: " + "; ".join(problems[:20]))
    return doc


def _cross_problems(docs: Mapping[str, Any]) -> list[str]:
    problems = []
    categories = {c["id"] for c in docs["catalog"]["spend_categories"]}
    rules = docs["merchant_rules"]
    used = {
        "merchant_rules": {e["category"] for e in (*rules["merchants"], *rules["keywords"])},
        "mcc": {e["category"] for e in (*docs["mcc"]["codes"], *docs["mcc"]["ranges"])}
        | set(docs["mcc"].get("core", {})),
    }
    for name, values in used.items():
        unknown = sorted(values - categories - {None})
        if unknown:
            problems.append(f"{name}: categories the catalog lacks: {unknown[:10]}")
    listed = {p["id"] for p in docs["lounges"]["programmes"]}
    linked = {c["programme_id"] for c in docs["catalog"]["card_programmes"]}
    opened = {a["programme"] for x in docs["lounges"]["lounges"] for a in x["access"]}
    if linked - listed:
        problems.append(f"catalog: lounge lists not in lounges: {sorted(linked - listed)[:5]}")
    if listed - linked - opened:
        unnamed = sorted(listed - linked - opened)
        problems.append(f"lounges: programmes nothing names: {unnamed[:5]}")
    others = set(docs["sender_headers"])
    both = sorted(
        h
        for issuer in docs["bank_senders"]["issuers"]
        for h in issuer["headers"]
        if pack_key(h) in others
    )
    if both:
        problems.append(f"headers in both sender parts: {both[:5]}")
    return problems


def check_pack(parts: Mapping[str, bytes]) -> None:
    """Every part and the rules across them. `parts` maps every name to its
    bytes. Raises PackError."""
    check_sizes(parts)
    docs = {name: check_part(name, parts[name]) for name in sorted(parts)}
    problems = _cross_problems(docs)
    problems += released_pack_problems(
        {name: (part_format(name, content), len(content)) for name, content in parts.items()}
    )
    if problems:
        raise PackError("part", "; ".join(problems))
