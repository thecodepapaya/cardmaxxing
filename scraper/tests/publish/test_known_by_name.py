"""Banks and cards known by name only, from staged identity facts to a signed snapshot
that the released app reads (P37, P39; server-interfaces.md 4.4, catalog-schema.md 5).

The catalog is ``KnownWorld`` (conftest): invented banks, with cards that must be in the
snapshot (one with rules, two known by name) and cards and senders that must not
(a candidate nobody confirmed although a tier 1 rule names it, a card with no network,
a rejected card, retired and unverified senders, a bank nobody confirmed).

The built document is also the shared fixture
``docs/specs/fixtures/catalog/known-product-snapshot.json`` (with its ``.sig.json``,
signed with the test key). ``UPDATE_CATALOG_FIXTURES=1`` rewrites both.
"""

from __future__ import annotations

import base64
import json
import os
from datetime import UTC, date, datetime, timedelta
from pathlib import Path

import pytest
from psycopg.types.json import Jsonb

from scraper.publish import build_snapshot, envelope, publish, verify_snapshot
from scraper.publish.released import ENUMS, released_app_problems
from scraper.publish.signing import public_key_from_b64, sign_snapshot
from scraper.publish.validate import crossref_problems, schema_problems, validate_snapshot
from scraper.reconcile import reconcile

FIXTURES = Path(__file__).resolve().parents[3] / "docs" / "specs" / "fixtures" / "catalog"
SNAPSHOT = FIXTURES / "known-product-snapshot.json"
ENVELOPE = FIXTURES / "known-product-snapshot.sig.json"
KEY_ID = "test-2026-01"
NOW1 = datetime(2026, 12, 22, 21, 30, tzinfo=UTC)
NIGHT2 = date(2026, 12, 24)
NOW2 = NOW1 + timedelta(days=1)

IN_ISSUERS = ["mrd", "nwb", "tdw"]
IN_PRODUCTS = ["mrd-compass-debit", "nwb-aurora-credit", "nwb-zenith-credit"]
OUT_PRODUCTS = ["nwb-ember-credit", "nwb-quartz-credit", "nwb-relic-credit"]
OUT_SENDERS = ["TDWOLD", "LKSHOR", "ZZTEST"]


def first_snapshot(known, signing_key) -> dict:
    run = known.night_one()
    result = build_snapshot(known.conn, run, signing_key=signing_key, now=NOW1, key_id=KEY_ID)
    assert result is not None and result.version == 1
    return stored(known, 1)[2]


def stored(known, version: int) -> tuple[bytes, dict, dict]:
    row = known.one("SELECT * FROM catalog_snapshots WHERE version = %s", (version,))
    content = bytes(row["content"])
    env = {
        "format": 1, "algorithm": row["algorithm"], "key_id": row["key_id"],
        "snapshot_version": row["version"], "size_bytes": row["size_bytes"],
        "sha256": row["sha256"], "signature": row["signature"],
    }  # fmt: skip
    return content, env, json.loads(content)


