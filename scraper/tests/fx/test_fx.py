"""The rate table (data-pack.md section 15). recorded/ holds the first twelve days of
the ECB's file as served on 2026-12-25; no test uses the network."""

import io
import json
from datetime import date, timedelta
from pathlib import Path

import httpx
import pytest

from scraper.core.cli import main
from scraper.fx import (
    DAILY_URL,
    HISTORY_URL,
    fetch,
    merge,
    next_part,
    nightly,
    parse,
    read_part,
    screen,
    write_part,
)
from scraper.pack.canonical import PackError, canonical
from scraper.pack.fx_rates import KEEP_DAYS, MAX_BYTES, MAX_MICROS

RECORDED = (Path(__file__).parent / "recorded" / "eurofxref-hist-90d.xml").read_bytes()
BUNDLED = Path(__file__).parents[3] / "data" / "pack" / "fx_rates.json"
NEWEST = date(2026, 12, 24)


def client(answer):
    return httpx.Client(transport=httpx.MockTransport(answer))


def cube(day: str, **rates: str) -> bytes:
    inner = "".join(f'<Cube currency="{c}" rate="{r}"/>' for c, r in rates.items())
    return (
        '<gesmes:Envelope xmlns:gesmes="http://www.gesmes.org/xml/2002-08-01"'
        ' xmlns="http://www.ecb.int/vocabulary/2002-08-01/eurofxref">'
        f'<Cube><Cube time="{day}">{inner}</Cube></Cube></gesmes:Envelope>'
    ).encode()


def test_the_recorded_file_is_crossed_to_the_rupee():
    table = parse(RECORDED)
    assert len(table) == 12 and max(table) == NEWEST
    rates = table[NEWEST]
    # INR 99.3505 and USD 1.0695 to the euro.
    assert rates["EUR"] == 99_350_500
    assert rates["USD"] == round(99.3505 / 1.0695 * 1_000_000)
    assert rates["JPY"] == round(99.3505 / 173.21 * 1_000_000)
    assert "INR" not in rates


def test_currencies_held_at_a_fixed_rate_are_added_from_their_anchor():
    rates = parse(RECORDED)[NEWEST]
    assert rates["AED"] == round(99.3505 / 1.0695 / 3.6725 * 1_000_000)
    assert rates["OMR"] == round(99.3505 / 1.0695 / 0.3845 * 1_000_000)
    assert rates["BND"] == rates["SGD"]
    assert (rates["BTN"], rates["NPR"]) == (1_000_000, 625_000)
    # Not fixed, and not quoted: left out, never guessed.
    assert not {"KWD", "LKR", "VND"} & set(rates)


def test_a_quoted_rate_wins_over_a_fixed_one_and_a_missing_anchor_adds_nothing():
    rates = parse(cube("2026-12-24", INR="100", AED="4"))[NEWEST]
    assert rates["AED"] == 25_000_000
    assert "SAR" not in rates


@pytest.mark.parametrize(
    "content",
    [
        b"",
        b"<html>busy</html>",
        cube("2026-12-24", USD="1.07"),
        cube("2026-13-01", INR="99"),
        cube("2026-12-24", INR="99", USD="0"),
        cube("2026-12-24", INR="99", USD="n/a"),
        cube("2026-12-24", INR="99", USD="-1.07"),
        cube("2026-12-24", INR="99", USD="1e-300"),
        cube("2026-12-24", INR="0"),
        cube("2026-12-24", INR="99")[:-30],
        b'<?xml version="1.0" encoding="no-such"?><a/>',
        b'<!DOCTYPE x [<!ENTITY a "b">]>' + cube("2026-12-24", INR="99"),
    ],
)
def test_a_file_that_is_not_as_expected_is_refused(content):
    with pytest.raises(PackError):
        parse(content)


def test_the_same_table_gives_the_same_bytes_and_reads_back():
    table = parse(RECORDED)
    content = write_part(table)
    assert content == write_part(dict(reversed(table.items())))
    assert read_part(content) == table


def test_merging_keeps_what_was_known_and_drops_what_is_too_old():
    old, edge = NEWEST - timedelta(days=KEEP_DAYS + 1), NEWEST - timedelta(days=KEEP_DAYS)
    merged = merge({old: {"USD": 1}, edge: {"USD": 2}, NEWEST: {"USD": 3}}, {NEWEST: {"USD": 4}})
    assert merged == {edge: {"USD": 2}, NEWEST: {"USD": 4}}


def test_a_currency_no_longer_quoted_is_null_from_then_on():
    day = date(2026, 12, 23)
    content = write_part({day: {"BGN": 5, "USD": 6}, NEWEST: {"USD": 7}})
    assert json.loads(content)["days"][1]["rates"] == [None, 7]
    assert read_part(content)[NEWEST] == {"USD": 7}


def test_the_next_part_is_the_same_when_nothing_was_fetched():
    bundled = write_part({date(2026, 12, 1): {"USD": 5}})
    latest = write_part(parse(RECORDED))
    both = next_part([bundled, latest], None)
    assert set(read_part(both)) == {date(2026, 12, 1), *parse(RECORDED)}
    assert next_part([bundled, both], None) == both
    assert next_part([both], parse(RECORDED)) == both


def broken(**change):
    doc = json.loads(write_part({NEWEST: {"USD": 7}}))
    return canonical(doc | change)


