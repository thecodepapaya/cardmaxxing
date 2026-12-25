"""Snapshot build, versioning, changelog, unchanged nights and rollback against Postgres."""

from __future__ import annotations

import hashlib
import json
from datetime import UTC, date, datetime, timedelta

import pytest

from scraper.publish import build_snapshot, publish, rollback_snapshot
from scraper.publish.rollback import RollbackError
from scraper.publish.snapshot import SnapshotInvalid, build_document
from scraper.reconcile import reconcile

pytestmark = pytest.mark.db

NIGHT1 = date(2026, 12, 23)
NOW1 = datetime(2026, 12, 22, 21, 30, tzinfo=UTC)
NIGHT2 = date(2026, 12, 24)
NOW2 = NOW1 + timedelta(days=1)
SERIES = "zzb-orbit-credit.dom-lounge"

LOUNGE_RULE = {
    "benefit_type": "domestic_airport_lounge",
    "title": "Domestic airport lounge access",
    "period": "calendar_quarter",
    "quota": 2,
    "spend_gate": {"threshold_paise": 3500000, "measured_over": "previous_period"},
    "earn": None,
    "cap": None,
    "eligible_categories": [],
    "eligible_merchants": [],
    "excluded_categories": ["fuel", "rent"],
    "upi_spend_counts": True,
    "delivery": "swipe",
    "reward_description": None,
}


def night_one(world) -> None:
    """Publish a first catalog through reconcile and publish, plus lounge rows."""
    run = world.run(NIGHT1)
    world.conn.execute(
        "INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome, document_sha256)"
        " VALUES (%s, %s, %s, 'new', %s)",
        (run.id, world.sources[1], NOW1, world.docs[1]),
    )
    world.conn.commit()
    world.fact(run, 20)  # issuer typical_grace_days
    world.fact(
        run, {"joining_paise": 50000, "annual_paise": 50000},
        entity_type="card_product", entity_id=world.credit, field="fees",
        quote="Annual fee: Rs. 500 plus taxes",
    )  # fmt: skip
    world.fact(
        run, dict(LOUNGE_RULE, product_id=world.credit), entity_type="benefit_rule",
        entity_id=SERIES, field="rule", effective_from=date(2025, 4, 1),
        quote="2 complimentary domestic lounge visits per calendar quarter",
    )  # fmt: skip
    cp_fact = world.fact(
        run, {"rule_series": SERIES, "zones": None, "except": []}, entity_type="card_programme",
        entity_id=f"{world.credit}:{world.programme}:{SERIES}", field="link",
        quote="lounge access is through ZZ Lounge Club",
    )  # fmt: skip
    listing = {
        "name": "ZZ Lounge", "location_code": "DEL", "terminal": "T3",
        "kind": "airport", "zone": "domestic", "city": "New Delhi",
    }  # fmt: skip
    listing_fact = world.fact(
        run, listing, entity_type="lounge_listing",
        entity_id=f"{world.programme}:DEL:zz lounge", field="listing", tier=3,
        quote="New Delhi T3 Domestic - ZZ Lounge",
    )  # fmt: skip
    reconcile(world.conn, run)
    # Tier 3 listings wait for review; approve it like the review page would.
    world.conn.execute(
        "UPDATE extracted_facts SET review_decision = 'approved', reviewed_at = now() WHERE id = %s",
        (listing_fact,),
    )
    world.conn.execute(
        "UPDATE conflicts SET status = 'resolved', resolution = 'accept_new',"
        " resolved_at = now() WHERE fact_id = %s",
        (listing_fact,),
    )
    world.conn.commit()
    publish(world.conn, run, now=NOW1)
    # What the lounges stage would write for these facts.
    world.conn.execute(
        "INSERT INTO lounges (id, kind, location_code, location_name, city, terminal, zone, name,"
        " normalised_name) VALUES ('del-t3-zz-lounge', 'airport', 'DEL', 'Delhi', 'New Delhi',"
        " 'T3', 'domestic', 'ZZ Lounge', 'zz lounge')"
    )
    world.conn.execute(
        "INSERT INTO programme_lounges (programme_id, lounge_id, fact_id) VALUES (%s, %s, %s)",
        (world.programme, "del-t3-zz-lounge", listing_fact),
    )
    world.conn.execute(
        "INSERT INTO card_programmes (card_product_id, programme_id, rule_series, fact_id)"
        " VALUES (%s, %s, %s, %s)",
        (world.credit, world.programme, SERIES, cp_fact),
    )
    world.conn.commit()
    return run