def assert_known_by_name_catalog(doc: dict) -> None:
    """What the any-card catalog must and must not hold, in any version of it."""
    issuers = {i["id"]: i for i in doc["issuers"]}
    products = {p["id"]: p for p in doc["products"]}
    assert sorted(issuers) == IN_ISSUERS  # Lakeshore: nobody confirmed it
    assert sorted(products) == IN_PRODUCTS

    # A bank with no product at all is there on its identity citation, with its senders.
    assert not [p for p in products.values() if p["issuer_id"] == "tdw"]
    [cite] = issuers["tdw"]["citations"]
    assert cite["quote"] == "Tidewater Small Finance Bank" and cite["tier"] == 2
    assert cite["url"] == "https://example.com/tidewater/cards"
    assert issuers["tdw"]["typical_grace_days"] is None and "website" not in issuers["tdw"]
    by_issuer: dict[str, list[str]] = {}
    for s in doc["senders"]:
        by_issuer.setdefault(s["issuer_id"], []).append(s["key"])
    assert sorted(by_issuer["tdw"]) == ["TDWOTP", "TDWPRM", "TDWTRB"]
    assert by_issuer["mrd"] == ["MRDNBK"]
    assert len(by_issuer["nwb"]) == 25  # many senders for one bank
    assert set(by_issuer) == set(IN_ISSUERS)
    keys = {s["key"] for s in doc["senders"]}
    assert not keys & set(OUT_SENDERS)

    # A card known by name only: identity, one citation, and nothing else.
    rules_of: dict[str, list[dict]] = {}
    for r in doc["benefit_rules"]:
        rules_of.setdefault(r["product_id"], []).append(r)
    for pid in ("nwb-zenith-credit", "mrd-compass-debit"):
        p = products[pid]
        assert "fees" not in p and pid not in rules_of
        assert len(p["citations"]) == 1 and p["citations"][0]["tier"] == 2
        assert p["citations"][0]["quote"] == p["name"]
        assert p["network"] in ENUMS["network"] and p["status"] == "active"
        assert not [cp for cp in doc["card_programmes"] if cp["product_id"] == pid]
    assert products["nwb-zenith-credit"]["short_name"] == "Zenith"
    assert products["nwb-zenith-credit"]["network"] == "mastercard"
    assert products["nwb-aurora-credit"]["fees"] == {"joining_paise": 49900, "annual_paise": 49900}
    assert [r["series"] for r in rules_of["nwb-aurora-credit"]] == [
        "nwb-aurora-credit.dining-cashback"
    ]

    # Nothing about a card that is not listed, or has no network, anywhere in the document.
    text = json.dumps(doc)
    for pid in OUT_PRODUCTS:
        assert pid not in text
    for word in ("candidate", "lifecycle", "unverified", "identity", "product_url"):
        assert word not in text

    # The frozen contract: no empty citations, no null network, no value the app lacks.
    for coll in ("issuers", "products", "benefit_rules", "lounge_programmes", "lounges"):
        assert all(x["citations"] for x in doc[coll])
    assert all(p["network"] is not None for p in doc["products"])
    assert doc["schema_version"] == 1
    for e in doc["changelog"]:
        assert e["op"] in ENUMS["change_op"]
        assert e["entity"] in ENUMS["change_entity"]
        assert e["reason"] in ENUMS["change_reason"]
    assert schema_problems(doc) == [] and crossref_problems(doc) == []
    assert released_app_problems(doc) == []
    validate_snapshot(doc)


# ---------------------------------------------------------------------------
# The committed fixture (no database needed)
# ---------------------------------------------------------------------------


def test_fixture_is_signed_valid_and_readable_by_the_released_app(test_signing_key) -> None:
    content = SNAPSHOT.read_bytes()
    env = json.loads(ENVELOPE.read_text())
    public = public_key_from_b64(test_signing_key["public_key_base64"])
    assert verify_snapshot(content, env, public, KEY_ID)
    assert env["snapshot_version"] == 1 and env["size_bytes"] == len(content)
    assert content.endswith(b"\n")
    assert_known_by_name_catalog(json.loads(content))


def test_fixture_uses_only_invented_names() -> None:
    doc = json.loads(SNAPSHOT.read_bytes())
    urls = {c["url"] for coll in ("issuers", "products", "benefit_rules") for x in doc[coll]
            for c in x["citations"]}  # fmt: skip
    assert urls and all(u.startswith("https://example.com/") for u in urls)
    assert {i["short_name"] for i in doc["issuers"]} == {"Northwind", "Tidewater", "Meridian"}


# ---------------------------------------------------------------------------
# Built from the database
# ---------------------------------------------------------------------------

db = pytest.mark.db


@db
def test_identity_facts_wait_for_the_owner_and_never_publish_alone(known) -> None:
    reconcile(known.conn, known.run)
    rows = known.rows(
        "SELECT f.id, f.status, c.kind, c.detail FROM extracted_facts f"
        " JOIN conflicts c ON c.fact_id = f.id AND c.status = 'open'"
        " WHERE f.field = 'identity' ORDER BY f.id"
    )
    assert len(rows) == 8  # three banks, five cards
    assert {r["status"] for r in rows} == {"conflict"}
    assert {r["kind"] for r in rows} == {"needs_review"}
    assert all(r["detail"].startswith("identity") for r in rows)

    result = publish(known.conn, known.run, now=NOW1)
    assert result.published == 5  # the tier 1 facts only
    assert not known.rows(
        "SELECT 1 FROM extracted_facts WHERE field = 'identity' AND status = 'published'"
    )
    lifecycles = {r["lifecycle"] for r in known.rows("SELECT lifecycle FROM card_products")}
    assert lifecycles == {"listed", "candidate", "rejected"}
    assert known.one("SELECT count(*) AS n FROM card_products WHERE lifecycle = 'listed'")["n"] == 1


