"""check_pack: each part's format and the rules across parts (data-pack.md 2 and 9)."""

from __future__ import annotations

import copy
import json
import shutil
from pathlib import Path

import pytest

from scraper.pack import PARTS, PackError, canonical, check_pack, check_part
from scraper.pack.parts import _cross_problems
from tests.pack import make_golden

REPO = Path(__file__).resolve().parents[3]
FIXTURE = REPO / "docs" / "specs" / "fixtures" / "pack" / "parts"


def fixture_parts() -> dict[str, bytes]:
    return {name: (FIXTURE / file).read_bytes() for name, (file, _, _) in PARTS.items()}


def test_the_schema_copies_are_the_specs():
    copies = REPO / "scraper" / "scraper" / "pack" / "schemas"
    for spec in (
        "docs/specs/data-pack/lounges.schema.json",
        "docs/specs/data-pack/manifest.schema.json",
        "docs/specs/template.schema.json",
        "docs/specs/scrub-check.schema.json",
    ):
        source = REPO / spec
        assert (copies / source.name).read_bytes() == source.read_bytes(), spec


def refused_with(name: str, edit, *, raw: bytes | None = None) -> str:
    parts = fixture_parts()
    if raw is None:
        doc = json.loads(parts[name])
        edit(doc)
        raw = canonical(doc)
    with pytest.raises(PackError) as error:
        check_pack({**parts, name: raw})
    return str(error.value)


def header_file(
    *differences: int, count: int | None = None, version: int = 1, day: int = 20261225
) -> bytes:
    body = bytearray()
    for n in differences:
        while n >= 128:
            body.append(n & 127 | 128)
            n >>= 7
        body.append(n)
    head = b"CMSH" + bytes([version]) + day.to_bytes(4, "big")
    return head + (len(differences) if count is None else count).to_bytes(4, "big") + bytes(body)


