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


def test_verified_card_programme_needs_a_citation(seed):
    bad = copy.deepcopy(seed)
    bad["card_programmes"][0]["citations"] = []
    assert any("card programme" in e and "citation" in e for e in errors_of(bad))


def test_card_programme_dates_are_required_and_checked(seed):
    bad = copy.deepcopy(seed)
    del bad["card_programmes"][0]["effective_to"]
    bad["card_programmes"][1]["effective_from"] = "2026-13-01"
    errs = errors_of(bad)
    assert any("effective_from and effective_to are required" in e for e in errs)
    assert any("bad date" in e for e in errs)


def test_card_programmes_render_to_the_snapshot_shape(seed):
    sources = {s["key"]: s for s in seed["sources"]}
    validator = seedtool._rule_schema_validator("card_programme")
    for cp in seed["card_programmes"]:
        assert cp["citations"], cp
        validator.validate(seedtool.card_programme_shaped(cp, sources))


def test_partial_fee_facts_are_rejected(seed):
    bad = copy.deepcopy(seed)
    next(p for p in bad["products"] if p["id"] == "hdfc-millennia-debit")["fee_facts"] = [
        {"field": "fees.annual_paise", "value": 50000, "verified": True, "citations": []}]
    assert any("fee_facts" in e for e in errors_of(bad))


def test_exclusive_amazon_variants_are_not_both_verified(seed):
    verified = {r["rule"]["series"] for r in seed["benefit_rules"] if r["verified"]}
    assert "icici-amazon-pay-credit.amazon-non-prime" in verified
    assert "icici-amazon-pay-credit.amazon-prime" not in verified


def test_coral_earns_less_on_utilities_and_insurance(seed):
    retail = rule(seed, "icici-coral-rupay-credit.reward-points.v1")["rule"]
    utility = rule(seed, "icici-coral-rupay-credit.reward-points-utility.v1")["rule"]
    # D86: ICICI's MITC counts telecom MCCs and (since Feb 2024) government, incl. tax MCCs, as utility; rent,
    # e-wallet reloads and fuel earn nothing.
    utility_like = {"utilities", "telecom", "government", "tax", "insurance"}
    assert retail["earn"]["points"] == 2
    assert set(retail["excluded_categories"]) == utility_like | {"rent", "wallet_load", "fuel"}
    assert utility["earn"]["points"] == 1 and set(utility["eligible_categories"]) == utility_like


def test_telecom_follows_each_issuers_utility_definition(seed):
    """D85: telecom is carved out of utilities; a rule names it only where its terms put telecom under utility."""
    assert "telecom" in rule(seed, "icici-amazon-pay-credit.other-spends.v1")["rule"]["excluded_categories"]
    assert "telecom" in rule(seed, "axis-my-zone-credit.annual-milestone.v1")["rule"]["excluded_categories"]
    assert rule(seed, "hdfc-upi-rupay-credit.cashpoints-utility.v1")["rule"]["eligible_categories"] == ["utilities"]
    coral = rule(seed, "icici-coral-rupay-credit.reward-points-utility.v1")["rule"]
    assert "telecom" in coral["eligible_categories"]  # D86: ICICI's MITC Utility MCC list includes 4812 to 4815


def test_rules_follow_each_issuers_own_category_terms(seed):
    """D86: a rule lists a category only where its source names or defines it."""
    amazon = rule(seed, "icici-amazon-pay-credit.other-spends.v1")["rule"]["excluded_categories"]
    assert "tax" in amazon and "government" not in amazon  # 'Tax-related payments' only
    for rid in ("hdfc-upi-rupay-credit.cashpoints-other.v1", "hdfc-millennia-credit.cashback-merchants.v1"):
        assert {"gift_cards", "gaming", "tax"} <= set(rule(seed, rid)["rule"]["excluded_categories"])
    assert "gift_cards" not in rule(seed, "hdfc-millennia-credit.cashback-other.v1")["rule"]["excluded_categories"]
    assert {"investments", "tolls"} <= set(rule(seed, "hdfc-millennia-debit.cashback-other.v1")["rule"]["excluded_categories"])
    axis = rule(seed, "axis-my-zone-credit.annual-milestone.v1")["rule"]["excluded_categories"]
    assert "gift_cards" in axis and "tolls" not in axis


