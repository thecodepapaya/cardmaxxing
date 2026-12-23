"""The fixed instructions, reply schema and per-chunk message for the model."""

from __future__ import annotations

import json
from collections.abc import Sequence
from dataclasses import dataclass

from scraper.extract.chunking import Chunk
from scraper.extract.facts import BENEFIT_TYPES, DELIVERIES, FIELDS, PERIODS

SCHEMA_NAME = "catalog_facts"

# Strict structured-output schema: every property required, no extras. The
# value travels as a JSON string because strict mode cannot express "any JSON".
REPLY_SCHEMA: dict = {
    "type": "object",
    "additionalProperties": False,
    "required": ["facts"],
    "properties": {
        "facts": {
            "type": "array",
            "items": {
                "type": "object",
                "additionalProperties": False,
                "required": [
                    "entity_type",
                    "entity_id",
                    "field",
                    "value_json",
                    "effective_from",
                    "effective_to",
                    "page",
                    "quote",
                ],
                "properties": {
                    "entity_type": {"type": "string", "enum": list(FIELDS)},
                    "entity_id": {"type": "string"},
                    "field": {"type": "string"},
                    "value_json": {"type": "string"},
                    "effective_from": {"type": ["string", "null"]},
                    "effective_to": {"type": ["string", "null"]},
                    "page": {"type": ["integer", "null"]},
                    "quote": {"type": "string"},
                },
            },
        }
    },
}

_FIELD_LINES = "\n".join(
    f"- {entity}: {', '.join(fields)}" for entity, fields in FIELDS.items()
)

SYSTEM_PROMPT = f"""You extract facts about Indian credit and debit cards from one public \
document (an issuer's terms, a key-facts sheet, a product page, or a lounge list) \
for a card catalog. Reply with JSON matching the given schema.

Rules:
1. Only state what the document says. Never use outside knowledge. If unsure, leave the fact out.
2. Every fact needs "quote": a short passage copied character for character from the \
document text that states the fact. Do not paraphrase, fix typos, change case, \
reorder words or join text from different places. Facts whose quote is not found \
literally in the document are discarded.
3. "page" is the number from the "=== Page N ===" header above the quoted text.
4. "value_json" is the value encoded as a JSON string, for example "true", "15", \
"\\"Aurora\\"", or an object.
5. Money is an integer number of paise: Rs. 1,000 is 100000.
6. Dates are YYYY-MM-DD. "effective_from" and "effective_to" are the first and last \
day (inclusive) the document says the fact applies; null when it does not say.
7. Use only the entity ids listed in the message. Skip facts about anything else.

Entity types and their fields:
{_FIELD_LINES}

Value shapes:
- issuer.typical_grace_days: integer days from statement date to payment due date.
- card_product.fees: {{"joining_paise": int, "annual_paise": int}}. aliases: list of strings.
- card_product.kind: credit | debit. network: visa | mastercard | rupay | amex | diners.
- lounge_programme.operator: visa | mastercard | rupay | amex | diners | aggregator | issuer.
- lounge_listing: entity_id is the lounge programme id whose list this is; field "listing"; \
value {{"name", "location_code" (IATA airport code or railway station code, upper case), \
"terminal" (e.g. "T1" or null), "kind" (airport | railway), "zone" (domestic | \
international, null for railway), "city"}}. One fact per lounge.
- card_programme: entity_id "<card_product_id>:<programme_id>"; field "link"; value \
{{"rule_series": "<card_product_id>.<slug>"}}, the benefit rule series whose quota is \
spent at that programme's lounges.
- benefit_rule: entity_id is the rule series "<card_product_id>.<slug>" (lower case, \
stable, e.g. "<product>.dom-lounge"); field "rule"; value object with exactly: \
benefit_type ({" | ".join(BENEFIT_TYPES)}), title (max 80 chars), \
period ({" | ".join(PERIODS)}), quota (int or null), \
spend_gate ({{"threshold_paise", "measured_over": previous_period | current_period}} or null), \
earn ({{"unit": "paise", "rate_bp"}} or {{"unit": "points", "points", "per_spend_paise"}} \
or null), cap ({{"amount"}} in the earn unit, or null), eligible_categories, \
eligible_merchants, excluded_categories (lists of snake_case keys), upi_spend_counts \
(bool), delivery ({" | ".join(DELIVERIES)}), reward_description (string or null).

If the document holds no facts about the listed entities, reply {{"facts": []}}."""


@dataclass(frozen=True)
class EntityContext:
    """What the model is told about the catalog's known entities."""

    issuers: Sequence[tuple[str, str]]  # (id, name)
    products: Sequence[tuple[str, str]]
    programmes: Sequence[tuple[str, str]]
    source_hint: str  # what this source is about


def user_message(ctx: EntityContext, chunk: Chunk, total_chunks: int) -> str:
    known = {
        "issuers": [{"id": i, "name": n} for i, n in ctx.issuers],
        "card_products": [{"id": i, "name": n} for i, n in ctx.products],
        "lounge_programmes": [{"id": i, "name": n} for i, n in ctx.programmes],
    }
    return (
        f"Source: {ctx.source_hint}\n"
        f"Known entities:\n{json.dumps(known, ensure_ascii=False)}\n\n"
        f"Document part {chunk.index + 1} of {total_chunks}, pages "
        f"{', '.join(str(p) for p in chunk.pages)}:\n\n{chunk.render()}"
    )