CASES = {
    "two issuers, one header": (
        "bank_senders",
        lambda d: d["issuers"][1].update(headers=["LKSALT"]),
        "in two issuers",
    ),
    "issuer ids out of order": ("bank_senders", lambda d: d["issuers"].reverse(), "not ascending"),
    "headers out of order": (
        "bank_senders",
        lambda d: d["issuers"][1]["headers"].reverse(),
        "not ascending",
    ),
    "a numeric header": (
        "bank_senders",
        lambda d: d["issuers"][0].update(headers=["123456"]),
        "schema",
    ),
    "a header with a line break": (
        "bank_senders",
        lambda d: d["issuers"][0].update(headers=["LKSALT\n"]),
        "does not match",
    ),
    "a list date that is no day": (
        "bank_senders",
        lambda d: d.update(as_on="2026-02-30"),
        "not a day",
    ),
    "a catalog id with a line break": (
        "catalog",
        lambda d: d["issuers"][0].update(id=d["issuers"][0]["id"] + "\n"),
        "does not match",
    ),
    "catalog of another schema": ("catalog", lambda d: d.update(schema_version=2), "catalog"),
    "catalog naming no product": (
        "catalog",
        lambda d: d["benefit_rules"][0].update(product_id="nothing"),
        "rule 2",
    ),
    "a template sample": (
        "templates",
        lambda d: d["active"][0].update(scrubbed_sample="x"),
        "schema",
    ),
    "a template description": (
        "templates",
        lambda d: d["active"][0].update(description="x"),
        "schema",
    ),
    "a candidate template": (
        "templates",
        lambda d: d["active"][0].update(status="candidate"),
        "schema",
    ),
    "active twice": ("templates", lambda d: d["active"].append(d["active"][0]), "not ascending"),
    "active and withdrawn": (
        "templates",
        lambda d: d.update(withdrawn=[d["active"][0]["id"]]),
        "both active and withdrawn",
    ),
    "a lounge twice": (
        "lounges",
        lambda d: d["lounges"].insert(0, d["lounges"][0]),
        "lounge ids are not ascending",
    ),
    "lounges out of order": ("lounges", lambda d: d["lounges"].reverse(), "lounge ids are not"),
    "a place twice": (
        "lounges",
        lambda d: d["places"].insert(0, d["places"][0]),
        "places are not ascending",
    ),
    "places out of order": ("lounges", lambda d: d["places"].reverse(), "places are not ascending"),
    "documents out of order": (
        "lounges",
        lambda d: d["documents"].reverse(),
        "document ids are not ascending",
    ),
    "a programme twice": (
        "lounges",
        lambda d: d["programmes"].insert(0, d["programmes"][0]),
        "programme ids are not ascending",
    ),
    "a programme twice in one lounge": (
        "lounges",
        lambda d: d["lounges"][0]["access"].insert(0, d["lounges"][0]["access"][0]),
        "access of blr-t1-sky-lounge are not ascending",
    ),
    "a place that is not there": (
        "lounges",
        lambda d: d["lounges"][0].update(place="BOM"),
        "places named and not there: ['airport BOM']",
    ),
    "a station's code for an airport": (
        "lounges",
        lambda d: d["lounges"][0].update(place="NDLS"),
        "places named and not there: ['airport NDLS']",
    ),
    "a document that is not there": (
        "lounges",
        lambda d: d["lounges"][0]["access"][0].update(document="other"),
        "documents named and not there: ['other']",
    ),
    "a programme that is not there": (
        "lounges",
        lambda d: d["lounges"][0]["access"][1].update(programme="zz-other"),
        "programmes named and not there: ['zz-other']",
    ),
    "a place no lounge names": (
        "lounges",
        lambda d: d["lounges"].pop(),
        "places no lounge names: ['railway NDLS']",
    ),
    "a document no lounge names": (
        "lounges",
        lambda d: d["documents"].append({**d["documents"][0], "id": "zz"}),
        "documents no lounge names: ['zz']",
    ),
    "a programme nothing names": (
        "lounges",
        lambda d: d["programmes"].append({**d["programmes"][0], "id": "zz"}),
        "programmes nothing names: ['zz']",
    ),
    "a card link to a list that is not there": (
        "catalog",
        lambda d: d["card_programmes"][0].update(programme_id="zz"),
        "lounge lists not in lounges: ['zz']",
    ),
    "a document read on no day": (
        "lounges",
        lambda d: d["documents"][0].update(read_on="2026-02-30"),
        "not a day",
    ),
    "an airport lounge without a zone": (
        "lounges",
        lambda d: d["lounges"][0].update(zone=None),
        "schema",
    ),
    "a railway lounge with a zone": (
        "lounges",
        lambda d: d["lounges"][-1].update(zone="domestic"),
        "schema",
    ),
    "a lounge on no list": ("lounges", lambda d: d["lounges"][0].update(access=[]), "schema"),
    "a new lounges property": ("lounges", lambda d: d.update(more=1), "schema"),
    "codes out of order": ("mcc", lambda d: d["codes"].reverse(), "not ascending"),
    "a code twice": ("mcc", lambda d: d["codes"].insert(0, d["codes"][0]), "not ascending"),
    "ranges overlap": (
        "mcc",
        lambda d: d["ranges"].append({**d["ranges"][0], "from": "3299", "to": "3400"}),
        "overlaps",
    ),
    "a range backwards": ("mcc", lambda d: d["ranges"][0].update(to="2000"), "backwards"),
    "main without a category": ("mcc", lambda d: d["codes"][-1].update(main=True), "is main"),
    "a core category the catalog lacks": (
        "mcc",
        lambda d: d.update(
            codes=[
                {"code": c, "name": "Yacht", "category": "yachts", "main": False}
                for c in ("0001", "0002")
            ],
            ranges=[],
            core={"yachts": ["0001", "0002"]},
        ),
        "catalog lacks: ['yachts']",
    ),
    "a long name": ("mcc", lambda d: d["codes"][0].update(name="x" * 41), "schema"),
    "a new mcc property": ("mcc", lambda d: d.update(more=1), "schema"),
    "a category the catalog lacks": (
        "mcc",
        lambda d: d["codes"][0].update(category="yachts"),
        "catalog lacks",
    ),
    "a merchant category the catalog lacks": (
        "merchant_rules",
        lambda d: d["keywords"][0].update(category="yachts"),
        "catalog lacks",
    ),
    "a merchant rules version": ("merchant_rules", lambda d: d.update(version=1), "schema"),
    "no scrub rule": ("scrub_rules", lambda d: d.update(rules=[]), "schema"),
    "an unknown rule kind": (
        "scrub_rules",
        lambda d: d["rules"][0].update(kind="maybe"),
        "schema",
    ),
    "an unknown step": ("scrub_rules", lambda d: d.update(pattern_input=["lower"]), "schema"),
    "a pattern that does not compile": (
        "scrub_rules",
        lambda d: d["rules"][0].update(pattern="["),
        "does not compile",
    ),
    "a word for two ways the money went": (
        "parse_rules",
        lambda d: d["lists"]["money_out"].append("credited"),
        "['credited'] are in money_out and in money_in",
    ),
    "a word of a payment that also says it was not made": (
        "parse_rules",
        lambda d: d["lists"]["wallet_in"].append("pending"),
        "['pending'] are in wallet_in and in not_made",
    ),
    "a parse rule of everyday words": (
        "parse_rules",
        lambda d: d["lists"]["money_out"].append("to your card"),
        "schema",
    ),
    "wallet providers out of order": (
        "wallets",
        lambda d: d["providers"].reverse(),
        "provider ids are not ascending",
    ),
    "a wallet phrase within another's": (
        "wallets",
        lambda d: d["providers"][0].update(phrases=["orchard"]),
        "'orchard' of lantern-cash is in one of orchard-money",
    ),
    "a wallet phrase of general words": (
        "wallets",
        lambda d: d["providers"][0].update(phrases=["wallet balance"]),
        "schema",
    ),
    "a rule id twice": (
        "scrub_rules",
        lambda d: d["rules"].append(copy.deepcopy(d["rules"][0])),
        "used twice",
    ),
}


