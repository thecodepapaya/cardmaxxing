"""The fixed instructions, reply schema and per-chunk message for the model."""

from __future__ import annotations

import json
from collections.abc import Sequence
from dataclasses import asdict, dataclass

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
                    "unmapped_categories",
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
                    # Spend terms of a benefit_rule or not_earned that fit no listed
                    # category (D86); [] for every other fact. Missing counts as empty.
                    "unmapped_categories": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "additionalProperties": False,
                            "required": ["list", "term"],
                            "properties": {
                                "list": {"type": "string", "enum": ["eligible", "excluded"]},
                                "term": {"type": "string"},
                            },
                        },
                    },
                },
            },
        }
    },
}

_FIELD_LINES = "\n".join(f"- {entity}: {', '.join(fields)}" for entity, fields in FIELDS.items())

SYSTEM_PROMPT = f"""You extract facts about Indian credit and debit cards from one public \
document (an issuer's terms, a key-facts sheet, a product page, or a lounge list) \
for a card catalog. Reply with JSON matching the given schema.

Rules:
1. Only state what the document says. Never use outside knowledge. If unsure, leave the fact out.
2. Every fact needs "quote": a short passage copied character for character from the \
document text that states the fact. Do not paraphrase, fix typos, change case, \
reorder words or join text from different places. Copy it from one line of the page \
text as given. Only a sentence that wraps may run on into the lines right after it, \
complete and in order. In a table or list one row is often spread over several lines \
with other cells in between: never put a row back together. Quote only the single line \
that holds the key value (for a lounge, the line with the lounge's name), even when the \
other values of the fact stand on other lines. A quote that is not found literally on \
its page is not accepted.
3. "page" is the number from the "=== Page N ===" header above the quoted text.
4. "value_json" is the value encoded as a JSON string, for example "true", "15", \
"\\"Aurora\\"", or an object.
5. Money is an integer number of paise: Rs. 1,000 is 100000.
6. Dates are YYYY-MM-DD. "effective_from" and "effective_to" are the first and last \
day (inclusive) the document says the fact applies; null when it does not say.
7. Use only the entity ids listed in the message. Skip facts about anything else. Two \
card_products with the same name and different "network" are one card issued on two \
networks: state a fact the document gives for one network for that id only, and a fact it \
gives for the card as a whole once for each of the ids.

Entity types and their fields:
{_FIELD_LINES}

Value shapes:
- issuer, field "typical_grace_days": integer days from statement date to payment due \
date (0 to 60), or null.
- card_product, field "fees": {{"joining_paise": int, "annual_paise": int}}.
- card_product, field "not_earned": {{"categories": [spend_categories ids], "mcc": [codes], \
"mcc_quote": see below}}: what the document says the card as a whole earns no reward on, \
whether or not it also gives rates. One fact for each card it applies to, naming everything \
listed; "quote" is the line or list that says it. Not for something that only one rate, \
offer or milestone leaves out, and not for "no accelerated points on" or "no bonus points \
on": the card still earns its base rate there.
- benefit_rule: entity_id is the rule series, a stable lower-case id of at most 60 \
characters, "<card_product_id>.<slug>" (e.g. "<product>.dom-lounge"); field "rule"; value \
object with exactly: product_id, benefit_type ({" | ".join(BENEFIT_TYPES)}), \
title (max 80 chars), period ({" | ".join(PERIODS)}), quota (int or null), \
spend_gate ({{"threshold_paise", "measured_over": previous_period | current_period}} or null), \
earn ({{"unit": "paise", "rate_bp"}} or {{"unit": "points", "points", "per_spend_paise"}} \
or null), cap ({{"amount"}} in the earn unit, or null), eligible_categories and \
excluded_categories (lists of spend_categories ids, only those listed in the message), \
eligible_merchants (list of lower-case merchant keys), upi_spend_counts \
(bool), delivery ({" | ".join(DELIVERIES)}), reward_description (string of at most 200 \
characters, or null). Lounge benefits have a quota and earn null. Earn benefits \
(reward_rate, cashback, fuel_surcharge_waiver, or any rule with earn) have earn, and quota \
and spend_gate null. milestone_reward and fee_waiver have a spend_gate, and quota and earn \
null. cap is null unless there is earn. Three more keys only when the document prints \
merchant category codes for the rule: mcc_include (codes that earn or count), mcc_exclude \
(codes that do not) and mcc_quote.
- Merchant category codes (MCC, four digits): copy every code the document gives for the \
fact, as a string "6513", or "3000-3299" for a printed range. Never add a code the document \
does not print, and never turn a code into a category or a category into a code: name \
categories from the document's words only. When the codes stand in another place of the \
document than "quote", add "mcc_quote": {{"page": int, "quote": the passage with the codes, \
copied character for character}}. The rule that a quote is one line does not hold for a list \
of codes: copy its lines one after the other, complete and in order.
- A benefit_rule states something the cardholder gets: an earn rate, a number of uses, or \
a reward or waiver that "reward_description" names (always fill it in for \
milestone_reward, welcome_benefit and other). What earns nothing is not a benefit: never \
make a rule such as "No reward points on rent". Put that category in "excluded_categories" \
of the card's earning rules, when this document gives their rates, and state it in \
"not_earned" when it holds for the card as a whole. Do not make a rule that only says the card earns points or cashback without a rate.
- Rule series ids: "known_rule_series" in the message lists the rules already recorded, \
with their product, benefit_type and title. When the document describes the same benefit \
of the same product, use that id exactly as listed, even if the document words it \
differently or gives other numbers. Make a new id only for a benefit that is not listed. \
Never state one benefit under two ids.
- Spend categories of a benefit_rule or not_earned: the document is the authority. Name a category only \
when the document names or defines it, and map the document's spend wording to a listed \
category only where the document's own wording fits that category's name; list every listed category the term covers. When \
a term the document uses for a rate, cap, exclusion, milestone or fee waiver fits no \
listed category, do not force it into one: leave it out of the category list and put \
the document's own term, copied as written, in "unmapped_categories" with the list it \
belonged to ("eligible" or "excluded"; always "excluded" for not_earned). Payments that are not purchases (EMI, cash \
advances, card bill or outstanding payments, fees and charges, international spend) are \
not spend categories: leave them out entirely and do not report them as unmapped. When \
the categories are what the fact is about, "quote" is the passage that names or defines \
them. Every other fact has "unmapped_categories": []. Hints: \
"utility" is utilities, plus telecom only when the document puts telecom, mobile, \
recharge, DTH or broadband under it; medicines are pharmacy, hospitals and diagnostics \
are healthcare; cabs, metro, bus and parking are transport; road and bridge tolls and \
FASTag are tolls; flights, hotels and rail are travel; tax payments are tax, other \
government fees, challans and services are government (plain "govt related transactions" \
covers both government and tax); gift cards, vouchers and prepaid card loads are gift_cards, \
wallet loads are wallet_load; skill-based or online gaming is gaming.
- lounge_listing: entity_id is the lounge programme id whose list this is; field "listing"; \
value {{"name", "location_code" (IATA airport code or railway station code, upper case), \
"terminal" (e.g. "T1" or null), "kind" (airport | railway), "zone" (domestic | \
international, or null; always null for railway), "city"}}. One fact per lounge.
- card_programme: entity_id "<card_product_id>:<programme_id>"; field "rule_series"; value \
the benefit rule series (a string) whose quota is spent at that programme's lounges.

If the document holds no facts about the listed entities, reply {{"facts": []}}."""