def rule_ids(world) -> list[str]:
    """Catalog ids of the benefit rule facts, in fact id order: `<series>.v<fact id>`."""
    rows = world.rows(
        "SELECT id, entity_id FROM extracted_facts WHERE entity_type = 'benefit_rule' ORDER BY id"
    )
    return [f"{r['entity_id']}.v{r['id']}" for r in rows]


def stored(world, version: int) -> tuple[dict, dict]:
    [row] = world.rows("SELECT * FROM catalog_snapshots WHERE version = %s", (version,))
    content = bytes(row["content"])
    return row, json.loads(content)


def test_first_snapshot_is_built_unsigned_and_stamps_the_ledger(world) -> None:
    run = night_one(world)
    result = build_snapshot(world.conn, run, now=NOW1)

    assert result is not None and result.version == 1
    row, doc = stored(world, 1)
    assert row["sha256"] == result.sha256 == hashlib.sha256(row["content"]).hexdigest()
    assert row["signature"] is None and row["key_id"] is None  # the pack is what is signed
    assert "previous_version" not in doc and "rollback_of" not in doc
    assert doc["generated_at"] == "2026-12-22T21:30:00Z"
    # The lounges and their lists are a part of the data pack of their own.
    assert not {"datasets", "lounge_programmes", "lounges"} & set(doc)

    [issuer] = doc["issuers"]
    assert (issuer["id"], issuer["typical_grace_days"], issuer["short_name"]) == (
        "zzb",
        20,
        "Zephyr",
    )
    # Only the product with citations is published; the debit card has none yet.
    [product] = doc["products"]
    assert product["id"] == world.credit and product["fees"]["annual_paise"] == 50000
    [rule] = doc["benefit_rules"]
    [rid] = rule_ids(world)
    assert (rule["id"], rule["series"], rule["product_id"]) == (
        rid,
        SERIES,
        world.credit,
    )
    assert (rule["effective_from"], rule["effective_to"]) == ("2025-04-01", None)
    cit = rule["citations"][0]
    assert cit["source_id"] == str(world.sources[1]) and cit["tier"] == 1 and cit["page"] == 2
    assert cit["retrieved_at"] == "2026-12-22T21:30:00Z"
    [cp] = doc["card_programmes"]
    assert (cp["effective_from"], cp["effective_to"]) == ("2000-01-01", None)
    assert "zones" not in cp and "except" not in cp
    assert [s["key"] for s in doc["senders"]] == ["ZZBANK"]
    assert {c["id"] for c in doc["spend_categories"]} >= {"dining", "fuel", "rent"}

    reasons = {(e["entity"], e["id"]): e["reason"] for e in doc["changelog"]}
    assert reasons[("benefit_rule", rid)] == "new_source"
    link_id = f"{world.credit}/{world.programme}/{SERIES}"
    assert reasons[("card_programme", link_id)] == "new_source"
    assert not any("lounge" in entity for entity, _ in reasons)
    assert all(e["op"] == "add" for e in doc["changelog"])
    assert world.rows("SELECT id FROM change_ledger WHERE snapshot_version IS NULL") == []

    [row] = world.rows("SELECT changelog, run_id FROM catalog_snapshots")
    assert row["changelog"] == doc["changelog"] and row["run_id"] == run.id


def pending_ledger_row(world, run) -> None:
    """A ledger row that repeats an already published fact, so content does not change."""
    fact_id = world.rows("SELECT fact_id FROM change_ledger ORDER BY id LIMIT 1")[0]["fact_id"]
    f = world.row("extracted_facts", fact_id)
    world.conn.execute(
        "INSERT INTO change_ledger (night, run_id, change_kind, reason, entity_type, entity_id,"
        " field, new_value, fact_id, source_id, tier, citation_document_sha256, citation_quote)"
        " VALUES (%s, %s, 'added', 'auto_publish_tier1', %s, %s, %s, %s, %s, %s, %s, %s, %s)",
        (run.run_date, run.id, f["entity_type"], f["entity_id"], f["field"],
         json.dumps(f["value"]), f["id"], f["source_id"], f["tier"],
         f["citation_document_sha256"], f["citation_quote"]),
    )  # fmt: skip
    world.conn.commit()


