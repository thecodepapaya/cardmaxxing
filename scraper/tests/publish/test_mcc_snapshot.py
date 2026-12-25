"""Merchant codes and not_earned from facts to the snapshot, and what reconcile makes of
them (data-pack.md section 9)."""

from __future__ import annotations

import copy
import json
from datetime import UTC, date, datetime, timedelta
from pathlib import Path

import pytest

from scraper.extract.mcc import not_quoted
from scraper.publish import build_snapshot, publish
from scraper.publish.validate import crossref_problems, schema_problems
from scraper.reconcile import reconcile
from scraper.reconcile.benefits import engine_value, not_a_benefit

NIGHT = date(2026, 12, 24)
NOW = datetime(2026, 12, 23, 21, 30, tzinfo=UTC)
CARD = "zzb-orbit-credit"
SAMPLE = Path(__file__).resolve().parents[3] / "docs/specs/fixtures/catalog/sample-snapshot.json"
RATE = {
    "product_id": CARD, "benefit_type": "cashback", "title": "1% cashback",
    "period": "statement_cycle", "quota": None, "spend_gate": None,
    "earn": {"unit": "paise", "rate_bp": 100}, "cap": None, "eligible_categories": [],
    "eligible_merchants": [], "excluded_categories": ["rent"], "upi_spend_counts": True,
    "delivery": "statement_credit", "reward_description": None,
}  # fmt: skip
CODES = RATE | {"mcc_exclude": ["6513"], "mcc_quote": {"page": 7, "quote": "Rent 6513"}}
db = pytest.mark.db


def add_rule(world, run, value, **kw):
    return world.fact(
        run, value, entity_type="benefit_rule", entity_id=f"{CARD}.base", field="rule", **kw
    )


def add_not_earned(world, run, categories, mcc=(), **kw):
    value = {"categories": list(categories), "mcc": list(mcc)}
    return world.fact(
        run, value, entity_type="card_product", entity_id=CARD, field="not_earned", **kw
    )


def build(world, signing_key, day=0):
    run, now = world.run(NIGHT + timedelta(days=day)), NOW + timedelta(days=day)
    reconcile(world.conn, run)
    publish(world.conn, run, now=now)
    if build_snapshot(world.conn, run, signing_key=signing_key, now=now, key_id="t") is None:
        return None
    [row] = world.rows("SELECT content FROM catalog_snapshots ORDER BY version DESC LIMIT 1")
    return json.loads(bytes(row["content"]))


@db
def test_codes_and_their_citation_reach_the_snapshot(world, signing_key):
    add_rule(world, world.run(NIGHT), CODES)
    [rule] = build(world, signing_key)["benefit_rules"]
    assert rule["mcc_exclude"] == ["6513"]
    assert "mcc_include" not in rule and "mcc_quote" not in rule
    first, second = rule["citations"]
    assert (second["page"], second["quote"]) == (7, "Rent 6513")
    assert {k: v for k, v in first.items() if k not in ("page", "quote")} == {
        k: v for k, v in second.items() if k not in ("page", "quote")
    }


@db
def test_a_rule_without_codes_is_as_before(world, signing_key):
    add_rule(world, world.run(NIGHT), RATE)
    [rule] = build(world, signing_key)["benefit_rules"]
    assert not [k for k in rule if k.startswith("mcc")] and len(rule["citations"]) == 1


@db
def test_a_document_with_exclusions_only_gives_the_card_its_not_earned(world, signing_key):
    run = world.run(NIGHT)
    add_not_earned(world, run, ["rent"], ["6513", "7523"], quote="Rent 6513, parking 7523")
    doc = build(world, signing_key)
    assert doc["benefit_rules"] == []
    [card] = doc["products"]
    stated = card["not_earned"]
    assert (stated["categories"], stated["mcc"]) == (["rent"], ["6513", "7523"])
    assert [c["quote"] for c in stated["citations"]] == ["Rent 6513, parking 7523"]
    assert stated["citations"] == card["citations"]

    # A longer list is an update of the product, with the new document as its citation.
    add_not_earned(world, world.run(NIGHT + timedelta(days=1)), ["fuel", "rent"], ["6513"])
    new = build(world, signing_key, 1)
    [entry] = [e for e in new["changelog"] if e["entity"] == "product"]
    assert entry["op"] == "update" and "not_earned" in [f["path"] for f in entry["fields"]]
    assert entry["citation"]
    # The old list and its citation are gone: only the published fact is cited.
    [card] = new["products"]
    assert card["not_earned"]["categories"] == ["fuel", "rent"]
    assert "Rent 6513, parking 7523" not in {c["quote"] for c in card["citations"]}


