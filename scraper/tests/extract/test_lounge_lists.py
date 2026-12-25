"""Lounge lists, their rooms and the cards that open them, from a bank's page to the tables
(lounges-and-benefits.md 5.2 to 5.4). Bank, cards, lists and rooms are invented; the airports
are the real ones of places.json. The model is the fake."""

import json
from datetime import UTC, datetime

import pytest

from scraper.core.fakes import FakeLLMClient
from scraper.extract import extract_documents
from scraper.extract.facts import InvalidFact
from scraper.extract.lounge_lists import read_item
from scraper.extract.stated import near
from scraper.lounges import merge_lounges
from scraper.lounges.places import lookup
from scraper.pack.lounges import collect
from scraper.publish.facts import publish
from scraper.reconcile import reconcile
from scraper.reconcile.stage import same_words

AURORA, BOREALIS = "nwb-aurora-credit", "nwb-borealis-credit"
NOW = datetime(2026, 12, 23, 20, 0, tzinfo=UTC)
DOMESTIC = "domestic_airport_lounge"


def item(entity_type, field, label, value, quote):
    return {
        "entity_type": entity_type, "entity_id": label, "field": field,
        "value_json": json.dumps(value), "effective_from": None, "effective_to": None,
        "page": 1, "quote": quote, "unmapped_categories": [],
    }  # fmt: skip


def heading(name, label="", quote=None):
    return item("lounge_programme", "identity", label, {"name": name}, quote or name)


def room(name, place, label="", quote=None, **over):
    value = {"name": name, "place_text": place, "address_text": None, "terminal": None,
             "zone": None, "kind": "airport", **over}  # fmt: skip
    return item("lounge_listing", "listing", label, value, quote or name)


def link(card, label="", kind=DOMESTIC, quote=None, **over):
    value = {"card": card, "benefit_type": kind, "zones": None, "except": [], **over}
    return item("card_programme", "link", label, value, quote or card)


def visits(card=AURORA, quote="2 domestic lounge visits a quarter", kind=DOMESTIC, **over):
    value = {
        "product_id": card, "benefit_type": kind, "title": "Lounge visits",
        "period": "calendar_quarter", "quota": 2, "spend_gate": None, "earn": None, "cap": None,
        "eligible_categories": [], "eligible_merchants": [], "excluded_categories": [],
        "upi_spend_counts": True, "delivery": "swipe", "reward_description": None, **over,
    }  # fmt: skip
    return item("benefit_rule", "rule", f"{card}.{kind.split('_')[0]}-lounge", value, quote)


@pytest.fixture
def world(catalog):
    catalog.conn.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network) VALUES"
        " (%s, 'nwb', 'Northwind Borealis Credit Card', 'Borealis', 'credit', 'visa')",
        (BOREALIS,),
    )
    catalog.conn.commit()
    return catalog


def read(world, lines, *replies, llm=None, **kw):
    """Extract one page with these lines; the lounge facts it staged."""
    html = "<html><body>" + "".join(f"<p>{line}</p>" for line in lines) + "</body></html>"
    doc = world.add_document(
        html.encode(), fmt="html", content_type="text/html; charset=utf-8", **kw
    )
    llm = llm or FakeLLMClient(replies=[{"facts": list(r)} for r in replies])
    result = extract_documents(world.conn, world.run, [doc], llm=llm)
    rows = world.conn.execute(
        "SELECT * FROM extracted_facts WHERE source_id = %s AND entity_type IN"
        " ('lounge_programme', 'lounge_listing', 'card_programme') ORDER BY id",
        (doc.source_id,),
    ).fetchall()
    world.conn.rollback()
    return result, rows


def ids(rows, entity_type):
    return [r["entity_id"] for r in rows if r["entity_type"] == entity_type]


def table(world, sql, *params):
    rows = world.conn.execute(sql, params).fetchall()
    world.conn.rollback()
    return rows


def night(world):
    done = reconcile(world.conn, world.run)
    publish(world.conn, world.run, now=NOW)
    merge_lounges(world.conn, world.run)
    return done


def decide(world, entity_type, decision):
    """What the review page writes for the owner's yes or no."""
    world.conn.execute(
        "UPDATE conflicts SET status = 'resolved', resolved_at = now(), resolution ="
        " CASE %s WHEN 'approved' THEN 'accept_new' ELSE 'keep_existing' END"
        " WHERE status = 'open' AND fact_id IN"
        " (SELECT id FROM extracted_facts WHERE entity_type = %s)",
        (decision, entity_type),
    )
    world.conn.execute(
        "UPDATE extracted_facts SET review_decision = %s, reviewed_at = now()"
        " WHERE entity_type = %s AND status IN ('staging', 'conflict')",
        (decision, entity_type),
    )
    world.conn.commit()