def test_unchanged_night_writes_no_new_version(world) -> None:
    run = night_one(world)
    assert build_snapshot(world.conn, run, now=NOW1)
    # Nothing new at all.
    run2 = world.run(NIGHT2)
    assert build_snapshot(world.conn, run2, now=NOW2) is None
    # A night whose ledger rows do not change the content: still no new version.
    world.fact(run2, 20)
    reconcile(world.conn, run2)  # unchanged -> rejected, nothing to publish
    publish(world.conn, run2, now=NOW2)
    pending_ledger_row(world, run2)
    assert build_snapshot(world.conn, run2, now=NOW2) is None
    assert len(world.rows("SELECT version FROM catalog_snapshots")) == 1
    # The rows are covered by version 1, so they no longer force a rebuild.
    assert world.rows("SELECT id FROM change_ledger WHERE snapshot_version IS NULL") == []


def test_future_dated_devaluation_and_rollback(world) -> None:
    run = night_one(world)
    build_snapshot(world.conn, run, now=NOW1)

    run2 = world.run(NIGHT2)
    revised = world.add_document("tier 1 document, revised terms")
    world.conn.execute(
        "INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome, document_sha256)"
        " VALUES (%s, %s, %s, 'new', %s)",
        (run2.id, world.sources[1], NOW2, revised),
    )
    world.conn.commit()
    devalued = dict(
        LOUNGE_RULE,
        product_id=world.credit,
        quota=1,
        spend_gate={"threshold_paise": 5000000, "measured_over": "previous_period"},
    )
    world.fact(
        run2, devalued, entity_type="benefit_rule", entity_id=SERIES, field="rule",
        effective_from=date(2027, 1, 1), doc=revised,
        quote="With effect from 1 January 2027, 1 complimentary domestic lounge visit",
    )  # fmt: skip
    reconcile(world.conn, run2)
    publish(world.conn, run2, now=NOW2)
    result = build_snapshot(world.conn, run2, now=NOW2)

    assert result is not None and result.version == 2
    _, doc = stored(world, 2)
    assert doc["previous_version"] == 1
    r1, r2 = rule_ids(world)
    v1, v2 = doc["benefit_rules"]
    assert (v1["id"], v1["effective_from"], v1["effective_to"]) == (
        r1,
        "2025-04-01",
        "2026-12-31",
    )
    assert (v2["id"], v2["effective_from"], v2["effective_to"], v2["quota"]) == (
        r2, "2027-01-01", None, 1,
    )  # fmt: skip
    log = {(e["op"], e["id"]): e for e in doc["changelog"]}
    assert log[("add", r2)]["reason"] == "source_changed"
    assert log[("add", r2)]["citation"]["quote"].startswith("With effect from")
    update = log[("update", r1)]
    assert update["fields"] == [{"path": "effective_to", "before": None, "after": "2026-12-31"}]

    # A later night whose ledger row changes nothing is covered by version 2...
    pending_ledger_row(world, run2)
    assert build_snapshot(world.conn, run2, now=NOW2) is None

    # Roll back to version 1.
    new_version = rollback_snapshot(
        world.conn, to_version=1, reason="devaluation misread", now=NOW2 + timedelta(hours=1),
    )  # fmt: skip
    assert new_version == 3
    _, doc3 = stored(world, 3)
    _, doc1 = stored(world, 1)
    assert (doc3["rollback_of"], doc3["previous_version"]) == (1, 2)
    assert doc3["benefit_rules"] == doc1["benefit_rules"]
    assert {e["reason"] for e in doc3["changelog"]} == {"rollback"}
    assert {(e["op"], e["id"]) for e in doc3["changelog"]} == {
        ("remove", r2), ("update", r1),
        # The product and issuer lose the v2 rule's citation; no field changes.
        ("update", world.credit), ("update", world.issuer),
    }  # fmt: skip
    citation_only = [e for e in doc3["changelog"] if e["id"] in (world.credit, world.issuer)]
    assert all("fields" not in e and "citations" in e["summary"] for e in citation_only)
    [rb] = world.rows("SELECT * FROM change_ledger WHERE change_kind = 'snapshot_rollback'")
    assert rb["snapshot_version"] == 3 and "devaluation misread" in rb["note"]
    [row3] = world.rows("SELECT rollback_of, run_id FROM catalog_snapshots WHERE version = 3")
    assert row3["rollback_of"] == 1 and row3["run_id"] is None

    # ...so the rollback holds until facts change again.
    assert build_snapshot(world.conn, run2, now=NOW2) is None


