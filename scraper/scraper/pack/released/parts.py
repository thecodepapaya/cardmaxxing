"""What the app refuses in the other parts of format 1 beyond their schemas, the whole of
`sender_headers` (it is binary and has none), and that app's size limits.

Frozen: see the package. Transcribed from the app, and reading nothing else.
Each function names the reader it states. `problems` gets a part that matches its schema.
"""

from __future__ import annotations

import itertools
import re
import unicodedata
from collections.abc import Callable
from datetime import date
from typing import Any

# `pack/PackManifest.kt`, PackPart and MAX_PARTS_BYTES.
MAX_BYTES = {
    "bank_senders": 64 * 1024,
    "catalog": 8 * 1024 * 1024,
    "fx_rates": 256 * 1024,
    "lounges": 1024 * 1024,
    "mcc": 128 * 1024,
    "merchant_rules": 256 * 1024,
    "parse_rules": 64 * 1024,
    "scrub_rules": 64 * 1024,
    "sender_headers": 1024 * 1024,
    "templates": 1024 * 1024,
    "wallets": 64 * 1024,
}
MAX_PARTS_BYTES = 10 * 1024 * 1024


def _ascending(values: list[str], what: str) -> list[str]:
    if all(a < b for a, b in itertools.pairwise(values)):
        return []
    return [f"{what} are not ascending and unique"]


def _day(value: str) -> list[str]:
    try:
        date.fromisoformat(value)
    except ValueError:
        return [f"{value} is not a day"]
    return []


def bank_senders(doc: dict[str, Any]) -> list[str]:
    """`BankSenderList.parse`."""
    issuers = doc["issuers"]
    headers = [h for i in issuers for h in i["headers"]]
    out = _day(doc["as_on"]) + _ascending([i["id"] for i in issuers], "issuer ids")
    for i in issuers:
        out += _ascending(i["headers"], f"headers of {i['id']}")
    if len(set(headers)) != len(headers):
        out.append("a header is in two banks")
    return out


def fx_rates(doc: dict[str, Any]) -> list[str]:
    """`FxRatesTable.parse`."""
    out = _ascending(doc["currencies"], "currencies")
    out += _ascending([d["date"] for d in doc["days"]], "days")
    for d in doc["days"]:
        out += _day(d["date"])
        if len(d["rates"]) != len(doc["currencies"]):
            out.append(f"{d['date']} has not one rate a currency")
    return out


def lounges(doc: dict[str, Any]) -> list[str]:
    """`LoungeDirectory.parse`."""
    out = [p for d in doc["documents"] for p in _day(d["read_on"])]
    access = [a for x in doc["lounges"] for a in x["access"]]
    for x in doc["lounges"]:
        out += _ascending([a["programme"] for a in x["access"]], f"programmes of {x['id']}")
    for name in ("documents", "programmes", "lounges"):
        out += _ascending([x["id"] for x in doc[name]], name)
    out += _ascending([f"{p['kind']} {p['code']}" for p in doc["places"]], "places")
    if {a["document"] for a in access} != {d["id"] for d in doc["documents"]}:
        out.append("documents and access entries differ")
    named = {(x["kind"], x["place"]) for x in doc["lounges"]}
    if named != {(p["kind"], p["code"]) for p in doc["places"]}:
        out.append("places and lounges differ")
    if not {a["programme"] for a in access} <= {p["id"] for p in doc["programmes"]}:
        out.append("an unknown programme")
    return out


def mcc(doc: dict[str, Any]) -> list[str]:
    """`MccTable.parse`."""
    codes, ranges = doc["codes"], doc["ranges"]
    out = _ascending([c["code"] for c in codes], "codes")
    if any(r["from"] > r["to"] for r in ranges):
        out.append("a range runs backwards")
    if any(a["to"] >= b["from"] for a, b in itertools.pairwise(ranges)):
        out.append("ranges overlap or are not ascending")
    if any(e["main"] and e["category"] is None for e in (*codes, *ranges)):
        out.append("an entry is main without a category")
    category_of = {c["code"]: c["category"] for c in codes}
    for category, core in doc.get("core", {}).items():
        out += _ascending(core, f"core codes of {category}")
        if any(category_of.get(c) != category for c in core):
            out.append(f"core codes of {category} are not codes of that category")
    return out


def _is_latin(c: str) -> bool:
    """`\\p{IsLatin}`. Every character of that script is named so but a few, and one cross."""
    if c in "\u2132\u2180\u2181\u2182\u2183":
        return True
    return unicodedata.name(c, "").startswith("LATIN ") and c != "\u271d"