def owner(world, entity_id, decision):
    """The owner's answer about one list, room or link."""
    world.conn.execute(
        "UPDATE conflicts SET status = 'resolved', resolved_at = now(), resolution ="
        " CASE %s WHEN 'approved' THEN 'accept_new' ELSE 'keep_existing' END"
        " WHERE status = 'open' AND fact_id IN"
        " (SELECT id FROM extracted_facts WHERE entity_id = %s)",
        (decision, entity_id),
    )
    done = world.conn.execute(
        "UPDATE extracted_facts SET review_decision = %s, reviewed_at = now()"
        " WHERE entity_id = %s AND status IN ('staging', 'conflict')",
        (decision, entity_id),
    )
    assert done.rowcount
    world.conn.commit()


TWO_SETS = [
    "Aurora: 2 domestic lounge visits a quarter",
    "Borealis: 2 domestic lounge visits a quarter",
    "Set A: Northwind partner lounges",
    "Northwind Aurora Credit Card",
    "Meridian Lounge",
    "Bengaluru, Terminal 2",
    "Copper Lounge",
    "Mumbai",
    "Set B: Northwind partner lounges",
    "Northwind Borealis Credit Card",
    "Tamarind Lounge",
    "Delhi, T3",
]
TWO_SETS_REPLY = [
    visits(AURORA, TWO_SETS[0]),
    visits(BOREALIS, TWO_SETS[1]),
    heading("Northwind partner lounges", "Set A", TWO_SETS[2]),
    link("Northwind Aurora Credit Card", "Set A"),
    room("Meridian Lounge", "Bengaluru", "Set A", terminal="T2", zone="domestic"),
    room("Copper Lounge", "Mumbai", "Set A", zone="domestic"),
    heading("Northwind partner lounges", "Set B", TWO_SETS[8]),
    link("Northwind Borealis Credit Card", "Set B"),
    room("Tamarind Lounge", "Delhi", "Set B", terminal="T3", zone="domestic"),
]


@pytest.mark.db
def test_two_sets_of_a_bank_are_two_lists_and_each_card_has_its_own(world):
    result, rows = read(world, TWO_SETS, TWO_SETS_REPLY)
    assert (result.invalid, result.unverified, result.held) == (0, 0, 0)
    assert result.new_lounge_lists == 2
    lists = table(world, "SELECT * FROM lounge_programmes WHERE issuer_id = 'nwb' ORDER BY id")
    assert [(p["id"], p["name"], p["label"], p["lifecycle"]) for p in lists] == [
        ("nwb-lounges-set-a", "Northwind partner lounges, Set A", "Set A", "candidate"),
        ("nwb-lounges-set-b", "Northwind partner lounges, Set B", "Set B", "candidate"),
    ]
    assert ids(rows, "card_programme") == [
        f"{AURORA}:nwb-lounges-set-a:{AURORA}.domestic-lounge",
        f"{BOREALIS}:nwb-lounges-set-b:{BOREALIS}.domestic-lounge",
    ]
    listings = {r["entity_id"]: r["value"] for r in rows if r["entity_type"] == "lounge_listing"}
    assert {(v["location_code"], v["city"], v["terminal"]) for v in listings.values()} == {
        ("BLR", "Bengaluru", "T2"), ("BOM", "Mumbai", None), ("DEL", "New Delhi", "T3"),
    }  # fmt: skip

    # A list nobody confirmed reaches nothing, night after night.
    done = night(world)
    assert done.conflicts == 2  # the two lists
    assert table(world, "SELECT 1 FROM programme_lounges") == []
    details = table(world, "SELECT kind, detail FROM conflicts")
    assert all(c["kind"] == "needs_review" and c["detail"].startswith("identity") for c in details)

    # A yes to the lists alone is no yes to what was read of them.
    decide(world, "lounge_programme", "approved")
    night(world)
    assert not table(world, "SELECT 1 FROM lounge_programmes WHERE lifecycle = 'candidate'")
    assert table(world, "SELECT 1 FROM programme_lounges") == []
    assert table(world, "SELECT 1 FROM card_programmes") == []

    # Confirmed, the rooms and links publish the same night.
    decide(world, "lounge_listing", "approved")
    decide(world, "card_programme", "approved")
    night(world)
    got = table(world, "SELECT programme_id, count(*) AS n FROM programme_lounges GROUP BY 1")
    assert {r["programme_id"]: r["n"] for r in got} == {
        "nwb-lounges-set-a": 2, "nwb-lounges-set-b": 1,
    }  # fmt: skip
    links = table(world, "SELECT card_product_id, programme_id FROM card_programmes ORDER BY 1")
    assert [tuple(r.values()) for r in links] == [
        (AURORA, "nwb-lounges-set-a"),
        (BOREALIS, "nwb-lounges-set-b"),
    ]


