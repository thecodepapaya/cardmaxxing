"""What released apps read stays what the writer signs (data-pack.md section 4)."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path

import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

from scraper.pack import PARTS, PackError, canonical, check_pack, check_part, compat
from scraper.pack import parts as writer
from scraper.pack.bundle import read_parts
from scraper.pack.manifest import sign

REPO = Path(__file__).resolve().parents[3]
FIXTURE = REPO / "docs" / "specs" / "fixtures" / "pack"
RELEASED = REPO / "scraper" / "scraper" / "pack" / "released"

# The snapshot changes only on purpose. No release is protected yet (D117): a changed format
# changes its files here and these hashes in the same commit. Once a release has users, a
# wider shape is a new format with files of its own: add lines, never change one.
FROZEN = {
    "__init__.py": "db7ef1896daadd6b4b80b20137e437ae630b58297cb26d895b38037664eb8aad",
    "bank_senders.1.schema.json": "4e20accf0efa7d776d4ed59c257bb9f948541d2f411d86b0b59ff59cc27e1940",
    "catalog.1.schema.json": "91b8b696de218a93917133f464755fd45ddf2a968febcd5da84bfbae0d5c922a",
    "catalog.py": "ff0e1e9ab87888ad7301c75ec069b00408131291100f14e0bc480bf8ee0b52e4",
    "fx_rates.1.schema.json": "20bd120235b5af8ec3e9d44c0cd794d23393dfb9aaf6b6121835f3e8e154b50a",
    "lounges.1.schema.json": "889b2a5a526517356510fded6804c73238b90bac8987d9325ea694814589a5e1",
    "manifest.py": "d2fcee537beca5cc764b5107bdfceaff8327fa9ee277c6f35e8ef42d5cefcf3c",
    "mcc.1.schema.json": "09f84c69ca2b173ad28e3a79c52b1c1f69d5e63d9f14793797404d74a3e3b5e5",
    "merchant_rules.1.schema.json": "0a12e6800d46cec74fee0d97428dbecfd15fa49fb27f74fa2cff3799bb2fc122",
    "parse_rules.1.schema.json": "e5e09fe08d01e92aa7b3a1fba74ef4096be0cd4461320f0b2d5bc4d7ed0094e0",
    "parts.py": "cec8449a3afa7dc7d10367d5d56fdd00b92662d801f003c4f0c40d169164cfc6",
    "reader.py": "912d213fc152051a43a8b7d7f860470b9a0d07a4a24fefa7986ce5bd94e9c1a9",
    "scrub_rules.1.schema.json": "36a488998e1d54fbed08971360710a3f88b93ba89102e527cae933b8741aee99",
    "templates.1.schema.json": "076161ecf742678cf6001a6afe148b5ffb5a4966dd633f72ee490d14b4dcba3b",
    "wallets.1.schema.json": "a18f791a41497b52a2225e509deba8b0e1e0fbcfd92aec26480f673029b15ae3",
}


def test_no_released_file_has_changed():
    found = {
        path.name: hashlib.sha256(path.read_bytes()).hexdigest()
        for path in RELEASED.iterdir()
        if path.is_file()
    }
    assert found == FROZEN


def test_every_part_is_in_the_snapshot():
    schemas = {tuple(f.name.split(".")[:2]) for f in RELEASED.glob("*.schema.json")}
    assert {(name, 1) for name in PARTS} == set(compat.RELEASED)
    assert {(n, str(f)) for n, f in compat.RELEASED} - schemas == {("sender_headers", "1")}
    assert schemas <= {(n, str(f)) for n, f in compat.RELEASED}


def golden() -> dict[str, bytes]:
    return {name: (FIXTURE / "parts" / file).read_bytes() for name, (file, _, _) in PARTS.items()}


def refusals(name: str, content: bytes) -> list[str]:
    """The released rules alone, without the writer's current ones."""
    return compat.released_problems(name, 1, content)


@pytest.mark.parametrize("name", sorted(PARTS))
def test_the_golden_and_the_bundled_pack_are_read(name):
    assert refusals(name, golden()[name]) == []
    assert refusals(name, read_parts(REPO / "data" / "pack")[name]) == []


MUTATIONS = json.loads((FIXTURE / "mutations.json").read_text("utf-8"))


