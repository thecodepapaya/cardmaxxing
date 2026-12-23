"""Every cross-reference rule of catalog-schema.md section 3 on its own, and the
inclusive date boundaries of rules 3 and 4 (month ends, leap days)."""

from __future__ import annotations

import copy
import json
from collections.abc import Callable
from pathlib import Path

import pytest

from scraper.publish.validate import SnapshotInvalid, crossref_problems, validate_snapshot

SAMPLE = Path(__file__).resolve().parents[3] / "docs" / "specs" / "fixtures" / "catalog"


@pytest.fixture
def doc() -> dict:
    return json.loads((SAMPLE / "sample-snapshot.json").read_text())


def _rule(d: dict, rule_id: str) -> dict:
    return next(r for r in d["benefit_rules"] if r["id"] == rule_id)


def _product(d: dict, pid: str) -> dict:
    return next(p for p in d["products"] if p["id"] == pid)


DOM1 = "nwb-aurora-credit.dom-lounge.v1"  # 2025-04-01 .. 2026-12-31
DOM2 = "nwb-aurora-credit.dom-lounge.v2"  # 2027-01-01 .. open
DEBIT_LOUNGE = "mrb-compass-debit.dom-lounge.v1"
HARBOR_CASHBACK = "lsb-harbor-credit.travel-cashback.v1"


def _set(getter: Callable[[dict], dict], key: str, value) -> Callable[[dict], None]:
    return lambda d: getter(d).__setitem__(key, value)


MUTATIONS: list[tuple[str, Callable[[dict], None], str]] = [
    ("duplicate issuer", lambda d: d["issuers"].append(copy.deepcopy(d["issuers"][0])), "rule 1: duplicate issuer"),
    ("duplicate rule id", lambda d: d["benefit_rules"].append(copy.deepcopy(d["benefit_rules"][2])), "rule 1: duplicate benefit rule"),
    ("duplicate sender", lambda d: d["senders"].append(copy.deepcopy(d["senders"][0])), "rule 1: duplicate sender"),
    ("duplicate lounge", lambda d: d["lounges"].append(copy.deepcopy(d["lounges"][0])), "rule 1: duplicate lounge"),
    ("sender of unknown issuer", lambda d: d["senders"][0].__setitem__("issuer_id", "ghost-bank"), "rule 2: sender"),
    ("rule of unknown product", _set(lambda d: _rule(d, HARBOR_CASHBACK), "product_id", "ghost-card"), "rule 2: rule"),
    ("rule names unknown category", lambda d: _rule(d, DOM1)["excluded_categories"].append("casino"), "unknown category casino"),
    ("lounge of unknown programme", lambda d: d["lounges"][0]["programme_ids"].append("ghost-club"), "rule 2: lounge"),
    ("card programme of unknown product", _set(lambda d: d["card_programmes"][0], "product_id", "ghost-card"), "rule 2: card programme names unknown product"),
    ("card programme of unknown programme", _set(lambda d: d["card_programmes"][0], "programme_id", "ghost-club"), "rule 2: card programme names unknown programme"),
    ("series mixes products", _set(lambda d: _rule(d, DOM2), "product_id", "lsb-harbor-credit"), "rule 3: series"),
    ("series mixes types", _set(lambda d: _rule(d, DOM2), "benefit_type", "international_airport_lounge"), "rule 3: series"),
    ("debit rule on statement cycle", _set(lambda d: _rule(d, DEBIT_LOUNGE), "period", "statement_cycle"), "rule 5"),
    ("category both allowed and excluded", lambda d: _rule(d, DOM1)["eligible_categories"].append("fuel"), "rule 6"),
    ("UPI on a Visa card", _set(lambda d: _product(d, "nwb-aurora-credit"), "upi_capable", True), "rule 7"),
    ("UPI on a RuPay debit card", lambda d: _product(d, "nwb-pulse-upi-credit").__setitem__("kind", "debit"), "rule 7"),
    ("airport lounge without zone", lambda d: d["lounges"][0].__setitem__("zone", None), "rule 8"),
    ("previous version higher", lambda d: d.__setitem__("previous_version", d["snapshot_version"] + 1), "rule 10"),
]  # fmt: skip


