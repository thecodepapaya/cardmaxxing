"""Card names: folding, identity matching, ids and networks. Deterministic, no model.

Nothing here knows a bank or a card. The only word lists are the generic words
of a card's name ("card", "credit", "debit") and the five networks the catalog
schema has.
"""

from __future__ import annotations

import re
from collections.abc import Collection, Iterable, Sequence

from scraper.lounges.normalise import normalise_lounge_name

# Words every card name may carry and that tell two cards apart from nothing.
GENERIC_WORDS = frozenset({"card", "cards", "credit", "debit"})

# The catalog's networks and the ways a page spells each, folded (see fold()).
NETWORK_SPELLINGS: dict[str, tuple[str, ...]] = {
    "visa": ("visa",),
    "mastercard": ("mastercard", "master card"),
    "rupay": ("rupay",),
    "amex": ("amex", "american express"),
    "diners": ("diners",),
}
NETWORKS = tuple(NETWORK_SPELLINGS)

ID_MAX = 80
SHORT_NAME_MAX = 40
_ID_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{0,79}$")


def fold(text: str) -> str:
    """Lower-case ASCII words separated by single spaces (normalise_lounge_name)."""
    return normalise_lounge_name(text)


def _remove_phrase(tokens: list[str], phrase: Sequence[str]) -> list[str]:
    """`tokens` without any run equal to `phrase`."""
    if not phrase:
        return tokens
    out: list[str] = []
    i, n = 0, len(phrase)
    while i < len(tokens):
        if tokens[i : i + n] == list(phrase):
            i += n
        else:
            out.append(tokens[i])
            i += 1
    return out


def name_tokens(name: str, issuer_names: Iterable[str]) -> tuple[str, ...]:
    """The words that identify a card among its issuer's cards, in order.

    The folded name without the issuer's own names (longest first, so "Northwind
    Bank" goes before "Northwind") and without the generic words. A name made of
    nothing else keeps its folded words, so it is never empty for a real name.
    """
    tokens = fold(name).split()
    stripped = tokens
    for phrase in sorted({fold(n) for n in issuer_names if n}, key=len, reverse=True):
        stripped = _remove_phrase(stripped, phrase.split())
    stripped = [t for t in stripped if t not in GENERIC_WORDS]
    return tuple(stripped or tokens)


def name_key(name: str, issuer_names: Iterable[str]) -> str:
    return " ".join(name_tokens(name, issuer_names))


def near_match(a: Collection[str], b: Collection[str]) -> bool:
    """The same set of name tokens but for one, either way: one set is the other
    plus exactly one token, and they share at least one."""
    sa, sb = set(a), set(b)
    return bool(sa & sb) and len(sa ^ sb) == 1 and (sa <= sb or sb <= sa)


def contains_words(folded_text: str, folded_phrase: str) -> bool:
    """True when `folded_phrase` occurs in `folded_text` on word boundaries."""
    return bool(folded_phrase) and f" {folded_phrase} " in f" {folded_text} "


def networks_named(text: str) -> list[str]:
    """The networks `text` names as words, in the catalog's order."""
    folded = fold(text)
    return [
        network
        for network, spellings in NETWORK_SPELLINGS.items()
        if any(contains_words(folded, s) for s in spellings)
    ]


def variant_key(name: str, issuer_names: Iterable[str]) -> str:
    """What is left of a card's identifying words without any network's name: equal
    for "RuPay Platinum Debit Card" and "Platinum Debit Card". Cards of one issuer
    and kind with the same key are one card on several networks (may be empty)."""
    phrases = sorted({fold(n) for n in issuer_names if n}, key=len, reverse=True)
    phrases += [s for spellings in NETWORK_SPELLINGS.values() for s in spellings]
    tokens = fold(name).split()
    for phrase in phrases:
        tokens = _remove_phrase(tokens, phrase.split())
    return " ".join(t for t in tokens if t not in GENERIC_WORDS)


def variant_id(card_id: str, network: str, known_ids: Collection[str]) -> str:
    """The id of `card_id` on another network: ``<base id>-<network>``, cut to 80
    characters. Always the same for the same card and network, so a variant is never
    minted twice; a variant's own variants hang off the same base."""
    base = card_id
    for n in NETWORKS:
        if card_id.endswith(f"-{n}") and card_id.removesuffix(f"-{n}") in known_ids:
            base = card_id.removesuffix(f"-{n}")
            break
    tail = f"-{network}"
    return base[: ID_MAX - len(tail)].rstrip("-") + tail


def short_name(name: str, issuer_names: Iterable[str]) -> str:
    """The name without the issuer prefix, cut to 40 characters."""
    text = " ".join(name.split())
    for prefix in sorted({" ".join(n.split()) for n in issuer_names if n}, key=len, reverse=True):
        if len(text) > len(prefix) and text[: len(prefix)].casefold() == prefix.casefold():
            rest = text[len(prefix) :]
            if rest[:1].isspace() or rest[:1] in "-:,":
                text = rest.lstrip(" -:,")
                break
    text = text or " ".join(name.split())
    return text[:SHORT_NAME_MAX].rstrip() or text[:SHORT_NAME_MAX]


def mint_id(
    issuer_id: str, name: str, kind: str, issuer_names: Iterable[str], taken: Collection[str]
) -> str:
    """``<issuer_id>-<slug of name>-<credit|debit>``, at most 80 characters, with
    ``-2``, ``-3``... when `taken` holds it. The slug is the name's identifying
    words (name_tokens), so the issuer is not said twice. Code mints every id;
    the model never supplies one.
    """
    slug = "-".join(name_tokens(name, issuer_names)) or "card"
    suffix = f"-{kind}"
    room = ID_MAX - len(issuer_id) - 1 - len(suffix)
    if room < 1:
        raise ValueError(f"issuer id {issuer_id!r} leaves no room for a card id")
    base = f"{issuer_id}-{slug[:room].strip('-') or 'card'}{suffix}"
    candidate, n = base, 1
    while candidate in taken:
        n += 1
        tail = f"-{n}"
        candidate = base[: ID_MAX - len(tail)].rstrip("-") + tail
    if not _ID_RE.match(candidate):
        raise ValueError(f"cannot mint a card id from issuer {issuer_id!r}")
    return candidate
