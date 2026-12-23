"""Owner review of seeded lounge data (migration 0003, server-interfaces.md 4.4).

Seeded programme_lounges rows have no fact. They reach the snapshot only once the owner
confirms them on the review page (simulated here with the same SQL the page runs), cited
from their seed document. A later fact that disagrees with an owner decision opens an
``owner_review_disagrees`` conflict and never overrides the row silently. Every name, URL
and quote is invented.
"""

from __future__ import annotations

import hashlib
import json
from datetime import UTC, date, datetime, timedelta

import pytest

from scraper.core.models import Run
from scraper.lounges import merge_lounges
from scraper.publish import build_snapshot, verify_snapshot

pytestmark = pytest.mark.db

NIGHT1 = date(2026, 12, 23)
NOW1 = datetime(2026, 12, 22, 21, 30, tzinfo=UTC)
NIGHT2 = date(2026, 12, 24)
NOW2 = NOW1 + timedelta(days=1)
KEY_ID = "test-2026-01"
SERIES = "zzb-orbit-credit.dom-lounge"
SEED_PROG = "zz-seed-pass"
SEED_SHA = hashlib.sha256(b"seed list bytes read at research time").hexdigest()
LOUNGE_RULE = {
    "product_id": "zzb-orbit-credit",
    "benefit_type": "domestic_airport_lounge",
    "title": "Domestic airport lounge access",
    "period": "calendar_quarter",
    "quota": 2,
    "spend_gate": None,
    "earn": None,
    "cap": None,
    "eligible_categories": [],
    "eligible_merchants": [],
    "excluded_categories": [],
    "upi_spend_counts": True,
    "delivery": "swipe",
    "reward_description": None,
}


def _published(world, run, entity_type, entity_id, field, value, *, tier=1, dates=(None, None)):
    """A published fact plus its ledger row, as publish would leave them."""
    c = world.conn
    fid = c.execute(
        """
        INSERT INTO extracted_facts (run_id, entity_type, entity_id, field, value, source_id,
            tier, effective_from, effective_to, citation_document_sha256, citation_page,
            citation_quote, citation_verified, status, published_at)
        VALUES (%s, %s, %s, %s, %s::jsonb, %s, %s, %s, %s, %s, 2, 'a literal quote', true,
                'published', now()) RETURNING id
        """,
        (run.id, entity_type, entity_id, field, json.dumps(value), world.sources[tier], tier,
         *dates, world.docs[tier]),
    ).fetchone()["id"]  # fmt: skip
    c.execute(
        "INSERT INTO change_ledger (night, run_id, change_kind, reason, entity_type, entity_id,"
        " field, new_value, fact_id, source_id, tier, citation_document_sha256, citation_quote)"
        " VALUES (%s, %s, 'added', 'auto_publish_tier1', %s, %s, %s, %s::jsonb, %s, %s, %s, %s,"
        " 'a literal quote')",
        (run.run_date, run.id, entity_type, entity_id, field, json.dumps(value), fid,
         world.sources[tier], tier, world.docs[tier]),
    )  # fmt: skip
    c.commit()
    return fid