@pytest.mark.parametrize("case", CASES)
def test_refused(case):
    name, edit, message = CASES[case]
    assert message in refused_with(name, edit)


def test_a_list_only_a_card_names_and_an_exception_that_has_closed():
    """A list whose lounges are not known yet, and a lounge id the part no longer has."""
    parts = fixture_parts()
    catalog, lounges = json.loads(parts["catalog"]), json.loads(parts["lounges"])
    lounges["lounges"].pop()  # the one railway lounge, alone on its list
    lounges["places"].pop()
    lounges["lounges"][0]["zone"] = "both"
    catalog["card_programmes"][0]["except"] = ["a-lounge-that-closed"]
    check_pack({**parts, "catalog": canonical(catalog), "lounges": canonical(lounges)})


def test_the_golden_fixture_is_what_its_script_writes(tmp_path):
    specs = REPO / "docs" / "specs"
    names = ("fixtures/catalog", "fixtures/pack", "data-pack")
    for name in names:
        shutil.copytree(specs / name, tmp_path / name)
    make_golden.main(tmp_path)
    for name in names:
        for path in (p for p in (tmp_path / name).rglob("*") if p.is_file()):
            assert path.read_bytes() == (specs / path.relative_to(tmp_path)).read_bytes(), path


@pytest.mark.parametrize("name", ["bank_senders", "catalog", "lounges", "templates"])
def test_a_generated_part_must_be_canonical(name):
    raw = fixture_parts()[name] + b"\n"
    assert "not in canonical form" in refused_with(name, None, raw=raw)


@pytest.mark.parametrize(
    "raw",
    [
        header_file(5, 0),
        header_file(5, count=2),
        header_file(5) + b"\x80",
        header_file(5, version=2),
        header_file(5, day=0),
        header_file(5, day=20260230),
        header_file(37**12),
        header_file(5)[:-1] + b"\x85\x00",
        header_file(5)[:-1] + b"\xff" * 2000,
        b"XMSH" + header_file(5)[4:],
    ],
)
def test_bad_header_files(raw):
    assert "sender_headers" in refused_with("sender_headers", None, raw=raw)


