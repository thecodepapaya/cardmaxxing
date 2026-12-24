"""The reply schema and system prompt (D86: unmapped spend categories)."""

from scraper.extract.prompt import REPLY_SCHEMA, SYSTEM_PROMPT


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
    assert "MCC list" in text
    assert "not spend categories" in text
    for key in ("tolls", "tax", "gift_cards", "wallet_load", "gaming", "pharmacy"):
        assert key in text
    assert "FASTag are tolls" in text
    assert "9311" in text and "9313" in text