@db
def test_approved_identity_publishes_and_lists_the_card(known) -> None:
    known.night_one()
    state = {
        r["id"]: (r["lifecycle"], r["network"])
        for r in known.rows("SELECT id, lifecycle, network FROM card_products")
    }
    assert state["nwb-zenith-credit"] == ("listed", "mastercard")
    assert state["mrd-compass-debit"] == ("listed", "rupay")
    assert state["nwb-ember-credit"] == ("candidate", "visa")  # nobody confirmed it
    assert state["nwb-relic-credit"] == ("rejected", "visa")
    fact = known.one(
        "SELECT status, published_at FROM extracted_facts WHERE id = %s",
        (known.facts["nwb-zenith-credit"],),
    )
    assert fact["status"] == "published" and fact["published_at"] is not None
    ledger = known.one(
        "SELECT change_kind, reason, tier, citation_quote FROM change_ledger WHERE fact_id = %s",
        (known.facts["nwb-zenith-credit"],),
    )
    assert (ledger["change_kind"], ledger["reason"], ledger["tier"]) == (
        "added",
        "review_approved",
        2,
    )
    rejected = known.one(
        "SELECT status, status_reason FROM extracted_facts WHERE id = %s",
        (known.facts["nwb-relic-credit"],),
    )
    assert (rejected["status"], rejected["status_reason"]) == ("rejected", "review_rejected")


@db
def test_identity_is_refused_while_the_network_is_unknown(known) -> None:
    known.night_one()
    fid = known.facts["nwb-quartz-credit"]
    fact = known.one(
        "SELECT status, status_reason, review_decision FROM extracted_facts WHERE id = %s", (fid,)
    )
    assert (fact["status"], fact["status_reason"], fact["review_decision"]) == (
        "conflict",
        "network_unknown",
        None,
    )
    conflict = known.one(
        "SELECT kind, detail FROM conflicts WHERE fact_id = %s AND status = 'open'", (fid,)
    )
    assert (conflict["kind"], conflict["detail"]) == ("needs_review", "network_unknown")
    card = known.one("SELECT lifecycle FROM card_products WHERE id = 'nwb-quartz-credit'")
    assert card["lifecycle"] == "candidate"
    assert not known.rows("SELECT 1 FROM change_ledger WHERE fact_id = %s", (fid,))

    # The owner sets the network and confirms again: the next night lists the card.
    known.conn.execute("UPDATE card_products SET network = 'visa' WHERE id = 'nwb-quartz-credit'")
    known.decide("nwb-quartz-credit")
    publish(known.conn, known.next_run(NIGHT2), now=NOW2)
    card = known.one("SELECT lifecycle FROM card_products WHERE id = 'nwb-quartz-credit'")
    assert card["lifecycle"] == "listed"


@db
def test_a_rejected_card_is_never_listed_by_a_late_approval(known) -> None:
    reconcile(known.conn, known.run)
    known.decide("nwb-relic-credit")  # approved, although the card row says rejected
    publish(known.conn, known.run, now=NOW1)
    card = known.one("SELECT lifecycle FROM card_products WHERE id = 'nwb-relic-credit'")
    assert card["lifecycle"] == "rejected"


@db
def test_snapshot_holds_known_banks_and_cards_and_leaves_the_rest_out(known, signing_key) -> None:
    doc = first_snapshot(known, signing_key)
    content, env, _ = stored(known, 1)
    assert verify_snapshot(content, env, signing_key.public_key(), KEY_ID)
    assert_known_by_name_catalog(doc)
    # The tier 1 facts about the unreviewed card were published, and still are not in it.
    published = known.rows(
        "SELECT id FROM extracted_facts WHERE status = 'published' AND id = ANY(%s)",
        ([known.facts["ember-rule"], known.facts["ember-fees"]],),
    )
    assert len(published) == 2