def pack_part(world):
    """The part `lounges` as the pack stage would collect it: (lists, (room, list) pairs)."""
    with world.conn.cursor() as cur:
        part = collect(cur, [], NOW)
    world.conn.rollback()
    rooms = {(x["name"], a["programme"]) for x in part["lounges"] for a in x["access"]}
    return {p["id"] for p in part["programmes"]}, rooms


@pytest.mark.db
def test_only_what_the_owner_confirmed_of_a_found_list_reaches_the_pack(world):
    read(world, TWO_SETS, TWO_SETS_REPLY)
    night(world)
    assert pack_part(world) == (set(), set())
    # Set A and one of its rooms: yes. Its other room: no. Set B: no, though its room had a yes.
    owner(world, "nwb-lounges-set-a", "approved")
    owner(world, "nwb-lounges-set-a:BLR/T2/domestic:meridian lounge", "approved")
    owner(world, "nwb-lounges-set-a:BOM/x/domestic:copper lounge", "rejected")
    owner(world, "nwb-lounges-set-b", "rejected")
    owner(world, "nwb-lounges-set-b:DEL/T3/domestic:tamarind lounge", "approved")
    world.conn.execute(
        "UPDATE lounge_programmes SET lifecycle = 'rejected' WHERE id = 'nwb-lounges-set-b'"
    )
    world.conn.commit()
    night(world)
    assert pack_part(world) == ({"nwb-lounges-set-a"}, {("Meridian Lounge", "nwb-lounges-set-a")})
    # The room without an answer after a later reading, and the refused one, still wait or stay out.
    read(world, [*TWO_SETS, "A new line"], TWO_SETS_REPLY)
    night(world)
    assert pack_part(world)[1] == {("Meridian Lounge", "nwb-lounges-set-a")}
    # "Not right" on a room a document gave takes it out, and the same words do not bring it back.
    world.conn.execute(
        "UPDATE programme_lounges SET owner_decision = 'rejected', owner_decided_at = now(),"
        " owner_decided_by = 'owner-review'"
    )
    world.conn.commit()
    read(world, [*TWO_SETS, "Another new line"], TWO_SETS_REPLY)
    night(world)
    assert pack_part(world) == (set(), set())
    assert table(world, "SELECT 1 FROM conflicts WHERE kind = 'owner_review_disagrees'") == []


@pytest.mark.db
def test_a_refused_room_is_asked_about_again_only_in_other_words(world):
    room_id = "nwb-lounges-set-a:BOM/x/domestic:copper lounge"
    read(world, TWO_SETS, TWO_SETS_REPLY)
    night(world)
    owner(world, "nwb-lounges-set-a", "approved")
    owner(world, room_id, "rejected")
    night(world)

    def last():
        [row] = table(world, "SELECT status, status_reason FROM extracted_facts"
                      " WHERE entity_id = %s ORDER BY id DESC LIMIT 1", room_id)  # fmt: skip
        return tuple(row.values())

    read(world, [*TWO_SETS, "Page 2"], TWO_SETS_REPLY)
    night(world)
    assert last() == ("rejected", "refused_before")
    lines = ["Copper Lounge (reopened)" if x == "Copper Lounge" else x for x in TWO_SETS]
    reply = [
        room("Copper Lounge", "Mumbai", "Set A", quote="Copper Lounge (reopened)", zone="domestic")
        if json.loads(i["value_json"]).get("name") == "Copper Lounge" else i
        for i in TWO_SETS_REPLY
    ]  # fmt: skip
    read(world, lines, reply)
    night(world)
    assert last() == ("staging", None)
    assert table(world, "SELECT 1 FROM programme_lounges") == []


def reworded(old, new):
    """TWO_SETS and its reply with one lounge's line printed in other words."""
    reply = [
        room("Copper Lounge", "Mumbai", "Set A", quote=new, zone="domestic")
        if json.loads(i["value_json"]).get("name") == "Copper Lounge" else i
        for i in TWO_SETS_REPLY
    ]  # fmt: skip
    return [new if x == old else x for x in TWO_SETS], reply


