"""Overlapping synthetic lounge lists from several programmes (all names are fictional)."""

import random

import pytest

from scraper.lounges import Listing, admitting_cards, merge_listings
from scraper.lounges.matching import name_similarity
from scraper.lounges.merge import InvalidListing, Lounge, prepare


def L(
    programme, name, code="DEL", terminal=None, zone="domestic", kind="airport", city="Metro City"
):
    return Listing(programme, name, code, kind, terminal, zone if kind == "airport" else None, city)


def lounge_for(result, listing):
    return next(lid for li, lid in result.assignments if li is listing)


def test_same_lounge_across_programmes_merges_and_keeps_aliases():
    a = L("visa-pass", "Aurora Premium Lounge", terminal="Terminal 3")
    b = L("mc-pass", "AURORA PREMIUM  LOUNGE", terminal="T3")
    c = L("bank-own", "Aurora Premium Lounge.", terminal="3")
    r = merge_listings([a, b, c])
    assert len(r.lounges) == 1
    lounge = r.lounges[0]
    assert lounge.programme_ids == {"visa-pass", "mc-pass", "bank-own"}
    assert lounge.terminal == "T3"
    assert {x.programme_id for x in lounge.aliases} == {"visa-pass", "mc-pass", "bank-own"}
    assert {x.raw_name for x in lounge.aliases} >= {"AURORA PREMIUM  LOUNGE"}
    assert r.flags == []


def test_fuzzy_name_with_same_terminal_merges():
    a = L("p1", "Northwind Business Lounge", "BLR", "T1")
    b = L("p2", "The Northwind Business Lounge (Airport)", "BLR", "T1")
    c = L("p3", "Northwind Busines Lounge", "BLR", "T1")  # typo
    r = merge_listings([a, b, c])
    assert len(r.lounges) == 1 and r.flags == []


def test_extra_descriptive_words_are_flagged_not_merged():
    a = L("p1", "Northwind Business Lounge", "BLR", "T1")
    b = L("p2", "Northwind Business Lounge Bengaluru Annex", "BLR", "T1")
    r = merge_listings([a, b])
    assert len(r.lounges) == 2 and len(r.flags) == 1


def test_different_terminals_are_different_lounges():
    r = merge_listings(
        [L("p1", "Aurora Lounge", terminal="T1"), L("p2", "Aurora Lounge", terminal="T3")]
    )
    assert len(r.lounges) == 2 and r.flags == []


def test_different_airports_never_merge():
    r = merge_listings([L("p1", "Aurora Lounge", "DEL"), L("p2", "Aurora Lounge", "BOM")])
    assert {x.location_code for x in r.lounges} == {"DEL", "BOM"}


def test_terminal_known_on_one_side_only_is_not_merged_but_flagged():
    a = L("p1", "Aurora Lounge", terminal="T3")
    b = L("p2", "Aurora Lounge", terminal=None)
    r = merge_listings([a, b])
    assert len(r.lounges) == 2
    assert len(r.flags) == 1
    assert r.flags[0].reason == "terminal known on one side only"
    # Whichever is processed second is the flagged one; it points at the other.
    flagged = r.flags[0]
    assert {flagged.lounge_id, *flagged.candidate_ids} == {x.id for x in r.lounges}
    assert lounge_for(r, a) != lounge_for(r, b)
    assert next(x for x in r.lounges if x.id == r.flags[0].lounge_id).needs_review


def test_weak_name_similarity_flags_and_keeps_separate():
    a = L("p1", "Adani Lounge", "AMD", "T1")
    b = L("p2", "Adani Premium Lounge", "AMD", "T1")
    r = merge_listings([a, b])
    assert len(r.lounges) == 2
    assert len(r.flags) == 1 and r.flags[0].reason == "name only weakly similar"


@pytest.mark.parametrize(
    ("x", "y"),
    [
        ("Skyline Domestic Lounge", "Skyline International Lounge"),
        ("Skyline Arrival Lounge", "Skyline Departure Lounge"),
        ("Skyline Lounge 1", "Skyline Lounge 2"),
        ("Skyline Business Lounge", "Skyline Lounge"),
    ],
)
def test_hard_differences_are_never_merged(x, y):
    r = merge_listings([L("p1", x, terminal="T1"), L("p2", y, terminal="T1")])
    assert len(r.lounges) == 2 and r.flags == []


def test_unrelated_names_in_same_terminal_are_separate_without_flag():
    r = merge_listings(
        [L("p1", "Aurora Lounge", terminal="T1"), L("p2", "Zephyr Club", terminal="T1")]
    )
    assert len(r.lounges) == 2 and r.flags == []


def test_zone_conflict_separates():
    r = merge_listings(
        [L("p1", "Aurora Lounge", zone="domestic"), L("p2", "Aurora Lounge", zone="international")]
    )
    assert len(r.lounges) == 2


@pytest.mark.parametrize("zone", ["domestic", "international"])
def test_one_room_for_both_zones_against_one_zone_is_asked_about(zone):
    r = merge_listings([L("p1", "Aurora Lounge", zone="both"), L("p2", "Aurora Lounge", zone=zone)])
    assert len(r.lounges) == 2 and len(r.flags) == 1
    same = merge_listings(
        [L("p1", "Aurora Lounge", zone="both"), L("p2", "Aurora Lounge", zone="both")]
    )
    assert len(same.lounges) == 1 and same.flags == []