@db
def test_changelog_for_identity_uses_existing_values(known, signing_key) -> None:
    doc = first_snapshot(known, signing_key)
    entries = {(e["entity"], e["id"]): e for e in doc["changelog"]}
    for key in (
        ("issuer", "tdw"),
        ("product", "nwb-zenith-credit"),
        ("product", "mrd-compass-debit"),
    ):
        e = entries[key]
        assert (e["op"], e["reason"]) == ("add", "review_approved")
        assert e["citation"]["tier"] == 2 and e["citation"]["quote"]
    assert entries[("issuer", "tdw")]["citation"]["quote"] == "Tidewater Small Finance Bank"
    assert entries[("sender", "TDWTRB")]["reason"] == "source_changed"
    assert "citation" not in entries[("sender", "TDWTRB")]
    assert not [k for k in entries if k[1] in OUT_PRODUCTS or k[1] in OUT_SENDERS]


@db
def test_owner_review_of_a_card_is_an_update_entry_without_citation(known, signing_key) -> None:
    first_snapshot(known, signing_key)
    # The review page renames a listed card: the old name moves to aliases, and an
    # owner_review ledger row records it (server-interfaces.md 3.5).
    c = known.conn
    c.execute(
        "UPDATE card_products SET name = 'Northwind Zenith Plus Credit Card',"
        " aliases = ARRAY['Northwind Zenith Credit Card', ''] WHERE id = 'nwb-zenith-credit'"
    )
    c.execute(
        "INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field,"
        " old_value, new_value, note) VALUES (%s, 'owner_confirmed', 'owner_review',"
        " 'card_product', 'nwb-zenith-credit', 'identity', %s, %s, 'renamed')",
        (
            NIGHT2,
            Jsonb({"name": "Northwind Zenith Credit Card"}),
            Jsonb({"name": "Northwind Zenith Plus Credit Card"}),
        ),
    )
    c.commit()
    result = build_snapshot(
        c, known.next_run(NIGHT2), signing_key=signing_key, now=NOW2, key_id=KEY_ID
    )
    assert result is not None and result.version == 2
    doc = stored(known, 2)[2]
    [entry] = doc["changelog"]
    assert (entry["op"], entry["entity"], entry["id"]) == ("update", "product", "nwb-zenith-credit")
    assert entry["reason"] == "review_approved" and "citation" not in entry
    assert entry["summary"].endswith("Confirmed by owner review.")
    assert {f["path"] for f in entry["fields"]} == {"name", "aliases"}
    [product] = [p for p in doc["products"] if p["id"] == "nwb-zenith-credit"]
    assert product["aliases"] == ["Northwind Zenith Credit Card"]  # the empty alias is dropped
    assert released_app_problems(doc) == []


@db
def test_a_night_with_only_candidates_builds_nothing(known, signing_key) -> None:
    first_snapshot(known, signing_key)
    c = known.conn
    # Discover mints a card and stages its identity; the API records an unknown sender;
    # the owner retires nothing. None of it can be in a snapshot.
    c.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle)"
        " VALUES ('tdw-harbor-credit', 'tdw', 'Tidewater Harbor Credit Card', 'Harbor', 'credit',"
        " NULL, 'candidate')"
    )
    c.execute("UPDATE card_products SET network = 'visa' WHERE id = 'nwb-quartz-credit'")
    c.execute(
        "INSERT INTO senders (id, issuer_id, display_name, kind, status)"
        " VALUES ('QQTEST', NULL, 'QQTEST', 'transactional', 'unverified')"
    )
    c.execute("UPDATE senders SET display_name = 'Old Tidewater' WHERE id = 'TDWOLD'")
    c.commit()
    run = known.next_run(NIGHT2)
    known._fact(
        "harbor", "card_product", "tdw-harbor-credit", "identity",
        {"issuer_id": "tdw", "name": "Tidewater Harbor Credit Card", "kind": "credit",
         "network": None, "product_url": None},
        "Tidewater Harbor Credit Card", source="tdw-index", tier=2, run=run,
    )  # fmt: skip
    assert reconcile(c, run).conflicts == 1
    assert publish(c, run, now=NOW2).published == 0
    assert build_snapshot(c, run, signing_key=signing_key, now=NOW2, key_id=KEY_ID) is None
    assert known.one("SELECT count(*) AS n FROM catalog_snapshots")["n"] == 1

    # An active sender for a bank in the snapshot does count.
    c.execute(
        "INSERT INTO senders (id, issuer_id, display_name, kind) VALUES"
        " ('TDWNEW', 'tdw', 'Tidewater', 'service')"
    )
    c.commit()
    result = build_snapshot(c, run, signing_key=signing_key, now=NOW2, key_id=KEY_ID)
    assert result is not None and result.version == 2
    [entry] = stored(known, 2)[2]["changelog"]
    assert (entry["op"], entry["entity"], entry["id"], entry["reason"]) == (
        "add",
        "sender",
        "TDWNEW",
        "source_changed",
    )


