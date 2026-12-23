"""Snapshot signature verification: every step of catalog-schema.md section 6 rejects
on its own, any single-byte change is caught, and malformed envelopes never raise."""

from __future__ import annotations

import base64
import hashlib
import json
import random
from pathlib import Path

import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

from scraper.publish import envelope, sign_snapshot, verify_snapshot
from scraper.publish.signing import public_key_from_b64

FIXTURES = Path(__file__).resolve().parents[3] / "docs" / "specs" / "fixtures" / "catalog"
KEY_ID = "unit-test-key"


@pytest.fixture(scope="module")
def private() -> Ed25519PrivateKey:
    # Deterministic, synthetic seed: never a real key.
    return Ed25519PrivateKey.from_private_bytes(bytes(range(32)))


@pytest.fixture(scope="module")
def content() -> bytes:
    return (FIXTURES / "sample-snapshot.json").read_bytes()


@pytest.fixture(scope="module")
def env(private, content) -> dict:
    return envelope(version=7, key_id=KEY_ID, signed=sign_snapshot(content, private))


def test_valid_envelope_verifies(private, content, env) -> None:
    assert verify_snapshot(content, env, private.public_key(), KEY_ID)


def test_envelope_shape(env, content) -> None:
    assert set(env) == {
        "format",
        "algorithm",
        "key_id",
        "snapshot_version",
        "size_bytes",
        "sha256",
        "signature",
    }
    assert env["size_bytes"] == len(content)
    assert env["sha256"] == hashlib.sha256(content).hexdigest()
    assert env["sha256"] == env["sha256"].lower() and len(env["sha256"]) == 64
    assert len(base64.b64decode(env["signature"], validate=True)) == 64
    assert json.loads(json.dumps(env)) == env  # plain JSON types only


def _b64(raw: bytes) -> str:
    return base64.b64encode(raw).decode()


@pytest.mark.parametrize(
    ("label", "change"),
    [
        ("step 1: format", {"format": 2}),
        ("step 1: format as string", {"format": "1"}),
        ("step 1: algorithm", {"algorithm": "ed25519"}),
        ("step 1: algorithm case", {"algorithm": "ED25519-SHA256"}),
        ("step 2: key id", {"key_id": "prod-2027-01"}),
        ("step 2: key id missing", {"key_id": None}),
        ("step 3: size one short", {"size_bytes": "SIZE-1"}),
        ("step 3: size as string", {"size_bytes": "SIZE-STR"}),
        ("step 4: hash upper case", {"sha256": "UPPER"}),
        ("step 4: hash of nothing", {"sha256": hashlib.sha256(b"").hexdigest()}),
        ("step 5: signature empty", {"signature": ""}),
        ("step 5: signature not base64", {"signature": "!!!not-base64!!!"}),
        ("step 5: signature url-safe alphabet", {"signature": "URLSAFE"}),
        ("step 5: signature truncated", {"signature": "TRUNC"}),
        ("step 5: signature zeroed", {"signature": _b64(bytes(64))}),
        ("step 5: signature over raw bytes, not digest", {"signature": "RAW"}),
        ("step 5: signature is a number", {"signature": 12345}),
    ],
)
def test_each_step_rejects(label, change, private, content, env) -> None:
    bad = dict(env)
    for k, v in change.items():
        if v == "SIZE-1":
            v = len(content) - 1
        elif v == "SIZE-STR":
            v = str(len(content))
        elif v == "UPPER":
            v = env["sha256"].upper()
        elif v == "URLSAFE":
            v = base64.urlsafe_b64encode(base64.b64decode(env["signature"])).decode()
            if v == env["signature"]:  # no '+' or '/' in this signature: force one
                v = v[:-3] + "-_="
        elif v == "TRUNC":
            v = _b64(base64.b64decode(env["signature"])[:63])
        elif v == "RAW":
            v = _b64(private.sign(content))
        bad[k] = v
    assert not verify_snapshot(content, bad, private.public_key(), KEY_ID), label


@pytest.mark.parametrize(
    "missing", ["format", "algorithm", "key_id", "size_bytes", "sha256", "signature"]
)
def test_missing_field_rejects_without_raising(missing, private, content, env) -> None:
    bad = {k: v for k, v in env.items() if k != missing}
    assert not verify_snapshot(content, bad, private.public_key(), KEY_ID)


def test_signature_from_another_key_rejects(content, env) -> None:
    other = Ed25519PrivateKey.from_private_bytes(bytes(range(1, 33)))
    assert not verify_snapshot(content, env, other.public_key(), KEY_ID)
    # and a fully consistent envelope made by the other key fails against ours
    forged = envelope(version=7, key_id=KEY_ID, signed=sign_snapshot(content, other))
    ours = Ed25519PrivateKey.from_private_bytes(bytes(range(32))).public_key()
    assert not verify_snapshot(content, forged, ours, KEY_ID)


def test_any_single_byte_change_is_caught(private, content, env) -> None:
    """Property: flipping one bit anywhere (seeded sample of positions) fails, even when
    the attacker also fixes up size_bytes and sha256 in the envelope."""
    rng = random.Random(20261223)
    positions = {0, len(content) - 1, *rng.sample(range(len(content)), 64)}
    public = private.public_key()
    for pos in positions:
        tampered = bytearray(content)
        tampered[pos] ^= 1 << rng.randrange(8)
        tampered = bytes(tampered)
        assert not verify_snapshot(tampered, env, public, KEY_ID), pos
        fixed = dict(env, sha256=hashlib.sha256(tampered).hexdigest())
        assert not verify_snapshot(tampered, fixed, public, KEY_ID), pos


def test_appended_or_truncated_bytes_are_caught(private, content, env) -> None:
    public = private.public_key()
    for changed in (content + b" ", content + b"\n", content[:-1], b"", b"\n" + content):
        assert not verify_snapshot(changed, env, public, KEY_ID)
        fixed = dict(env, size_bytes=len(changed), sha256=hashlib.sha256(changed).hexdigest())
        assert not verify_snapshot(changed, fixed, public, KEY_ID)


def test_sign_verify_round_trip_on_varied_content(private) -> None:
    rng = random.Random(7)
    public = private.public_key()
    for size in (0, 1, 31, 32, 33, 64, 1000, 65536):
        data = rng.randbytes(size)
        signed = sign_snapshot(data, private)
        env = envelope(version=size + 1, key_id=KEY_ID, signed=signed)
        assert signed.size_bytes == size
        assert verify_snapshot(data, env, public, KEY_ID)


def test_signing_is_deterministic(private, content) -> None:
    # Ed25519 is deterministic (RFC 8032): same key, same bytes, same signature.
    assert sign_snapshot(content, private) == sign_snapshot(content, private)


@pytest.mark.parametrize(
    "value",
    [
        "",
        "not base64!",
        _b64(bytes(31)),
        _b64(bytes(33)),
        _b64(bytes(64)),
        base64.urlsafe_b64encode(b"\xfb" * 32).decode(),  # url-safe alphabet is not standard
    ],
)
def test_public_key_from_b64_rejects_malformed(value) -> None:
    with pytest.raises(ValueError):
        public_key_from_b64(value)


def test_public_key_from_b64_round_trip(private) -> None:
    from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

    raw = private.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)
    assert public_key_from_b64(_b64(raw)).public_bytes(Encoding.Raw, PublicFormat.Raw) == raw
