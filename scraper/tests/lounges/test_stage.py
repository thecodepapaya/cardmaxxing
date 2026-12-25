"""merge_lounges against a real Postgres (needs Docker; skipped otherwise)."""

from __future__ import annotations

import hashlib
import json
from datetime import date

import pytest

from scraper.core.models import Run
from scraper.lounges import merge_lounges

pytestmark = pytest.mark.db

NIGHT = date(2026, 12, 23)
DOC = b"synthetic lounge list"
SHA = hashlib.sha256(DOC).hexdigest()


@pytest.fixture
def db(pg_conn):
    c = pg_conn
    c.execute(
        "INSERT INTO issuers (id, name, short_name) VALUES ('northwind', 'Northwind Bank', 'NW')"
    )
    c.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network)"
        " VALUES ('nw-aurora', 'northwind', 'Aurora Credit', 'Aurora', 'credit', 'visa')"
    )
    for pid, op in (("visa-pass", "visa"), ("bank-own", "issuer")):
        c.execute(
            "INSERT INTO lounge_programmes (id, name, operator) VALUES (%s, %s, %s)",
            (pid, pid.upper(), op),
        )
    c.execute(
        "INSERT INTO raw_documents (sha256, content, content_type, byte_size)"
        " VALUES (%s, %s, 'text/plain', %s)",
        (SHA, DOC, len(DOC)),
    )
    c.execute(
        "INSERT INTO sources (url, tier, source_type, format, programme_id)"
        " VALUES ('https://example.test/list', 3, 'lounge_programme_page', 'html', 'visa-pass')"
    )
    row = c.execute(
        "INSERT INTO pipeline_runs (run_date) VALUES (%s) RETURNING id", (NIGHT,)
    ).fetchone()
    c.commit()
    return c, Run(row["id"], NIGHT)


def add_fact(
    c, run, entity_type, entity_id, field, value, *, status="published", dates=(None, None)
):
    src = c.execute("SELECT id FROM sources").fetchone()["id"]
    fid = c.execute(
        """
        INSERT INTO extracted_facts (run_id, entity_type, entity_id, field, value, source_id, tier,
            effective_from, effective_to, citation_document_sha256, citation_quote,
            citation_verified, status, published_at)
        VALUES (%s, %s, %s, %s, %s::jsonb, %s, 3, %s, %s, %s, 'q', true, %s, now()) RETURNING id
        """,
        (run.id, entity_type, entity_id, field, json.dumps(value), src, *dates, SHA, status),
    ).fetchone()["id"]
    c.execute(
        "INSERT INTO change_ledger (night, run_id, change_kind, reason, entity_type, entity_id,"
        " field, new_value, fact_id, source_id, tier, citation_document_sha256, citation_quote)"
        " VALUES (%s, %s, 'added', 'auto_publish_tier1', %s, %s, %s, %s::jsonb, %s, %s, 3, %s, 'q')",
        (run.run_date, run.id, entity_type, entity_id, field, json.dumps(value), fid, src, SHA),
    )
    c.commit()
    return fid


def listing(c, run, programme, name, code="DEL", terminal=None, kind="airport", zone="domestic",
            city="Metro City", **kw):  # fmt: skip
    value = {"name": name, "location_code": code, "terminal": terminal, "kind": kind,
             "zone": None if kind == "railway" else zone, "city": city}  # fmt: skip
    return add_fact(
        c, run, "lounge_listing", f"{programme}:{code}:{name.lower()}", "listing", value, **kw
    )


def card_link(c, run, card, programme, series, zones=None, without=(), **kw):
    value = {"rule_series": series, "zones": zones, "except": list(without)}
    return add_fact(c, run, "card_programme", f"{card}:{programme}:{series}", "link", value, **kw)


def rows(c, sql):
    return c.execute(sql).fetchall()


def test_merges_across_programmes_and_records_everything(db):
    c, run = db
    listing(c, run, "visa-pass", "Aurora Premium Lounge", terminal="Terminal 3")
    listing(c, run, "bank-own", "AURORA PREMIUM LOUNGE", terminal="T3")
    listing(c, run, "bank-own", "Executive Lounge Metro Station", "NDLS", kind="railway")
    card_link(c, run, "nw-aurora", "visa-pass", "nw-aurora.domestic-lounge")

    res = merge_lounges(c, run)

    assert (res.lounges_added, res.aliases_added, res.ambiguous) == (2, 3, 0)
    lounges = rows(c, "SELECT * FROM lounges ORDER BY id")
    assert [x["id"] for x in lounges] == [
        "del-t3-aurora-premium-lounge",
        "ndls-x-executive-lounge-metro-station",
    ]
    assert lounges[0]["terminal"] == "T3" and lounges[1]["zone"] is None
    pl = rows(c, "SELECT programme_id, lounge_id FROM programme_lounges ORDER BY 1, 2")
    assert [(x["programme_id"], x["lounge_id"]) for x in pl] == [
        ("bank-own", "del-t3-aurora-premium-lounge"),
        ("bank-own", "ndls-x-executive-lounge-metro-station"),
        ("visa-pass", "del-t3-aurora-premium-lounge"),
    ]
    methods = {
        x["programme_id"]: x["match_method"]
        for x in rows(c, "SELECT * FROM lounge_aliases WHERE location_code = 'DEL'")
    }
    assert methods == {"bank-own": "normalised", "visa-pass": "exact"} or methods == {
        "bank-own": "exact",
        "visa-pass": "normalised",
    }
    cp = rows(c, "SELECT * FROM card_programmes")
    assert len(cp) == 1 and cp[0]["rule_series"] == "nw-aurora.domestic-lounge"
    assert rows(c, "SELECT * FROM conflicts") == []


