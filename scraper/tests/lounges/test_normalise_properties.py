"""Property checks on lounge normalisation over a seeded corpus of synthetic names.

The extract stage keeps its own copy of the name rule (so it does not import the
lounges package); both build the same lounge_listing entity ids, so they must agree
on every input."""

from __future__ import annotations

import random
import re

import pytest

from scraper.extract.facts import normalise_lounge_name as extract_normalise
from scraper.lounges import (
    lounge_id_for,
    normalise_location_code,
    normalise_lounge_name,
    normalise_terminal,
)

ALPHABET = (
    "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    " \t\n&-_.,()/'!:"
    "\u00e9\u00e8\u00ea\u00f1\u00fc\u00e7\u00c5"  # precomposed accents
    "e\u0301a\u0300"  # decomposed accents
    "\u00a0\u2009\u200b"  # odd spaces
    "\uff21\uff42\uff13"  # full-width letters and digit
    "\ufb01"  # the 'fi' ligature
    "\u0928\u092e\u0938\u094d\u0924\u0947"  # Devanagari
    "\u2013\u2014\u00ae\u2122"  # dashes and marks
)
ID_RE = re.compile(r"^[a-z0-9][a-z0-9._-]{0,79}$")


def _corpus(n: int = 2000) -> list[str]:
    rng = random.Random(4004)
    fixed = [
        "Sky Lounge (Domestic)",
        "SKY  LOUNGE - domestic",
        "Caf\u00e9 & Rest",
        "Cafe\u0301 and Rest",
        "\uff34\uff11 Lounge",
        "",
        "   ",
        "&&&",
        "\u0928\u092e\u0938\u094d\u0924\u0947 Lounge",
    ]
    return fixed + [
        "".join(rng.choice(ALPHABET) for _ in range(rng.randrange(0, 40))) for _ in range(n)
    ]


CORPUS = _corpus()


def test_both_copies_of_the_name_rule_agree() -> None:
    for s in CORPUS:
        assert extract_normalise(s) == normalise_lounge_name(s), repr(s)


def test_name_output_shape_and_idempotence() -> None:
    for s in CORPUS:
        out = normalise_lounge_name(s)
        assert re.fullmatch(r"([a-z0-9]+( [a-z0-9]+)*)?", out), (s, out)
        assert normalise_lounge_name(out) == out


@pytest.mark.parametrize(
    ("a", "b"),
    [
        ("Sky Lounge (Domestic)", "sky lounge domestic"),
        ("Caf\u00e9 & Rest", "Cafe\u0301 and Rest"),  # NFC vs NFD and '&' vs 'and'
        ("\uff34\uff11 Lounge", "T1 Lounge"),  # full-width folds to ASCII
        ("\ufb01rst Lounge", "first lounge"),  # ligature folds
        ("Sky\u00a0Lounge", "Sky Lounge"),
        ("Sky\u2013Lounge", "Sky Lounge"),
    ],
)
def test_spellings_of_one_name_normalise_together(a, b) -> None:
    assert normalise_lounge_name(a) == normalise_lounge_name(b)


@pytest.mark.parametrize(
    ("a", "b"),
    [("Sky Lounge 1", "Sky Lounge 2"), ("Sky Lounge", "Sky Lounges"), ("Sky Lounge", "Skye Lounge")],
)
def test_different_names_stay_different(a, b) -> None:
    assert normalise_lounge_name(a) != normalise_lounge_name(b)


def test_terminal_output_shape_and_idempotence() -> None:
    for s in CORPUS:
        t = normalise_terminal(s)
        if t is None:
            continue
        assert re.fullmatch(r"[A-Z0-9]{1,8}", t), (s, t)
        assert any(ch.isdigit() for ch in t) or re.fullmatch(r"T[A-Z]", t), (s, t)
        assert normalise_terminal(t) == t, (s, t)


def test_location_code_output_shape() -> None:
    for s in CORPUS:
        code = normalise_location_code(s)
        if code is not None:
            assert re.fullmatch(r"[A-Z]{2,5}", code), (s, code)
            assert normalise_location_code(code) == code


def test_lounge_ids_are_catalog_ids() -> None:
    rng = random.Random(81)
    for s in CORPUS:
        name = normalise_lounge_name(s)
        if not name:
            continue
        code = rng.choice(["BLR", "DEL", "NDLS", "BOM", "MAA"])
        terminal = rng.choice([None, "T1", "T2D", "T3"])
        lounge_id = lounge_id_for(code, terminal, name)
        assert len(lounge_id) <= 80
        assert ID_RE.match(lounge_id), lounge_id
        assert lounge_id.startswith(f"{code.lower()}-{(terminal or 'x').lower()}-")
