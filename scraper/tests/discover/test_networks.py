"""Networks and variants: what a page states, and the cards it makes. All invented."""

from __future__ import annotations

import pytest

from scraper.discover.names import variant_id, variant_key
from scraper.discover.networks import (
    network_lines,
    printed_names,
    stated_networks,
    telling_names,
)
from scraper.discover.stage import check_items

from .conftest import HOST, LISTING, card, cards, html
from .test_stage import listing

ISSUER = ("Northwind Bank", "Northwind")
URL = f"https://{HOST}/cards/platinum"
NAME = "Northwind Platinum Credit Card"
BASE = "northwind-platinum-credit"


# The review page groups rows by the same rule: api/internal/review/variants_test.go
# holds the same cases.
@pytest.mark.parametrize(
    ("name", "key"),
    [
        ("Northwind Platinum Credit Card", "platinum"),
        ("Northwind Bank RuPay Platinum Debit Card", "platinum"),
        ("PLATINUM Master Card", "platinum"),
        ("Visa Platinum Business Debit Card", "platinum business"),
        ("American Express Gold & Go Card", "gold and go"),
        ("RuPay Debit Card", ""),
        ("Debit Card", ""),
    ],
)
def test_variant_key(name, key):
    assert variant_key(name, ISSUER) == key


def test_variant_id_is_stable_short_and_hangs_off_the_base():
    assert variant_id(BASE, "rupay", {BASE}) == f"{BASE}-rupay"
    assert variant_id(f"{BASE}-rupay", "visa", {BASE, f"{BASE}-rupay"}) == f"{BASE}-visa"
    long = "northwind-" + "x" * 63 + "-credit"
    assert len(long) == 80 and len(variant_id(long, "mastercard", {long})) == 80


def stated(*lines, own_page=False, network_known=False, others=("Northwind Gold Credit Card",)):
    names = printed_names(NAME, (), ISSUER)
    other = frozenset().union(*(printed_names(o, (), ISSUER) for o in others))
    found = stated_networks(
        network_lines({1: "\n".join(lines)}),
        names,
        other - names,
        own_page=own_page,
        network_known=network_known,
    )
    return {c.network: c.quote for c in found}


def test_only_a_line_about_the_card_states_a_network():
    line = "Platinum Credit Card | Visa / RuPay"
    assert stated("Pick a card", line) == {"visa": line, "rupay": line}
    assert stated("We issue Visa and RuPay cards") == {}
    assert stated("Platinum Credit Card and Gold Credit Card on Visa") == {}
    assert stated("Platinum Credit Card is accepted at Visa merchants") == {}
    assert stated("Platinum Credit Card is not issued on RuPay") == {}
    # A longer name is another card.
    sibling = ("Northwind RuPay Platinum Credit Card",)
    assert stated("RuPay Platinum Credit Card", others=sibling) == {}


def test_on_its_own_page_a_choice_of_networks_counts():
    line = "Available on Visa and RuPay"
    assert stated(line) == {}
    assert stated(line, own_page=True) == {"visa": line, "rupay": line}
    assert stated("Use it at Visa and RuPay ATMs, issued free", own_page=True) == {}
    assert stated("Visa and RuPay", own_page=True) == {}
    # One network on the whole page answers only for a card that has none.
    line = "This card is issued on RuPay"
    assert stated(line, own_page=True) == {"rupay": line}
    assert stated(line, own_page=True, network_known=True) == {}
    assert stated(line, "Visa privileges", own_page=True) == {}


@pytest.mark.parametrize(
    "line",
    [  # the shapes real banks' card pages print about something else
        "RuPay Credit Card",
        "Go local with RuPay Credit Card and enjoy awesome rewards",
        "Visa Payment Passkey",
        "Emergency card replacement fee when overseas (through VISA)",
        "Choose 'Add RuPay Credit Card' in your UPI app",
        "Carry your passport, visa and travel tickets",
    ],
)
def test_one_network_named_in_passing_on_the_cards_own_page_states_nothing(line):
    assert stated(line, own_page=True) == {}


def test_a_line_the_banks_other_pages_print_too_is_not_about_this_card():
    line = "Mastercard and RuPay network in one card"
    lines = network_lines({1: line})
    for elsewhere, n in (((), 2), ({lines[0].folded}, 0)):
        got = stated_networks(
            lines, (), (), own_page=True, network_known=False, elsewhere=elsewhere
        )
        assert len(got) == n


def test_a_name_that_tells_no_card_apart_is_in_no_line():
    names = printed_names("Northwind Bank Credit Card", (), ISSUER)
    assert telling_names(names, ISSUER) == frozenset()
    assert telling_names(printed_names(NAME, (), ISSUER), ISSUER) == {
        "northwind platinum credit card",
        "platinum credit card",
    }