def decide_sender(c, sender: str, status: str, kind: str, old: str, *, ledger: bool = True) -> None:
    """What the review page does on /senders for one sender."""
    c.execute("UPDATE senders SET status = %s WHERE id = %s", (status, sender))
    if ledger:
        c.execute(
            "INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field,"
            " old_value, new_value) VALUES (%s, %s, 'owner_review', 'sender', %s, 'status', %s, %s)",
            (NIGHT2, kind, sender, Jsonb(old), Jsonb(status)),
        )
    c.commit()


@db
@pytest.mark.parametrize("ledger", [True, False], ids=["review-page", "seed-file"])
def test_retiring_and_restoring_a_sender_reaches_the_phones(known, signing_key, ledger) -> None:
    first_snapshot(known, signing_key)
    c = known.conn
    decide_sender(c, "TDWTRB", "retired", "owner_rejected", "active", ledger=ledger)
    result = build_snapshot(
        c, known.next_run(NIGHT2), signing_key=signing_key, now=NOW2, key_id=KEY_ID
    )
    assert result is not None and result.version == 2
    doc = stored(known, 2)[2]
    assert "TDWTRB" not in {s["key"] for s in doc["senders"]}
    [entry] = doc["changelog"]
    assert (entry["op"], entry["entity"], entry["id"]) == ("remove", "sender", "TDWTRB")
    assert entry["reason"] == ("review_approved" if ledger else "source_changed")
    assert released_app_problems(doc) == []

    decide_sender(c, "TDWTRB", "active", "owner_confirmed", "retired", ledger=ledger)
    result = build_snapshot(
        c, known.next_run(NIGHT2), signing_key=signing_key, now=NOW2, key_id=KEY_ID
    )
    assert result is not None and result.version == 3
    doc = stored(known, 3)[2]
    [entry] = doc["changelog"]
    assert (entry["op"], entry["entity"], entry["id"]) == ("add", "sender", "TDWTRB")
    assert released_app_problems(doc) == []


@db
def test_owner_review_rows_on_cards_that_are_not_listed_change_nothing(known, signing_key) -> None:
    """The review page writes owner_review ledger rows for candidates too (edit, fold into
    another card with same_as, discontinue). They start a build; the build finds nothing a
    phone could see, stores no version, and stamps the rows so they do not ask again."""
    first_snapshot(known, signing_key)
    c = known.conn
    c.execute(
        "UPDATE card_products SET lifecycle = 'rejected', status = 'discontinued'"
        " WHERE id = 'nwb-ember-credit'"
    )
    for card, new_value in (
        ("nwb-ember-credit", {"same_as": "nwb-aurora-credit", "lifecycle": "rejected"}),
        ("nwb-quartz-credit", {"name": "Northwind Quartz Card"}),
        ("no-such-card", {"status": "discontinued"}),
    ):
        c.execute(
            "INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field,"
            " new_value) VALUES (%s, 'owner_rejected', 'owner_review', 'card_product', %s,"
            " 'identity', %s)",
            (NIGHT2, card, Jsonb(new_value)),
        )
    # 0007 lets a retired sender have no issuer; only active ones reach a snapshot.
    c.execute(
        "INSERT INTO senders (id, issuer_id, display_name, kind, status)"
        " VALUES ('QQGONE', NULL, 'QQGONE', 'transactional', 'retired')"
    )
    c.commit()
    run = known.next_run(NIGHT2)
    assert build_snapshot(c, run, signing_key=signing_key, now=NOW2, key_id=KEY_ID) is None
    assert known.one("SELECT count(*) AS n FROM catalog_snapshots")["n"] == 1
    assert not known.rows("SELECT 1 FROM change_ledger WHERE snapshot_version IS NULL")
    assert_known_by_name_catalog(stored(known, 1)[2])