@dataclass(frozen=True)
class RuleSeries:
    """A benefit rule the catalog already has, so the model can reuse its id."""

    id: str
    product_id: str
    benefit_type: str
    title: str


@dataclass(frozen=True)
class EntityContext:
    """What the model is told about the catalog's known entities."""

    issuers: Sequence[tuple[str, str]]  # (id, name)
    products: Sequence[tuple[str, str, str]]  # (id, name, network)
    programmes: Sequence[tuple[str, str]]
    source_hint: str  # what this source is about
    categories: Sequence[tuple[str, str]] = ()  # spend_categories (id, name)
    rule_series: Sequence[RuleSeries] = ()  # benefit rules already recorded


def user_message(ctx: EntityContext, chunk: Chunk, total_chunks: int) -> str:
    known = {
        "issuers": [{"id": i, "name": n} for i, n in ctx.issuers],
        "card_products": [{"id": i, "name": n, "network": w} for i, n, w in ctx.products],
        "lounge_programmes": [{"id": i, "name": n} for i, n in ctx.programmes],
        "spend_categories": [{"id": i, "name": n} for i, n in ctx.categories],
        "known_rule_series": [asdict(r) for r in ctx.rule_series],
    }
    return (
        f"Source: {ctx.source_hint}\n"
        f"Known entities:\n{json.dumps(known, ensure_ascii=False)}\n\n"
        f"Document part {chunk.index + 1} of {total_chunks}, pages "
        f"{', '.join(str(p) for p in chunk.pages)}:\n\n{chunk.render()}"
    )