def test_rerun_is_idempotent(db):
    c, run = db
    listing(c, run, "visa-pass", "Aurora Premium Lounge", terminal="T3")
    listing(c, run, "bank-own", "Aurora Lounge", terminal=None)  # ambiguous: conflict only
    first = merge_lounges(c, run)
    again = merge_lounges(c, run)
    assert first.lounges_added == 1 and first.ambiguous == 1
    assert (again.lounges_added, again.aliases_added) == (0, 0)
    assert len(rows(c, "SELECT 1 FROM lounges")) == 1
    assert len(rows(c, "SELECT 1 FROM conflicts WHERE status = 'open'")) == 1
    assert len(rows(c, "SELECT 1 FROM programme_lounges")) == 1


def test_weak_match_opens_conflict_and_writes_nothing_else(db):
    c, run = db
    listing(c, run, "visa-pass", "Adani Lounge", "AMD", "T1")
    listing(c, run, "bank-own", "Adani Premium Lounge", "AMD", "T1")
    res = merge_lounges(c, run)
    assert res.lounges_added == 1 and res.ambiguous == 1
    conflict = rows(c, "SELECT * FROM conflicts")[0]
    assert conflict["kind"] == "lounge_match_ambiguous"
    assert "amd-t1-adani-lounge" in conflict["detail"]
    assert len(rows(c, "SELECT 1 FROM lounge_aliases")) == 1
    assert [r["programme_id"] for r in rows(c, "SELECT * FROM programme_lounges")] == ["visa-pass"]


def test_manual_alias_resolves_ambiguous_listing_next_run(db):
    c, run = db
    listing(c, run, "visa-pass", "Adani Lounge", "AMD", "T1")
    listing(c, run, "bank-own", "Adani Premium Lounge", "AMD", "T1")
    merge_lounges(c, run)
    c.execute(
        "INSERT INTO lounge_aliases (lounge_id, programme_id, raw_name, location_code,"
        " raw_terminal, normalised_name, match_method)"
        " VALUES ('amd-t1-adani-lounge', 'bank-own', 'Adani Premium Lounge', 'AMD', 'T1',"
        " 'adani premium lounge', 'manual')"
    )
    c.commit()
    res = merge_lounges(c, run)
    assert res.ambiguous == 0 and res.lounges_added == 0
    assert len(rows(c, "SELECT 1 FROM programme_lounges")) == 2


def test_domestic_and_international_lounge_of_one_name_and_terminal_are_two(db):
    c, run = db
    listing(c, run, "visa-pass", "Aurora Lounge", terminal="T3", zone="domestic")
    # Same programme: the aliases differ in nothing but the lounge they belong to.
    listing(c, run, "visa-pass", "Aurora  Lounge", terminal="T3", zone="international")
    assert merge_lounges(c, run).lounges_added == 2
    found = rows(c, "SELECT l.id, l.zone FROM lounges l JOIN programme_lounges p"
                    " ON p.lounge_id = l.id ORDER BY l.id")  # fmt: skip
    assert [(r["id"], r["zone"]) for r in found] == [
        ("del-t3-aurora-lounge", "domestic"),
        ("del-t3-aurora-lounge-2", "international"),
    ]
    assert merge_lounges(c, run).lounges_added == 0
    assert len(rows(c, "SELECT 1 FROM programme_lounges")) == 2

    # A listing without a zone could mean either: it is not attached to one of them.
    listing(c, run, "visa-pass", "Aurora Lounge.", terminal="T3", zone=None)
    merge_lounges(c, run)
    assert [r["detail"] for r in rows(c, "SELECT detail FROM conflicts")] == ["incomplete_listing"]


def test_card_programme_without_a_published_rule_is_counted_every_night(db):
    c, run = db
    card_link(c, run, "nw-aurora", "visa-pass", "nw-aurora.lounge")
    assert merge_lounges(c, run).unlinked_card_programmes == 1
    assert merge_lounges(c, run).unlinked_card_programmes == 1
    rule = {"product_id": "nw-aurora"}
    add_fact(c, run, "benefit_rule", "nw-aurora.lounge", "rule", rule)
    assert merge_lounges(c, run).unlinked_card_programmes == 0


