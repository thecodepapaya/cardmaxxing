"""Migration 0011: discovered cards confirmed before P63 wait again, and the next
snapshot, which leaves them out, is valid."""

from __future__ import annotations

import json
from datetime import date, timedelta

from scraper.publish import build_snapshot, publish
from scraper.publish.validate import validate_snapshot
from scraper.reconcile import reconcile
from tests.conftest import MIGRATIONS_DIR

NIGHTS = [date(2026, 12, 23), date(2026, 12, 24), date(2026, 12, 25), date(2026, 12, 26)]
TYPED = "hsbc-advance-debit"  # an id of seed 0120
FOUND = ["mrd-compass-debit", "nwb-zenith-credit"]


def _reset(known) -> None:
    sql = (MIGRATIONS_DIR / "0011_reset_confirmed_cards.sql").read_text(encoding="utf-8")
    known.conn.execute(sql)
    known.conn.commit()


def _snapshot(known, signing_key, n: int) -> dict | None:
    run = known.next_run(NIGHTS[n])
    reconcile(known.conn, run)
    publish(known.conn, run, now=known_time(n))
    result = build_snapshot(
        known.conn, run, signing_key=signing_key, now=known_time(n), key_id="test-2026-01"
    )
    if result is None:
        return None
    row = known.one("SELECT content FROM catalog_snapshots WHERE version = %s", (result.version,))
    doc = json.loads(bytes(row["content"]))
    validate_snapshot(doc)
    return doc


def known_time(n: int):
    from tests.publish.test_known_by_name import NOW1

    return NOW1 + timedelta(days=n)


def _products(doc: dict) -> list[str]:
    return sorted(p["id"] for p in doc["products"])


def _cards(known) -> dict[str, str]:
    return {r["id"]: r["lifecycle"] for r in known.rows("SELECT id, lifecycle FROM card_products")}


def test_reset_takes_discovered_cards_out_and_confirming_brings_them_back(known, signing_key):
    # A card typed into the seed that has an identity fact, from a rename.
    known.conn.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network)"
        " VALUES (%s, 'nwb', 'Northwind Typed Debit Card', 'Typed', 'debit', 'visa')",
        (TYPED,),
    )
    value = {"issuer_id": "nwb", "name": "Northwind Typed Debit Card", "kind": "debit",
             "network": "visa", "product_url": None}  # fmt: skip
    known._identity(TYPED, "card_product", TYPED, value, "Northwind Typed Debit Card")
    reconcile(known.conn, known.run)
    known.decide(TYPED)
    # A benefit of a discovered card: it stays published and comes back with the card.
    rule = known.one("SELECT value FROM extracted_facts WHERE id = %s", (known.facts["rule"],))
    known._fact(
        "zenith-rule", "benefit_rule", "nwb-zenith-credit.dining-cashback", "rule",
        dict(rule["value"], product_id="nwb-zenith-credit"), "5% cashback on dining with Zenith",
    )  # fmt: skip
    known.night_one()
    first = _snapshot(known, signing_key, 0)
    assert _products(first) == sorted(["nwb-aurora-credit", TYPED, *FOUND])
    # Confirmed, not published yet.
    known.decide("nwb-ember-credit")
    before = _cards(known)

    _reset(known)
    after = _cards(known)
    assert {i for i in after if after[i] != before[i]} == set(FOUND)
    assert all(after[i] == "candidate" for i in (*FOUND, "nwb-ember-credit"))
    assert after["nwb-relic-credit"] == "rejected"  # a refusal is not a confirmation
    facts = {
        r["entity_id"]: r
        for r in known.rows("SELECT * FROM extracted_facts WHERE field = 'identity'")
    }
    for card in (*FOUND, "nwb-ember-credit"):
        f = facts[card]
        assert f["status"] in ("staging", "conflict") and f["review_decision"] is None
        assert (f["published_at"], f["effective_from"], f["effective_to"]) == (None, None, None)
    for kept in (TYPED, "nwb", "tdw", "mrd"):
        assert facts[kept]["status"] == "published"
    ledger = known.rows(
        "SELECT entity_id, old_value, new_value FROM change_ledger"
        " WHERE reason = 'owner_review' AND change_kind = 'owner_cleared' ORDER BY entity_id"
    )
    # Quartz was approved with no network, so publish had held it.
    assert set(FOUND) < {r["entity_id"] for r in ledger}
    assert TYPED not in {r["entity_id"] for r in ledger}
    zenith = next(r for r in ledger if r["entity_id"] == "nwb-zenith-credit")
    assert zenith["old_value"]["lifecycle"] == "listed"
    assert zenith["new_value"]["lifecycle"] == "candidate"
    _reset(known)  # nothing is left to reset
    assert len(
        known.rows("SELECT 1 FROM change_ledger WHERE change_kind = 'owner_cleared'")
    ) == len(ledger)

    second = _snapshot(known, signing_key, 1)
    assert _products(second) == sorted(["nwb-aurora-credit", TYPED])
    assert not [r for r in second["benefit_rules"] if r["product_id"] in FOUND]
    # A bank keeps its place, and its senders, without a card.
    assert {i["id"] for i in second["issuers"]} == {i["id"] for i in first["issuers"]}
    gone = {e["id"]: e for e in second["changelog"] if e["entity"] == "product"}
    assert {i: e["op"] for i, e in gone.items()} == dict.fromkeys(FOUND, "remove")
    assert gone["nwb-zenith-credit"]["reason"] == "review_approved"

    # They wait for the owner, are not published by themselves, and come back whole.
    assert _snapshot(known, signing_key, 2) is None
    for card in FOUND:
        known.decide(card)
    third = _snapshot(known, signing_key, 3)
    assert _products(third) == _products(first)
    assert [r["product_id"] for r in third["benefit_rules"]] == [
        r["product_id"] for r in first["benefit_rules"]
    ]