def test_sample_is_clean(doc) -> None:
    assert crossref_problems(doc) == []


@pytest.mark.parametrize(("name", "mutate", "expected"), MUTATIONS, ids=[m[0] for m in MUTATIONS])
def test_each_rule_is_enforced(doc, name, mutate, expected) -> None:
    mutate(doc)
    problems = crossref_problems(doc)
    assert any(expected in p for p in problems), (name, problems)


# ---------------------------------------------------------------------------
# Rules 3 and 4 use inclusive dates: touching ranges overlap by one day
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("v1_to", "v2_from", "overlap"),
    [
        ("2026-12-31", "2027-01-01", False),  # the sample: back to back
        ("2027-01-01", "2027-01-01", True),  # shares New Year's Day
        ("2028-02-28", "2028-02-29", False),  # leap day starts the next version
        ("2028-02-29", "2028-02-29", True),
        ("2028-02-29", "2028-03-01", False),
        ("2027-02-28", "2027-03-01", False),
        ("2027-03-01", "2027-02-28", True),  # v2 starts before v1 ends
        (None, "2030-01-01", True),  # an open-ended v1 overlaps any later version
    ],
)
def test_series_versions_overlap_on_inclusive_dates(doc, v1_to, v2_from, overlap) -> None:
    _rule(doc, DOM1)["effective_to"] = v1_to
    _rule(doc, DOM2)["effective_from"] = v2_from
    problems = [p for p in crossref_problems(doc) if p.startswith("rule 3")]
    assert bool(problems) is overlap, problems


@pytest.mark.parametrize(
    ("first_to", "second_from", "overlap"),
    [
        ("2026-12-31", "2027-01-01", False),
        ("2027-01-01", "2027-01-01", True),
        ("2028-02-29", "2028-03-01", False),
    ],
)
def test_two_quota_series_for_one_benefit_must_not_overlap(doc, first_to, second_from, overlap):
    """Rule 4: two different series granting the same lounge quota on one product."""
    second = copy.deepcopy(_rule(doc, DOM2))
    second.update(
        id="nwb-aurora-credit.dom-lounge-alt.v1", series="nwb-aurora-credit.dom-lounge-alt"
    )
    second["effective_from"] = second_from
    doc["benefit_rules"] = [r for r in doc["benefit_rules"] if r["id"] != DOM2]
    _rule(doc, DOM1)["effective_to"] = first_to
    doc["benefit_rules"].append(second)
    problems = [p for p in crossref_problems(doc) if p.startswith("rule 4")]
    assert bool(problems) is overlap, problems


def test_card_programme_naming_another_products_series(doc) -> None:
    doc["card_programmes"][0]["rule_series"] = "lsb-harbor-credit.intl-lounge"
    assert any(p.startswith("rule 9") for p in crossref_problems(doc))
    with pytest.raises(SnapshotInvalid):
        validate_snapshot(doc)


@pytest.mark.parametrize("prev", [None, 0, 127])
def test_previous_version_lower_or_absent_is_fine(doc, prev) -> None:
    doc["previous_version"] = prev
    assert not [p for p in crossref_problems(doc) if p.startswith("rule 10")]


def test_schema_problems_take_precedence_and_are_all_listed(doc) -> None:
    doc["products"][0]["fees"]["annual_paise"] = -1
    doc["products"][1]["fees"]["joining_paise"] = 1.5
    with pytest.raises(SnapshotInvalid) as e:
        validate_snapshot(doc)
    text = str(e.value)
    assert "products/0/fees/annual_paise" in text and "products/1/fees/joining_paise" in text
