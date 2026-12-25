import json
from datetime import date

import pytest

from scraper.extract.facts import (
    InvalidFact,
    KnownEntities,
    build_fact,
    db_effective_to,
    normalise_lounge_name,
)

KNOWN = KnownEntities(
    issuers=frozenset({"nwb"}),
    products=frozenset({"nwb-aurora-credit"}),
    programmes=frozenset({"visa-domestic-lounges", "railrest"}),
    categories=frozenset({"fuel", "rent", "dining"}),
)
SHA = "a" * 64


def item(**kw):
    base = {
        "entity_type": "card_product",
        "entity_id": "nwb-aurora-credit",
        "field": "fees",
        "value_json": json.dumps({"joining_paise": 100000, "annual_paise": 100000}),
        "effective_from": None,
        "effective_to": None,
        "page": 2,
        "quote": "Annual fee: Rs. 1,000 plus applicable taxes",
    }
    base.update(kw)
    return base


def build(**kw):
    return build_fact(item(**kw), document_sha256=SHA, chunk_pages=(1, 2), known=KNOWN)


def test_valid_product_fact():
    f = build()
    assert (f.entity_type, f.entity_id, f.field) == ("card_product", "nwb-aurora-credit", "fees")
    assert f.value == {"joining_paise": 100000, "annual_paise": 100000}
    assert f.citation.document_sha256 == SHA and f.citation.page == 2


@pytest.mark.parametrize(
    ("override", "message"),
    [
        ({"entity_type": "merchant"}, "entity_type"),
        ({"field": "colour"}, "unknown field"),
        ({"entity_id": "nwb-other-credit"}, "unknown card product"),
        ({"value_json": "{not json"}, "not valid JSON"),
        ({"value_json": json.dumps({"joining_paise": -1, "annual_paise": 0})}, "integer"),
        ({"value_json": json.dumps({"annual_paise": 0})}, "missing"),
        ({"effective_from": "2027-04-01", "effective_to": "2027-03-31"}, "before"),
        ({"effective_from": "1 April 2027"}, "YYYY-MM-DD"),
        ({"page": 0}, "page"),
        ({"field": "digital_only", "value_json": "true"}, "unknown field"),  # not in v1
        (
            {"entity_type": "lounge_programme", "entity_id": "railrest", "field": "name"},
            "entity_type",
        ),
    ],
)
def test_invalid_facts(override, message):
    with pytest.raises(InvalidFact, match=message):
        build(**override)


def test_issuer_grace_days():
    f = build(entity_type="issuer", entity_id="nwb", field="typical_grace_days", value_json="20")
    assert f.value == 20
    with pytest.raises(InvalidFact):
        build(entity_type="issuer", entity_id="nwb", field="typical_grace_days", value_json="90")


def test_dates_are_kept_inclusive_and_converted_for_the_database():
    f = build(effective_from="2027-01-01", effective_to="2027-03-31")
    assert f.effective_from == date(2027, 1, 1)
    assert f.effective_to == date(2027, 3, 31)
    assert db_effective_to(f.effective_to) == date(2027, 4, 1)
    assert db_effective_to(None) is None


def test_missing_page_defaults_to_the_only_page_of_the_chunk():
    f = build_fact(item(page=None), document_sha256=SHA, chunk_pages=(4,), known=KNOWN)
    assert f.citation.page == 4
    f = build_fact(item(page=None), document_sha256=SHA, chunk_pages=(4, 5), known=KNOWN)
    assert f.citation.page is None


def test_lounge_listing_id_is_rebuilt_from_the_value():
    value = {
        "name": "Sky Lounge (Domestic)",
        "location_code": "blr",
        "terminal": "T1",
        "kind": "airport",
        "zone": "domestic",
        "city": "Bengaluru",
    }
    f = build(
        entity_type="lounge_listing",
        entity_id="visa-domestic-lounges",
        field="listing",
        value_json=json.dumps(value),
    )
    assert f.entity_id == "visa-domestic-lounges:BLR/T1/domestic:sky lounge domestic"
    assert f.value["location_code"] == "BLR"
    with pytest.raises(InvalidFact, match="railway"):
        build(
            entity_type="lounge_listing",
            entity_id="railrest",
            field="listing",
            value_json=json.dumps({**value, "kind": "railway"}),
        )
    with pytest.raises(InvalidFact, match="programme"):
        build(
            entity_type="lounge_listing",
            entity_id="nope",
            field="listing",
            value_json=json.dumps(value),
        )