def mcc_table(core: dict[str, list[str]]) -> bytes:
    codes = [("8211", "education"), ("8220", "education"), ("8999", None), ("9311", "tax")]
    return canonical(
        {
            "format": 1,
            "codes": [
                {"code": c, "name": "Shop", "category": category, "main": False}
                for c, category in codes
            ],
            "ranges": [],
            "core": core,
        }
    )


def test_core_codes_of_a_category():
    assert check_part("mcc", mcc_table({"education": ["8211", "8220"]}))["core"]


@pytest.mark.parametrize(
    ("codes", "message"),
    [
        (["8220", "8211"], "core codes of education are not ascending"),
        (["8211", "9311"], "not codes of that category: ['9311']"),
        (["8211", "8999"], "not codes of that category: ['8999']"),
        (["8211", "8212"], "not codes of that category: ['8212']"),
    ],
)
def test_core_codes_that_do_not_stand_for_the_category(codes, message):
    with pytest.raises(PackError) as error:
        check_part("mcc", mcc_table({"education": codes}))
    assert message in str(error.value)


def test_a_core_category_counts_as_used():
    """Also when no entry has it, which `check_part` refuses first."""
    docs = {n: check_part(n, raw) for n, raw in fixture_parts().items()}
    assert _cross_problems(docs) == []
    docs["mcc"] = {**docs["mcc"], "core": {"yachts": []}}
    assert _cross_problems(docs) == ["mcc: categories the catalog lacks: ['yachts']"]


def test_a_header_in_both_sender_parts():
    value = 0
    for c in "NWBALT":
        value = value * 37 + ord(c) - 54
    assert "both sender parts" in refused_with("sender_headers", None, raw=header_file(value))


def test_a_part_alone_is_held_to_its_size_limit():
    for name, (_, _, limit) in PARTS.items():
        with pytest.raises(PackError, match=r"^too_large"):
            check_part(name, b"[" * (limit + 1))


def test_a_committed_part_holds_only_values_every_reader_reads_alike():
    raw = fixture_parts()["mcc"]
    for bad in (b'"\\ud800"', b"[" * 5000 + b"]" * 5000, b"1.0"):
        edited = raw.replace(b'"Supermarket"', bad, 1)
        assert edited != raw
        with pytest.raises(PackError, match=r"^not_"):
            check_part("mcc", edited)


def test_the_schemas_patterns_compile_in_every_engine():
    """No lookaround and no backreference: Go's regexp has neither."""

    def patterns(node):
        if isinstance(node, dict):
            if isinstance(node.get("pattern"), str):
                yield node["pattern"]
            for value in node.values():
                yield from patterns(value)
        elif isinstance(node, list):
            for value in node:
                yield from patterns(value)

    copies = REPO / "scraper" / "scraper" / "pack" / "schemas"
    found = [p for f in copies.glob("*.json") for p in patterns(json.loads(f.read_text("utf-8")))]
    assert found
    assert not [p for p in found if "(?" in p or any(f"\\{n}" in p for n in range(1, 10))]


MUTATIONS = json.loads((FIXTURE.parent / "mutations.json").read_text("utf-8"))


@pytest.mark.parametrize("case", MUTATIONS, ids=lambda c: f"{c['part']}: {c['case']}")
def test_writer_and_phone_agree(case):
    """The app's PackConformanceTest reads the same file and must give the same answers."""
    name = case["part"]
    if "hex" in case:
        content = bytes.fromhex(case["hex"])
    else:
        doc = target = json.loads(fixture_parts()[name])
        *way, last = case.get("set") or case["drop"]
        for step in way:
            target = target[step]
        if "drop" in case:
            del target[last]
        else:
            target[last] = case["value"]
        content = canonical(doc)
    if case["reads"]:
        check_part(name, content)
    else:
        with pytest.raises(PackError):
            check_part(name, content)