@pytest.mark.db
def test_not_right_on_a_published_room_ends_when_its_line_changes(world):
    """The words count, also when the room they name is the same: the owner is asked, and the
    room stays off phones until they answer. A new line number or another case are no words."""
    room_id = "nwb-lounges-set-a:BOM/x/domestic:copper lounge"
    read(world, TWO_SETS, TWO_SETS_REPLY)
    night(world)
    owner(world, "nwb-lounges-set-a", "approved")
    owner(world, room_id, "approved")
    night(world)
    assert pack_part(world)[1] == {("Copper Lounge", "nwb-lounges-set-a")}
    world.conn.execute(
        "UPDATE programme_lounges SET owner_decision = 'rejected', owner_decided_at = now(),"
        " owner_decided_by = 'owner-review'"
    )
    world.conn.commit()

    def asked():
        return len(table(world, "SELECT 1 FROM conflicts WHERE status = 'open'"
                         " AND kind = 'owner_review_disagrees'"))  # fmt: skip

    for same in ("7. Copper Lounge", "COPPER\u00a0 Lounge"):
        read(world, *reworded("Copper Lounge", same))
        night(world)
        assert asked() == 0, same
    for again in ("Copper Lounge (reopened)", "Copper Lounge (open all night)"):
        read(world, *reworded("Copper Lounge", again))
        night(world)
        assert asked() == 1, again
        assert pack_part(world)[1] == set()
        world.conn.execute(
            "UPDATE conflicts SET status = 'resolved', resolution = 'keep_existing',"
            " resolved_at = now() WHERE kind = 'owner_review_disagrees'"
        )
        world.conn.commit()
        read(world, *reworded("Copper Lounge", again.upper()))
        night(world)
        assert asked() == 0, again


@pytest.mark.parametrize(
    ("entity_type", "a", "b", "same"),
    [
        ("lounge_listing", "4. Mumbai | Copper Lounge", "5.  mumbai |\u00a0copper LOUNGE", True),
        ("lounge_listing", "4 Mumbai Copper Lounge", "Mumbai Copper Lounge", True),
        ("lounge_listing", "Mumbai Copper Lounge", "Mumbai Copper Lounge, closed", False),
        ("lounge_listing", "Copper Lounge T1", "Copper Lounge T2", False),
        ("card_programme", "2 visits a quarter at Set A", "4 visits a quarter at Set A", False),
    ],
)
def test_same_words(entity_type, a, b, same):
    assert same_words(entity_type, a, b) is same


@pytest.mark.db
def test_a_list_the_owner_said_is_another_is_read_as_that_one(world):
    """What "Same list as..." writes: the next reading mints nothing and files under the other,
    also when that one has the same label; its rooms wait there."""
    world.conn.execute(
        "INSERT INTO lounge_programmes (id, name, operator, issuer_id, label) VALUES"
        " ('nwb-partner-a', 'Northwind domestic lounges, first set', 'issuer', 'nwb', 'Set A')"
    )
    world.conn.commit()
    heading_a = "Set A: Northwind international partner lounges"
    lines = [heading_a, *TWO_SETS[3:7]]
    reply = [
        heading("Northwind international partner lounges", "Set A", heading_a),
        room("Meridian Lounge", "Bengaluru", "Set A", terminal="T2", zone="domestic"),
    ]
    read(world, [*lines, "domestic"], reply)
    [found] = table(world, "SELECT id FROM lounge_programmes WHERE lifecycle = 'candidate'")
    night(world)
    owner(world, found["id"], "rejected")
    world.conn.execute(
        "UPDATE lounge_programmes SET lifecycle = 'rejected', same_as = 'nwb-partner-a'"
        " WHERE id = %s", (found["id"],)
    )  # fmt: skip
    world.conn.commit()
    result, rows = read(world, [*lines, "domestic", "A new line"], reply)
    assert result.new_lounge_lists == 0 and ids(rows, "lounge_programme") == []
    assert ids(rows, "lounge_listing") == ["nwb-partner-a:BLR/T2/domestic:meridian lounge"]
    # The other list is seeded and listed, yet what comes through a found list waits (P86).
    night(world)
    assert table(world, "SELECT 1 FROM programme_lounges") == []
    owner(world, "nwb-partner-a:BLR/T2/domestic:meridian lounge", "approved")
    night(world)
    assert pack_part(world)[1] == {("Meridian Lounge", "nwb-partner-a")}