@db
def test_every_code_of_a_long_list_is_cited(world, signing_key):
    filler = "a kind of business the bank describes at some length " * 12
    codes = ["5541", "5542", "5960", "6300", "6513", "7523"]
    listed = " ".join(f"{c} {filler}" for c in codes)
    long = f"No reward points on: {listed}"
    add_not_earned(world, world.run(NIGHT), ["fuel"], codes, quote=long)
    add_rule(world, world.run(NIGHT), RATE | {"mcc_exclude": codes, "mcc_quote": {"quote": listed}})
    doc = build(world, signing_key)
    for item in (doc["products"][0]["not_earned"], doc["benefit_rules"][0]):
        quotes = [c["quote"] for c in item["citations"]]
        assert not not_quoted(codes, *quotes)
        assert all(len(q) <= 1000 and q in long for q in quotes[1:])
    assert schema_problems(doc) == [] and crossref_problems(doc) == []


@pytest.fixture
def second_source(world):
    """A second tier 1 document of the bank, as a context for add_not_earned."""
    sid = world.conn.execute(
        "INSERT INTO sources (url, tier, source_type, format, issuer_id)"
        " VALUES ('https://example.com/zephyr/other', 1, 'issuer_document', 'pdf', %s)"
        " RETURNING id",
        (world.issuer,),
    ).fetchone()
    world.conn.commit()
    sid = next(iter(sid.values())) if isinstance(sid, dict) else sid[0]

    def add(run, *args, **kw):
        first, world.sources[1] = world.sources[1], sid
        try:
            return add_not_earned(world, run, *args, **kw)
        finally:
            world.sources[1] = first

    return add


@db
@pytest.mark.parametrize(
    ("categories", "codes", "missing"),
    [
        (["fuel"], ["5541-5542", "6513"], "rent"),
        (["fuel", "rent"], ["5541-5542"], "MCC 6513"),
        (["dining"], [], "fuel, rent, MCC 5541, MCC 6513"),
        (["dining", "fuel", "rent"], ["5541-5542", "6513"], None),  # the range has 5541
    ],
)
def test_a_shorter_list_of_another_source_is_held(
    world, signing_key, second_source, categories, codes, missing
):
    old = add_not_earned(world, world.run(NIGHT), ["fuel", "rent"], ["5541", "6513"])
    build(world, signing_key)
    new = second_source(world.run(NIGHT + timedelta(days=1)), categories, codes)
    build(world, signing_key, 1)
    if missing is None:
        assert world.row("extracted_facts", new)["status"] == "published"
        return
    assert world.row("extracted_facts", old)["status"] == "published"
    assert world.row("extracted_facts", new)["status"] == "conflict"
    query = "SELECT * FROM conflicts WHERE fact_id = %s"
    [c] = world.rows(query, (new,))
    assert (c["kind"], c["existing_fact_id"], c["status"]) == ("needs_review", old, "open")
    assert c["detail"].startswith(f"shorter_list: leaves out {missing}, which fact {old} ")
    # The next night asks nothing again.
    build(world, signing_key, 2)
    assert [x["id"] for x in world.rows(query, (new,))] == [c["id"]]


@db
def test_the_same_source_read_again_replaces_its_list(world, signing_key):
    old = add_not_earned(world, world.run(NIGHT), ["fuel", "rent"], ["5541", "6513"])
    build(world, signing_key)
    new = add_not_earned(world, world.run(NIGHT + timedelta(days=1)), ["fuel"], ["5541"])
    [card] = build(world, signing_key, 1)["products"]
    assert card["not_earned"]["categories"] == ["fuel"]
    assert world.row("extracted_facts", old)["status"] == "superseded"
    assert world.row("extracted_facts", new)["status"] == "published"