def seeded(world) -> Run:
    """A cited issuer, product and lounge rule, plus a seeded programme with three lounges."""
    run = world.run(NIGHT1)
    c = world.conn
    _published(world, run, "issuer", world.issuer, "typical_grace_days", 20)
    _published(world, run, "benefit_rule", SERIES, "rule", LOUNGE_RULE)
    c.execute(
        "INSERT INTO lounge_programmes (id, name, operator) VALUES (%s, 'ZZ Seed Pass', 'visa')",
        (SEED_PROG,),
    )
    src = c.execute(
        "INSERT INTO sources (url, tier, source_type, format, programme_id)"
        " VALUES ('https://example.com/seed-list.pdf', 3, 'network_page', 'pdf', %s)"
        " RETURNING id",
        (SEED_PROG,),
    ).fetchone()["id"]
    c.execute(
        "INSERT INTO seed_documents (source_id, document_sha256, retrieved_at)"
        " VALUES (%s, %s, '2026-12-23 00:00:00+05:30')",
        (src, SEED_SHA),
    )
    for lid, code, name in (
        ("bom-t2-alpha-lounge", "BOM", "Alpha Lounge"),
        ("blr-t1-beta-lounge", "BLR", "Beta Lounge"),
        ("maa-t1-gamma-lounge", "MAA", "Gamma Lounge"),
    ):
        term = lid.split("-")[1].upper()
        c.execute(
            "INSERT INTO lounges (id, kind, location_code, location_name, city, terminal, zone,"
            " name, normalised_name) VALUES (%s, 'airport', %s, %s, %s, %s, 'domestic', %s, %s)",
            (lid, code, code, code, term, name, name.lower()),
        )
        c.execute(
            "INSERT INTO lounge_aliases (lounge_id, programme_id, source_id, raw_name,"
            " location_code, raw_terminal, normalised_name, match_method)"
            " VALUES (%s, %s, %s, %s, %s, %s, %s, 'exact')",
            (lid, SEED_PROG, src, name.upper(), code, term, name.lower()),
        )
        c.execute(
            "INSERT INTO programme_lounges (programme_id, lounge_id) VALUES (%s, %s)",
            (SEED_PROG, lid),
        )
    c.commit()
    return run


def owner(world, table, where, params, decision, kind) -> None:
    """What the review page does for one row: the decision, then one ledger row."""
    c = world.conn
    row = c.execute(
        f"UPDATE {table} SET owner_decision = %s,"
        " owner_decided_at = CASE WHEN %s::text IS NULL THEN NULL ELSE now() END,"
        " owner_decided_by = CASE WHEN %s::text IS NULL THEN NULL ELSE 'owner-review' END"
        f" WHERE {where} AND fact_id IS NULL RETURNING *",
        (decision, decision, decision, *params),
    ).fetchone()
    assert row is not None
    if table == "programme_lounges":
        etype, eid, field = (
            "programme_lounge",
            f"{row['programme_id']}:{row['lounge_id']}",
            "membership",
        )
    else:
        etype, eid, field = (
            "card_programme",
            f"{row['card_product_id']}:{row['programme_id']}",
            "rule_series",
        )
    c.execute(
        "INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field,"
        " new_value, note) VALUES (%s, %s, 'owner_review', %s, %s, %s, %s::jsonb, 'test')",
        (NIGHT1, kind, etype, eid, field, json.dumps({"owner_decision": decision})),
    )  # fmt: skip
    c.commit()


def confirm_lounge(world, lounge_id, decision="confirmed", kind="owner_confirmed") -> None:
    owner(world, "programme_lounges", "programme_id = %s AND lounge_id = %s",
          (SEED_PROG, lounge_id), decision, kind)  # fmt: skip


def doc_of(world, version: int, signing_key) -> dict:
    [row] = world.rows("SELECT * FROM catalog_snapshots WHERE version = %s", (version,))
    content = bytes(row["content"])
    env = {
        "format": 1, "algorithm": row["algorithm"], "key_id": row["key_id"],
        "snapshot_version": row["version"], "size_bytes": row["size_bytes"],
        "sha256": row["sha256"], "signature": row["signature"],
    }  # fmt: skip
    assert verify_snapshot(content, env, signing_key.public_key(), KEY_ID)
    return json.loads(content)


def test_unconfirmed_seeded_rows_stay_out(world, signing_key) -> None:
    run = seeded(world)
    result = build_snapshot(world.conn, run, signing_key=signing_key, now=NOW1, key_id=KEY_ID)
    assert result is not None
    doc = doc_of(world, result.version, signing_key)
    assert doc["lounges"] == []
    assert SEED_PROG not in {g["id"] for g in doc["lounge_programmes"]}