@pytest.mark.parametrize(
    "content",
    [
        broken(format=2),
        broken(format=True),
        broken(source="elsewhere"),
        broken(currencies=["INR"]),
        broken(currencies=["USD", "EUR"]),
        broken(currencies=[]),
        broken(days=[]),
        broken(days=[{"date": "2026-02-30", "rates": [7]}]),
        broken(days=[{"date": "2026-12-24", "rates": [0]}]),
        broken(days=[{"date": "2026-12-24", "rates": [MAX_MICROS + 1]}]),
        broken(days=[{"date": "2026-12-24", "rates": [7, 8]}]),
        broken(days=[{"date": "2026-12-24", "rates": [7]}] * 2),
        broken(note="x"),
        write_part({NEWEST: {"USD": 7}}) + b"\n",
        b" " * (MAX_BYTES + 1),
    ],
)
def test_a_part_that_breaks_a_rule_is_refused(content):
    with pytest.raises(PackError):
        read_part(content)


def test_one_request_a_night():
    asked = []

    def answer(request):
        asked.append(str(request.url))
        return httpx.Response(200, content=RECORDED)

    assert fetch(client(answer)) == parse(RECORDED)
    assert asked == [DAILY_URL]


@pytest.mark.parametrize(
    "answer",
    [httpx.Response(503), httpx.Response(302, headers={"location": "/x"}), httpx.Response(200)],
)
def test_a_failed_night_gives_none_says_so_and_raises_nothing(answer):
    table, report = nightly(client(lambda _: answer), DAILY_URL, {NEWEST: {"USD": 7}})
    assert table is None and report["error"] and report["newest"] == "2026-12-24"


def test_a_good_night_says_how_new_the_rates_are():
    table, report = nightly(client(lambda _: httpx.Response(200, content=RECORDED)), DAILY_URL, {})
    assert table == parse(RECORDED)
    assert report == {"error": None, "newest": "2026-12-24", "refused": {}}


def days(first: date, *rates: int) -> dict[date, dict[str, int]]:
    return {first + timedelta(days=n): {"USD": rate} for n, rate in enumerate(rates)}


def test_a_rate_too_far_from_the_last_one_is_left_out():
    known = {NEWEST - timedelta(days=1): {"EUR": 100, "USD": 100}}
    believed, refused = screen(known, {NEWEST: {"EUR": 126, "USD": 125}})
    assert believed == {NEWEST: {"USD": 125}} and refused == {"EUR": NEWEST}
    assert screen(known, {NEWEST: {"USD": 79}})[1] == {"USD": NEWEST}
    assert screen(known, {NEWEST: {"USD": 80}})[1] == {}
    # The rupee ten times off moves every currency: that night adds nothing.
    assert screen(known, {NEWEST: {"EUR": 1000, "USD": 1000}})[0] == {}


def test_a_known_day_keeps_what_a_later_file_lacks_or_has_wrong():
    known = {NEWEST: {"EUR": 100, "USD": 100}}
    assert screen(known, {NEWEST: {"USD": 101}})[0] == {NEWEST: {"EUR": 100, "USD": 101}}
    assert screen(known, {NEWEST: {"USD": 900}}) == (known, {"USD": NEWEST})


def test_a_real_jump_is_believed_after_ten_days_and_a_wild_one_never():
    start = date(2026, 12, 1)
    believed, refused = screen(days(start, 100), days(start, 100, *[160] * 12))
    assert refused == {"USD": date(2026, 12, 2)}
    assert sorted(believed) == [start, date(2026, 12, 12), date(2026, 12, 13)]
    assert sorted(screen(days(start, 100), days(start, 100, *[201] * 12))[0]) == [start]


def test_the_bundled_table_holds_no_rate_that_would_be_refused():
    table = read_part(BUNDLED.read_bytes())
    assert screen({}, table) == (table, {})


def test_the_command_adds_to_the_file(tmp_path, monkeypatch):
    path = tmp_path / "fx_rates.json"
    path.write_bytes(write_part({date(2026, 11, 2): {"USD": 5}}))
    asked = []
    real = httpx.Client

    def answer(request):
        asked.append(str(request.url))
        return httpx.Response(200, content=RECORDED)

    monkeypatch.setattr(
        "scraper.fx.cli.httpx.Client", lambda **_: real(transport=httpx.MockTransport(answer))
    )
    out = io.StringIO()
    assert main(["fx-rates", "--dir", str(tmp_path)], env={}, out=out) == 0
    assert len(read_part(path.read_bytes())) == 13 and "13 days" in out.getvalue()
    assert main(["fx-rates", "--history", "--dir", str(tmp_path)], env={}, out=out) == 0
    assert asked == [DAILY_URL, HISTORY_URL]

    before = path.read_bytes()
    monkeypatch.setattr(
        "scraper.fx.cli.httpx.Client",
        lambda **_: real(transport=httpx.MockTransport(lambda _: httpx.Response(500))),
    )
    assert main(["fx-rates", "--dir", str(tmp_path)], env={}, out=out) == 1
    assert path.read_bytes() == before


def test_the_bundled_table_is_a_good_part():
    table = read_part(BUNDLED.read_bytes())
    assert {"USD", "EUR", "GBP", "AED", "SGD", "THB"} <= set(table[max(table)])