# -- the model's quotes ---------------------------------------------------------

GOLD = "Northwind Gold Credit Card"


@pytest.mark.parametrize(
    ("lines", "network", "quote", "kept"),
    [
        ((NAME, "Comes on Visa"), "visa", "Comes on Visa", True),
        ((NAME, "Comes on Visa"), "visa", "Visa", True),
        ((NAME, "Comes  on\u00a0VISA"), "visa", "Comes on VISA", True),
        ((f"{NAME} | Visa",), "visa", "Visa", True),
        # not on the page as printed
        ((NAME, "Comes on Visa"), "visa", "comes on visa", False),
        ((NAME, "Comes on Visa"), "rupay", "Comes on Visa", False),
        # inside another word, or cut out of one
        ((NAME, "Our Visage service"), "visa", "Visa", False),
        ((NAME, "Our Visage service"), "visa", "Our Visa", False),
        # another subject, also when the quote leaves that part of the line out
        ((NAME, "Accepted at all Visa merchants"), "visa", "Visa", False),
        ((NAME, "Not issued on Visa"), "visa", "issued on Visa", False),
        ((NAME, "Visa lounge access"), "visa", "Visa", False),
        ((NAME, "Offers on Visa"), "visa", "on Visa", False),
        ((NAME, "Free at Visa ATMs"), "visa", "Visa", False),
        # another card's line, under another card, above any card, far below
        ((NAME, f"{GOLD} on RuPay"), "rupay", "on RuPay", False),
        ((NAME, GOLD, "On RuPay"), "rupay", "On RuPay", False),
        (("We issue RuPay cards", NAME), "rupay", "We issue RuPay cards", False),
        ((NAME, "x " * 400, "On RuPay"), "rupay", "On RuPay", False),
        # a longer name is another card
        (("Northwind Business Platinum Credit Card", "On RuPay"), "rupay", "On RuPay", False),
        # no such network, no quote
        ((NAME, "On Discover"), "discover", "On Discover", False),
        ((NAME, "On Visa"), "visa", "", False),
        ((NAME, "On Visa"), "visa", None, False),
    ],
)
def test_the_page_not_the_model_decides_a_quoted_network(lines, network, quote, kept):
    others = (GOLD, "Northwind Business Platinum Credit Card")
    raw = card(NAME, quote="Platinum Credit Card", networks={network: quote})
    raw["name"] = "Platinum Credit Card"
    items, dropped, refused = check_items(
        [raw], {1: "\n".join(lines)}, [], issuer_names=ISSUER, known_names=others
    )
    assert dropped == 0
    assert ([c.network for c in items[0].networks], refused) == (
        ([network], 0) if kept else ([], 1)
    )


# -- the stage ------------------------------------------------------------------


def networks(world):
    return {i: (p["network"], p["lifecycle"]) for i, p in world.products().items()}


def test_a_card_stated_on_two_networks_is_one_candidate_per_network(world):
    listing(world, NAME, "Comes on Visa or on RuPay", links={"Platinum": "/cards/platinum"})
    quote = "Comes on Visa or on RuPay"
    item = card(NAME, url=URL, co_brand=None, networks={"rupay": quote, "visa": quote})
    result = world.discover(cards(item))
    assert (result.candidates, result.variants, result.dropped_networks) == (1, 1, 0)
    rows = world.products()
    assert networks(world) == {
        BASE: ("visa", "candidate"),
        f"{BASE}-rupay": ("rupay", "candidate"),
    }
    assert rows[BASE]["name"] == rows[f"{BASE}-rupay"]["name"] == NAME
    assert (rows[BASE]["product_url"], rows[f"{BASE}-rupay"]["product_url"]) == (URL, None)
    facts = {f["entity_id"]: f for f in world.facts()}
    fact = facts[f"{BASE}-rupay"]
    assert fact["citation_quote"] == quote and fact["status_reason"] is None
    assert fact["value"]["network_quote"] == quote and fact["value"]["network_url"] == LISTING
    assert facts[BASE]["citation_quote"] == NAME and facts[BASE]["status_reason"] is None

    # Read again, changed page or not: the same two cards.
    world.next_night()
    listing(world, NAME, quote, "New this month", links={"Platinum": "/cards/platinum"})
    result = world.discover(cards(item))
    assert (result.candidates, result.variants, result.matched_existing) == (0, 0, 1)
    assert len(world.products()) == len(world.facts()) == 2 and world.conflicts() == []