def test_confirmed_row_publishes_a_new_version_cited_from_its_seed_document(
    world, signing_key
) -> None:
    run = seeded(world)
    v1 = build_snapshot(world.conn, run, signing_key=signing_key, now=NOW1, key_id=KEY_ID)
    assert v1 is not None
    confirm_lounge(world, "bom-t2-alpha-lounge")
    confirm_lounge(world, "maa-t1-gamma-lounge", "rejected", "owner_rejected")

    run2 = world.run(NIGHT2)
    v2 = build_snapshot(world.conn, run2, signing_key=signing_key, now=NOW2, key_id=KEY_ID)
    assert v2 is not None and v2.version == v1.version + 1
    doc = doc_of(world, v2.version, signing_key)
    [lounge] = doc["lounges"]  # beta unreviewed, gamma rejected: both left out
    assert lounge["id"] == "bom-t2-alpha-lounge" and lounge["programme_ids"] == [SEED_PROG]
    [cit] = lounge["citations"]
    assert cit["document_sha256"] == SEED_SHA and cit["quote"] == "ALPHA LOUNGE"
    assert cit["tier"] == 3 and cit["url"] == "https://example.com/seed-list.pdf"
    assert cit["retrieved_at"] == "2026-12-22T18:30:00Z" and "page" not in cit
    [prog] = [g for g in doc["lounge_programmes"] if g["id"] == SEED_PROG]
    assert prog["citations"] == [cit]
    assert doc["datasets"]["lounges"]["version"] == 2
    entries = {(e["entity"], e["id"]): e for e in doc["changelog"]}
    added = entries[("lounge", "bom-t2-alpha-lounge")]
    assert added["op"] == "add" and added["reason"] == "review_approved"
    assert added["summary"].endswith("Confirmed by owner review.") and "citation" not in added
    assert world.rows("SELECT id FROM change_ledger WHERE snapshot_version IS NULL") == []

    # Undo: the next build removes it again.
    confirm_lounge(world, "bom-t2-alpha-lounge", None, "owner_cleared")
    run3 = world.run(NIGHT2 + timedelta(days=1))
    v3 = build_snapshot(world.conn, run3, signing_key=signing_key, now=NOW2, key_id=KEY_ID)
    assert v3 is not None
    doc3 = doc_of(world, v3.version, signing_key)
    assert doc3["lounges"] == []
    [gone] = [e for e in doc3["changelog"] if e["entity"] == "lounge"]
    assert gone["op"] == "remove" and gone["summary"].endswith("decision withdrawn.")


def test_unconfirmed_membership_does_not_leak_into_programme_ids(world, signing_key) -> None:
    """A lounge cited through one programme does not list a programme whose row is unconfirmed."""
    run = seeded(world)
    world.conn.execute(
        "INSERT INTO lounge_programmes (id, name, operator) VALUES ('zz-other', 'ZZ Other', 'visa')"
    )
    world.conn.execute(
        "INSERT INTO programme_lounges (programme_id, lounge_id) VALUES ('zz-other', 'blr-t1-beta-lounge')"
    )
    world.conn.commit()
    confirm_lounge(world, "blr-t1-beta-lounge")
    result = build_snapshot(world.conn, run, signing_key=signing_key, now=NOW1, key_id=KEY_ID)
    assert result is not None
    [lounge] = doc_of(world, result.version, signing_key)["lounges"]
    assert lounge["programme_ids"] == [SEED_PROG]


def test_owner_confirmed_card_programme_carries_its_rule_citations(world, signing_key) -> None:
    run = seeded(world)
    confirm_lounge(world, "bom-t2-alpha-lounge")
    world.conn.execute(
        "INSERT INTO card_programmes (card_product_id, programme_id, rule_series, owner_decision,"
        " owner_decided_at, owner_decided_by) VALUES (%s, %s, %s, 'confirmed', now(), 'owner-review'),"
        " (%s, 'zz-lounge-club', %s, 'rejected', now(), 'owner-review')",
        (world.credit, SEED_PROG, SERIES, world.credit, SERIES),
    )
    world.conn.commit()
    result = build_snapshot(world.conn, run, signing_key=signing_key, now=NOW1, key_id=KEY_ID)
    assert result is not None
    doc = doc_of(world, result.version, signing_key)
    [cp] = doc["card_programmes"]  # the rejected mapping is left out
    [rule] = doc["benefit_rules"]
    assert (cp["product_id"], cp["programme_id"], cp["rule_series"]) == (
        world.credit,
        SEED_PROG,
        SERIES,
    )
    assert cp["citations"] == rule["citations"]