@pytest.mark.db
def test_a_renamed_list_is_found_again_by_its_printed_name(world):
    """The owner's name says nothing the document prints; the old one is an alias."""
    lines = ["Northwind international lounges", "Meridian Lounge", "Bengaluru", "international"]
    reply = [heading(lines[0]), room("Meridian Lounge", "Bengaluru", zone="international")]
    read(world, lines, reply)
    world.conn.execute(
        "UPDATE lounge_programmes SET aliases = ARRAY[name], name = 'Travel rooms'"
        " WHERE lifecycle = 'candidate'"
    )
    world.conn.commit()
    result, rows = read(world, [*lines, "A new line"], reply)
    assert result.new_lounge_lists == 0
    assert ids(rows, "lounge_listing")[0].startswith("nwb-lounges:BLR")


@pytest.mark.db
def test_what_was_read_of_a_rejected_list_is_rejected(world):
    read(world, TWO_SETS, TWO_SETS_REPLY)
    night(world)
    world.conn.execute(
        "UPDATE lounge_programmes SET lifecycle = 'rejected' WHERE issuer_id = 'nwb'"
    )
    decide(world, "lounge_programme", "rejected")
    night(world)
    rows = table(world, "SELECT status, status_reason FROM extracted_facts"
                 " WHERE entity_type IN ('lounge_listing', 'card_programme')")  # fmt: skip
    assert {tuple(r.values()) for r in rows} == {("rejected", "list_rejected")}
    assert table(world, "SELECT 1 FROM card_programmes") == []


@pytest.mark.db
def test_a_list_is_found_again_and_asked_about_once(world):
    read(world, TWO_SETS, TWO_SETS_REPLY)
    result, rows = read(world, [*TWO_SETS, "Page 2 of the bank's site"], TWO_SETS_REPLY)
    assert result.new_lounge_lists == 0
    assert ids(rows, "lounge_programme") == []
    assert ids(rows, "lounge_listing")[0].startswith("nwb-lounges-set-a:BLR/T2")


@pytest.mark.db
def test_a_list_goes_on_in_the_next_part_of_the_document(world):
    lines = ["Set A: Northwind lounges", *(f"Paragraph {i} of the terms" for i in range(40)),
             "Copper Lounge", "Mumbai"]  # fmt: skip
    seen = []

    def reply(call):
        seen.append(call.user)
        if len(seen) == 1:
            return {"facts": [heading("Northwind lounges", "Set A", lines[0])]}
        found = [room("Copper Lounge", "Mumbai", "Set A")] if "Copper Lounge" in call.user else []
        return {"facts": found}

    html = "<html><body>" + "".join(f"<p>{line}</p>" for line in lines) + "</body></html>"
    doc = world.add_document(html.encode(), fmt="html", content_type="text/html")
    llm = FakeLLMClient(responder=reply)
    extract_documents(world.conn, world.run, [doc], llm=llm, max_chunk_chars=600)
    assert len(seen) > 1
    assert "lounge_lists_so_far" not in seen[0]
    assert all('"lounge_lists_so_far": ["Set A"]' in user for user in seen[1:])
    [row] = table(
        world, "SELECT entity_id FROM extracted_facts WHERE entity_type = 'lounge_listing'"
    )
    assert row["entity_id"].startswith("nwb-lounges-set-a:BOM")


ONE = {"programme_id": "visa-domestic-lounges"}


@pytest.mark.db
@pytest.mark.parametrize(
    ("lines", "fact", "entity", "held"),
    [
        # The city alone when it has one airport, its code, or the address when it has two.
        (["Copper Lounge", "Mumbai"], room("Copper Lounge", "Mumbai"), "BOM", None),
        (["Copper Lounge", "BOM"], room("Copper Lounge", "BOM"), "BOM", None),
        (["Copper Lounge", "Goa"], room("Copper Lounge", "Goa"), "x", 'place_unknown: "Goa"'),
        (["Copper Lounge", "Goa", "Mopa, Pernem"],
         room("Copper Lounge", "Goa", address_text="Mopa, Pernem"), "GOX", None),
        # The address must be printed to decide anything.
        (["Copper Lounge", "Goa"], room("Copper Lounge", "Goa", address_text="Mopa"), "x",
         'place_unknown: "Goa"'),
        (["Copper Lounge", "New Delhi"], room("Copper Lounge", "New Delhi", kind="railway"),
         "NDLS", None),
        (["Copper Lounge", "Atlantis"], room("Copper Lounge", "Atlantis"), "x",
         'place_unknown: "Atlantis"'),
    ],
)  # fmt: skip
def test_the_place_of_a_room(world, lines, fact, entity, held):
    _, [row] = read(world, lines, [fact], **ONE)
    assert row["entity_id"].split(":")[1].split("/")[0] == entity
    assert row["status_reason"] == held and row["citation_verified"] is True