def test_a_card_has_one_link_to_a_list_for_each_rule(db):
    """Its domestic and its international visits can both be spent at one list."""
    c, run = db
    card_link(c, run, "nw-aurora", "visa-pass", "nw-aurora.dom", ["domestic"], ["del-t3-x"])
    old = card_link(c, run, "nw-aurora", "visa-pass", "nw-aurora.intl", ["international"])
    merge_lounges(c, run)
    query = "SELECT rule_series, zones, except_lounges FROM card_programmes ORDER BY 1"
    first = {"rule_series": "nw-aurora.dom", "zones": ["domestic"], "except_lounges": ["del-t3-x"]}
    second = {"rule_series": "nw-aurora.intl", "zones": ["international"], "except_lounges": []}
    assert rows(c, query) == [first, second]

    # A newer statement for one of them changes that row alone.
    c.execute("UPDATE extracted_facts SET status = 'rejected' WHERE id = %s", (old,))
    card_link(c, run, "nw-aurora", "visa-pass", "nw-aurora.intl", ["abroad", "international"])
    merge_lounges(c, run)
    assert rows(c, query) == [first, {**second, "zones": ["abroad", "international"]}]
    assert rows(c, "SELECT 1 FROM conflicts") == []


def test_zone_is_normalised_and_bad_zone_is_a_conflict(db):
    c, run = db
    listing(c, run, "visa-pass", "Aurora Lounge", terminal="T3", zone="Intl")
    listing(c, run, "visa-pass", "Borealis Lounge", terminal="T3", zone="Terminal side")
    merge_lounges(c, run)
    assert [r["zone"] for r in rows(c, "SELECT zone FROM lounges")] == ["international"]
    assert len(rows(c, "SELECT 1 FROM conflicts WHERE detail LIKE 'invalid_listing%'")) == 1


def _next_run(c, day):
    rid = c.execute(
        "INSERT INTO pipeline_runs (run_date) VALUES (%s) RETURNING id", (day,)
    ).fetchone()["id"]
    c.commit()
    return Run(rid, day)


def test_later_dated_fact_keeps_earlier_coverage(db):
    c, run = db
    p = listing(c, run, "visa-pass", "Aurora Lounge", terminal="T3")
    merge_lounges(c, run)
    run2 = _next_run(c, date(2026, 12, 24))
    # publish truncates P and publishes F from February
    c.execute("UPDATE extracted_facts SET effective_to = '2027-02-01' WHERE id = %s", (p,))
    listing(c, run2, "visa-pass", "Aurora Lounge", terminal="T3", dates=(date(2027, 2, 1), None))
    merge_lounges(c, run2)
    pl = rows(c, "SELECT effective_from, effective_to FROM programme_lounges ORDER BY id")
    assert [(r["effective_from"], r["effective_to"]) for r in pl] == [
        (None, date(2027, 2, 1)),
        (date(2027, 2, 1), None),
    ]


def test_corrected_listing_drops_link_to_old_lounge(db):
    c, run = db
    old = listing(c, run, "visa-pass", "Aurora Lounge", terminal="T1")
    merge_lounges(c, run)
    run2 = _next_run(c, date(2026, 12, 24))
    new = listing(c, run2, "visa-pass", "Aurora Lounge", terminal="T2", status="staging")
    c.execute(
        "UPDATE extracted_facts SET status = 'superseded', superseded_by = %s WHERE id = %s",
        (new, old),
    )
    c.execute("UPDATE extracted_facts SET status = 'published' WHERE id = %s", (new,))
    c.commit()
    merge_lounges(c, run2)
    pl = rows(c, "SELECT lounge_id FROM programme_lounges")
    assert [r["lounge_id"] for r in pl] == ["del-t2-aurora-lounge"]


def test_existing_lounge_gets_alias_for_new_programme_on_later_night(db):
    c, run = db
    listing(c, run, "visa-pass", "Aurora Premium Lounge", terminal="T3")
    merge_lounges(c, run)
    next_run = Run(
        c.execute(
            "INSERT INTO pipeline_runs (run_date) VALUES ('2026-12-24') RETURNING id"
        ).fetchone()["id"],
        date(2026, 12, 24),
    )
    c.commit()
    listing(c, next_run, "bank-own", "The Aurora Premium Lounge", terminal="T3")
    # ledger night follows the run's date
    res = merge_lounges(c, next_run)
    assert (res.lounges_added, res.aliases_added, res.ambiguous) == (0, 1, 0)
    assert len(rows(c, "SELECT 1 FROM lounges")) == 1
    assert len(rows(c, "SELECT 1 FROM programme_lounges")) == 2


