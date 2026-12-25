"""data/pack/mcc.json, the real table (data-pack.md section 9), and lookups in it."""

import json
from itertools import pairwise
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator

from scraper.core.config import DEFAULT_PACK_DIR
from scraper.extract.mcc import Kind, load_table, map_codes, parse_items

ROOT = Path(__file__).resolve().parents[3]
FILE = ROOT / "data" / "pack" / "mcc.json"
SPECS = ROOT / "docs" / "specs"
SEED = json.loads((ROOT / "db/seeds/catalog/catalog_seed.json").read_text())
CATEGORIES = frozenset(c["id"] for c in SEED["spend_categories"])
DOC = json.loads(FILE.read_text())
TABLE = load_table(DEFAULT_PACK_DIR)


def test_shape_order_and_no_overlap():
    schema = json.loads((SPECS / "data-pack" / "manifest.schema.json").read_text())
    Draft202012Validator({"$defs": schema["$defs"], "$ref": "#/$defs/mcc"}).validate(DOC)
    codes = [e["code"] for e in DOC["codes"]]
    assert codes == sorted(set(codes))
    assert all(r["from"] <= r["to"] for r in DOC["ranges"])
    assert all(a["to"] < b["from"] for a, b in pairwise(DOC["ranges"]))


def test_one_entry_a_line():
    lines = [line.strip().rstrip(",") for line in FILE.read_text().splitlines()]
    entries = [json.loads(line) for line in lines if line.startswith("{ ")]
    assert entries == [*DOC["codes"], *DOC["ranges"]]


def test_categories_exist_and_main_needs_one():
    for e in (*DOC["codes"], *DOC["ranges"]):
        assert e["category"] is None or e["category"] in CATEGORIES, e
        assert e["category"] or not e["main"], e


def test_which_codes_stand_for_a_whole_category():
    """Adding one here changes what cards' terms exclude: decide it, do not drift."""
    assert {e["code"]: e["category"] for e in DOC["codes"] if e["main"]} == {
        "4784": "tolls", "4814": "telecom", "4900": "utilities",
        "5411": "groceries", "5541": "fuel", "5542": "fuel", "5732": "electronics",
        "5812": "dining", "5816": "gaming", "5912": "pharmacy", "5944": "jewellery",
        "6211": "investments", "6300": "insurance", "6513": "rent",
        "6540": "wallet_load", "8398": "donations", "9311": "tax", "9399": "government",
    }  # fmt: skip
    assert not any(r["main"] for r in DOC["ranges"])


def test_the_ranges_are_the_blocks_the_networks_set_aside():
    ranges = [(r["from"], r["to"], r["name"]) for r in DOC["ranges"]]
    assert ranges == [
        ("3000", "3350", "Airline"), ("3351", "3500", "Car hire"), ("3501", "3999", "Hotel"),
    ]  # fmt: skip


def test_the_table_names_its_sources():
    readme = (ROOT / "data" / "README.md").read_text()
    for source in ("visa-merchant-data-standards-manual.pdf", "Merchant-Category-Codes.pdf"):
        assert source in readme


@pytest.mark.parametrize(
    ("code", "category"),
    [
        ("3000", "travel"), ("3308", "travel"), ("3350", "travel"), ("3351", "travel"),
        ("3500", "travel"), ("3501", "travel"), ("5262", "online_shopping"),
        ("6381", "insurance"), ("3999", "travel"), ("4011", "travel"), ("4112", "travel"),
        ("5983", "fuel"), ("5960", "insurance"), ("7523", "transport"), ("9222", "government"),
        ("9402", "government"), ("9405", "government"), ("8211", "education"),
        ("8220", "education"), ("8241", "education"), ("8244", "education"),
        ("8249", "education"), ("8299", "education"), ("6051", None), ("8999", None),
    ],
)  # fmt: skip
def test_known_codes_that_are_only_a_corner(code, category):
    assert TABLE.find(code) == Kind(category, False)


def test_the_codes_of_a_real_exclusion_list():
    """The code lists of a bank's published exclusions, as printed (Kotak, June 2025)."""
    printed = """
        4900 4814 4899 5960 6300 6540 6513 9211 9222 9311 9399 9402 9405 5541 5542
        8211 8220 8241 8244 8249 8299 5816 4111 4112 4784 2741 2791 2842 5021 5039 5046 5051
        5065 5072 5074 5085 5099 5111 5131 5137 5139 5169 5199 7311 7361 7372 7375 7379 7395
        7399 8734 0763 0780 5261 1520 1711 1731 1740 1750 1761 1771 1799
    """

    mapped = map_codes(TABLE, CATEGORIES, exclude=parse_items(printed.split())[0])
    assert mapped.held == ()
    assert mapped.excluded == [
        "education", "fuel", "gaming", "government", "insurance", "rent", "tax", "telecom", "tolls",
        "utilities", "wallet_load",
    ]  # fmt: skip


EDUCATION = ["8211", "8220", "8241", "8244", "8249", "8299"]


def test_core_codes():
    assert DOC["core"] == {"education": EDUCATION}
    for category, codes in DOC["core"].items():
        assert codes == sorted(set(codes))
        assert all(TABLE.codes[c].category == category for c in codes)
    for printed in (EDUCATION, ["8211-8299"]):
        assert map_codes(TABLE, CATEGORIES, exclude=printed).excluded == ["education"]
    for missing in EDUCATION:
        rest = [c for c in EDUCATION if c != missing]
        assert map_codes(TABLE, CATEGORIES, exclude=rest).excluded == []


@pytest.mark.parametrize("core", [[], ["8211", "9998"], ["5541", "8211"]])
def test_a_core_set_that_does_not_fit_the_table_is_refused(tmp_path, core):
    (tmp_path / "mcc.json").write_text(json.dumps(DOC | {"core": {"education": core}}))
    with pytest.raises(ValueError, match="core codes of education"):
        load_table(tmp_path)


def test_lookups_of_the_shared_fixture():
    table = load_table(SPECS / "fixtures" / "pack" / "parts")
    assert table.find("5541") == Kind("fuel", True)
    assert table.find("5814") == Kind("dining", False)
    assert table.find("8999") == Kind(None, False)
    assert table.find("3150") == Kind("travel", False)
    assert table.find("9999") is None


def test_a_missing_empty_or_newer_table_is_refused(tmp_path):
    with pytest.raises(FileNotFoundError, match=r"mcc\.json is missing: set PACK_DIR"):
        load_table(tmp_path)
    (tmp_path / "mcc.json").write_text('{"format": 1, "codes": [], "ranges": []}')
    with pytest.raises(ValueError, match="is empty"):
        load_table(tmp_path)
    (tmp_path / "mcc.json").write_text('{"format": 2, "codes": [], "ranges": []}')
    with pytest.raises(ValueError, match="format 2"):
        load_table(tmp_path)