@db
def test_many_banks_cards_and_senders_build_a_snapshot_the_app_reads(known, signing_key) -> None:
    """Any bank, any card: 120 more banks found by discovery, each with senders, two
    confirmed cards and one nobody looked at."""
    c = known.conn
    networks = ["visa", "mastercard", "rupay", "amex", "diners"]
    for n in range(120):
        iid = f"bank{n:03d}"
        c.execute(
            "INSERT INTO issuers (id, name, short_name) VALUES (%s, %s, %s)",
            (iid, f"Invented Bank {n:03d}", f"Invented {n:03d}"),
        )
        known._source(f"{iid}-index", iid, f"https://example.com/{iid}/cards", role="index")
        for suffix in ("BK", "OTP", "PRM"):
            c.execute(
                "INSERT INTO senders (id, issuer_id, display_name, kind) VALUES (%s, %s, %s, %s)",
                (f"B{n:03d}{suffix}", iid, iid, "promotional" if suffix == "PRM" else "service"),
            )
        known._identity(iid, "issuer", iid, {"name": f"Invented Bank {n:03d}"}, f"Bank {n:03d}")
        for kind, tail in (("credit", "one"), ("debit", "two"), ("credit", "unseen")):
            pid = f"{iid}-{tail}-{kind}"
            network = networks[n % 5] if tail != "unseen" else None
            c.execute(
                "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network,"
                " lifecycle) VALUES (%s, %s, %s, %s, %s, %s, 'candidate')",
                (pid, iid, f"Invented {n:03d} {tail} card", tail, kind, network),
            )
            value = {"issuer_id": iid, "name": f"Invented {n:03d} {tail} card", "kind": kind,
                     "network": network, "product_url": None}  # fmt: skip
            known._identity(pid, "card_product", pid, value, f"Invented {n:03d} {tail} card")
    c.commit()
    reconcile(c, known.run)
    c.execute(
        "UPDATE extracted_facts SET review_decision = 'approved', reviewed_at = now()"
        " WHERE field = 'identity' AND status = 'conflict' AND entity_id NOT LIKE %s"
        " AND entity_id LIKE %s",
        ("%-unseen-credit", "bank%"),
    )
    c.execute(
        "UPDATE conflicts SET status = 'resolved', resolution = 'accept_new', resolved_at = now()"
    )
    c.commit()
    doc = first_snapshot(known, signing_key)

    assert len(doc["issuers"]) == 3 + 120
    assert len(doc["products"]) == 3 + 240
    assert len(doc["senders"]) == 29 + 360
    assert len(doc["benefit_rules"]) == 1
    assert not [p for p in doc["products"] if "unseen" in p["id"]]
    assert {p["network"] for p in doc["products"]} == set(networks)
    assert schema_problems(doc) == [] and crossref_problems(doc) == []
    assert released_app_problems(doc) == []
    content, env, _ = stored(known, 1)
    assert verify_snapshot(content, env, signing_key.public_key(), KEY_ID)


@db
def test_fixture_is_what_the_builder_writes(known, signing_key) -> None:
    """Byte-stable: the same catalog always serialises and signs to the committed files."""
    first_snapshot(known, signing_key)
    content, env, _ = stored(known, 1)
    signed = sign_snapshot(content, signing_key)
    assert env == envelope(version=1, key_id=KEY_ID, signed=signed)
    assert len(base64.b64decode(env["signature"])) == 64
    env_text = json.dumps(env, indent=2) + "\n"
    if os.environ.get("UPDATE_CATALOG_FIXTURES") == "1":
        SNAPSHOT.write_bytes(content)
        ENVELOPE.write_text(env_text)
    assert SNAPSHOT.read_bytes() == content
    assert ENVELOPE.read_text() == env_text