def test_rule_product_comes_from_the_fact_value(world) -> None:
    night_one(world)
    run = world.run(NIGHT2)
    # A series that does not start with its product id.
    odd = world.fact(
        run, dict(
            LOUNGE_RULE, product_id=world.credit, benefit_type="railway_lounge",
            title="Partner railway lounge access",
        ),
        entity_type="benefit_rule", entity_id="zzb-partner.lounge", field="rule",
        effective_from=date(2025, 4, 1), quote="Partner lounge access",
    )  # fmt: skip
    # A rule naming a product the catalog does not know is left out.
    world.fact(
        run, dict(LOUNGE_RULE, product_id="zzb-no-such-card"),
        entity_type="benefit_rule", entity_id="zzb-no-such-card.dom-lounge", field="rule",
        effective_from=date(2025, 4, 1), quote="Lounge access on an unknown card",
    )  # fmt: skip
    reconcile(world.conn, run)
    publish(world.conn, run, now=NOW2)
    result = build_snapshot(world.conn, run, now=NOW2)

    assert result is not None
    _, doc = stored(world, 1)
    by_series = {r["series"]: r for r in doc["benefit_rules"]}
    assert set(by_series) == {SERIES, "zzb-partner.lounge"}
    assert by_series["zzb-partner.lounge"]["product_id"] == world.credit
    assert by_series["zzb-partner.lounge"]["id"] == f"zzb-partner.lounge.v{odd}"


def _build(world, run, now=NOW1) -> dict | None:
    result = build_snapshot(world.conn, run, now=now)
    return None if result is None else stored(world, result.version)[1]


def test_a_list_that_is_not_listed_opens_nothing(world) -> None:
    """Taken back after a snapshot, its links leave with the next one."""
    run = night_one(world)
    assert _build(world, run)["card_programmes"]
    for lifecycle in ("candidate", "rejected"):
        world.conn.execute(
            "UPDATE lounge_programmes SET lifecycle = %s, updated_at = now() + interval '1 day'",
            (lifecycle,),
        )
        world.conn.commit()
        built = build_document(world.conn, NIGHT1)
        assert built.body["card_programmes"] == [] and built.body["benefit_rules"]
        world.conn.rollback()
    doc = _build(world, run, NOW2)
    assert doc["card_programmes"] == []
    [gone] = [e for e in doc["changelog"] if e["entity"] == "card_programme"]
    assert gone["op"] == "remove"


def test_a_link_the_owner_took_back_is_left_out_though_a_fact_states_it(world) -> None:
    night_one(world)
    world.conn.execute(
        "UPDATE card_programmes SET owner_decision = 'rejected', owner_decided_at = now(),"
        " owner_decided_by = 'owner-review'"
    )
    assert build_document(world.conn, NIGHT1).body["card_programmes"] == []


def test_two_rules_of_a_card_are_spent_at_one_list(world) -> None:
    run = night_one(world)
    intl = f"{world.credit}.intl-lounge"
    world.fact(
        run, dict(LOUNGE_RULE, product_id=world.credit, benefit_type="international_airport_lounge",
                  title="International airport lounge access", spend_gate=None, unlimited=True,
                  quota=None, period=None, note="Primary card only"),
        entity_type="benefit_rule", entity_id=intl, field="rule",
        effective_from=date(2025, 4, 1), quote="Unlimited international lounge access",
    )  # fmt: skip
    world.fact(
        run, {"rate_bp": 200}, entity_type="card_product", entity_id=world.credit,
        field="forex_markup", quote="Foreign currency markup: 2%",
    )  # fmt: skip
    # The rule and the markup as publish leaves them; how they are read comes later.
    world.conn.execute(
        "UPDATE extracted_facts SET status = 'published', published_at = now()"
        " WHERE status = 'staging'"
    )
    world.conn.execute(
        "INSERT INTO card_programmes (card_product_id, programme_id, rule_series, owner_decision,"
        " owner_decided_at, owner_decided_by) VALUES (%s, %s, %s, 'confirmed', now(),"
        " 'owner-review')",
        (world.credit, world.programme, intl),
    )
    world.conn.commit()

    # International visits that do not say where they work are left out, not guessed.
    body = build_document(world.conn, NIGHT1).body
    assert [c["rule_series"] for c in body["card_programmes"]] == [SERIES]

    world.conn.execute(
        "UPDATE card_programmes SET zones = '{abroad,international}',"
        " except_lounges = '{del-t3-zz-lounge}' WHERE rule_series = %s",
        (intl,),
    )
    world.conn.commit()
    doc = _build(world, run)
    links = {c["rule_series"]: c for c in doc["card_programmes"]}
    assert set(links) == {SERIES, intl}
    assert links[intl]["zones"] == ["abroad", "international"]
    assert links[intl]["except"] == ["del-t3-zz-lounge"]
    [rule] = [r for r in doc["benefit_rules"] if r["series"] == intl]
    assert (rule["unlimited"], rule["period"], rule["note"]) == (True, None, "Primary card only")
    [product] = doc["products"]
    assert product["forex_markup_bp"] == 200
    assert "Foreign currency markup: 2%" in {c["quote"] for c in product["citations"]}