@pytest.mark.parametrize("case", MUTATIONS, ids=lambda c: f"{c['part']}: {c['case']}")
def test_the_released_rules_alone_answer_as_the_app_does(case):
    """The app's PackConformanceTest gives the same answers."""
    name = case["part"]
    if "hex" in case:
        content = bytes.fromhex(case["hex"])
    else:
        doc = target = json.loads(golden()[name])
        *way, last = case.get("set") or case["drop"]
        for step in way:
            target = target[step]
        if "drop" in case:
            del target[last]
        else:
            target[last] = case["value"]
        content = canonical(doc)
    assert (refusals(name, content) == []) == case["reads"]


def with_pattern(pattern: str) -> bytes:
    doc = json.loads(golden()["scrub_rules"])
    next(r for r in doc["rules"] if "pattern" in r)["pattern"] = pattern
    return canonical(doc)


@pytest.mark.parametrize(
    "pattern", [r"\(?[0-9]{4}\)?", "[\\-a]", "a\\$", "^(?:a|[^b-d]{2,}?)+$", "₹ ?[0-9]", "a{100}"]
)
def test_a_scrub_pattern_every_engine_reads_is_not_refused(pattern):
    assert refusals("scrub_rules", with_pattern(pattern)) == []


@pytest.mark.parametrize(
    "pattern",
    # The JVM or Android's ICU refuses these, or reads them in another way; Python takes most.
    [
        "}",
        "a{,3}",
        "a{",
        "[[]",
        "[a&&b]",
        "[a&&]",
        "a++",
        "(?P<n>a)",
        "(?i)a",
        r"\Z",
        r"\d",
        "(a)",
        "(?:a",
        "a)",
        "[b-a]",
        "a{3,2}",
        "a**",
        "a^b",
        "a$b",
        "a\\",
        "[]a]",
        "a\xa0",
    ],
)
def test_a_scrub_pattern_android_may_refuse_is_refused(pattern):
    assert refusals("scrub_rules", with_pattern(pattern))


@pytest.mark.parametrize(
    ("place", "reads"),
    [
        ("Kraków", True),
        ("मुंबई", True),
        ("ℲↃ", True),
        ("--", False),
        # Letters of Unicode 17 and 14, blank to a phone that does not know them, and a sigma.
        ("\U00016ea5", False),
        ("\U0001df13", False),
        ("\u0391\u03a3-\u0392", False),
    ],
)
def test_a_name_phones_may_read_in_different_ways_is_refused(place, reads):
    doc = json.loads(golden()["merchant_rules"])
    doc["places"] = [place]
    assert (refusals("merchant_rules", canonical(doc)) == []) == reads


@pytest.mark.parametrize(
    "bad",
    [
        b"\xef\xbb\xbf{}",
        b'{"format":1,"format":1}',
        b'{"format":1.0}',
        b'{"format":1e0}',
        b"{} x",
        b'{"\\u00e9":1}',
        b'{"a":"\\ud800"}',
        b'{"a":9007199254740992}',
        b"[" * 33 + b"]" * 33,
        b"\xff",
    ],
)
def test_the_released_reader_of_json_is_the_apps(bad):
    with pytest.raises(ValueError):
        compat.reader.load(bad)


def test_a_wider_reader_of_today_does_not_widen_what_the_app_reads():
    """JSON Schema takes 1.0 for the integer 1; the app does not."""
    content = golden()["catalog"].replace(b'"schema_version":1', b'"schema_version":1.0')
    assert content != golden()["catalog"]
    assert refusals("catalog", content)


def signed(edit=lambda m: None, **file) -> bytes:
    doc = json.loads((FIXTURE / "pack.json").read_bytes())
    manifest = json.loads(doc["manifest"])
    edit(manifest)
    return canonical({**doc, "manifest": canonical(manifest).decode(), **file})


def entry(name: str, number: int = 1) -> dict:
    return {"name": name, "format": number, "sha256": "0" * 64, "size": 1, "url": "x"}


def set_part(**values):
    return lambda m: m["parts"][1].update(values)


