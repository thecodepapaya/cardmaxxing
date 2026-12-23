"""Signing and validation against the shared fixtures in docs/specs/fixtures/catalog."""

from __future__ import annotations

import base64
import copy
import json
from pathlib import Path

import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

from scraper.publish import envelope, sign_snapshot, verify_snapshot
from scraper.publish.signing import public_key_from_b64
from scraper.publish.validate import (
    SnapshotInvalid,
    catalog_schema,
    crossref_problems,
    validate_snapshot,
)

FIXTURES = Path(__file__).resolve().parents[3] / "docs" / "specs" / "fixtures" / "catalog"


@pytest.fixture(scope="module")
def key() -> dict[str, str]:
    return json.loads((FIXTURES / "test-signing-key.json").read_text())


@pytest.fixture(scope="module")
def sample() -> bytes:
    return (FIXTURES / "sample-snapshot.json").read_bytes()


@pytest.fixture(scope="module")
def sample_env() -> dict:
    return json.loads((FIXTURES / "sample-snapshot.sig.json").read_text())


def test_signing_reproduces_the_fixture_signature(key, sample, sample_env) -> None:
    private = Ed25519PrivateKey.from_private_bytes(base64.b64decode(key["private_seed_base64"]))
    signed = sign_snapshot(sample, private)
    env = envelope(version=128, key_id=key["key_id"], signed=signed)
    assert env == sample_env


def test_fixture_verifies_and_tampered_copy_does_not(key, sample, sample_env) -> None:
    public = public_key_from_b64(key["public_key_base64"])
    assert verify_snapshot(sample, sample_env, public, key["key_id"])
    tampered = (FIXTURES / "sample-snapshot.tampered.json").read_bytes()
    assert len(tampered) == len(sample)
    assert not verify_snapshot(tampered, sample_env, public, key["key_id"])
    # A forged envelope with the right hash still fails on the signature.
    import hashlib

    forged = dict(sample_env, sha256=hashlib.sha256(tampered).hexdigest())
    assert not verify_snapshot(tampered, forged, public, key["key_id"])


def test_verification_rejects_wrong_key_id_size_and_algorithm(key, sample, sample_env) -> None:
    public = public_key_from_b64(key["public_key_base64"])
    assert not verify_snapshot(sample, sample_env, public, "prod-2027-01")
    assert not verify_snapshot(sample, dict(sample_env, size_bytes=1), public, key["key_id"])
    assert not verify_snapshot(sample, dict(sample_env, algorithm="ed25519"), public, key["key_id"])
    other = Ed25519PrivateKey.generate().public_key()
    assert not verify_snapshot(sample, sample_env, other, key["key_id"])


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
