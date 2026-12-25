"""Canonical JSON, the manifest and the signed file, against the golden pack in
docs/specs/fixtures/pack (its README lists what a reader and a writer must do)."""

from __future__ import annotations

import base64
import hashlib
import json
from datetime import UTC, datetime, timedelta, timezone
from pathlib import Path

import pytest

from scraper.pack import (
    PARTS,
    PackError,
    build_manifest,
    canonical,
    check_pack,
    check_parts,
    sign,
    verify,
)
from scraper.pack.canonical import load

REPO = Path(__file__).resolve().parents[3]
FIXTURE = REPO / "docs" / "specs" / "fixtures" / "pack"
TEST_KEY = json.loads(
    (REPO / "docs/specs/fixtures/catalog/test-signing-key.json").read_text("utf-8")
)
KEYS = {TEST_KEY["key_id"]: TEST_KEY["public_key_base64"]}
CREATED = "2026-12-25T21:40:05Z"


def private_key():
    from scraper.core.keys import private_key_from_seed_b64

    return private_key_from_seed_b64(TEST_KEY["private_seed_base64"])


def fixture_parts() -> dict[str, bytes]:
    return {name: (FIXTURE / "parts" / file).read_bytes() for name, (file, _, _) in PARTS.items()}


def fixture_signed() -> bytes:
    return (FIXTURE / "pack.json").read_bytes()


def refused(reason: str):
    return pytest.raises(PackError, match=f"^{reason}:")


def signed_over(manifest: dict) -> bytes:
    return sign(canonical(manifest), private_key(), TEST_KEY["key_id"])


def nested(depth: int) -> list:
    value: list = []
    for _ in range(depth - 1):
        value = [value]
    return value


# ---- canonical JSON


def test_canonical_bytes():
    got = canonical({"b": [1, True, None, "é\u2028\x7f"], "a": '"\\\b\t\n\f\r\x01\x1f'})
    assert got == (
        b'{"a":"\\"\\\\\\b\\t\\n\\f\\r\\u0001\\u001f","b":[1,true,null,"'
        + "é\u2028\x7f".encode()
        + b'"]}'
    )
    assert canonical(2**53 - 1) == b"9007199254740991"
    assert (
        canonical({"b": 1, "B": 2, "": 3, "a_": 4, "aa": 5}) == b'{"":3,"B":2,"a_":4,"aa":5,"b":1}'
    )
    assert canonical(nested(32)) == b"[" * 32 + b"]" * 32


@pytest.mark.parametrize(
    "value",
    [
        1.0,
        float("nan"),
        2**53,
        -(2**53),
        {"é": 1},
        {1: 1},
        "\ud800",
        {"a": b"x"},
        [{1, 2}],
        nested(33),
    ],
)
def test_canonical_refuses(value):
    with pytest.raises(PackError):
        canonical(value)


@pytest.mark.parametrize(
    "data",
    [b"\xef\xbb\xbf{}", b'{"a":1,"a":2}', b"[1.5]", b"[1e3]", b"[NaN]", b'"\xff"', b"{}x"],
)
def test_strict_parse_refuses(data):
    with refused("not_json"):
        load(data)


@pytest.mark.parametrize(
    "data", [b'["\\ud800"]', b'{"\\u00e9":1}', b"[9007199254740992]", b"[" * 5000 + b"]" * 5000]
)
def test_strict_parse_refuses_what_canonical_json_cannot_hold(data):
    with refused("not_canonical_value"):
        load(data)


# ---- the golden pack: writer


def test_writer_reproduces_the_golden_pack_byte_for_byte():
    parts = fixture_parts()
    check_pack(parts)
    manifest = build_manifest(parts, CREATED, None)
    assert manifest == (REPO / "docs/specs/data-pack/example-manifest.json").read_bytes()
    assert sign(manifest, private_key(), "test-2026-01") == fixture_signed()


def test_generated_fixture_parts_are_canonical():
    for name in ("bank_senders", "catalog", "lounges", "templates"):
        content = fixture_parts()[name]
        assert canonical(load(content)) == content, name


def test_version_goes_up():
    parts = fixture_parts()
    seconds = 1798234805

    def version(previous, created=CREATED):
        return json.loads(build_manifest(parts, created, previous))["version"]

    assert version(None) == seconds
    assert version(5) == seconds
    assert version(seconds) == seconds + 1
    assert version(seconds + 100) == seconds + 101
    ist = datetime(2026, 12, 26, 3, 10, 5, 999999, tzinfo=timezone(timedelta(hours=5, minutes=30)))
    assert version(None, ist) == seconds
    assert version(None, ist.astimezone(UTC)) == seconds
    with refused("manifest"):
        build_manifest(parts, datetime(2026, 12, 25), None)
    with refused("manifest"):
        build_manifest(parts, "2026-12-25T21:40:05+00:00", None)