# The app's PackConformanceTest gives the same answers.
SIGNED = {
    "as it is": (True, signed()),
    "an unknown part and a second format": (
        True,
        signed(lambda m: m["parts"].extend([entry("golf_courses"), entry("mcc", 2)])),
    ),
    "a new property of the manifest": (True, signed(lambda m: m.update(more=1))),
    "a new property of the signed file": (False, signed(more=1)),
    "another format of the file": (False, signed(format=2)),
    "another algorithm": (False, signed(algorithm="ed448")),
    "a signature that is no base64": (False, signed(signature="!!")),
    "another format of the manifest": (False, signed(lambda m: m.update(format=2))),
    "version 0": (False, signed(lambda m: m.update(version=0))),
    "a version in quotes": (False, signed(lambda m: m.update(version="5"))),
    "a day that is none": (False, signed(lambda m: m.update(created_at="2026-02-30T00:00:00Z"))),
    "a time with an offset": (
        False,
        signed(lambda m: m.update(created_at="2026-12-26T00:00:00+05:30")),
    ),
    "a part gone": (False, signed(lambda m: m["parts"].pop())),
    "a part in a later format alone": (False, signed(set_part(format=2))),
    "a part twice": (False, signed(lambda m: m["parts"].append(m["parts"][0]))),
    "a hash in upper case": (False, signed(set_part(sha256="A" * 64))),
    "a part over its limit": (False, signed(set_part(size=8 * 1024 * 1024 + 1))),
    "an unknown entry without a hash": (False, signed(lambda m: m["parts"].append({"name": "x"}))),
    "a character that is not ASCII": (False, signed(lambda m: m.update(more="₹"))),
    "more than 64 KiB": (False, signed(lambda m: m.update(more="x" * 65536))),
}


@pytest.mark.parametrize("case", SIGNED)
def test_the_manifest_is_frozen_too(case):
    reads, content = SIGNED[case]
    assert (compat.released_manifest_problems(content) == []) == reads


def test_a_manifest_a_released_app_refuses_is_not_signed():
    key = Ed25519PrivateKey.from_private_bytes(bytes(32))
    manifest = json.loads(json.loads((FIXTURE / "pack.json").read_bytes())["manifest"])
    sign(canonical(manifest), key, "k")
    manifest["parts"] = [{**e, "format": 2} if e["name"] == "mcc" else e for e in manifest["parts"]]
    with pytest.raises(PackError, match="a released app refuses it: no mcc of format 1"):
        sign(canonical(manifest), key, "k")


def add_property(doc):
    doc["added_later"] = 1


SHAPE_CHANGES = {
    "a new property": ("catalog", add_property),
    "a required property gone": ("catalog", lambda d: d["products"][0].pop("network")),
    "a new enum value": ("catalog", lambda d: d["products"][0].update(network="discover")),
    "another type": ("catalog", lambda d: d["products"][0].update(aliases="none")),
    "null for a value": ("catalog", lambda d: d["products"][0].update(network=None)),
    "a looser limit": ("catalog", lambda d: d["issuers"][0].update(short_name="x" * 25)),
    "a rate source": ("fx_rates", lambda d: d.update(source="rbi")),
    "a lounge operator": ("lounges", lambda d: d["programmes"][0].update(operator="airline")),
    "a longer code name": ("mcc", lambda d: d["codes"][0].update(name="x" * 41)),
    "a merchant list gone": ("merchant_rules", lambda d: d.pop("places")),
    "a kind of scrub rule": ("scrub_rules", lambda d: d["rules"][0].update(kind="reject_word")),
    "an event type": ("templates", lambda d: d["active"][0].update(event_type="reversal")),
    "a bank's property": ("bank_senders", lambda d: d["issuers"][0].update(website="x")),
    "a list of words": ("parse_rules", lambda d: d["lists"].update(more=["word"])),
    "a wallet's property": ("wallets", lambda d: d["providers"][0].update(website="x")),
}


@pytest.mark.parametrize("change", SHAPE_CHANGES)
def test_a_change_the_current_rules_allow_is_still_not_signed(change, monkeypatch):
    name, edit = SHAPE_CHANGES[change]
    monkeypatch.setattr(writer, "_schema_problems", lambda part, doc: [])
    monkeypatch.setattr(writer, "_RULES", {})
    doc = json.loads(golden()[name])
    edit(doc)
    with pytest.raises(PackError, match="a released app refuses it"):
        check_part(name, canonical(doc))


def test_a_pack_without_a_format_a_released_app_reads_is_not_signed(monkeypatch):
    check_pack(golden())
    monkeypatch.setitem(writer.FORMATS, "mcc", frozenset({1, 2}))
    monkeypatch.setattr(writer, "_schema_problems", lambda part, doc: [])
    newer = {**golden(), "mcc": golden()["mcc"].replace(b'"format": 1', b'"format": 2')}
    with pytest.raises(PackError, match="no mcc of format 1"):
        check_pack(newer)


def test_the_size_limits_are_the_apps():
    for name, (_, _, limit) in PARTS.items():
        assert compat.parts.MAX_BYTES[name] == limit
        assert compat.released_problems(name, 1, b" " * (limit + 1))
    assert compat.released_pack_problems({n: (1, 2 * 1024 * 1024) for n in PARTS})
