"""Every cross-reference rule of catalog-schema.md section 3 on its own, and the
inclusive date boundaries of rules 3 and 4 (month ends, leap days)."""

from __future__ import annotations

import copy
import json
from collections.abc import Callable
from pathlib import Path

import pytest

from scraper.publish.validate import (
    SnapshotInvalid,
    crossref_problems,
    schema_problems,
    validate_snapshot,
)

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


INTL = "lsb-harbor-credit.intl-lounge"
RAIL = "lsb-harbor-credit.rail-lounge"


def _link(d: dict, series: str) -> dict:
    return next(c for c in d["card_programmes"] if c["rule_series"] == series)


MUTATIONS: list[tuple[str, Callable[[dict], None], str]] = [
    ("duplicate issuer", lambda d: d["issuers"].append(copy.deepcopy(d["issuers"][0])), "rule 1: duplicate issuer"),
    ("duplicate rule id", lambda d: d["benefit_rules"].append(copy.deepcopy(d["benefit_rules"][2])), "rule 1: duplicate benefit rule"),
    ("duplicate sender", lambda d: d["senders"].append(copy.deepcopy(d["senders"][0])), "rule 1: duplicate sender"),
    ("sender of unknown issuer", lambda d: d["senders"][0].__setitem__("issuer_id", "ghost-bank"), "rule 2: sender"),
    ("rule of unknown product", _set(lambda d: _rule(d, HARBOR_CASHBACK), "product_id", "ghost-card"), "rule 2: rule"),
    ("rule names unknown category", lambda d: _rule(d, DOM1)["excluded_categories"].append("casino"), "unknown category casino"),
    ("card programme of unknown product", _set(lambda d: d["card_programmes"][0], "product_id", "ghost-card"), "rule 2: card programme names unknown product"),
    ("series mixes products", _set(lambda d: _rule(d, DOM2), "product_id", "lsb-harbor-credit"), "rule 3: series"),
    ("series mixes types", _set(lambda d: _rule(d, DOM2), "benefit_type", "international_airport_lounge"), "rule 3: series"),
    ("debit rule on statement cycle", _set(lambda d: _rule(d, DEBIT_LOUNGE), "period", "statement_cycle"), "rule 5"),
    ("category both allowed and excluded", lambda d: _rule(d, DOM1)["eligible_categories"].append("fuel"), "rule 6"),
    ("UPI on a Visa card", _set(lambda d: _product(d, "nwb-aurora-credit"), "upi_capable", True), "rule 7"),
    ("UPI on a RuPay debit card", lambda d: _product(d, "nwb-pulse-upi-credit").__setitem__("kind", "debit"), "rule 7"),
    ("link of a rule that is no lounge rule", _set(lambda d: _link(d, INTL), "rule_series", "lsb-harbor-credit.travel-cashback"), "not a lounge benefit"),
    ("international visits that do not say where", lambda d: _link(d, INTL).pop("zones"), "rule 9: card programme lsb-harbor-credit/mastercard-lounges/lsb-harbor-credit.intl-lounge: where"),
    ("zones on a railway link", _set(lambda d: _link(d, RAIL), "zones", ["domestic"]), "a railway rule has no zones"),
    ("zones out of order", _set(lambda d: _link(d, INTL), "zones", ["international", "abroad"]), "zones is not ascending"),
    ("exceptions out of order", _set(lambda d: _link(d, INTL), "except", ["b", "a"]), "except is not ascending"),
    ("one link twice", lambda d: d["card_programmes"].append(copy.deepcopy(_link(d, INTL))), "rule 11"),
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


def _second_rule(doc: dict, **changes) -> list[str]:
    """The problems of rule 4 when a card has another rule beside its first lounge rule."""
    rule = copy.deepcopy(_rule(doc, DOM2))
    rule.update(id="nwb-aurora-credit.more.v1", series="nwb-aurora-credit.more", **changes)
    doc["benefit_rules"].append(rule)
    return [p for p in crossref_problems(doc) if p.startswith("rule 4")]


@pytest.mark.parametrize(
    ("changes", "clash"),
    [
        ({"benefit_type": "airport_lounge"}, True),
        ({"quota": None, "unlimited": True}, True),
        ({"benefit_type": "international_airport_lounge"}, False),
        ({"benefit_type": "lounge_guest_visit"}, False),
        ({"benefit_type": "railway_lounge"}, False),
    ],
)
def test_one_count_for_each_lounge_type(doc, changes, clash) -> None:
    assert bool(_second_rule(doc, **changes)) is clash


def test_other_types_may_have_several_counts(doc) -> None:
    _rule(doc, DOM1)["benefit_type"] = _rule(doc, DOM2)["benefit_type"] = "golf_round"
    assert _second_rule(doc, benefit_type="golf_round") == []


def test_one_list_can_take_two_rules_and_one_rule_two_periods(doc) -> None:
    """Rule 11: the key is the card, the list and the rule, once on a day."""
    rail = _link(doc, RAIL)
    rail.update(programme_id="mastercard-lounges")
    ended = copy.deepcopy(_link(doc, INTL))
    ended.update(effective_from="2025-01-01", effective_to="2025-12-31")
    doc["card_programmes"].append(ended)
    assert crossref_problems(doc) == []
    ended["effective_to"] = "2026-01-01"
    assert [p[:7] for p in crossref_problems(doc)] == ["rule 11"]


SCHEMA_CASES: dict[str, tuple[dict, bool]] = {
    "golf with a count": ({"benefit_type": "golf_round"}, True),
    "golf with no count": ({"benefit_type": "golf_round", "quota": None}, False),
    "golf that earns": (
        {
            "benefit_type": "golf_round",
            "spend_gate": None,
            "earn": {"unit": "paise", "rate_bp": 100},
        },
        False,
    ),
    "unlimited with a count": ({"unlimited": True}, False),
    "unlimited, no period": (
        {"unlimited": True, "quota": None, "period": None, "spend_gate": None},
        True,
    ),
    "unlimited, no period, a gate on a period": (
        {"unlimited": True, "quota": None, "period": None},
        False,
    ),
    "unlimited, no period, a gate on months": (
        {
            "unlimited": True,
            "quota": None,
            "period": None,
            "spend_gate": {"threshold_paise": 1, "measured_over": "previous_months", "months": 3},
        },
        True,
    ),
    "unlimited said to be false": ({"unlimited": False}, False),
    "a count with no period": ({"period": None, "spend_gate": None}, False),
    "months without previous_months": (
        {"spend_gate": {"threshold_paise": 1, "measured_over": "previous_period", "months": 3}},
        False,
    ),
    "previous_months without months": (
        {"spend_gate": {"threshold_paise": 1, "measured_over": "previous_months"}},
        False,
    ),
    "13 months": (
        {"spend_gate": {"threshold_paise": 1, "measured_over": "previous_months", "months": 13}},
        False,
    ),
    "2 a quarter within a year": (
        {"period": "calendar_year", "quota_limit": {"quota": 2, "period": "calendar_quarter"}},
        True,
    ),
    "a limit as long as the period": (
        {"period": "calendar_quarter", "quota_limit": {"quota": 1, "period": "calendar_quarter"}},
        False,
    ),
    "concierge described": (
        {"benefit_type": "concierge", "quota": None, "reward_description": "Help at any hour"},
        True,
    ),
    "concierge with nothing said": (
        {"benefit_type": "concierge", "quota": None, "reward_description": " "},
        False,
    ),
    "insurance with a count": (
        {"benefit_type": "insurance_cover", "reward_description": "Accident cover"},
        False,
    ),
    "a film offer with a count": ({"benefit_type": "movie_offer"}, True),
    "a film offer with no count and no words": (
        {"benefit_type": "movie_offer", "quota": None, "reward_description": None},
        False,
    ),
    "foreign spends": ({"spend_region": "foreign"}, True),
    "a region nobody knows": ({"spend_region": "europe"}, False),
    "a note": ({"note": "x" * 200}, True),
    "a long note": ({"note": "x" * 201}, False),
    "a membership card": ({"delivery": "membership_card"}, True),
}


@pytest.mark.parametrize("case", SCHEMA_CASES)
def test_the_shapes_the_schema_allows(doc, case) -> None:
    changes, good = SCHEMA_CASES[case]
    _rule(doc, DOM2).update(changes)
    assert (schema_problems(doc) == []) is good, schema_problems(doc)


@pytest.mark.parametrize(
    ("changes", "good"),
    [
        (
            {"zones": ["abroad", "domestic", "international"], "except": ["del-t3-cedar-lounge"]},
            True,
        ),
        ({"zones": []}, False),
        ({"zones": ["both"]}, False),
        ({"except": []}, False),
    ],
)
def test_the_link_the_schema_allows(doc, changes, good) -> None:
    _link(doc, INTL).update(changes)
    assert (schema_problems(doc) == []) is good


@pytest.mark.parametrize("key", ["datasets", "lounge_programmes", "lounges"])
def test_lounges_are_no_longer_in_the_catalog(doc, key) -> None:
    doc[key] = [] if key != "datasets" else {}
    assert schema_problems(doc)


def test_forex_markup(doc) -> None:
    doc["products"][0]["forex_markup_bp"] = 200
    assert schema_problems(doc) == []
    doc["products"][0]["forex_markup_bp"] = 1001
    assert schema_problems(doc)
