"""The contract of the released app, v0.1.0, as the snapshot build enforces it (P39).

``scraper.publish.released`` restates what the app on phones accepts, from its code and
not from the schema file. These tests hold the three things together: the schema file
is the one v0.1.0 shipped with, the shared fixtures pass, and each thing the app is
known to reject is rejected here too. Rejections marked "real" were confirmed against
the app's own ``SignedSnapshotVerifier`` built from the ``v0.1.0`` tag.
"""

from __future__ import annotations

import copy
import hashlib
import json
from collections.abc import Callable
from pathlib import Path

import pytest

from scraper.publish.released import ENUMS, SHAPES, released_app_problems
from scraper.publish.snapshot import SnapshotInvalid
from scraper.publish.validate import catalog_schema, schema_problems, validate_snapshot

SPECS = Path(__file__).resolve().parents[3] / "docs" / "specs"
FIXTURES = SPECS / "fixtures" / "catalog"
PACKAGED = Path(__file__).resolve().parents[2] / "scraper" / "publish" / "catalog.schema.json"
# sha256 of docs/specs/catalog.schema.json at tag v0.1.0. It changes only together with
# a decision to stop serving the released app (catalog-schema.md section 5, Q25).
RELEASED_SCHEMA_SHA256 = "239c35beb2359cfc6f864a23d07c407bac4894f78005bdc1b70a5cf9f58731fe"


def load(name: str) -> dict:
    return json.loads((FIXTURES / name).read_text())


@pytest.fixture
def doc() -> dict:
    return load("known-product-snapshot.json")


def test_schema_is_the_one_the_released_app_was_built_against() -> None:
    for path in (SPECS / "catalog.schema.json", PACKAGED):
        assert hashlib.sha256(path.read_bytes()).hexdigest() == RELEASED_SCHEMA_SHA256, path


@pytest.mark.parametrize("name", ["sample-snapshot.json", "known-product-snapshot.json"])
def test_shared_fixtures_are_readable_by_the_released_app(name: str) -> None:
    assert released_app_problems(load(name)) == []
    validate_snapshot(load(name))


def test_enums_and_properties_are_exactly_the_schema_s() -> None:
    """The two statements of the contract agree, so neither drifts alone."""
    defs = catalog_schema()["$defs"]
    assert set(SHAPES["snapshot"]) == set(catalog_schema()["properties"])
    for shape in ("citation", "issuer", "product", "benefit_rule", "lounge_programme", "lounge",
                  "card_programme", "sender", "changelog_entry", "spend_category"):  # fmt: skip
        props = defs[shape]["properties"]
        assert set(SHAPES[shape]) == set(props), shape
        required = {name for name, (_, needed) in SHAPES[shape].items() if needed}
        assert required == set(defs[shape]["required"]), shape
    pairs = {
        "network": defs["product"]["properties"]["network"],
        "product_kind": defs["product"]["properties"]["kind"],
        "product_status": defs["product"]["properties"]["status"],
        "benefit_type": defs["benefit_type"],
        "period": defs["period_type"],
        "delivery": defs["delivery"],
        "operator": defs["lounge_programme"]["properties"]["operator"],
        "sender_kind": defs["sender"]["properties"]["kind"],
        "change_op": defs["changelog_entry"]["properties"]["op"],
        "change_entity": defs["changelog_entry"]["properties"]["entity"],
        "change_reason": defs["changelog_entry"]["properties"]["reason"],
    }
    for name, node in pairs.items():
        assert set(node["enum"]) == ENUMS[name], name


def _product(d: dict) -> dict:
    return next(p for p in d["products"] if p["id"] == "nwb-zenith-credit")


def _set(path: Callable[[dict], dict], key: str, value: object) -> Callable[[dict], None]:
    def mutate(d: dict) -> None:
        path(d)[key] = value

    return mutate


def _cut(path: Callable[[dict], dict], key: str) -> Callable[[dict], None]:
    def mutate(d: dict) -> None:
        del path(d)[key]

    return mutate