@pytest.mark.parametrize("undone", [BASE, f"{BASE}-rupay"])
def test_a_rejection_taken_back_leaves_one_card_and_one_fact(world, undone):
    """The owner rejects both networks, then undoes one: the next runs mint nothing
    and stage nothing again, whether the page changed or not."""
    quote = "Comes on Visa or on RuPay"
    item = card(NAME, url=URL, co_brand=None, networks={"rupay": quote, "visa": quote})
    listing(world, NAME, quote, links={"Platinum": "/cards/platinum"})
    world.discover(cards(item))
    for card_id in (BASE, f"{BASE}-rupay"):
        world.reject(card_id)
    world.next_night()
    listing(world, NAME, quote, "While rejected", links={"Platinum": "/cards/platinum"})
    world.discover(cards(item))
    world.undo_reject(undone)
    before = networks(world), [(f["id"], f["entity_id"], f["status"]) for f in world.facts()]
    assert [i for i, (_, state) in before[0].items() if state == "candidate"] == [undone]
    assert len(before[0]) == len(before[1]) == 2
    for line in ("New this month", "New next month"):
        world.next_night()
        listing(world, NAME, quote, line, links={"Platinum": "/cards/platinum"})
        result = world.discover(cards(item))
        assert (result.candidates, result.variants) == (0, 0)
    world.next_night()
    assert world.discover().calls == 0
    assert before == (
        networks(world),
        [(f["id"], f["entity_id"], f["status"]) for f in world.facts()],
    )
    assert world.conflicts() == []


def test_a_network_its_quote_does_not_back_is_dropped_and_the_card_kept(world):
    listing(world, NAME, "We take Visa")
    result = world.discover(
        cards(
            card(
                NAME,
                networks={
                    "rupay": "Comes on RuPay",  # not on the page
                    "mastercard": "We take Visa",  # does not name it
                    "discover": "We take Visa",
                },
            )
        )
    )
    assert (result.candidates, result.dropped_items, result.dropped_networks) == (1, 0, 3)
    assert networks(world) == {BASE: (None, "candidate")}


def test_the_name_decides_over_the_model(world):
    listing(world, "Northwind RuPay Select Credit Card", "Also on Visa")
    world.discover(
        cards(card("Northwind RuPay Select Credit Card", networks={"visa": "Also on Visa"}))
    )
    assert networks(world) == {"northwind-rupay-select-credit": ("rupay", "candidate")}


def test_a_network_named_card_is_not_proposed_twice(world):
    both = f"{NAME} on Visa and RuPay"
    listing(world, both, "Northwind RuPay Platinum Credit Card")
    world.discover(
        cards(
            card(NAME, networks={"visa": both, "rupay": both}),
            card("Northwind RuPay Platinum Credit Card"),
        )
    )
    assert networks(world) == {
        BASE: ("visa", "candidate"),
        "northwind-rupay-platinum-credit": ("rupay", "candidate"),
    }


def old_candidate(world, network=None, **kw):
    """A candidate as the first production run left it: its listing page read already,
    no evidence for a network in its fact."""
    listing(world, *kw.get("lines", (NAME,)), links={"Platinum": "/cards/platinum"})
    world.discover(cards(card(NAME, url=URL)))
    if network:
        world.conn.execute("UPDATE card_products SET network = %s", (network,))
        world.conn.commit()
    world.next_night()


def test_stored_listing_pages_fill_cards_found_before_without_the_model(world):
    line = f"{NAME} | Visa | RuPay"
    old_candidate(world, lines=(NAME, line))
    # As if the rule had not existed when the page was read.
    world.conn.execute("UPDATE card_products SET network = NULL WHERE id = %s", (BASE,))
    world.conn.execute(
        "UPDATE extracted_facts SET status = 'conflict', status_reason = 'network_unknown'"
        " WHERE entity_id = %s",
        (BASE,),
    )
    world.conn.execute(
        "UPDATE card_products SET lifecycle = 'rejected' WHERE id = %s", (f"{BASE}-rupay",)
    )
    world.conn.commit()
    result = world.discover()
    assert (result.calls, result.networks_filled, result.variants) == (0, 1, 0)
    # The variant the owner refused stays refused.
    assert networks(world) == {
        BASE: ("visa", "candidate"),
        f"{BASE}-rupay": ("rupay", "rejected"),
    }
    fact = next(f for f in world.facts() if f["entity_id"] == BASE)
    assert fact["status"] == "conflict" and fact["status_reason"] is None
    assert fact["value"]["network_quote"] == line


