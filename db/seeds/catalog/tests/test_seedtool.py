"""Tests for the catalog seed. The database tests run when SEED_TEST_DATABASE_URL points at a
throwaway Postgres that already has db/migrations/0001_init.sql applied (see verify.sh)."""
from __future__ import annotations

import copy
import importlib.util
import json
import os
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location("seedtool", HERE / "seedtool.py")
seedtool = importlib.util.module_from_spec(spec)
spec.loader.exec_module(seedtool)


@pytest.fixture()
def seed():
    return seedtool.load_seed()


def errors_of(seed) -> list[str]:
    with pytest.raises(seedtool.SeedError) as exc:
        seedtool.validate(seed)
    return exc.value.errors


def rule(seed, rule_id):
    return next(r for r in seed["benefit_rules"] if r["rule"]["id"] == rule_id)


def test_seed_is_valid_and_covers_the_nine_cards(seed):
    rules = seedtool.validate(seed)
    assert {p["id"] for p in seed["products"]} == {
        "icici-amazon-pay-credit", "icici-coral-rupay-credit", "hdfc-millennia-credit",
        "hdfc-millennia-debit", "axis-my-zone-credit", "au-ixigo-credit",
        "hdfc-upi-rupay-credit", "yes-uni-credit", "hsbc-advance-debit"}
    assert len(rules) > 30
    upi = {p["id"] for p in seed["products"] if p["upi_capable"]}
    assert upi == {"icici-coral-rupay-credit", "hdfc-upi-rupay-credit"}
    assert [p["id"] for p in seed["products"] if p["digital_only"]] == ["hdfc-upi-rupay-credit"]


def test_generated_files_are_current(seed):
    rules = seedtool.validate(seed)
    for path, text in seedtool.expected_outputs(seed, rules).items():
        assert path.read_text(encoding="utf-8") == text, f"{path.name} is stale; run seedtool.py generate"


def test_coral_milestones_expand_to_the_annual_maximum(seed):
    expanded = seedtool.expand_coral_milestones(seed)
    thresholds = [r["rule"]["spend_gate"]["threshold_paise"] for r in expanded]
    assert thresholds == [lakh * 100_000 * 100 for lakh in range(2, 11)]
    assert expanded[0]["rule"]["reward_description"] == "2,000 reward points"
    assert all(r["rule"]["reward_description"] == "1,000 reward points" for r in expanded[1:])


def test_every_verified_rule_cites_a_fetched_issuer_or_network_source(seed):
    sources = {s["key"]: s for s in seed["sources"]}
    for entry in seedtool.all_rules(seed):
        if entry["verified"]:
            assert any(sources[c["source"]]["source_type"] != "community"
                       and sources[c["source"]]["url_status"] == "ok" for c in entry["citations"]), entry["rule"]["id"]


def test_co_brand_and_blocked_sources_never_back_a_verified_rule(seed):
    bad = copy.deepcopy(seed)
    rule(bad, "au-ixigo-credit.reward-points.v1")["verified"] = True
    assert any("verified but no citation" in e for e in errors_of(bad))


def test_unknown_category_is_rejected(seed):
    bad = copy.deepcopy(seed)
    rule(bad, "hdfc-millennia-credit.cashback-other.v1")["rule"]["excluded_categories"].append("casino")
    assert any("unknown spend category 'casino'" in e for e in errors_of(bad))


def test_overlapping_versions_are_rejected(seed):
    bad = copy.deepcopy(seed)
    rule(bad, "hdfc-millennia-debit.dom-lounge.v1")["rule"]["effective_to"] = "2026-02-01"
    assert any("overlap" in e for e in errors_of(bad))


def test_debit_statement_cycle_is_rejected(seed):
    bad = copy.deepcopy(seed)
    rule(bad, "hdfc-millennia-debit.cashback-other.v1")["rule"]["period"] = "statement_cycle"
    assert any("debit products cannot use statement_cycle" in e for e in errors_of(bad))


def test_schema_shape_rules_apply(seed):
    bad = copy.deepcopy(seed)
    rule(bad, "icici-coral-rupay-credit.railway-lounge.v1")["rule"]["quota"] = None
    assert any("schema" in e for e in errors_of(bad))


def test_upi_capable_only_on_rupay_credit(seed):
    bad = copy.deepcopy(seed)
    next(p for p in bad["products"] if p["id"] == "hdfc-millennia-debit")["upi_capable"] = True
    assert any("upi_capable" in e for e in errors_of(bad))


def test_card_programme_must_point_at_a_lounge_series(seed):
    bad = copy.deepcopy(seed)
    bad["card_programmes"][0]["rule_series"] = "icici-coral-rupay-credit.fee-waiver"
    assert any("not a lounge series" in e for e in errors_of(bad))


def test_sql_literals_escape_quotes():
    assert seedtool.q("Rs 1,000 O'Brien") == "'Rs 1,000 O''Brien'"
    assert seedtool.q(None) == "NULL"
    assert seedtool.q_array([]) == "'{}'::text[]"


def test_no_digit_runs_that_look_like_card_numbers(seed):
    text = json.dumps(seed)
    import re
    # Long digit runs would suggest a card or account number slipped in; phone numbers in quotes
    # are bank helplines, which are not in the seed either.
    assert not re.search(r"\d{9,}", text)


DB_URL = os.environ.get("SEED_TEST_DATABASE_URL")


@pytest.mark.skipif(not DB_URL, reason="SEED_TEST_DATABASE_URL not set")
def test_load_into_migrated_database_is_idempotent(seed):
    import psycopg

    first = seedtool.load(DB_URL, seed)
    second = seedtool.load(DB_URL, seed)
    assert set(first) == set(seedtool.SQL_FILES)
    assert all(v == 0 for v in second.values())
    with psycopg.connect(DB_URL) as conn:
        n_products = conn.execute("SELECT count(*) FROM card_products").fetchone()[0]
        assert n_products >= len(seed["products"])
        tiers = dict(conn.execute(
            "SELECT url, tier FROM sources WHERE url = ANY(%s)", ([s["url"] for s in seed["sources"]],)).fetchall())
        assert len(tiers) == len(seed["sources"])
        assert conn.execute(
            "SELECT upi_capable FROM card_products WHERE id = 'hdfc-upi-rupay-credit'").fetchone()[0] is True


@pytest.mark.skipif(not DB_URL, reason="SEED_TEST_DATABASE_URL not set")
def test_sql_files_apply_cleanly_a_second_time(seed):
    """The Go runner applies each file once, but ON CONFLICT keeps a manual re-run harmless."""
    import psycopg

    with psycopg.connect(DB_URL) as conn:
        for name in seedtool.SQL_FILES:
            conn.execute((HERE / name).read_text(encoding="utf-8"))
        conn.commit()
        assert conn.execute("SELECT count(*) FROM issuers WHERE id = ANY(%s)",
                            ([i["id"] for i in seed["issuers"]],)).fetchone()[0] == len(seed["issuers"])


def test_rule_fact_uses_half_open_dates_and_drops_identity_fields(seed):
    entry = rule(seed, "hdfc-millennia-debit.dom-lounge.v1")
    fact = seedtool.rule_fact(entry["rule"])
    assert fact["entity_type"] == "benefit_rule"
    assert fact["entity_id"] == "hdfc-millennia-debit.dom-lounge"
    assert fact["effective_from"] is None and fact["effective_to"] == "2026-01-10"
    assert not {"id", "series", "effective_from", "effective_to", "citations"} & set(fact["value"])
    assert fact["value"]["product_id"] == "hdfc-millennia-debit"
