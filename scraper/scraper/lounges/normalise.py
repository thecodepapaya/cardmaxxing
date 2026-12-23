"""Normalisation of lounge names, terminals and location codes. Deterministic, no LLM."""

from __future__ import annotations

import re
import unicodedata

_TERMINAL_RE = re.compile(r"^(?:TERMINAL|TERM|T)?\s*-?\s*(\d+[A-Z]?|[A-Z])$")
_CODE_RE = re.compile(r"^[A-Z]{2,5}$")


def normalise_lounge_name(name: str) -> str:
    """server-interfaces.md 4.4: NFKD, drop non-ASCII marks, lowercase, '&' -> 'and',
    every non-alphanumeric run -> one space, strip."""
    decomposed = unicodedata.normalize("NFKD", name)
    ascii_only = "".join(c for c in decomposed if not unicodedata.combining(c) and ord(c) < 128)
    lowered = ascii_only.lower().replace("&", " and ")
    return " ".join(re.sub(r"[^a-z0-9]+", " ", lowered).split())


def normalise_terminal(raw: str | None) -> str | None:
    """'Terminal 1', 'T-1', 't1', '1' -> 'T1'; 'Terminal 2D' -> 'T2D'; unknown -> None.

    Anything that is not a number-with-optional-letter or one letter is reduced to its
    upper-case alphanumerics when that fits the database's 8 character limit.
    """
    if raw is None:
        return None
    text = unicodedata.normalize("NFKD", raw)
    text = "".join(c for c in text if ord(c) < 128).upper().strip()
    if not text:
        return None
    m = _TERMINAL_RE.match(text)
    if m:
        return "T" + m.group(1)
    cleaned = re.sub(r"[^A-Z0-9]+", "", text)
    if not cleaned or len(cleaned) > 8:
        return None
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
