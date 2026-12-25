"""The fixed instructions, reply schema and per-chunk message for listing pages."""

from __future__ import annotations

from collections.abc import Sequence

from scraper.discover.links import Anchor
from scraper.discover.names import NETWORKS
from scraper.extract.chunking import Chunk

SCHEMA_NAME = "listed_cards"
MAX_ANCHORS_IN_MESSAGE = 400
MAX_NAMES_IN_MESSAGE = 400

# Strict structured output: every property required, no extras. There is no id
# anywhere in it: code mints ids after identity matching.
REPLY_SCHEMA: dict = {
    "type": "object",
    "additionalProperties": False,
    "required": ["cards"],
    "properties": {
        "cards": {
            "type": "array",
            "items": {
                "type": "object",
                "additionalProperties": False,
                "required": ["name", "kind", "networks", "co_brand", "quote", "product_url"],
                "properties": {
                    "name": {"type": "string"},
                    "kind": {"type": "string", "enum": ["credit", "debit"]},
                    "networks": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "additionalProperties": False,
                            "required": ["network", "quote"],
                            "properties": {
                                "network": {"type": "string", "enum": list(NETWORKS)},
                                "quote": {"type": "string"},
                            },
                        },
                    },
                    "co_brand": {"type": ["string", "null"]},
                    "quote": {"type": "string"},
                    "product_url": {"type": ["string", "null"]},
                },
            },
        }
    },
}

SYSTEM_PROMPT = """You read one page of a bank's or card issuer's own website that lists \
the credit and debit cards it offers, for a card catalog. Reply with JSON matching the \
given schema: one item per card product the page lists.

Rules:
1. Only state what the page says. Never use outside knowledge. A card the page does not \
name is not in your reply, however well known it is. If unsure, leave the card out.
2. "name": the card's name copied character for character from the page text, as printed. \
Do not expand, shorten, translate or correct it, and do not add the issuer's name when the \
page does not print it there.
3. "quote": one short line copied character for character from the page text that names \
the card. It must contain the name. Do not paraphrase or join text from different places.
4. "kind": "credit" or "debit". Leave out prepaid, forex, gift and fleet cards, loans, \
accounts, offers, and headings that name a category of cards rather than one card.
5. "networks": every network the page says that card is issued on (visa, mastercard, \
rupay, amex, diners), each with "quote": one short line copied character for character \
from the page text that names the network for that card. A card offered on two networks \
has two entries. An empty list when the page does not say. Never guess a network from the \
card's tier, and never take one from text about where cards are accepted, about offers or \
about another card.
6. "co_brand": the partner brand of a co-branded card, copied as the page prints it, \
else null.
7. "product_url": the link to that card's own page, chosen from the list "Links on this \
page" and copied exactly. null when no listed link is that card's own page. Never write a \
URL that is not in the list, and never give one link to two cards.
8. Give each card once, also when it comes on several networks. An empty list is the right reply for a page that lists no cards.
9. You are not asked for ids, fees or benefits; give none."""


def user_message(
    *,
    issuer_name: str,
    page_url: str,
    chunk: Chunk,
    chunk_count: int,
    anchors: Sequence[Anchor],
    known_names: Sequence[str],
) -> str:
    """The chunk, the kept anchors and the names of this issuer's cards. Nothing
    about any other issuer."""
    lines = [
        f"Issuer: {issuer_name}",
        f"Page: {page_url} (part {chunk.index + 1} of {chunk_count})",
        "",
        "Cards of this issuer already known (use the same spelling only when the page does):",
    ]
    lines += [f"- {n}" for n in known_names[:MAX_NAMES_IN_MESSAGE]] or ["(none)"]
    lines += ["", "Links on this page (text | URL):"]
    lines += [f"- {a.text or '(no text)'} | {a.url}" for a in anchors[:MAX_ANCHORS_IN_MESSAGE]] or [
        "(none)"
    ]
    lines += ["", "Page text:", chunk.render()]
    return "\n".join(lines)
