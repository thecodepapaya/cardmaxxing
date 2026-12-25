"""The table of airports and stations (lounges-and-benefits.md 5.2)."""

import csv
import json
import re
from importlib import resources

from scraper.lounges.places import places
from tests.conftest import REPO_ROOT


def test_every_row_is_whole_and_no_code_is_there_twice() -> None:
    rows = json.loads(resources.files("scraper.lounges").joinpath("places.json").read_bytes())
    order = [(r["kind"], r["code"]) for r in rows]
    assert order == sorted(set(order)), "ascending by kind and code, each once"
    for r in rows:
        assert r["kind"] in ("airport", "railway") and re.fullmatch("[A-Z]{2,5}", r["code"]), r
        assert r["country"] == "IN" and r["source"] and r["name"] and len(r["city"]) <= 60, r


def test_an_alias_names_one_place_of_its_kind() -> None:
    """But for the two stations of North Goa: a list names the district and the station."""
    seen: dict[tuple[str, str], str] = {}
    for place in places().values():
        for alias in place.aliases:
            other = seen.setdefault((place.kind, alias), place.code)
            assert other == place.code or alias == "North Goa", alias


def test_every_seeded_lounge_is_where_its_code_says() -> None:
    merged = REPO_ROOT / "db" / "seeds" / "lounges" / "merged-lounges.csv"
    with merged.open(encoding="utf-8") as f:
        wrong = [
            r["id"]
            for r in csv.DictReader(f)
            if not (p := places().get((r["kind"], r["location_code"])))
            or not p.is_called(r["city"])
        ]
    assert wrong == []
