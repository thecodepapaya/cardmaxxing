"""Validation against the shared fixtures in docs/specs/fixtures/catalog."""

from __future__ import annotations

import copy
import json
from pathlib import Path

import pytest

from scraper.publish.validate import (
    SnapshotInvalid,
    catalog_schema,
    crossref_problems,
    validate_snapshot,
)

FIXTURES = Path(__file__).resolve().parents[3] / "docs" / "specs" / "fixtures" / "catalog"


@pytest.fixture(scope="module")
def sample() -> bytes:
    return (FIXTURES / "sample-snapshot.json").read_bytes()


def test_packaged_schema_matches_the_spec() -> None:
    spec = json.loads((FIXTURES.parent.parent / "catalog.schema.json").read_text())
    assert catalog_schema() == spec


def test_sample_snapshot_passes_schema_and_cross_reference_rules(sample) -> None:
    validate_snapshot(json.loads(sample))


@pytest.mark.parametrize(
    ("mutate", "rule"),
    [
        (lambda d: d["products"].append(copy.deepcopy(d["products"][0])), "rule 1"),
        (lambda d: d["products"][0].__setitem__("issuer_id", "nobody"), "rule 2"),
        (lambda d: d["benefit_rules"][0].__setitem__("effective_to", None), "rule 3"),
        (lambda d: d["lounges"][0].__setitem__("zone", None), "rule 8"),
        (
            lambda d: d["card_programmes"][0].__setitem__(
                "rule_series", d["benefit_rules"][-1]["series"]
            ),
            "rule 9",
        ),
        (lambda d: d.__setitem__("previous_version", d["snapshot_version"]), "rule 10"),
    ],
)
def test_cross_reference_violations_are_reported(sample, mutate, rule) -> None:
    doc = json.loads(sample)
    mutate(doc)
    problems = crossref_problems(doc)
    assert any(p.startswith(rule) for p in problems), problems
    with pytest.raises(SnapshotInvalid):
        validate_snapshot(doc)


def test_schema_violation_is_reported(sample) -> None:
    doc = json.loads(sample)
    doc["benefit_rules"][0]["quota"] = None  # lounge rules need a quota
    with pytest.raises(SnapshotInvalid, match="schema"):
        validate_snapshot(doc)