@pytest.mark.db
@pytest.mark.parametrize(
    ("lines", "fact", "why"),
    [
        (["Copper Lounge", "Mumbai"], room("Silver Lounge", "Mumbai", quote="Copper Lounge"),
         "name"),
        (["Copper Lounge"], room("Copper Lounge", "Mumbai"), "place_text"),
        (["Copper Lounge", "Mumbai"], room("Copper Lounge", "Mumbai", terminal="T2"), "terminal"),
    ],
)  # fmt: skip
def test_a_room_with_words_the_page_does_not_print_is_never_published(world, lines, fact, why):
    result, [row] = read(world, lines, [fact], **ONE)
    assert result.unverified == 1 and row["citation_verified"] is False
    assert row["status_reason"].startswith(f"citation_not_found: {why} ")
    night(world)
    assert table(world, "SELECT 1 FROM programme_lounges") == []


@pytest.mark.db
def test_an_invented_card_or_list_is_refused(world):
    lines = ["2 domestic lounge visits a quarter", "Copper Lounge", "Mumbai"]
    result, rows = read(
        world, lines, [visits(), link("Zephyr Card", quote="Copper Lounge"), heading("Zephyr", "Set Z", "Mumbai")]
    )  # fmt: skip
    assert rows == [] and result.invalid == 2


@pytest.mark.db
def test_a_room_under_no_known_list_waits(world):
    _, [row] = read(world, ["Copper Lounge", "Mumbai"], [room("Copper Lounge", "Mumbai", "Set Q")])
    assert row["entity_id"].startswith("x:BOM") and row["status_reason"] == 'list_unknown: "Set Q"'
    night(world)
    # The owner's yes alone cannot say which list it is: back to review.
    decide(world, "lounge_listing", "approved")
    publish(world.conn, world.run, now=NOW)
    [fact] = table(world, "SELECT status, review_decision FROM extracted_facts")
    assert fact == {"status": "conflict", "review_decision": None}
    details = [c["detail"] for c in table(world, "SELECT detail FROM conflicts ORDER BY id")]
    assert details[-1].startswith("unresolved")


@pytest.mark.db
def test_a_card_on_two_networks_opens_the_list_on_both_unless_the_line_says_one(world):
    world.conn.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network) VALUES"
        " ('nwb-aurora-credit-rupay', 'nwb', 'Northwind Aurora Credit Card', 'Aurora', 'credit',"
        " 'rupay')"
    )
    world.conn.commit()
    both = [AURORA, "nwb-aurora-credit-rupay"]
    quote = "2 domestic lounge visits a quarter"
    rules = [visits(c, quote) for c in both]
    _, rows = read(world, [quote, "Aurora"], [*rules, link("Aurora")], **ONE)
    assert [i.split(":")[0] for i in ids(rows, "card_programme")] == both
    _, rows = read(world, [quote, "Aurora RuPay"], [*rules, link("Aurora RuPay")], **ONE)
    assert [i.split(":")[0] for i in ids(rows, "card_programme")] == both[1:]


@pytest.mark.db
@pytest.mark.parametrize(
    ("facts", "entity", "held"),
    [
        ([link("Aurora")], f"{AURORA}:visa-domestic-lounges:x", 'rule_unknown: "Aurora"'),
        ([visits(), link("Zephyr Card")], "x:visa-domestic-lounges:x",
         'card_unknown: "Zephyr Card"'),
        ([visits(), link("Aurora", **{"except": ["Copper Lounge"]})],
         f"{AURORA}:visa-domestic-lounges:{AURORA}.domestic-lounge",
         'lounge_unknown: "Copper Lounge"'),
    ],
)  # fmt: skip
def test_a_link_code_cannot_settle_waits(world, facts, entity, held):
    lines = ["2 domestic lounge visits a quarter", "Aurora", "Zephyr Card", "Not at Copper Lounge"]
    _, rows = read(world, lines, facts, **ONE)
    [row] = [r for r in rows if r["entity_type"] == "card_programme"]
    assert (row["entity_id"], row["status_reason"]) == (entity, held)
    night(world)
    assert table(world, "SELECT 1 FROM card_programmes") == []