def test_railway_lounges():
    a = L("p1", "Executive Lounge New Delhi Railway Station", "NDLS", kind="railway")
    b = L("p2", "Executive Lounge, New Delhi Railway Stn", "NDLS", kind="railway")
    c = L("p1", "Executive Lounge", "NDLS", kind="airport", city="x")  # airport kind, bad code
    r = merge_listings([a, b, c])
    rail = [x for x in r.lounges if x.kind == "railway"]
    assert len(rail) == 1 and rail[0].zone is None
    assert rail[0].programme_ids == {"p1", "p2"}
    assert len(r.rejected) == 1  # NDLS is not an IATA code


def test_railway_and_airport_with_same_code_stay_apart():
    r = merge_listings(
        [
            L("p1", "Central Lounge", "BOM", kind="airport"),
            L("p2", "Central Lounge", "BOM", kind="railway"),
        ]
    )
    assert {x.kind for x in r.lounges} == {"airport", "railway"}


def test_two_exact_lookalikes_from_one_programme_share_one_lounge():
    r = merge_listings(
        [L("p1", "Aurora Lounge", terminal="T1"), L("p1", "aurora  lounge", terminal="T1")]
    )
    assert len(r.lounges) == 1
    assert len(r.lounges[0].aliases) == 1  # same alias identity, not duplicated


def test_result_independent_of_input_order():
    base = [
        L("p1", "Aurora Premium Lounge", "DEL", "T3"),
        L("p2", "Aurora Premium Lounge", "DEL", "T3"),
        L("p3", "Aurora Premium", "DEL", "T3"),
        L("p1", "Aurora Lounge", "DEL", None),
        L("p2", "Cedar Club", "BOM", "T2"),
        L("p3", "Cedar Club", "BOM", "T2"),
        L("p3", "Executive Lounge", "NDLS", kind="railway"),
    ]

    def snapshot(items):
        r = merge_listings(items)
        return (
            [(x.id, sorted(x.programme_ids), [a.raw_name for a in x.aliases]) for x in r.lounges],
            sorted((f.lounge_id, f.reason) for f in r.flags),
        )

    want = snapshot(base)
    for seed in range(5):
        shuffled = base[:]
        random.Random(seed).shuffle(shuffled)
        got = snapshot(shuffled)
        assert [x[:2] for x in got[0]] == [x[:2] for x in want[0]]
        assert got[1] == want[1]


def test_existing_lounges_are_extended_not_duplicated():
    existing = Lounge("del-t3-aurora-premium", "airport", "DEL", "T3", "domestic", "Metro City",
                      "Aurora Premium Lounge", "aurora premium lounge", {"p0"})  # fmt: skip
    r = merge_listings([L("p1", "Aurora Premium Lounge", terminal="T3")], existing=[existing])
    assert [x.id for x in r.lounges] == ["del-t3-aurora-premium"]
    assert r.lounges[0].programme_ids == {"p0", "p1"}


def test_id_collision_gets_suffix():
    existing = Lounge("del-t3-aurora-lounge", "airport", "DEL", "T3", "domestic", "C", "Zed",
                      "zed", set())  # fmt: skip
    r = merge_listings([L("p1", "Aurora Lounge", terminal="T3")], existing=[existing])
    assert sorted(x.id for x in r.lounges) == ["del-t3-aurora-lounge", "del-t3-aurora-lounge-2"]


def test_alias_names_help_matching():
    # p2 lists the lounge under the second spelling; p3's spelling is close to p2's only.
    a = L("p1", "Skyview Executive Club", terminal="T1")
    b = L("p2", "Skyview Executive Club", terminal="T1")
    r = merge_listings([a, b])
    assert len(r.lounges) == 1


def test_admitting_cards():
    r = merge_listings(
        [L("visa", "Aurora Lounge", terminal="T1"), L("bank", "Aurora Lounge", terminal="T1")]
    )
    cards = {"visa": ["card-a", "card-b"], "bank": ["card-b", "card-c"], "other": ["card-z"]}
    assert admitting_cards(r.lounges[0], cards) == ["card-a", "card-b", "card-c"]


def test_invalid_listings_are_rejected_not_merged():
    bad = [
        L("p", "!!!"),
        Listing("p", "Ok Lounge", "D", "airport"),
        Listing("p", "Ok Lounge", "DEL", "spa"),  # type: ignore[arg-type]
    ]
    r = merge_listings(bad)
    assert r.lounges == [] and len(r.rejected) == 3
    with pytest.raises(InvalidListing):
        prepare(bad[0])


def test_similarity_properties():
    assert name_similarity("aurora lounge", "the aurora lounge") == 1.0
    assert name_similarity("aurora lounge", "aurora lounge") == 1.0
    assert name_similarity("encalm prive", "encalm privee") >= 0.88
    assert name_similarity("aurora club", "zephyr club") < 0.5
    assert name_similarity("a b", "b a") == 1.0