def _read_alike(text: str) -> bool:
    """Whether every phone makes the same key of `text`. A phone knows the characters of its
    Android's Unicode version, so a newer letter is a blank name there: only those of Unicode
    3.2 are sure. A capital sigma is lower-cased by what stands around it, not always alike."""
    old = unicodedata.ucd_3_2_0
    return not any(c == "\u03a3" or old.category(c) == "Cn" for c in _nfkd(text) + text)


def _nfkd(text: str) -> str:
    return unicodedata.normalize("NFKD", text)


def _key(text: str) -> str:
    """`MerchantText.basicKey`: accents of Latin letters folded away, lower case, and one
    space for every run of what is no letter, digit or mark of any script. Empty for a
    text without a letter or digit, where the app has null."""
    kept, latin = [], False  # latin: a Latin letter, or marks after one, come before
    for c in _nfkd(text):
        if unicodedata.category(c)[0] == "M" and latin:
            continue
        kept.append(c)
        latin = _is_latin(c)
    folded = unicodedata.normalize("NFC", "".join(kept)).lower()
    kinds = [unicodedata.category(c)[0] for c in folded]
    if not {"L", "N"} & set(kinds):
        return ""
    spaced = "".join(c if k in "LNM" else " " for c, k in zip(folded, kinds, strict=True))
    return " ".join(spaced.split())


def merchant_rules(doc: dict[str, Any]) -> list[str]:
    """`MerchantRules.validate`. Dictionary names are compared without spaces, the names
    that aliases stand for with them."""

    def compact(text: str) -> str:
        return _key(text).replace(" ", "")

    noise = ("gateway_prefixes", "gateway_words", "leading_noise", "legal_suffixes", "places")
    words = [w for name in noise for w in doc[name]]
    words += [n for m in doc["merchants"] for n in m["names"]]
    words += [t for k in doc["keywords"] for t in k["terms"]]
    words += [n for canon, aliases in doc["canonical"].items() for n in (canon, *aliases)]
    out = [f"{w!r} has no letter or digit" for w in words if not _key(w)]
    out += [f"{w!r} is not read alike on every phone" for w in words if not _read_alike(w)]
    category_of: dict[str, str | None] = {}
    for m in doc["merchants"]:
        for name in m["names"]:
            if category_of.setdefault(compact(name), m["category"]) != m["category"]:
                out.append(f"merchant {name!r} is under two categories")
    alias_of: dict[str, str] = {}
    for canon, aliases in doc["canonical"].items():
        for name in (canon, *aliases):
            if compact(name) not in category_of:
                out.append(f"{name!r} of {canon!r} is not a dictionary name")
            elif category_of[compact(name)] != category_of.get(compact(canon)):
                out.append(f"{name!r} and {canon!r} have different categories")
        for alias in aliases:
            if alias_of.setdefault(compact(alias), _key(canon)) != _key(canon):
                out.append(f"alias {alias!r} is under two names")
    for canon in doc["canonical"]:
        if alias_of.get(compact(canon), _key(canon)) != _key(canon):
            out.append(f"canonical {canon!r} is itself an alias")
    return out


# The regex dialect of template-format.md 6.1 without named groups: what `Pattern.compile`
# reads alike on Android (ICU) and on the JVM. Each engine also takes other forms, and they
# are not the same ones: ICU refuses a bare `}`, both refuse `[[]`, and Python reads both.
_SPACES = "\x85\xa0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000"
_CONTROL = r"\x00-\x1f\x7f" + _SPACES
_IN_CLASS = rf"(?:[^\[\]\\^&{{}}{_CONTROL}-]|\\[\]\[\\^&{{}}.$|?*+()/-])"
_ATOM = (
    rf"(?:[^.^$|?*+()\[\]{{}}\\{_CONTROL}]|\\[\]\[.^$|?*+(){{}}\\/-]|\."
    rf"|\[\^?(?:{_IN_CLASS}(?:-{_IN_CLASS})?)+\])"
)
_COUNT = r"(?:0|[1-9][0-9]?|100)"
_REPEAT = rf"(?:(?:[*+?]|\{{{_COUNT}(?:,{_COUNT}?)?\}})\??)?"
_PIECE = re.compile(rf"(?P<open>\(\?:)|\||(?:(?P<close>\))|{_ATOM}){_REPEAT}")