@pytest.mark.db
def test_a_footnote_takes_a_known_room_from_a_card(world):
    lines = ["Copper Lounge", "Mumbai domestic terminal", "Mumbai"]
    read(world, lines, [room("Copper Lounge", "Mumbai", zone="domestic")], **ONE)
    decide(world, "lounge_listing", "approved")
    night(world)
    lines = ["2 domestic lounge visits a quarter", "Aurora*", "* not at Copper Lounge"]
    _, rows = read(world, lines, [visits(), link("Aurora", **{"except": ["Copper Lounge"]})], **ONE)
    [row] = rows
    [known] = table(world, "SELECT lounge_id FROM programme_lounges")
    assert row["status_reason"] is None and row["value"]["except"] == [known["lounge_id"]]


ABROAD = "international_airport_lounge"


@pytest.mark.db
@pytest.mark.parametrize(
    ("words", "zones", "want", "held"),
    [
        ("Valid at lounges outside India", ["abroad"], ["abroad"], None),
        ("Valid at our partner lounges", ["abroad"], None, 'zones_unknown: "Aurora"'),
        ("Valid at our partner lounges", [], None, 'zones_unknown: "Aurora"'),
    ],
)
def test_which_zones_international_visits_open(world, words, zones, want, held):
    quote = "2 visits a quarter to partner lounges"
    _, [row] = read(
        world, [quote, "Aurora", words],
        [visits(AURORA, quote, ABROAD), link("Aurora", kind=ABROAD, zones=zones)], **ONE,
    )  # fmt: skip
    assert (row["value"]["zones"], row["status_reason"]) == (want, held)


@pytest.mark.db
@pytest.mark.parametrize(
    ("quote", "entity", "held"),
    [
        ("2 domestic lounge visits a quarter under RailRest", "railrest", None),
        # A network runs several lists: its name alone picks none.
        ("2 domestic visits a quarter through the Visa lounge programme", "x",
         'programme_ambiguous: "Visa lounge programme"'),
        ("2 domestic lounge visits a quarter", None, None),
    ],
)  # fmt: skip
def test_the_list_a_rules_own_words_name(world, quote, entity, held):
    _, rows = read(world, [quote], [visits(AURORA, quote)])
    if entity is None:
        assert rows == []
        return
    [row] = rows
    assert row["entity_id"] == f"{AURORA}:{entity}:{AURORA}.domestic-lounge"
    assert row["status_reason"] == held and row["citation_quote"] == quote


WRAPPED = """Sr  Lounge          City
1   Copper          Mumbai
    Sky Lounge*     Terminal 2
    & Bar
2   Tamarind        Delhi
    Lounge          T3
3   Meridian        Pune
4   Juniper         Goa
"""


@pytest.mark.parametrize(
    ("text", "want"),
    [
        ("Copper Sky Lounge & Bar", True),
        ("Copper Sky Lounge", True),
        ("Mumbai", True),
        ("Delhi", True),
        ("Copper Mumbai Lounge Bar", False),  # words of a cell are not taken apart
        ("Silver Lounge", False),
        ("Goa", False),  # further than three lines
        ("Copper Lounge", False),  # that is the next room's cell
        ("", False),
    ],
)
def test_near_reads_whole_cells_around_the_quote(text, want):
    assert near(text, "Copper          Mumbai", WRAPPED) is want


def test_lookup_takes_exact_names_and_codes_in_capitals():
    def codes(kind, text):
        return sorted(p.code for p in lookup(kind, text))

    assert codes("airport", "goa") == ["GOI", "GOX"]
    assert codes("airport", "BLR") == codes("airport", "Bangalore") == ["BLR"]
    assert codes("airport", "blr") == codes("airport", "Bengaluru and Mumbai") == []
    assert codes("railway", "New Delhi") == ["NDLS"]


@pytest.mark.parametrize(
    "bad",
    [
        heading(""),
        heading(7),
        room("Copper Lounge", ""),
        room("Copper Lounge", "Mumbai", zone="abroad"),
        room("Copper Lounge", "Mumbai", kind="bus"),
        room("Copper Lounge", "Mumbai", kind="railway", zone="domestic"),
        room("Copper Lounge", "Mumbai", lounge_id="bom-x-copper"),
        link("Aurora", kind="golf_round"),
        link("Aurora", zones=["everywhere"]),
        link("Aurora", zones="abroad"),
        {**room("Copper Lounge", "Mumbai"), "field": "link"},
    ],
)
def test_a_reply_of_another_shape_is_refused(bad):
    with pytest.raises(InvalidFact):
        read_item(bad, (1,))