def test_normalise_lounge_name():
    assert normalise_lounge_name("  Caf\u00e9 & Rest -- Lounge (T2) ") == "cafe and rest lounge t2"


def test_card_programme():
    f = build(
        entity_type="card_programme",
        entity_id="nwb-aurora-credit:visa-domestic-lounges",
        field="link",
        value_json=json.dumps("nwb-aurora-credit.dom-lounge"),
    )
    assert f.entity_id == ("nwb-aurora-credit:visa-domestic-lounges:nwb-aurora-credit.dom-lounge")
    assert f.value == {"rule_series": "nwb-aurora-credit.dom-lounge", "zones": None, "except": []}
    with pytest.raises(InvalidFact, match="catalog id"):
        build(
            entity_type="card_programme",
            entity_id="nwb-aurora-credit:visa-domestic-lounges",
            field="link",
            value_json=json.dumps({"rule_series": "nwb-aurora-credit.dom-lounge"}),
        )
    with pytest.raises(InvalidFact, match="unknown lounge programme"):
        build(
            entity_type="card_programme",
            entity_id="nwb-aurora-credit:nope",
            field="link",
            value_json=json.dumps("nwb-aurora-credit.dom-lounge"),
        )


RULE = {
    "product_id": "nwb-aurora-credit",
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


def test_benefit_rule():
    f = build(
        entity_type="benefit_rule",
        entity_id="nwb-aurora-credit.dom-lounge",
        field="rule",
        value_json=json.dumps(RULE),
    )
    assert f.value == RULE


@pytest.mark.parametrize(
    ("change", "message"),
    [
        ({"quota": None}, "quota"),
        ({"benefit_type": "cashback"}, "earn"),
        ({"benefit_type": "milestone_reward", "spend_gate": None}, "spend_gate"),
        ({"cap": {"amount": 10}}, "cap needs earn"),
        ({"eligible_categories": ["fuel"]}, "both eligible and excluded"),
        ({"period": "fortnight"}, "one of"),
        ({"extra": 1}, "unknown keys"),
        ({"product_id": "Not An Id"}, "product_id"),
    ],
)
def test_benefit_rule_invalid(change, message):
    with pytest.raises(InvalidFact, match=message):
        build(
            entity_type="benefit_rule",
            entity_id="nwb-aurora-credit.dom-lounge",
            field="rule",
            value_json=json.dumps({**RULE, **change}),
        )


def test_benefit_rule_product_must_be_known_and_series_short():
    with pytest.raises(InvalidFact, match="unknown card product"):
        build(
            entity_type="benefit_rule",
            entity_id="nwb-aurora-credit.dom-lounge",
            field="rule",
            value_json=json.dumps({**RULE, "product_id": "other-card"}),
        )
    with pytest.raises(InvalidFact, match="60"):
        build(
            entity_type="benefit_rule",
            entity_id="nwb-aurora-credit." + "x" * 50,
            field="rule",
            value_json=json.dumps(RULE),
        )


EARN_RULE = {
    **RULE,
    "benefit_type": "reward_rate",
    "title": "Reward points on spends",
    "period": "statement_cycle",
    "quota": None,
    "spend_gate": None,
    "earn": {"unit": "points", "points": 2, "per_spend_paise": 15000},
    "cap": {"amount": 5000},
    "delivery": "reward_points",
}
MILESTONE_RULE = {
    **RULE,
    "benefit_type": "milestone_reward",
    "title": "Annual spend milestone",
    "period": "card_anniversary_year",
    "quota": None,
    "earn": None,
    "delivery": "voucher",
    "reward_description": "A Rs. 1,000 voucher",
}


def build_rule(value):
    return build(
        entity_type="benefit_rule",
        entity_id="nwb-aurora-credit.rule",
        field="rule",
        value_json=json.dumps(value),
    )


def test_earn_and_milestone_rules_are_accepted():
    assert build_rule(EARN_RULE).value == EARN_RULE
    assert build_rule(MILESTONE_RULE).value == MILESTONE_RULE


@pytest.mark.parametrize(
    ("value", "message"),
    [
        # Each of these passes the per-field checks; catalog.schema.json rejects them.
        ({**EARN_RULE, "quota": 5}, "no quota"),
        (
            {
                **EARN_RULE,
                "spend_gate": {"threshold_paise": 100, "measured_over": "current_period"},
            },
            "no quota and no spend_gate",
        ),
        ({**RULE, "earn": {"unit": "paise", "rate_bp": 100}}, "no earn"),
        ({**MILESTONE_RULE, "quota": 5}, "no quota and no earn"),
        ({**MILESTONE_RULE, "earn": {"unit": "paise", "rate_bp": 100}}, "no quota and no earn"),
        (
            {
                **RULE,
                "benefit_type": "welcome_benefit",
                "quota": 1,
                "earn": {"unit": "paise", "rate_bp": 100},
            },
            "earn has no quota",
        ),
        ({**MILESTONE_RULE, "reward_description": "x" * 201}, "200"),
    ],
)
def test_rules_the_snapshot_schema_rejects_are_invalid(value, message):
    with pytest.raises(InvalidFact, match=message):
        build_rule(value)


@pytest.mark.parametrize(
    ("change", "reason"),
    [
        (
            {
                "title": "No reward points on rent",
                "excluded_categories": ["rent"],
                "reward_description": "No reward points on Rent transactions.",
            },
            "exclusion_only.*excludes rent",
        ),
        # The excluded term fits no category: still no benefit, so not sent to review either.
        (
            {
                "title": "No reward points on EMI",
                "excluded_categories": ["emi"],
                "reward_description": "No reward points on EMI.",
            },
            "exclusion_only",
        ),
        (
            {"title": "CashPoints for UPI", "reward_description": "Earn CashPoints on UPI."},
            "no_rate_stated",
        ),
        (
            {
                "benefit_type": "milestone_reward",
                "title": "Quarterly spend milestone",
                "spend_gate": {"threshold_paise": 10000000, "measured_over": "current_period"},
            },
            "no_reward_stated",
        ),
    ],
)
def test_a_rule_that_gives_nothing_is_invalid(change, reason):
    base = {**EARN_RULE, "benefit_type": "other", "earn": None, "cap": None}
    base = {**base, "excluded_categories": [], "reward_description": None}
    with pytest.raises(InvalidFact, match=f"not a benefit .{reason}"):
        build_rule({**base, **change})


def test_accepted_rules_validate_against_the_catalog_schema():
    from jsonschema import Draft202012Validator

    from scraper.publish.validate import catalog_schema

    schema = catalog_schema()
    validator = Draft202012Validator(
        {"$schema": schema["$schema"], "$defs": schema["$defs"], "$ref": "#/$defs/benefit_rule"}
    )
    citation = {
        "source_id": "nwb-mitc",
        "tier": 1,
        "url": "https://example.com/mitc.pdf",
        "document_sha256": SHA,
        "page": 2,
        "quote": "Annual fee",
        "retrieved_at": "2026-12-23T00:00:00Z",
    }
    for value in (RULE, EARN_RULE, MILESTONE_RULE):
        f = build_rule(value)
        doc = {
            "id": "nwb-aurora-credit.rule.v1",
            "series": f.entity_id,
            **f.value,
            "effective_from": "2027-01-01",
            "effective_to": None,
            "citations": [citation],
        }
        assert list(validator.iter_errors(doc)) == []


def test_schema_check_catches_what_the_field_checks_miss():
    # Guard: the schema itself is consulted, not only the hand-written checks.
    from scraper.extract import facts

    with pytest.raises(InvalidFact, match=r"catalog\.schema\.json"):
        facts._check_against_schema({**RULE, "title": ""})


def test_series_must_belong_to_the_rule_product():
    known = KnownEntities(
        issuers=KNOWN.issuers,
        products=KNOWN.products | {"nwb-zenith-credit"},
        programmes=KNOWN.programmes,
        categories=KNOWN.categories,
    )
    with pytest.raises(InvalidFact, match="belongs to product"):
        build_fact(
            item(
                entity_type="benefit_rule",
                entity_id="nwb-zenith-credit.dom-lounge",
                field="rule",
                value_json=json.dumps(RULE),
            ),
            document_sha256=SHA,
            chunk_pages=(1,),
            known=known,
        )


def test_long_terminal_is_accepted():
    f = build(
        entity_type="lounge_listing",
        entity_id="visa-domestic-lounges",
        field="listing",
        value_json=json.dumps(
            {
                "name": "Skyline Lounge",
                "location_code": "BOM",
                "terminal": "Terminal 2, International Departures, Level 4",
                "kind": "airport",
                "zone": "international",
                "city": "Mumbai",
            }
        ),
    )
    assert f.value["terminal"] == "Terminal 2, International Departures, Level 4"


# ---------------------------------------------------------------------------
# Unmapped spend categories (D86): never fatal, never lost.
# ---------------------------------------------------------------------------


def test_unknown_category_key_is_stripped_and_carried():
    f = build_rule({**EARN_RULE, "eligible_categories": ["dining", "casino"],
                    "excluded_categories": ["fuel", "groceries"]})  # fmt: skip
    assert f.value["eligible_categories"] == ["dining"]
    assert f.value["excluded_categories"] == ["fuel"]
    assert f.unmapped_categories == (("eligible", "casino"), ("excluded", "groceries"))


def test_stripping_every_eligible_key_still_builds_a_valid_rule():
    # Empty eligible list means "all spend": the fact must go to review, and it
    # does, because it carries the unmapped term.
    f = build_rule({**EARN_RULE, "eligible_categories": ["casino"]})
    assert f.value["eligible_categories"] == []
    assert f.unmapped_categories == (("eligible", "casino"),)


def test_model_reported_unmapped_terms_are_kept():
    f = build_fact(
        item(
            entity_type="benefit_rule",
            entity_id="nwb-aurora-credit.rule",
            field="rule",
            value_json=json.dumps(EARN_RULE),
            unmapped_categories=[
                {"list": "excluded", "term": "  Bridge Fees, Road Fees and\nTolls "},
                {"list": "eligible", "term": "Quick commerce"},
                {"list": "eligible", "term": "quick COMMERCE"},  # repeat
            ],
        ),
        document_sha256=SHA,
        chunk_pages=(1, 2),
        known=KNOWN,
    )
    assert f.value == EARN_RULE
    assert f.unmapped_categories == (
        ("excluded", "Bridge Fees, Road Fees and Tolls"),
        ("eligible", "Quick commerce"),
    )


def test_bad_unmapped_items_are_ignored():
    f = build_fact(
        item(
            entity_type="benefit_rule",
            entity_id="nwb-aurora-credit.rule",
            field="rule",
            value_json=json.dumps(EARN_RULE),
            unmapped_categories=[
                {"list": "both", "term": "Rent"},
                {"list": "eligible", "term": "   "},
                {"list": "eligible", "term": 5},
                "Groceries",
                {"list": "excluded", "term": "x" * 200},
            ],
        ),
        document_sha256=SHA,
        chunk_pages=(1, 2),
        known=KNOWN,
    )
    [(lst, term)] = f.unmapped_categories
    assert lst == "excluded" and len(term) == 80
    # A list that is not a list at all counts as empty.
    g = build_fact(
        item(entity_type="benefit_rule", entity_id="nwb-aurora-credit.rule", field="rule",
             value_json=json.dumps(EARN_RULE), unmapped_categories="Groceries"),
        document_sha256=SHA, chunk_pages=(1, 2), known=KNOWN,
    )  # fmt: skip
    assert g.unmapped_categories == ()


def test_unmapped_terms_on_other_facts_are_ignored():
    f = build(unmapped_categories=[{"list": "eligible", "term": "Groceries"}])
    assert f.unmapped_categories == ()
    assert build().unmapped_categories == ()  # missing property is fine