MUTATIONS: list[tuple[str, Callable[[dict], None], str]] = [
    # (what, mutation, text expected in the problem)
    ("null network (real)", _set(_product, "network", None), "network"),
    ("unknown network (real)", _set(_product, "network", "unknown"), "network"),
    ("new product property (real)", _set(_product, "lifecycle", "listed"), "lifecycle"),
    ("new top-level property", _set(lambda d: d, "candidates", []), "candidates"),
    ("null kind", _set(_product, "kind", None), "kind"),
    ("new status value", _set(_product, "status", "candidate"), "status"),
    ("product without citations", _set(_product, "citations", []), "no citations"),
    ("issuer without citations", _set(lambda d: d["issuers"][0], "citations", []), "no citations"),
    ("missing nullable co_brand", _cut(_product, "co_brand"), "co_brand"),
    ("empty alias", _set(_product, "aliases", [""]), "alias"),
    ("short_name too long", _set(_product, "short_name", "x" * 41), "short_name"),
    ("issuer short_name too long", _set(lambda d: d["issuers"][0], "short_name", "x" * 25),
     "short_name"),
    ("upi on a mastercard card", _set(_product, "upi_capable", True), "upi_capable"),
    ("tier 4 citation", _set(lambda d: _product(d)["citations"][0], "tier", 4), "tier 4"),
    ("quote over 1000 code points",
     _set(lambda d: _product(d)["citations"][0], "quote", "q" * 1001), "quote"),
    ("schema_version 2", _set(lambda d: d, "schema_version", 2), "schema_version"),
    ("sender with no issuer (real)", _set(lambda d: d["senders"][0], "issuer_id", None),
     "issuer_id"),
    ("sender status property", _set(lambda d: d["senders"][0], "status", "unverified"), "status"),
    ("sender of a bank not in the snapshot", _set(lambda d: d["senders"][0], "issuer_id", "lks"),
     "unknown issuer"),
    ("sender key with a hyphen", _set(lambda d: d["senders"][0], "key", "AD-NWBANK"), "sender key"),
    ("product of a bank not in the snapshot", _set(_product, "issuer_id", "lks"), "unknown issuer"),
    ("new changelog op", _set(lambda d: d["changelog"][0], "op", "discover"), "op"),
    ("new changelog entity", _set(lambda d: d["changelog"][0], "entity", "candidate"), "entity"),
    ("new changelog reason", _set(lambda d: d["changelog"][0], "reason", "discovered"), "reason"),
    ("new benefit type", _set(lambda d: d["benefit_rules"][0], "benefit_type", "unknown"),
     "benefit_type"),
    ("rule of a product not in the snapshot",
     _set(lambda d: d["benefit_rules"][0], "product_id", "nwb-ember-credit"), "unknown product"),
    ("generated_at with an offset", _set(lambda d: d, "generated_at", "2026-12-23T03:00:00+05:30"),
     "generated_at"),
    ("duplicate sender",
     lambda d: d["senders"].append(dict(d["senders"][0])), "duplicate sender"),
]  # fmt: skip


@pytest.mark.parametrize(("what", "mutate", "expected"), MUTATIONS, ids=[m[0] for m in MUTATIONS])
def test_what_the_released_app_rejects_is_rejected(doc, what, mutate, expected) -> None:
    broken = copy.deepcopy(doc)
    mutate(broken)
    problems = released_app_problems(broken)
    assert problems and any(expected in p for p in problems), problems
    assert all(p.startswith("released app v0.1.0: ") for p in problems)
    with pytest.raises(SnapshotInvalid):
        validate_snapshot(broken)


def test_one_card_on_two_networks_is_two_products_the_app_accepts(doc) -> None:
    """P45: the variants of a card differ by id and network only."""
    product = doc["products"][0]
    other = "rupay" if product["network"] != "rupay" else "visa"
    doc["products"].append(
        {**copy.deepcopy(product), "id": f"{product['id']}-{other}", "network": other}
    )
    assert released_app_problems(doc) == []
    validate_snapshot(doc)


def test_more_of_the_existing_shapes_is_accepted(doc) -> None:
    """More issuers, products and senders in the shapes the app knows are safe."""
    cite = doc["issuers"][0]["citations"]
    for n in range(500):
        iid = f"bank{n}"
        doc["issuers"].append(
            {"id": iid, "name": f"Bank {n}", "short_name": f"Bank {n}",
             "typical_grace_days": None, "citations": cite}
        )  # fmt: skip
        doc["products"].append(dict(_product(doc), id=f"{iid}-plain-credit", issuer_id=iid))
        for suffix in ("BK", "OTP", "ALR"):
            doc["senders"].append(
                {"key": f"B{n}{suffix}", "issuer_id": iid, "kind": "transactional"}
            )
    assert released_app_problems(doc) == []
    assert schema_problems(doc) == []
    validate_snapshot(doc)


def test_the_build_refuses_a_document_even_if_the_schema_were_loosened(doc, monkeypatch) -> None:
    """The released rules do not read the schema file: widening it cannot let a
    snapshot the app rejects through the build."""
    from scraper.publish import validate

    monkeypatch.setattr(validate, "schema_problems", lambda _doc: [])
    _product(doc)["lifecycle"] = "listed"
    with pytest.raises(SnapshotInvalid, match=r"released app v0\.1\.0"):
        validate_snapshot(doc)