@pytest.mark.db
def test_an_invented_list_leaves_no_row(world):
    result, rows = read(world, ["Copper Lounge", "Mumbai"],
                        [heading("Zephyr", "Set Z", "Mumbai"), room("Copper Lounge", "Mumbai", "Set Z")])  # fmt: skip
    assert result.new_lounge_lists == 0
    assert table(world, "SELECT 1 FROM lounge_programmes WHERE lifecycle = 'candidate'") == []
    assert [r["status_reason"] for r in rows] == ['list_unknown: "Set Z"']


@pytest.mark.db
def test_a_road_named_after_a_city_is_not_its_airport(world):
    lines = ["Copper Lounge", "Meerut", "Delhi Road, Partapur"]
    fact = room("Copper Lounge", "Meerut", address_text="Delhi Road, Partapur")
    _, [row] = read(world, lines, [fact], **ONE)
    assert row["entity_id"].split(":")[1].startswith("x/")
    lines = ["Copper Lounge", "Agra Terminal", "Kempegowda International Airport"]
    fact = room("Copper Lounge", "Agra Terminal", address_text=lines[2])
    _, [row] = read(world, lines, [fact], **ONE)
    assert row["entity_id"].split(":")[1].startswith("BLR/")


@pytest.mark.db
def test_a_room_is_not_given_the_place_or_terminal_of_another_row(world):
    lines = ["Copper Lounge | Mumbai", "Tamarind Lounge | Delhi", "Aa", "Bb", "Cc", "Dd",
             "Terminal 3"]  # fmt: skip
    quote = lines[1]
    _, [row] = read(world, lines, [room("Tamarind Lounge", "Mumbai", quote=quote)], **ONE)
    assert row["citation_verified"] is False
    _, [row] = read(world, lines, [room("Copper Lounge", "Mumbai", quote=lines[0], terminal="T3")], **ONE)  # fmt: skip
    assert row["citation_verified"] is False


@pytest.mark.db
def test_a_card_is_not_the_longer_name_it_begins(world):
    world.conn.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network) VALUES"
        " ('nwb-aurora-plus-credit', 'nwb', 'Northwind Aurora Plus Credit Card', 'Aurora Plus',"
        " 'credit', 'visa')"
    )
    world.conn.commit()
    lines = ["2 domestic lounge visits a quarter", "Northwind Aurora Plus Credit Card"]
    result, rows = read(world, lines, [visits(), link("Northwind Aurora", quote=lines[1])], **ONE)
    assert rows == [] and result.invalid == 1


@pytest.mark.db
def test_another_kind_of_list_of_the_bank_is_a_list_of_its_own(world):
    world.conn.execute(
        "INSERT INTO lounge_programmes (id, name, operator, issuer_id) VALUES"
        " ('nwb-domestic', 'Northwind domestic lounges', 'issuer', 'nwb')"
    )
    world.conn.commit()

    def reads(name):
        lines = [name, "Copper Lounge", "Mumbai"]
        result, rows = read(world, lines, [heading(name), room("Copper Lounge", "Mumbai")])
        return result.new_lounge_lists, ids(rows, "lounge_listing")[0].split(":")[0]

    assert reads("Partner lounges of Northwind") == (0, "nwb-domestic")
    assert reads("Northwind international lounges") == (1, "nwb-lounges")
    # Found again by its heading, not minted every time the page changes.
    assert reads("Northwind international lounges") == (0, "nwb-lounges")


@pytest.mark.db
def test_two_lists_with_one_label_are_told_apart_by_their_heading(world):
    def reads(name):
        lines = [f"Set A: {name}", "Copper Lounge", "Mumbai"]
        result, rows = read(
            world, lines, [heading(name, "Set A", lines[0]), room("Copper Lounge", "Mumbai", "Set A")]
        )  # fmt: skip
        return result.new_lounge_lists, ids(rows, "lounge_listing")[0].split(":")[0]

    assert reads("Domestic lounges") == (1, "nwb-lounges-set-a")
    assert reads("International lounges") == (1, "nwb-lounges-set-a-2")
    assert reads("International lounges") == (0, "nwb-lounges-set-a-2")
    assert reads("Domestic lounges") == (0, "nwb-lounges-set-a")
