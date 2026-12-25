"""The reply schema and system prompt (D86: unmapped spend categories)."""

from scraper.extract.chunking import chunk_pages
from scraper.extract.facts import BENEFIT_TYPES
from scraper.extract.prompt import (
    REPLY_SCHEMA,
    SYSTEM_PROMPT,
    EntityContext,
    RuleSeries,
    user_message,
)
from scraper.extract.text import Page


def test_reply_schema_requires_unmapped_categories_strictly():
    item = REPLY_SCHEMA["properties"]["facts"]["items"]
    assert "unmapped_categories" in item["required"]
    assert set(item["required"]) == set(item["properties"])
    prop = item["properties"]["unmapped_categories"]
    assert prop["type"] == "array"
    entry = prop["items"]
    assert entry["additionalProperties"] is False
    assert set(entry["required"]) == set(entry["properties"]) == {"list", "term"}
    assert entry["properties"]["list"]["enum"] == ["eligible", "excluded"]


def test_prompt_tells_the_model_not_to_force_categories():
    text = " ".join(SYSTEM_PROMPT.split())
    assert '"unmapped_categories"' in text
    assert "do not force it into one" in text
    assert "not spend categories" in text
    for key in ("tolls", "tax", "gift_cards", "wallet_load", "gaming", "pharmacy"):
        assert key in text
    assert "FASTag are tolls" in text


def test_prompt_leaves_the_mapping_of_codes_to_code():
    text = " ".join(SYSTEM_PROMPT.split())
    assert "MCC list" not in text and "9311" not in text
    assert "never turn a code into a category" in text
    for key in ("mcc_include", "mcc_exclude", "mcc_quote", "not_earned"):
        assert key in text
    assert "no accelerated points on" in text


def test_prompt_asks_for_one_line_quotes_and_known_series():
    text = " ".join(SYSTEM_PROMPT.split())
    assert "Copy it from one line of the page text as given" in text
    assert "never put a row back together" in text
    assert "the line with the lounge's name" in text
    assert "Never state one benefit under two ids" in text
    assert "What earns nothing is not a benefit" in text


def test_message_tells_the_networks_of_one_card_apart():
    products = [("p-credit", "P Card", "visa"), ("p-credit-rupay", "P Card", "rupay")]
    [chunk] = chunk_pages([Page(1, "text")])
    message = user_message(EntityContext([], products, "hint"), chunk, 1)
    assert '{"id": "p-credit", "name": "P Card", "network": "visa"}' in message
    assert '{"id": "p-credit-rupay", "name": "P Card", "network": "rupay"}' in message


def test_message_lists_the_known_rule_series():
    rule = RuleSeries("p.base", "p", "cashback", "1% on other spends")
    ctx = EntityContext([], [], "hint", rule_series=[rule])
    [chunk] = chunk_pages([Page(1, "text")])
    assert (
        '"known_rule_series": [{"id": "p.base", "product_id": "p",'
        ' "benefit_type": "cashback", "title": "1% on other spends"}]'
    ) in user_message(ctx, chunk, 1)


def test_prompt_names_every_kind_of_benefit_and_gives_no_list_ids():
    for kind in BENEFIT_TYPES:
        assert kind in SYSTEM_PROMPT
    assert "more_quotes" in SYSTEM_PROMPT and "unexpressed" in SYSTEM_PROMPT
    [chunk] = chunk_pages([Page(1, "text")])
    message = user_message(EntityContext([], [], "hint"), chunk, 1)
    assert "lounge_programme" not in message and "lounge_lists_so_far" not in message
    message = user_message(EntityContext([], [], "hint", lounge_lists=["Set A"]), chunk, 1)
    assert '"lounge_lists_so_far": ["Set A"]' in message


def test_prompt_stays_short():
    # About 2,400 tokens, paid for every part of every document.
    assert len(SYSTEM_PROMPT) < 10_000