def test_every_verified_figure_appears_in_a_quote(seed):
    """D38 for the seed itself: a verified earn rate or quota must appear literally in a quote."""
    for entry in seed["benefit_rules"]:
        if not entry["verified"]:
            continue
        r = entry["rule"]
        quotes = " ".join(c["quote"] for c in entry["citations"])
        figures = []
        if r["earn"] and r["earn"]["unit"] == "points":
            figures.append(str(r["earn"]["points"]))
        if r["earn"] and r["earn"]["unit"] == "paise":
            figures.append(f"{r['earn']['rate_bp'] / 100:g}%")
        if r["quota"] is not None:
            figures.append(str(r["quota"]))
        for fig in figures:
            assert fig in quotes, (r["id"], fig)


def test_record_names_match_the_runner_convention():
    assert seedtool.record_name("0100_catalog_spend_categories.sql") == "seed:0100_catalog_spend_categories"
    # Catalog files must sort before the lounge seed (0200_lounges), which relies on rupay-lounge and priority-pass.
    assert seedtool.SQL_FILES == sorted(seedtool.SQL_FILES)
    assert seedtool.SQL_FILES[-1] < "0200_lounges.sql"


ORIGINAL_CATEGORIES = {"dining", "education", "entertainment", "fuel", "government", "groceries", "insurance",
                       "jewellery", "online_shopping", "pharmacy", "rent", "travel", "utilities", "wallet_load"}
D85_CATEGORIES = {"apparel", "donations", "electronics", "gaming", "gift_cards", "healthcare", "investments",
                  "telecom", "transport"}
D86_CATEGORIES = {"tax", "tolls"}


def test_categories_added_later_go_into_their_own_file(seed):
    """The API applies a seed file once, so 0100 must keep the original list and D85's keys need a new file
    that already-seeded databases have not applied yet (db/seeds/README.md, "Changing seed data")."""
    files = seedtool.generate_sql(seed)
    first = files["0100_catalog_spend_categories.sql"]
    added = files["0101_catalog_spend_categories_d85.sql"]
    added86 = files["0102_catalog_spend_categories_d86.sql"]
    import re
    ids = lambda text: set(re.findall(r"^    \('([a-z_]+)',", text, re.M))
    assert ids(first) == ORIGINAL_CATEGORIES
    assert ids(added) == D85_CATEGORIES
    assert ids(added86) == D86_CATEGORIES
    assert {c["id"] for c in seed["spend_categories"]} == ORIGINAL_CATEGORIES | D85_CATEGORIES | D86_CATEGORIES
    assert list(seedtool.CATEGORY_FILES.values()) == [n for n in seedtool.SQL_FILES if "spend_categories" in n]


def test_unknown_added_by_is_rejected(seed):
    bad = copy.deepcopy(seed)
    bad["spend_categories"].append({"id": "pets", "name": "Pets", "added_by": "D999"})
    assert any("unknown added_by" in e for e in errors_of(bad))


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


@pytest.fixture()
def fresh_db_url():
    """A new database on the test server with db/migrations applied and nothing seeded."""
    import uuid

    import psycopg
    from psycopg import conninfo, sql

    name = f"seedtest_{uuid.uuid4().hex[:12]}"
    with psycopg.connect(DB_URL, autocommit=True) as admin:
        admin.execute(sql.SQL("CREATE DATABASE {}").format(sql.Identifier(name)))
    url = conninfo.make_conninfo(DB_URL, dbname=name)
    try:
        with psycopg.connect(url) as conn:
            for mig in sorted((seedtool.REPO / "db" / "migrations").glob("*.sql")):
                conn.execute(mig.read_text(encoding="utf-8"))
            conn.commit()
        yield url
    finally:
        with psycopg.connect(DB_URL, autocommit=True) as admin:
            admin.execute(sql.SQL("DROP DATABASE IF EXISTS {} WITH (FORCE)").format(sql.Identifier(name)))


@pytest.mark.skipif(not DB_URL, reason="SEED_TEST_DATABASE_URL not set")
def test_load_into_migrated_database_is_idempotent(seed, fresh_db_url):
    import psycopg

    with psycopg.connect(fresh_db_url) as conn:
        assert conn.execute("SELECT count(*) FROM card_products").fetchone()[0] == 0
    first = seedtool.load(fresh_db_url, seed)
    second = seedtool.load(fresh_db_url, seed)
    assert list(first) == seedtool.SQL_FILES
    assert all(v == 1 for v in first.values()), first
    assert all(v == 0 for v in second.values()), second
    with psycopg.connect(fresh_db_url) as conn:
        records = {r[0] for r in conn.execute("SELECT name FROM schema_migrations WHERE name LIKE 'seed:%'")}
        assert records == {seedtool.record_name(n) for n in seedtool.SQL_FILES}
        assert conn.execute("SELECT count(*) FROM card_products").fetchone()[0] == len(seed["products"])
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
            conn.execute((seedtool.SEEDS_ROOT / name).read_text(encoding="utf-8"))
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
