import pytest

from scraper.lounges import (
    lounge_id_for,
    normalise_location_code,
    normalise_lounge_name,
    normalise_terminal,
)


@pytest.mark.parametrize(
    ("raw", "want"),
    [
        ("Plaza Premium Lounge", "plaza premium lounge"),
        ("  Travel Club & Bar -- T1 ", "travel club and bar t1"),
        ("Encalm Priv\u00e9", "encalm prive"),
        ("A.B.C   Lounge!", "a b c lounge"),
        ("!!!", ""),
    ],
)
def test_normalise_name(raw, want):
    assert normalise_lounge_name(raw) == want


@pytest.mark.parametrize(
    ("raw", "want"),
    [
        ("Terminal 1", "T1"),
        ("terminal-2", "T2"),
        ("T-3", "T3"),
        ("t1", "T1"),
        ("1", "T1"),
        ("Terminal 2D", "T2D"),
        ("B", None),
        ("Intl", None),
        ("", None),
        (None, None),
        ("a very long terminal name", None),
        ("T", None),
        ("Domestic", None),
        ("Terminal A", "TA"),
    ],
)
def test_normalise_terminal(raw, want):
    assert normalise_terminal(raw) == want


def test_location_code():
    assert normalise_location_code(" del ") == "DEL"
    assert normalise_location_code("D3L") is None
    assert normalise_location_code("TOOLONG") is None
    assert normalise_location_code(None) is None


def test_lounge_id():
    assert lounge_id_for("DEL", "T3", "plaza premium") == "del-t3-plaza-premium"
    assert lounge_id_for("BOM", None, "x") == "bom-x-x"
    assert len(lounge_id_for("BOM", None, "word " * 40)) == 80