def test_a_snapshot_of_an_older_shape_is_replaced_and_never_restored(world) -> None:
    run = night_one(world)
    old = {
        "schema_version": 1, "snapshot_version": 1, "generated_at": "2026-12-21T21:30:00Z",
        "lounge_programmes": [], "lounges": [], "changelog": [],
        **build_document(world.conn, NIGHT1).body,
    }  # fmt: skip
    content = json.dumps(old).encode()
    world.conn.execute(
        "INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256,"
        " changelog) VALUES (1, 1, %s, %s, %s, '[]')",
        (content, len(content), hashlib.sha256(content).hexdigest()),
    )
    # Nothing new since: only its shape calls for another.
    world.conn.execute("UPDATE change_ledger SET snapshot_version = 1")
    world.conn.commit()
    doc = _build(world, run, NOW2)
    assert doc["snapshot_version"] == 2 and "lounges" not in doc
    with pytest.raises(RollbackError, match="no longer fits"):
        rollback_snapshot(world.conn, to_version=1, reason="x", now=NOW2)


def test_card_programme_without_its_rule_is_left_out(world) -> None:
    """server-interfaces.md 4.4: a card programme whose series has no rule in the
    snapshot (the rule awaits review) is left out instead of failing the build."""
    run = night_one(world)
    world.conn.execute(
        "UPDATE card_programmes SET rule_series = %s WHERE card_product_id = %s",
        (f"{world.credit}.awaiting-review", world.credit),
    )
    world.conn.commit()
    result = build_snapshot(world.conn, run, now=NOW1)
    assert result is not None
    _, doc = stored(world, 1)
    assert doc["card_programmes"] == []
    assert [r["series"] for r in doc["benefit_rules"]] == [SERIES]


def test_rollback_errors(world) -> None:
    run = night_one(world)
    build_snapshot(world.conn, run, now=NOW1)
    with pytest.raises(RollbackError):
        rollback_snapshot(world.conn, to_version=7, reason="x", now=NOW1)
    with pytest.raises(RollbackError):
        rollback_snapshot(world.conn, to_version=1, reason="x", now=NOW1)
    with pytest.raises(RollbackError):
        rollback_snapshot(world.conn, to_version=1, reason=" ", now=NOW1)


def test_invalid_catalog_stores_nothing(world) -> None:
    run = world.run(NIGHT1)
    bad = dict(LOUNGE_RULE, period="statement_cycle", product_id=world.debit)
    world.fact(
        run, bad, entity_type="benefit_rule", entity_id=f"{world.debit}.dom-lounge", field="rule",
    )  # fmt: skip
    reconcile(world.conn, run)
    publish(world.conn, run, now=NOW1)
    with pytest.raises(SnapshotInvalid, match="rule 5"):
        build_snapshot(world.conn, run, now=NOW1)
    assert world.rows("SELECT version FROM catalog_snapshots") == []
    assert len(world.rows("SELECT id FROM change_ledger WHERE snapshot_version IS NULL")) == 1


def test_seed_only_change_triggers_a_build(world) -> None:
    run = night_one(world)
    build_snapshot(world.conn, run, now=NOW1)
    world.conn.execute(
        "INSERT INTO senders (id, issuer_id, display_name, kind) VALUES ('ZZCARD', %s, 'Zephyr Cards', 'service')",
        (world.issuer,),
    )
    world.conn.commit()
    result = build_snapshot(world.conn, run, now=NOW2)
    assert result is not None and result.version == 2
    _, doc = stored(world, 2)
    [entry] = doc["changelog"]
    assert (entry["op"], entry["entity"], entry["id"], entry["reason"]) == (
        "add",
        "sender",
        "ZZCARD",
        "source_changed",
    )
    assert "citation" not in entry
