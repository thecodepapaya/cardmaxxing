"""Networks and variants: what a page states, and the cards it makes. All invented."""

from __future__ import annotations

import pytest
from psycopg.types.json import Jsonb

from scraper.discover.names import fold, variant_id, variant_key
from scraper.discover.networks import (
    OwnCard,
    document_networks,
    network_lines,
    own_page_networks,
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


# -- the card's own page (P79) --------------------------------------------------


def own(*lines, name=NAME, url=URL, others=(GOLD,), shared=()):
    names = printed_names(name, (), ISSUER)
    other = frozenset().union(*(printed_names(o, (), ISSUER) for o in others)) - names
    found = own_page_networks(
        network_lines({1: "\n".join(lines)}),
        OwnCard.of((name,), other, url, ISSUER),
        other,
        ISSUER,
        elsewhere={fold(s) for s in shared},
    )
    return {c.network: c.quote for c in found}


@pytest.mark.parametrize(
    ("line", "networks"),
    [
        ("Fly in style with your Northwind Bank Platinum Mastercard Credit Card", ["mastercard"]),
        ("Visa Platinum Credit Card", ["visa"]),
        ("Pay by UPI with your Platinum Credit Card (RuPay variant)", ["rupay"]),
        ("Priority access on Platinum Credit Card- VISA comes on request", ["visa"]),
        ("Voucher offer on the new Visa Platinum Credit Card", ["visa"]),
        # another card's name, longer at either end
        ("Royale Visa Platinum Credit Card", []),
        ("Signature Platinum Visa Credit Card", []),
        ("Visa Platinum Plus Credit Card", []),
        ("Visa Platinum Debit Card", []),
        # near the name, not of the name
        ("Platinum Credit Card Visa offers", []),
        ("Platinum Credit Card holders get a digital RuPay Credit Card", []),
        ("Link your Platinum RuPay virtual Credit Card", []),
        ("There is no Visa Platinum Credit Card", []),
        ("Platinum Credit Card is Verified by Visa", []),
    ],
)
def test_a_network_inside_the_cards_name(line, networks):
    assert own(line) == dict.fromkeys(networks, line)


def test_a_menu_line_with_a_one_word_name_is_not_this_card():
    line = "Visa Platinum Credit Card"
    assert own(line, shared=[line]) == {}
    two = "Visa Platinum Plus Credit Card"
    name = "Northwind Platinum Plus Credit Card (Discontinued)"
    assert own(two, name=name, shared=[two]) == {"visa": two}


def test_a_remark_after_card_is_dropped_unless_that_is_another_card():
    line = "Visa Trader First Debit Card"
    kw = {"name": "Trader First Debit Card (Harbour Account)"}
    assert own(line, **kw) == {"visa": line}
    assert own(line, **kw, others=("Trader First Debit Card",)) == {}


def test_master_before_a_tier_is_mastercard():
    assert own("Master World Zenith", name="Master World Zenith") == {
        "mastercard": "Master World Zenith"
    }
    assert own("Master the art of saving", name="Master Saver Card") == {}
    assert own("First Kite Black on Visa", name="First Kite") == {}


def test_the_words_of_the_pages_own_address():
    url = f"https://{HOST}/cards/visa-harbour-debit-card.html"
    kw = {"name": "Harbour Signature Debit Card", "url": url}
    line = "Visa Harbour Debit Card Features"
    assert own(line, **kw) == {"visa": line}
    # The address alone states nothing: the page has to print it.
    assert own("Harbour Debit Card", "Visa Payment Passkey", **kw) == {}
    # An address that names no card.
    assert own("RuPay Credit Card", url=f"https://{HOST}/cards/rupay-credit-card") == {}


def test_a_spec_row():
    row = "Card Platform | Visa/ Mastercard"
    # The same row on every debit card's page is still this card's.
    assert own(row, shared=[row]) == {"visa": row, "mastercard": row}
    assert own("Card Type: RuPay Select") == {"rupay": "Card Type: RuPay Select"}
    # A page that compares cards.
    assert own("Card Type | Visa | RuPay") == {}
    assert own("Card Type | Visa", "Card Type | RuPay") == {}
    assert own("Card Type | Visa Gold Credit Card") == {}
    assert own("Offers | Visa") == {}


@pytest.mark.parametrize(
    ("line", "networks"),
    [
        ("Your card is offered on Visa Network", ["visa"]),
        ("A. Domestic Lounge Access \u2013 VISA / RuPay Card", ["visa", "rupay"]),
        ("8 lounge visits a year (VISA) and 6 visits a year (Mastercard)", ["visa", "mastercard"]),
        (
            "Your Platinum Credit Card is accepted at all shops that accept Mastercard",
            ["mastercard"],
        ),
        # adverts, menus, programmes and other subjects
        ("(This card is currently Lifetime Free on the Visa Network)", []),
        # What Visa or Mastercard offers its holders hints at a network, no more.
        ("Available VISA/MasterCard offers on Platinum Credit Card", []),
        ("Visa Infinite Benefits", []),
        ("Enjoy Mastercard World Platform benefits, such as golf", []),
        ("Tap to pay is available only on RuPay variant.", []),
        ("Use your credit card globally to make payments across the Visa network.", []),
        # a card nobody listed yet
        ("Harbour Credit Card is offered on Visa Network", []),
        ("Lounge Access \u2013 RuPay Card", []),
        ("2 visits for Gold (Visa) and 4 visits for World (Mastercard)", []),
        ("Lounge visits by card: 2 visits on cards (Visa), 4 visits (RuPay)", []),
        ("Go local with RuPay Credit Card and enjoy awesome rewards", []),
        ("Only Northwind Credit Cards powered by RuPay can be linked on UPI", []),
        ("The digital card is offered on RuPay Network", []),
        ("Gold Credit Card is offered on Visa Network", []),
        ("Get airport lounge with VISA airport lounge offer", []),
        ("Lounges affiliated with Mastercard, 2 visits a quarter", []),
        ("Available VISA offers", []),
        ("Can be used at ATMs that show the Diners Club logo", []),
        ("Your Platinum Credit Card is accepted at all shops that accept Diners", []),
        ("Accepted at all shops that accept Mastercard", []),
        ("Visa Signature cardholders can enjoy 15% off", []),
        ("Purchase benefits | Visa and passport help", []),
    ],
)
def test_sentences_that_can_only_be_about_the_card_of_the_page(line, networks):
    assert own(line) == dict.fromkeys(networks, line)
    # A line another page of the bank prints too is a menu, a tile or a notice.
    if networks:
        assert own(line, shared=[line]) == {}


def test_an_acceptance_line_counts_only_when_the_page_names_no_other_network():
    line = "Your Platinum Credit Card is accepted at all shops that accept Mastercard"
    assert own(line, "Verified by Visa") == {"mastercard": line}
    assert own(line, "Visa concierge") == {}


@pytest.mark.parametrize(
    "title",
    [
        "Harbour Credit Card",  # a tile of a card the catalog does not know
        "Recommended Products",
        "Compare our credit cards",
        "You may also like",
    ],
)
def test_a_line_under_another_cards_title_is_not_this_cards(title):
    lounge = "8 visits a year (VISA) and 6 visits a year (Mastercard)"
    for line in ("Card Type | Visa", lounge, "Your card is offered on Visa Network"):
        assert own(line)
        assert own(title, "Free golf", line) == {}
        # The card's own title closes the tile.
        assert own(title, "Eligibility for your Platinum Credit Card", line) == own(line)
    choice = "Available on Visa and RuPay"
    assert stated(title, choice, own_page=True) == {}
    named = "Visa Platinum Credit Card"
    assert own(title, named) == {"visa": named}


@pytest.mark.parametrize(
    "line",
    [
        "10% off with Visa. Platinum Credit Card holders get more",
        "Offers on Visa, Platinum Credit Card fees and more",
        "Gold Credit Card (Visa) or your Platinum Credit Card",
        "Home | Visa | Platinum Credit Card",
        "Gold Credit Card - Visa | Platinum Credit Card",
        "We accept Visa, Mastercard, RuPay. Platinum Credit Card holders save",
        "Is there a Visa Platinum Credit Card?",
        "Upgrade from a Visa Platinum Credit Card",
    ],
)
def test_a_network_beside_the_name_in_another_phrase_is_not_the_cards(line):
    assert own(line) == {}


def test_brands_that_contain_a_networks_name():
    line = "Money Master Credit Card"
    assert own(line, name="Northwind Money Master Credit Card") == {}
    assert own("Quiz Master Gold Credit Card", name="Quiz Master Gold Credit Card") == {}
    line = "Happy Diners Credit Card"
    assert own(line, name="Northwind Happy Diners Credit Card") == {}
    assert stated("Diners save 20% with the Platinum Credit Card") == {}
    line = "Platinum Credit Card on the Diners Club network"
    assert stated(line) == {"diners": line}
    assert stated("Platinum Credit Card on Visa and Diners") != {}


@pytest.mark.parametrize(
    "line",
    [
        "The Platinum Credit Card is a Visa Platinum card.",
        "The Platinum Credit Card has no annual fee. It is a lifetime-free Visa card.",
        "Platinum Credit Card runs on Visa",
    ],
)
def test_what_a_card_is_states_its_network(line):
    assert stated(line) == {"visa": line}


def test_a_spec_rows_value_is_networks_only():
    assert own("Network | Visa offers and more") == {}
    assert own("Card Type | Visa and passport help") == {}
    row = "Card Platform | Mastercard / Rupay (for NRO accounts)"
    assert own(row) == {"mastercard": row, "rupay": row}


@pytest.mark.parametrize(
    "line",
    [
        "An exchange rate is applied by the networks (VISA / MasterCard / RuPay)",
        "Merchant codes are defined by networks e.g. Visa, MasterCard",
        "Payment options: Visa, Mastercard, RuPay",
        "Choose from our range of Visa and RuPay cards",
        "Is it available on Visa and RuPay?",
    ],
)
def test_a_line_about_networks_in_general_is_no_choice_of_this_card(line):
    assert stated(line, own_page=True) == {}


@pytest.mark.parametrize(
    "line",
    [
        "I have a Visa Infinite card, can I move to the Platinum Credit Card?",
        "Unlike a Visa card, the Platinum Credit Card has no fee",
        "Upgrade from your Visa card to the Platinum Credit Card",
        "Sign up your Platinum Credit Card for Verified by Visa",
        "10% off with Visa. Platinum Credit Card holders get more",
        "10% off with Visa cards on top of the Platinum Credit Card",
        "Platinum Credit Card holders can also apply for a RuPay card",
        "Link a RuPay credit card to UPI or use your Platinum Credit Card",
        "Pay your Platinum Credit Card bill through Visa Money Transfer",
        "The exchange rate for the Platinum Credit Card is set by Visa or Mastercard",
        "Home > Visa > Platinum Credit Card",
        "Home | Visa | Platinum Credit Card",
    ],
)
def test_a_line_that_prints_the_name_may_still_be_about_something_else(line):
    assert stated(line) == {} and own(line) == {}


def test_a_sentence_of_a_paragraph_that_names_the_card():
    filler = "Travel is a pleasure when everything is taken care of for you. " * 5
    said = "Your Platinum Mastercard Credit Card opens doors."
    assert own(filler + said) == {"mastercard": said}
    about = "The Platinum Credit Card runs on Visa."
    assert stated(filler + about) == {"visa": about}
    assert stated(filler + "It runs on Visa. The Platinum Credit Card is free.") == {}
    assert stated(filler + "The Platinum Credit Card is accepted by Visa merchants.") == {}


def test_acceptance_marks_do_not_make_a_second_network():
    line = "Issued under RuPay Select variant"
    atm = "Works at ATM terminals displaying the Diners Club International logo"
    assert stated(line, atm, own_page=True) == {"rupay": line}


def test_a_companion_card_and_a_security_programme_are_not_the_cards_network():
    assert stated("Opt for the digital RuPay variant of the Platinum Credit Card") == {}
    assert stated("Sign up your Platinum Credit Card for Verified by Visa") == {}


def test_offered_on_beats_a_question_about_another_card():
    line = "Platinum Credit Card is offered on Mastercard Network"
    ask = "I have a Visa Infinite card, can I move to the Platinum Credit Card?"
    assert stated(ask, line, own_page=True) == {"mastercard": line}


def test_stored_own_pages_are_read_again_by_these_rules_without_the_model(world):
    old_candidate(world)
    (src,) = world.rows("SELECT * FROM sources WHERE role = 'product'")
    row = "Card Platform | Visa/ RuPay"
    world.serve(src["id"], html("Platinum", row, title="Platinum"))
    result = world.discover()
    assert (result.calls, result.networks_filled, result.variants) == (0, 1, 1)
    assert networks(world) == {
        BASE: ("visa", "candidate"),
        f"{BASE}-rupay": ("rupay", "candidate"),
    }
    fact = next(f for f in world.facts() if f["entity_id"] == BASE)
    assert fact["value"]["network_quote"] == row and fact["value"]["network_url"] == URL
    rows, facts = world.products(), world.facts()
    world.next_night()
    result = world.discover()
    assert (result.calls, result.networks_filled, result.variants) == (0, 0, 0)
    assert (world.products(), world.facts()) == (rows, facts)


# -- a network taken back (P79) ---------------------------------------------------

QUESTION = "I have a Visa Infinite card, can I move to the Platinum Credit Card?"
SETTLED = "Platinum Credit Card is offered on Mastercard Network"


def given(world, *lines, quote=QUESTION, url=URL):
    """A candidate that got Visa from `quote`, its own page now printing `lines`."""
    old_candidate(world)
    (src,) = world.rows("SELECT * FROM sources WHERE role = 'product'")
    evidence = {"network": "visa"}
    if quote:
        evidence |= {"network_quote": quote, "network_url": url}
    world.conn.execute("UPDATE card_products SET network = 'visa' WHERE id = %s", (BASE,))
    world.conn.execute(
        "UPDATE extracted_facts SET value = value || %s, status_reason = NULL WHERE entity_id = %s",
        (Jsonb(evidence), BASE),
    )
    world.conn.commit()
    world.serve(src["id"], html("Platinum", *lines, title="Platinum"))


def settles(world):
    rows, facts = world.products(), world.facts()
    world.next_night()
    result = world.discover()
    assert (result.networks_filled, result.networks_cleared, result.variants) == (0, 0, 0)
    assert (world.products(), world.facts()) == (rows, facts)


@pytest.mark.parametrize("quote", [QUESTION, "Platinum Credit Card is Verified by Visa"])
def test_a_network_from_a_line_that_no_longer_counts_is_taken_back(world, quote):
    given(world, quote, quote=quote)
    result = world.discover()
    assert (result.calls, result.networks_cleared, result.networks_filled) == (0, 1, 0)
    assert networks(world) == {BASE: (None, "candidate")}
    (fact,) = world.facts()
    assert fact["status_reason"] == "network_unknown" and fact["value"]["network"] is None
    assert not {"network_quote", "network_url"} & set(fact["value"])
    settles(world)


@pytest.mark.parametrize("quote", [QUESTION, None])
def test_the_line_that_settles_it_gives_the_right_network_the_same_night(world, quote):
    given(world, QUESTION, SETTLED, quote=quote)
    result = world.discover()
    assert (result.networks_cleared, result.networks_filled, result.variants) == (1, 1, 0)
    assert networks(world) == {BASE: ("mastercard", "candidate")}
    (fact,) = world.facts()
    assert fact["value"]["network_quote"] == SETTLED and fact["status_reason"] is None
    settles(world)


def test_a_network_is_kept_while_nothing_speaks_against_its_evidence(world):
    # The line is gone from the page, or was never recorded: the page changed.
    given(world, "Lounge visits", quote="Comes on Visa")
    assert world.discover().networks_cleared == 0
    assert networks(world) == {BASE: ("visa", "candidate")}


def test_a_network_given_as_the_only_one_of_the_page_stays(world):
    # That rule asks for a card with no network; the check must not forget it.
    line = "Issued under the Visa Signature variant"
    given(world, line, quote=line)
    assert world.discover().networks_cleared == 0
    settles(world)


def test_what_the_owner_set_or_decided_is_never_taken_back(world):
    given(world, QUESTION, SETTLED)
    world.conn.execute(
        "INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field,"
        " old_value, new_value, note) VALUES (current_date, 'owner_confirmed', 'owner_review',"
        " 'card_product', %s, 'identity', %s, %s, 'set by the owner')",
        (BASE, Jsonb({"network": None}), Jsonb({"network": "visa"})),
    )
    world.conn.commit()
    assert world.discover().networks_cleared == 0
    assert networks(world)[BASE] == ("visa", "candidate")


def test_a_confirmed_card_keeps_its_network(world):
    given(world, QUESTION, SETTLED)
    world.conn.execute(
        "UPDATE extracted_facts SET review_decision = 'approved', reviewed_at = now()"
        " WHERE entity_id = %s",
        (BASE,),
    )
    world.conn.commit()
    assert world.discover().networks_cleared == 0
    assert networks(world)[BASE] == ("visa", "candidate")


# -- the documents linked from the card's own page (P85) --------------------------

HARBOUR = "Northwind Harbour Reward Credit Card"
KITE = "Northwind First Kite Credit Card"
TERMS = "Most Important Terms and Conditions of the Harbour Reward Credit Card"


def paper(*lines, top=TERMS, name=HARBOUR, others=(KITE, GOLD), title="/docs/harbour-mitc.pdf"):
    """What a document with the opening `top` states for the card `name`."""
    printed = printed_names(name, (), ISSUER)
    names = {o: printed_names(o, (), ISSUER) for o in others}
    every = frozenset().union(printed, *names.values())
    claims = document_networks(
        {1: top, 2: "\n".join(lines)},
        title,
        OwnCard.of((name,), every - printed, "", ISSUER),
        [OwnCard.of((o,), every - names[o], "", ISSUER) for o in others],
        ISSUER,
    )
    assert all(c.page == 2 for c in claims)
    return {c.network: c.quote for c in claims}


@pytest.mark.parametrize(
    ("line", "networks"),
    [
        ("Harbour Reward Credit Card Visa Signature", ["visa"]),
        ("Northwind Bank Harbour Reward Credit Card (RuPay variant)", ["rupay"]),
        ("Northwind Harbour Reward Mastercard\u00ae credit card holders register claims at", ["mastercard"]),
        ("\u2022 Harbour Reward Credit Card is offered only under Mastercard World platform currently.", ["mastercard"]),
        ("2. Harbour Reward Credit Card      Visa Signature      2,500 + taxes", ["visa"]),
        ("Harbour Reward Credit Card | Visa / RuPay | 2,500", ["visa", "rupay"]),
    ],
)  # fmt: skip
def test_a_line_of_a_document_that_names_the_card_and_its_network(line, networks):
    quote = " ".join(line.split())
    assert paper(line) == dict.fromkeys(networks, quote)
    # It counts in a paper on many cards too: the line itself names this one.
    assert paper(line, "First Kite Credit Card | 500", top="Fees of our cards") == dict.fromkeys(
        networks, quote
    )


@pytest.mark.parametrize(
    ("line", "networks"),
    [
        ("This card is issued on the RuPay network.", ["rupay"]),
        ("The Credit Card will be issued on Visa and RuPay networks", ["visa", "rupay"]),
        ("Card network / variant: Mastercard World", ["mastercard"]),
        ("1. Card Network        Visa Infinite", ["visa"]),
        ("Network | RuPay Select", ["rupay"]),
    ],
)
def test_a_document_about_this_card_alone_need_not_repeat_its_name(line, networks):
    assert paper(line) == dict.fromkeys(networks, " ".join(line.split()))
    # Not when another card of the bank is in it, or its opening does not name the card.
    assert paper(line, "First Kite Credit Card: 500 a year") == {}
    assert paper(line, "Harbour Reward Credit Card: 500", top="Schedule of charges") == {}
    assert paper(line, top="Schedule of charges") == {}


@pytest.mark.parametrize(
    "line",
    [
        # lounge programmes and offers
        "Harbour Reward Credit Card: enjoy Visa offers",
        "Visa offers",
        "Mastercard golf programme for Harbour Reward Credit Card holders",
        "Harbour Reward Credit Card | RuPay lounge list",
        "Harbour Reward Credit Card Visa Signature privileges",
        "\u201cEligible Card\u201d means card types issued on Visa, Mastercard or RuPay network",
        # paying and acceptance
        "Pay your Harbour Reward Credit Card via Visa Money Transfer",
        "Harbour Reward Credit Card is accepted at Visa, Mastercard and RuPay outlets",
        "You can pay via Visa/Mastercard/RuPay",
        "Harbour Reward Credit Card bill: Visa Money Transfer only for Visa Card holders",
        "The card is issued on the Visa network and accepted at its ATMs",
        # who defines codes and rates, whom to complain to
        "Codes are defined by card networks (VISA / MasterCard / Diners / RuPay)",
        "received a satisfactory response, card networks (VISA/RuPay). The Bank will",
        "The rate is set by Visa or Mastercard as the case may be",
        # some card, a card beside this one, what a card was
        "A card issued on the RuPay network can be linked to UPI",
        "If the card is issued on the RuPay network, it can be linked to UPI",
        "Any credit card issued on the RuPay network",
        "Your virtual card is issued on the RuPay network",
        "Harbour Reward Credit Card RuPay digital card",
        "Harbour Reward Visa Credit Card will be replaced",
        "This card is not issued on the Visa network",
        # another card
        "First Kite Credit Card Visa Signature",
        "Harbour Reward Plus Credit Card Visa Signature",
        "Signature Harbour Reward Visa Credit Card",
        "Harbour Reward Credit Card | RuPay Credit Card | Lagoon Card",
        "Harbour Reward Credit card/ Lagoon Bonvoy/ Diners Privilege/ Diners Black",
        "For Harbour Reward Credit Card- For MasterCard).",
        # rows that compare
        "Card Network | Visa | RuPay",
        "Card Network | depends on the Visa or RuPay form you choose",
    ],
)
def test_what_a_document_says_of_networks_for_other_reasons(line):
    assert paper(line) == {}


def test_rows_that_differ_compare_cards():
    assert paper("Card Network | Visa", "Card Network | RuPay") == {}
    assert set(paper("Card Network | Visa", "Card Network | Visa")) == {"visa"}


def test_a_comparison_without_this_cards_row_says_nothing_of_it():
    table = ("Card | Network", "First Kite Credit Card | RuPay", "Gold Credit Card | Visa")
    assert paper(*table) == {}
    row = "Harbour Reward Credit Card | Mastercard World"
    assert paper(*table, row) == {"mastercard": row}


def test_a_document_must_name_the_card():
    line = "This card is issued on the RuPay network."
    assert paper(line, top="Terms and Conditions") == {}
    assert paper(line, top="Terms of the First Kite Credit Card") == {}


@pytest.mark.parametrize(
    ("top", "title"),
    [
        ("Airport lounge access\nHarbour Reward Credit Card", "/docs/harbour.pdf"),
        (TERMS, "/docs/harbour-reward_lounge-list.pdf"),
        (TERMS, "/docs/offers/dining.pdf"),
        (TERMS, "/docs/17.pdf Golf programme"),
    ],
)
def test_a_lounge_or_offer_paper_states_nothing(top, title):
    line = "Harbour Reward Credit Card Visa Signature"
    assert paper(line, top=top, title=title) == {}


def test_a_short_name_with_a_network_before_it_may_be_another_product():
    # "Visa Platinum Credit Card" among other cards; in this card's own paper it is this one.
    line = "Visa Platinum Credit Card"
    assert paper(line, top="Fees of our cards", name=NAME, others=(KITE,)) == {}
    assert paper(line, top=f"Terms of the {NAME}", name=NAME, others=(KITE,)) == {"visa": line}


def with_paper(world, *lines, page=("Platinum",)):
    """The candidate, its own page naming no network, and a document linked from it."""
    old_candidate(world)
    (src,) = world.rows("SELECT * FROM sources WHERE role = 'product'")
    world.serve(src["id"], html(*page, title="Platinum"))
    doc = world.source(PAPER, role="document", card=BASE, origin="discovered")
    world.serve(doc, html(*lines, title="Terms"))
    return doc


PAPER = f"https://{HOST}/docs/platinum-mitc"
ABOUT = "Terms and conditions of the Northwind Platinum Credit Card"
ISSUED = "This card is issued on Visa and RuPay networks."


def test_a_linked_document_gives_the_networks_the_same_night(world):
    with_paper(world, ABOUT, ISSUED)
    result = world.discover()
    assert (result.calls, result.networks_filled, result.variants) == (0, 1, 1)
    assert networks(world) == {
        BASE: ("visa", "candidate"),
        f"{BASE}-rupay": ("rupay", "candidate"),
    }
    for fact in world.facts():  # the review page shows the line and the document
        assert (fact["value"]["network_quote"], fact["value"]["network_url"]) == (ISSUED, PAPER)
        assert fact["status_reason"] is None
    settles(world)


def test_a_fetched_page_or_document_has_no_text_until_discover_reads_it(world):
    # fetch stores the bytes, whichever step brought them (bank "dcb", 2026-12-25: five
    # pages from the scrapingbee_js step had no text until the next discover).
    with_paper(world, ABOUT, ISSUED)
    world.conn.execute("UPDATE sources SET fetch_step = 'scrapingbee_js' WHERE role = 'product'")
    world.conn.commit()
    texts = (
        "SELECT s.role FROM sources s JOIN raw_document_pages r"
        " ON r.document_sha256 = s.last_sha256 WHERE s.role <> 'index' ORDER BY 1"
    )
    assert world.rows(texts) == []
    world.discover()
    assert [r["role"] for r in world.rows(texts)] == ["document", "product"]


def test_the_cards_own_page_comes_before_its_documents(world):
    with_paper(world, ABOUT, "Card network: Visa", page=("Platinum", "Card Type | Visa"))
    assert world.discover().networks_filled == 1
    assert {f["value"]["network_url"] for f in world.facts()} == {URL}


def test_a_document_tied_to_another_card_states_nothing_for_this_one(world):
    doc = with_paper(world, ABOUT, ISSUED)
    world.product("northwind-first-kite-credit", KITE)
    world.conn.execute(
        "UPDATE sources SET card_product_id = 'northwind-first-kite-credit' WHERE id = %s", (doc,)
    )
    world.conn.commit()
    assert world.discover().networks_filled == 0
    assert networks(world)[BASE] == (None, "candidate")


def one_network(world):
    doc = with_paper(world, ABOUT, "Card network: Visa Signature")
    assert world.discover().networks_filled == 1
    world.next_night()
    return doc


@pytest.mark.parametrize(
    "lines",
    [
        (ABOUT, "Card network: to be announced"),  # the line is gone
        ("Terms of our cards", "Card network: Visa Signature"),  # no longer this card's
        ("Lounge list", ABOUT, "Card network: Visa Signature"),
    ],
)
def test_a_network_from_a_document_is_taken_back_with_its_line(world, lines):
    world.serve(one_network(world), html(*lines, title="Terms"))
    result = world.discover()
    assert (result.networks_cleared, result.networks_filled) == (1, 0)
    assert networks(world) == {BASE: (None, "candidate")}
    (fact,) = world.facts()
    assert fact["status_reason"] == "network_unknown" and "network_url" not in fact["value"]
    settles(world)


def test_a_document_that_cannot_be_read_now_takes_nothing_back(world):
    doc = one_network(world)
    world.conn.execute("UPDATE sources SET active = false WHERE id = %s", (doc,))
    world.conn.commit()
    settles(world)


def test_a_document_given_to_another_card_keeps_what_it_stated(world):
    # A listed card that links the same paper takes the source over (_insert_source).
    doc = one_network(world)
    world.product("northwind-first-kite-credit", KITE)
    world.conn.execute(
        "UPDATE sources SET card_product_id = 'northwind-first-kite-credit' WHERE id = %s", (doc,)
    )
    world.conn.commit()
    settles(world)


def test_the_owners_network_outlives_the_documents_line(world):
    doc = one_network(world)
    world.conn.execute(
        "INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field,"
        " old_value, new_value, note) VALUES (current_date, 'owner_confirmed', 'owner_review',"
        " 'card_product', %s, 'identity', %s, %s, 'set by the owner')",
        (BASE, Jsonb({"network": None}), Jsonb({"network": "visa"})),
    )
    world.conn.commit()
    world.serve(doc, html(ABOUT, title="Terms"))
    assert world.discover().networks_cleared == 0
    assert networks(world)[BASE] == ("visa", "candidate")


def test_a_document_that_drops_its_line_and_prints_it_again(world):
    doc = with_paper(world, ABOUT, ISSUED)
    world.discover()
    before = networks(world)
    for lines, wanted in (
        ((ABOUT,), {BASE: (None, "candidate"), f"{BASE}-rupay": (None, "candidate")}),
        (
            (ABOUT, "This card is issued on the RuPay network."),
            {BASE: (None, "candidate"), f"{BASE}-rupay": ("rupay", "candidate")},
        ),
        ((ABOUT, ISSUED), before),
    ):
        world.next_night()
        world.serve(doc, html(*lines, title="Terms"))
        world.discover()
        assert networks(world) == wanted
        settles(world)


@pytest.mark.parametrize("decided", ["review_decision", "listed"])
def test_a_variant_the_owner_confirmed_outlives_the_documents_line(world, decided):
    doc = with_paper(world, ABOUT, ISSUED)
    world.discover()
    variant = f"{BASE}-rupay"
    if decided == "listed":
        world.conn.execute("UPDATE card_products SET lifecycle='listed' WHERE id=%s", (variant,))
    else:
        world.conn.execute(
            "UPDATE extracted_facts SET review_decision = 'approved', reviewed_at = now()"
            " WHERE entity_id = %s",
            (variant,),
        )
    world.conn.commit()
    world.next_night()
    world.serve(doc, html(ABOUT, title="Terms"))
    assert world.discover().networks_cleared == 1  # the card that still waits
    assert networks(world)[variant][0] == "rupay"
    settles(world)


def test_a_page_that_still_states_the_network_keeps_it_when_the_document_drops_it(world):
    doc = one_network(world)
    (src,) = world.rows("SELECT * FROM sources WHERE role = 'product'")
    world.serve(src["id"], html("Platinum", "Card Type | Visa", title="Platinum"))
    world.serve(doc, html(ABOUT, title="Terms"))
    settles(world)


@pytest.mark.parametrize(
    "line",
    [
        # what follows the name is not only a network
        "Harbour Reward Credit Card: RuPay transactions earn 1% cashback",
        "Harbour Reward Credit Card - Visa transactions above 500",
        "Harbour Reward Credit Card (Visa rules apply)",
        # a list of things, or the columns of a table, of which this card is one
        "Mastercard/Harbour Reward Credit Card",
        "Harbour Reward Credit Card, American Express",
        "Harbour Reward Credit Card / Visa Signature",
        "Harbour Reward Credit Card | Visa Signature | Mastercard World",
        "Harbour Reward Credit Card      Visa Signature      Visa Platinum",
        # a form's list of every network, a choice nobody has made
        "Harbour Reward Credit Card is issued on Visa, Mastercard or RuPay network",
        "Harbour Reward Credit Card is available on Visa/RuPay network as per availability",
        "Harbour Reward Credit Card is issued on Visa/RuPay network at the Bank's discretion",
        "This card is issued on the RuPay network only if you ask for it",
        "Card Network: Visa/Mastercard/RuPay",
        "Type | Visa",
        # what is over
        "Harbour Reward Credit Card (Mastercard) has been withdrawn",
        "Harbour Reward Mastercard Credit Card has moved to RuPay",
        "Harbour Reward Credit Card is issued on Visa network upto 31 March",
        "Harbour Reward Credit Card, earlier issued on Mastercard network, is now on RuPay",
        "Harbour Reward Credit Card isn't issued on the Visa network",
        # the network's company as somebody's bank
        "Harbour Reward Credit Card issued by American Express",
    ],
)
def test_a_document_names_the_card_and_a_network_and_states_nothing(line):
    assert paper(line) == {}


@pytest.mark.parametrize(
    "lines",
    [
        ("In case", "the card is issued on the Visa network, disputes go to Visa"),
        ("Only provided that", "The card is issued on the Visa network"),
        ("It is not true that the", "Harbour Reward Credit Card is issued on the Visa network"),
        ("The card is issued on the Visa network", "if you ask for it."),
    ],
)
def test_a_condition_on_the_line_above_or_below(lines):
    assert paper(*lines) == {}


def test_a_tier_that_is_another_cards_name_is_that_card():
    row = "Harbour Reward Credit Card | Visa Signature | 500"
    assert paper(row) == {"visa": row}
    assert paper(row, others=("Northwind Visa Signature Credit Card",)) == {}


@pytest.mark.parametrize(
    ("name", "top", "others"),
    [
        # a card we do not know of, whose name holds this card's
        (HARBOUR, "Terms of the Blue Harbour Reward Credit Card", ()),
        (HARBOUR, "Terms of the Harbour Reward Plus Credit Card", ()),
        ("Northwind Regalia Credit Card", "Terms of the Regalia Gold Credit Card", ()),
        # a card we know of, whose name this card's holds
        (
            "Northwind Blue Harbour Credit Card",
            "Terms of the Blue Harbour Credit Card and the Harbour Credit Card",
            ("Northwind Harbour Credit Card",),
        ),
    ],
)
def test_a_paper_on_a_card_with_a_longer_or_shorter_name_is_not_this_cards(name, top, others):
    assert (
        paper("This card is issued on the RuPay network.", top=top, name=name, others=others) == {}
    )


@pytest.mark.parametrize(
    "line",
    [
        "card networks (VISA / MasterCard / Diners)",
        "received a satisfactory response, card networks (VISA/RuPay). The Bank will",
        "\u201cEligible Card\u201d means card types issued on Visa, Mastercard or RuPay network",
        "Eligible Card shall mean a card issued on Visa, Mastercard or Rupay",
        "Program Network i.e. Visa,/MasterCard/ Rupay or authorised service",
        "card network such as Visa, Mastercard or RuPay",
        "references to VISA / Mastercard network regulations",
        "Network: Visa or Mastercard as per availability",
    ],
)
def test_the_card_networks_as_such_on_the_cards_own_page(line):
    assert stated(line, own_page=True) == {}
    assert own(line) == {}