def test_writer_enforces_names_and_limits():
    parts = fixture_parts()
    with refused("missing_part"):
        build_manifest({k: v for k, v in parts.items() if k != "mcc"}, CREATED, None)
    with refused("part"):
        build_manifest({**parts, "other": b"{}"}, CREATED, None)
    for name, (_, _, limit) in PARTS.items():
        with refused("too_large"):
            build_manifest({**parts, name: b" " * (limit + 1)}, CREATED, None)


# ---- the golden pack: reader


def test_reader_accepts_the_golden_pack():
    manifest = verify(fixture_signed(), KEYS)
    assert manifest["version"] == 1798234805
    check_parts(manifest, fixture_parts())


def test_reader_refuses_another_key_and_the_tampered_copy():
    other = base64.b64encode(bytes(range(32))).decode()
    with refused("key_id"):
        verify(fixture_signed(), {"prod-2027-01": KEYS["test-2026-01"]})
    with refused("signature"):
        verify(fixture_signed(), {"test-2026-01": other})
    with refused("signature"):
        verify((FIXTURE / "pack.tampered.json").read_bytes(), KEYS)


@pytest.mark.parametrize("name", sorted(PARTS))
def test_reader_refuses_a_part_with_one_byte_changed_added_or_missing(name):
    manifest = verify(fixture_signed(), KEYS)
    parts = fixture_parts()
    good = parts[name]
    changed = good[:-1] + bytes([good[-1] ^ 1])
    for reason, content in (("sha256", changed), ("size", good + b"\n"), ("size", good[:-1])):
        with refused(reason):
            check_parts(manifest, {**parts, name: content})
    with refused("missing_part"):
        check_parts(manifest, {k: v for k, v in parts.items() if k != name})


def test_reader_ignores_what_it_does_not_know():
    manifest = verify(fixture_signed(), KEYS)
    extra = {"format": 1, "name": "news", "sha256": "0" * 64, "size": 1, "note": "x"}
    newer = {**manifest["parts"][1], "format": 2, "sha256": "1" * 64}
    manifest = {**manifest, "extra": "y", "parts": [*manifest["parts"], extra, newer]}
    got = verify(signed_over(manifest), KEYS)
    check_parts(got, fixture_parts())


def test_reader_refuses_a_manifest_it_cannot_use():
    manifest = verify(fixture_signed(), KEYS)
    parts = fixture_parts()
    only_newer = [{**e, "format": 2} if e["name"] == "mcc" else e for e in manifest["parts"]]
    with refused("missing_part"):
        check_parts(verify(signed_over({**manifest, "parts": only_newer}), KEYS), parts)
    with refused("manifest"):
        signed_over({**manifest, "parts": manifest["parts"] * 2})
    for bad in (
        {**manifest, "format": 2},
        {**manifest, "version": 0},
        {**manifest, "version": True},
    ):
        with refused("manifest"):
            signed_over(bad)
    huge = [
        {**e, "size": 9 * 1024 * 1024} if e["name"] == "catalog" else e for e in manifest["parts"]
    ]
    with refused("too_large"):
        check_parts({**manifest, "parts": huge}, parts)


def test_reader_checks_the_format_a_part_states():
    parts = fixture_parts()
    manifest = verify(fixture_signed(), KEYS)
    content = parts["mcc"].replace(b'"format": 1', b'"format": 2')
    entries = [
        {**e, "sha256": hashlib.sha256(content).hexdigest()} if e["name"] == "mcc" else e
        for e in manifest["parts"]
    ]
    with refused("part"):
        check_parts({**manifest, "parts": entries}, {**parts, "mcc": content})


def test_reader_refuses_a_bad_signed_file():
    doc = json.loads(fixture_signed())
    for reason, bad in (
        ("algorithm", {**doc, "algorithm": "none"}),
        ("signed_file", {**doc, "format": 2}),
        ("signed_file", {**doc, "extra": 1}),
        ("signature", {**doc, "signature": "!!"}),
        ("signature", {**doc, "signature": "é" * 88}),
        ("signature", {**doc, "signature": doc["signature"][4:]}),
        ("signed_file", {**doc, "manifest": json.loads(doc["manifest"])}),
        ("too_large", {**doc, "manifest": "x" * 70000}),
    ):
        with refused(reason):
            verify(canonical(bad), KEYS)


def test_every_altered_or_cut_signed_file_is_refused():
    signed = fixture_signed()
    for i in range(len(signed)):
        for bad in (signed[:i] + bytes([signed[i] ^ 1]) + signed[i + 1 :], signed[:i]):
            with pytest.raises(PackError):
                verify(bad, KEYS)
    with refused("not_json"):
        verify(b'{"manifest":' + b"[" * 60000, KEYS)


def test_only_a_canonical_manifest_and_a_good_key_id_are_signed():
    manifest = (REPO / "docs/specs/data-pack/example-manifest.json").read_bytes()
    with refused("manifest"):
        sign(manifest + b"\n", private_key(), "test-2026-01")
    with refused("key_id"):
        sign(manifest, private_key(), "test-2026-01\n")