@db
@pytest.mark.parametrize("longer_first", [True, False])
def test_two_sources_on_one_night_never_lose_a_code(
    world, signing_key, second_source, longer_first
):
    run = world.run(NIGHT)
    lists = [["6513", "7523"], ["6513"]]
    first, second = lists if longer_first else lists[::-1]
    add_not_earned(world, run, ["rent"], first)
    later = second_source(run, ["rent"], second)
    [card] = build(world, signing_key)["products"]
    assert card["not_earned"]["mcc"] == ["6513", "7523"]
    status = "conflict" if longer_first else "published"
    assert world.row("extracted_facts", later)["status"] == status


@db
def test_an_approved_fact_that_names_nothing_known_is_left_out(world, signing_key):
    add_not_earned(world, world.run(NIGHT), [], review_decision="approved")
    [card] = build(world, signing_key)["products"]
    assert "not_earned" not in card


@db
def test_two_documents_that_list_different_things_are_a_conflict(world):
    run = world.run(NIGHT)
    a = add_not_earned(world, run, ["rent"])
    b = add_not_earned(world, run, ["fuel", "rent"], doc=world.add_document("another list"))
    reconcile(world.conn, run)
    for fid in (a, b):
        [c] = world.rows("SELECT kind FROM conflicts WHERE fact_id = %s", (fid,))
        assert c["kind"] == "same_tier_disagrees"


@db
@pytest.mark.parametrize(("tier", "status"), [(1, "staging"), (2, "rejected")])
def test_codes_alone_are_wording(world, tier, status):
    run = world.run(NIGHT)
    add_rule(world, run, RATE, status="published")
    add_not_earned(world, run, ["rent"], status="published")
    new = [
        add_rule(world, run, CODES, tier=tier),
        add_not_earned(world, run, ["rent"], ["6513"], tier=tier),
    ]
    reconcile(world.conn, run)
    for fid in new:
        row = world.row("extracted_facts", fid)
        assert row["status"] == status
        assert row["status_reason"] == (None if tier == 1 else "wording_only")


def test_a_category_a_code_added_is_a_real_difference():
    added = CODES | {"excluded_categories": ["rent", "fuel"]}
    assert engine_value("benefit_rule", CODES) == engine_value("benefit_rule", RATE)
    assert engine_value("benefit_rule", added) != engine_value("benefit_rule", RATE)


def test_a_rule_of_excluded_codes_is_no_benefit():
    rule = RATE | {"benefit_type": "other", "earn": None, "title": "Reward programme"}
    rule |= {"excluded_categories": [], "mcc_exclude": ["6513"]}
    assert not_a_benefit(rule) == "exclusion_only"


# --- the schema


@pytest.fixture
def doc():
    return json.loads(SAMPLE.read_text())


def test_the_sample_without_codes_is_still_valid_and_so_is_one_with_them(doc):
    assert schema_problems(doc) == []
    cite = doc["products"][0]["citations"]
    category = doc["spend_categories"][0]["id"]
    doc["products"][0]["not_earned"] = {"categories": [category], "mcc": [], "citations": cite}
    doc["products"][1]["not_earned"] = {"categories": [], "mcc": ["6513"], "citations": cite}
    doc["benefit_rules"][0] |= {"mcc_include": ["5812"], "mcc_exclude": ["3000-3299", "6513"]}
    assert schema_problems(doc) == [] and crossref_problems(doc) == []


@pytest.mark.parametrize(
    "bad",
    [
        {"categories": [], "mcc": []},
        {"categories": ["rent"]},
        {"categories": ["rent"], "mcc": ["651"]},
        {"categories": ["rent"], "mcc": [], "note": "x"},
    ],
)
def test_malformed_not_earned_is_refused(doc, bad):
    doc["products"][0]["not_earned"] = bad | {"citations": doc["products"][0]["citations"]}
    assert schema_problems(doc)


def test_malformed_codes_and_unknown_categories_are_refused(doc):
    broken = copy.deepcopy(doc)
    broken["benefit_rules"][0]["mcc_exclude"] = []
    assert schema_problems(broken)
    cite = doc["products"][0]["citations"]
    doc["products"][0]["not_earned"] = {"categories": ["nope"], "mcc": [], "citations": cite}
    assert any("unknown category nope" in p for p in crossref_problems(doc))


def test_a_code_on_both_sides_is_refused_at_publish(doc):
    doc["benefit_rules"][0] |= {"mcc_include": ["5812"], "mcc_exclude": ["5812", "6513"]}
    assert schema_problems(doc) == []
    [problem] = crossref_problems(doc)
    assert "rule 6" in problem and "5812" in problem