def test_the_cards_own_page_proposes_variants_also_of_a_listed_card(world):
    old_candidate(world)
    world.approve(BASE)  # listed on Visa
    (src,) = world.rows("SELECT * FROM sources WHERE role = 'product'")
    line = "Available in two variants: Visa and RuPay"
    world.serve(src["id"], html(line, title="Platinum"))
    result = world.discover()
    assert (result.calls, result.variants) == (0, 1)
    assert networks(world) == {
        BASE: ("visa", "listed"),
        f"{BASE}-rupay": ("rupay", "candidate"),
    }
    fact = next(f for f in world.facts() if f["entity_id"] == f"{BASE}-rupay")
    assert (fact["source_id"], fact["citation_quote"]) == (src["id"], line)
    assert fact["value"]["network_url"] == URL

    world.next_night()
    assert world.discover().variants == 0
    # Renaming a card does not bring its variants a second time.
    world.conn.execute(
        "UPDATE card_products SET name = 'Platina', aliases = %s WHERE id = %s", ([NAME], BASE)
    )
    world.conn.commit()
    assert world.discover().variants == 0 and len(world.products()) == 2


def test_the_same_name_as_a_card_of_the_other_kind_stays_without_a_network(world):
    world.issuer()
    world.product("nw-debit", "Northwind Platinum", kind="debit", network="visa")
    listing(world, "Northwind Platinum")
    quote = "Northwind Platinum"
    world.serve(world.index, html(quote, "On Visa"))
    result = world.discover(cards(card(quote, networks={"visa": "On Visa"})))
    assert result.candidates == 1 and networks(world)[BASE] == (None, "candidate")


def test_a_model_that_invents_ids_and_links_changes_nothing(world):
    listing(world, NAME, "On Visa")
    item = card(NAME, networks={"visa": "On Visa"}, url="https://evil.test/x")
    item |= {"id": "evil", "network": "rupay"}
    item["networks"].append({"network": "rupay", "quote": "On Visa", "id": "evil-rupay"})
    world.discover(cards(item))
    assert networks(world) == {BASE: ("visa", "candidate")}
    assert world.products()[BASE]["product_url"] is None


def test_the_pass_leaves_listed_and_rejected_cards_alone_and_settles(world):
    line = f"{NAME} | Visa | RuPay | Mastercard"
    world.issuer()
    world.product(BASE, NAME, network="visa")
    world.product(f"{BASE}-rupay", NAME, network="rupay", lifecycle="rejected")
    before = world.products()
    listing(world, line)
    assert world.discover(cards()).variants == 1
    after = world.products()
    assert {i: after[i] for i in before} == before
    assert set(after) - set(before) == {f"{BASE}-mastercard"}
    # The owner refuses that one too: nothing is left to propose, on any later night.
    world.conn.execute(
        "UPDATE card_products SET lifecycle = 'rejected' WHERE id = %s", (f"{BASE}-mastercard",)
    )
    world.conn.commit()
    settled, facts = world.products(), world.facts()
    for _ in range(2):
        world.next_night()
        assert world.discover().variants == 0
    assert (world.products(), world.facts()) == (settled, facts)


def test_a_renamed_card_does_not_get_its_variant_again_under_another_id(world):
    listing(world, f"{NAME} | Visa | RuPay")
    world.product("nw-rupay-plat", "RuPay Platinum Credit Card", network="rupay")
    world.product(BASE, "Northwind Aurum Credit Card", network="visa", aliases=[NAME])
    assert world.discover(cards()).variants == 0


def test_an_older_candidate_gains_the_line_that_states_its_network_once(world):
    line = f"{NAME} | Visa"
    listing(world, line)
    world.product(BASE, NAME, network="visa", lifecycle="candidate")
    world.discover(cards(card(NAME)))
    (fact,) = world.facts()
    assert fact["value"]["network"] == "visa" and fact["value"]["network_quote"] == line
    world.next_night()
    world.discover()
    assert world.facts() == [fact] and world.products()[BASE]["network"] == "visa"


def test_a_variant_of_a_possible_duplicate_waits_for_the_same_answer(world):
    world.issuer()
    world.product("northwind-platinum-plus", "Northwind Platinum Plus Credit Card")
    listing(world, NAME, "On Visa and RuPay")
    quote = "On Visa and RuPay"
    result = world.discover(cards(card(NAME, networks={"visa": quote, "rupay": quote})))
    assert (result.candidates, result.variants, result.possible_duplicates) == (1, 1, 2)
    assert {f["entity_id"]: f["status"] for f in world.facts()} == {
        BASE: "conflict",
        f"{BASE}-rupay": "conflict",
    }
    details = [c["detail"] for c in world.conflicts()]
    assert details == ["possible_duplicate_product: northwind-platinum-plus"] * 2