def _in_dialect(pattern: str) -> bool:
    at, end = int(pattern.startswith("^")), len(pattern)
    if pattern.endswith("$") and (end - len(pattern[:-1].rstrip("\\"))) % 2:
        end -= 1
    depth = 0
    while at < end:
        piece = _PIECE.match(pattern, at, end)
        if not piece:
            return False
        depth += bool(piece["open"]) - bool(piece["close"])
        if depth < 0:
            return False
        at = piece.end()
    try:  # a range or a count that runs backwards
        return depth == 0 and bool(re.compile(pattern))
    except re.error:
        return False


def parse_rules(doc: dict[str, Any]) -> list[str]:
    """`ParseRules.parse`."""
    lists, out = doc["lists"], []
    not_made = ["failed", "scheduled", "initiated_words", "not_made", "wallet_failed"]
    not_made.append("wallet_pending")
    for group in (
        ["money_out", "money_in", "money_back", "back_nouns"],
        ["wallet_out", "wallet_in", "wallet_back"],
    ):
        for a, b in itertools.product(group, group + not_made):
            if a != b and set(lists[a]) & set(lists[b]):
                out.append(f"{a} and {b} have an entry in common")
    return out


def scrub_rules(doc: dict[str, Any]) -> list[str]:
    """`ScrubRules.parse`. A pattern that does not compile refuses the pack there."""
    ids = [r["id"] for r in doc["rules"]]
    out = [] if len(set(ids)) == len(ids) else ["a rule id is used twice"]
    for r in doc["rules"]:
        if not _in_dialect(r.get("pattern", "")):
            out.append(f"rule {r['id']}: a pattern outside the dialect of template-format.md 6.1")
        for item in r.get("code_points", ()):
            ends = [int(n, 16) for n in re.findall("[0-9A-F]{4,6}", item)]
            if not ends[0] <= ends[-1] <= 0x10FFFF:
                out.append(f"rule {r['id']}: bad code points {item}")
    return out


def templates(doc: dict[str, Any]) -> list[str]:
    """`TemplatesPart.parse`. A pattern the engine cannot use matches nothing there."""
    ids = [t["id"] for t in doc["active"]]
    out = _ascending(ids, "active ids") + _ascending(doc["withdrawn"], "withdrawn ids")
    if set(ids) & set(doc["withdrawn"]):
        out.append("an id is both active and withdrawn")
    return out


def wallets(doc: dict[str, Any]) -> list[str]:
    """`WalletDirectory.parse`."""
    providers = doc["providers"]
    out = _ascending([p["id"] for p in providers], "provider ids")
    for p in providers:
        out += _ascending(p["headers"], f"headers of {p['id']}")
        out += _ascending(p["phrases"], f"phrases of {p['id']}")
    for a, b in itertools.permutations(providers, 2):
        if any(f" {x} " in f" {y} " for x in a["phrases"] for y in b["phrases"]):
            out.append(f"a phrase of {a['id']} is in one of {b['id']}")
    return out


def sender_headers(content: bytes) -> list[str]:
    """`PackedHeaderClasses.read` (phone-data-model.md 8.5, "The header-class file"):
    `CMSH`, format 1, the list date YYYYMMDD and the number of keys (4 bytes each,
    big-endian), then the keys, packed in base 37 and ascending, as LEB128 differences."""
    if len(content) < 13 or content[:5] != b"CMSH\x01":
        return ["not a header-class file of format 1"]
    day, count = int.from_bytes(content[5:9], "big"), int.from_bytes(content[9:13], "big")
    try:
        if date(day // 10000, day // 100 % 100, day % 100).year < 2000:
            return ["a list date before 2000"]
    except ValueError, OverflowError:
        return [f"{day} is not a list date"]
    key = delta = shift = found = 0
    for byte in content[13:]:
        if shift == 63:
            return ["a number is too long"]
        delta |= (byte & 127) << shift
        shift += 7
        if byte & 128:
            continue
        if byte == 0:
            return ["keys are not ascending, or a number has a needless last byte"]
        key += delta
        if key >= 37**12:  # above twelve Z
            return ["a key is longer than 12 characters"]
        found += 1
        delta = shift = 0
    return [] if shift == 0 and found == count else ["cut short, or the count does not match"]


RULES: dict[str, Callable[[Any], list[str]]] = {
    "bank_senders": bank_senders,
    "fx_rates": fx_rates,
    "lounges": lounges,
    "mcc": mcc,
    "merchant_rules": merchant_rules,
    "parse_rules": parse_rules,
    "scrub_rules": scrub_rules,
    "sender_headers": sender_headers,
    "templates": templates,
    "wallets": wallets,
}