def test_fact_published_by_a_run_that_stopped_before_its_snapshot_is_caught_up(db):
    c, run = db
    listing(c, run, "visa-pass", "Aurora Premium Lounge", terminal="T3")
    later = Run(run.id, date(2026, 12, 30))
    assert merge_lounges(c, later).lounges_added == 1


def test_incomplete_listing_is_skipped_with_conflict(db):
    c, run = db
    listing(c, run, "visa-pass", "No City Lounge", city=None)
    listing(c, run, "visa-pass", "No Zone Lounge", zone=None)
    res = merge_lounges(c, run)
    assert res.lounges_added == 0
    details = sorted(x["detail"] for x in rows(c, "SELECT detail FROM conflicts"))
    assert details == ["incomplete_listing", "incomplete_listing"]
    assert rows(c, "SELECT 1 FROM lounges") == []


def test_unknown_programme_and_bad_card_programme_are_conflicts(db):
    c, run = db
    listing(c, run, "ghost-pass", "Aurora Lounge")
    card_link(c, run, "nope", "visa-pass", "x.y")
    # The id names one series and the value another.
    other = {"rule_series": "x.z", "zones": None, "except": []}
    add_fact(c, run, "card_programme", "nw-aurora:visa-pass:x.y", "link", other)
    merge_lounges(c, run)
    details = sorted(x["detail"] for x in rows(c, "SELECT detail FROM conflicts"))
    assert details == [
        "invalid_card_programme",
        "unknown_card_or_programme",
        "unknown_programme: ghost-pass",
    ]


def test_dated_listing_and_card_programme_update_in_place(db):
    c, run = db
    listing(c, run, "visa-pass", "Aurora Lounge", dates=(date(2026, 1, 1), None))
    card_link(c, run, "nw-aurora", "visa-pass", "s1", dates=(date(2026, 1, 1), None))
    merge_lounges(c, run)
    # a corrected fact for the same period replaces the first: the link row takes its dates
    c.execute("UPDATE extracted_facts SET status = 'rejected' WHERE entity_type = 'lounge_listing'")
    c.commit()
    listing(c, run, "visa-pass", "Aurora Lounge", dates=(date(2026, 1, 1), date(2027, 1, 1)))
    merge_lounges(c, run)
    pl = rows(c, "SELECT * FROM programme_lounges")
    assert len(pl) == 1 and pl[0]["effective_to"] == date(2027, 1, 1)


def test_unpublished_facts_are_ignored(db):
    c, run = db
    listing(c, run, "visa-pass", "Aurora Lounge", status="staging")
    res = merge_lounges(c, run)
    assert res.lounges_added == 0 and rows(c, "SELECT 1 FROM lounges") == []


def test_a_room_the_owner_said_is_another_leads_there(db):
    """ "Same room as...": the double is closed, and its name, its links' exceptions and a
    later list all mean the room that stays."""
    c, run = db
    listing(c, run, "visa-pass", "Aurora Lounge", terminal="T3")
    merge_lounges(c, run)
    [kept] = rows(c, "SELECT id FROM lounges")
    c.execute(
        "INSERT INTO lounges (id, kind, location_code, location_name, city, terminal, zone, name,"
        " normalised_name, status, same_as) VALUES ('del-t3-old', 'airport', 'DEL', 'Delhi',"
        " 'Delhi', 'T3', 'domestic', 'Zephyr Rooms', 'zephyr rooms', 'closed', %s)",
        (kept["id"],),
    )
    listing(c, run, "bank-own", "Zephyr Rooms", terminal="T3")
    merge_lounges(c, run)
    got = rows(c, "SELECT programme_id, lounge_id FROM programme_lounges ORDER BY programme_id")
    assert [tuple(r.values()) for r in got] == [("bank-own", kept["id"]), ("visa-pass", kept["id"])]
    assert len(rows(c, "SELECT 1 FROM lounges")) == 2


def test_a_refused_room_of_a_document_is_not_overridden_by_a_later_period(db):
    c, run = db
    listing(c, run, "visa-pass", "Aurora Lounge", terminal="T3")
    merge_lounges(c, run)
    c.execute(
        "UPDATE programme_lounges SET owner_decision = 'rejected', owner_decided_at = now(),"
        " owner_decided_by = 'owner-review'"
    )
    later = _next_run(c, date(2027, 2, 1))
    c.execute("UPDATE extracted_facts SET effective_to = '2027-02-01'")
    listing(c, later, "visa-pass", "Aurora Lounge", terminal="T3", dates=(date(2027, 2, 1), None))
    merge_lounges(c, later)
    assert len(rows(c, "SELECT 1 FROM programme_lounges")) == 1
    [conflict] = rows(c, "SELECT kind FROM conflicts")
    assert conflict["kind"] == "owner_review_disagrees"
