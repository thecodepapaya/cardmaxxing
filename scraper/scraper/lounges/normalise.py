"""Normalisation of lounge names, terminals and location codes. Deterministic, no LLM."""

from __future__ import annotations

import re
import unicodedata
from collections.abc import Mapping
from typing import Any

# A letter-only terminal needs an explicit prefix ("Terminal A", "T-B"); a bare number is fine.
_TERMINAL_RE = re.compile(r"^(?:(?:TERMINAL|TERM|T)\s*-?\s*(\d+[A-Z]?|[A-Z])|(\d+[A-Z]?))$")
_CODE_RE = re.compile(r"^[A-Z]{2,5}$")


def normalise_lounge_name(name: str) -> str:
    """server-interfaces.md 4.4: NFKD, drop non-ASCII marks, lowercase, '&' -> 'and',
    every non-alphanumeric run -> one space, strip."""
    decomposed = unicodedata.normalize("NFKD", name)
    # Only combining marks are dropped; any other non-ASCII character (a curly apostrophe,
    # an en dash) is a separator like any other non-alphanumeric character.
    unmarked = "".join(c for c in decomposed if not unicodedata.combining(c))
    lowered = unmarked.lower().replace("&", " and ")
    return " ".join(re.sub(r"[^a-z0-9]+", " ", lowered).split())


def normalise_terminal(raw: str | None) -> str | None:
    """'Terminal 1', 'T-1', 't1', '1' -> 'T1'; 'Terminal 2D' -> 'T2D'; unknown -> None.

    Other labels that contain a digit are reduced to their upper-case alphanumerics when
    that fits the database's 8 character limit; labels without a digit give None.
    """
    if raw is None:
        return None
    text = unicodedata.normalize("NFKD", raw)
    text = "".join(c for c in text if ord(c) < 128).upper().strip()
    if not text:
        return None
    m = _TERMINAL_RE.match(text)
    if m:
        return "T" + (m.group(1) or m.group(2))
    cleaned = re.sub(r"[^A-Z0-9]+", "", text)
    # '1-A', '1 A' and 'Terminal 2 D' are spellings of '1A' and '2D': same label, same result.
    m = _TERMINAL_RE.match(cleaned)
    if m:
        return "T" + (m.group(1) or m.group(2))
    if not cleaned or len(cleaned) > 8 or not any(ch.isdigit() for ch in cleaned):
        return None  # words such as "Domestic" or a lone "T" are not terminal labels
    return cleaned


def normalise_location_code(raw: str | None) -> str | None:
    """Upper-case airport IATA code or railway station code; None when it is not 2-5 letters."""
    if raw is None:
        return None
    code = raw.strip().upper()
    return code if _CODE_RE.match(code) else None


def lounge_id_for(location_code: str, terminal: str | None, normalised_name: str) -> str:
    """server-interfaces.md 4.4 id: <code lower>-<terminal lower or x>-<name with '-'>, 80 chars."""
    raw = f"{location_code.lower()}-{(terminal or 'x').lower()}-{normalised_name.replace(' ', '-')}"
    return raw[:80]


def listing_entity_id(programme_id: str, value: Mapping[str, Any]) -> str:
    """The entity id of a lounge_listing fact (server-interfaces.md 4.4):
    ``<programme_id>:<CODE>/<terminal or x>/<zone or x>:<normalised name>``.

    Three ':' separated parts with the name last, as the review page reads them."""
    terminal = normalise_terminal(value["terminal"]) or "x"
    place = f"{value['location_code']}/{terminal}/{value['zone'] or 'x'}"
    return f"{programme_id}:{place}:{normalise_lounge_name(value['name'])}"