def _listing(world, run, name, code, terminal, dates=(None, None)) -> int:
    value = {"name": name, "location_code": code, "terminal": terminal, "kind": "airport",
             "zone": "domestic", "city": code}  # fmt: skip
    return _published(world, run, "lounge_listing", f"{SEED_PROG}:{code}:{name.lower()}",
                      "listing", value, dates=dates)  # fmt: skip


def test_agreeing_fact_attaches_to_a_confirmed_row(world) -> None:
    seeded(world)
    confirm_lounge(world, "bom-t2-alpha-lounge")
    run = world.run(NIGHT2)
    fid = _listing(world, run, "Alpha Lounge", "BOM", "T2")
    merge_lounges(world.conn, run)
    [row] = world.rows("SELECT * FROM programme_lounges WHERE lounge_id = 'bom-t2-alpha-lounge'")
    assert row["fact_id"] == fid and row["owner_decision"] == "confirmed"
    assert world.rows("SELECT * FROM conflicts") == []


def test_contradicting_fact_raises_a_conflict_and_leaves_the_row(world) -> None:
    seeded(world)
    confirm_lounge(world, "bom-t2-alpha-lounge")
    confirm_lounge(world, "blr-t1-beta-lounge", "rejected", "owner_rejected")
    run = world.run(NIGHT2)
    ends = _listing(world, run, "Alpha Lounge", "BOM", "T2", dates=(None, date(2027, 2, 1)))
    revived = _listing(world, run, "Beta Lounge", "BLR", "T1")
    merge_lounges(world.conn, run)

    rows = {
        r["lounge_id"]: r
        for r in world.rows("SELECT * FROM programme_lounges WHERE programme_id = %s", (SEED_PROG,))
    }
    alpha, beta = rows["bom-t2-alpha-lounge"], rows["blr-t1-beta-lounge"]
    assert (alpha["fact_id"], alpha["effective_to"], alpha["owner_decision"]) == (
        None,
        None,
        "confirmed",
    )
    assert (beta["fact_id"], beta["owner_decision"]) == (None, "rejected")
    conflicts = {r["fact_id"]: r for r in world.rows("SELECT * FROM conflicts")}
    assert set(conflicts) == {ends, revived}
    assert all(c["kind"] == "owner_review_disagrees" for c in conflicts.values())
    assert conflicts[ends]["detail"].startswith(f"programme_lounges:{alpha['id']};")
    assert "owner rejected" in conflicts[revived]["detail"]


def test_card_programme_fact_with_another_series_raises_a_conflict(world) -> None:
    run = seeded(world)
    world.conn.execute(
        "INSERT INTO card_programmes (card_product_id, programme_id, rule_series, owner_decision,"
        " owner_decided_at, owner_decided_by) VALUES (%s, %s, %s, 'confirmed', now(), 'owner-review')",
        (world.credit, SEED_PROG, SERIES),
    )
    world.conn.commit()
    fid = _published(world, run, "card_programme", f"{world.credit}:{SEED_PROG}", "rule_series",
                     "zzb-orbit-credit.other-lounge")  # fmt: skip
    merge_lounges(world.conn, run)
    [row] = world.rows("SELECT * FROM card_programmes")
    assert (row["rule_series"], row["fact_id"]) == (SERIES, None)
    [c] = world.rows("SELECT * FROM conflicts")
    assert c["fact_id"] == fid and c["kind"] == "owner_review_disagrees"
