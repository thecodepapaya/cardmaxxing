"""The discover stage against a real schema, a scripted model and invented banks."""

from __future__ import annotations

import random
from datetime import UTC, datetime, time

from scraper.core.llm import LLMError, LLMResult
from scraper.discover.links import parse_anchors
from scraper.discover.prompt import REPLY_SCHEMA, SCHEMA_NAME

from .conftest import HOST, LISTING, card, cards, html

PLATINUM_URL = f"https://{HOST}/cards/platinum"


def at(world) -> datetime:
    """The clock of the world's current night."""
    return datetime.combine(world.night, time(20, 30), tzinfo=UTC)


def listing(world, *lines, links=None, title="Northwind Bank"):
    """An issuer with one listing page that prints `lines`."""
    if not world.rows("SELECT 1 FROM issuers WHERE id = 'northwind'"):
        world.issuer()
    if not world.rows("SELECT 1 FROM sources WHERE url = %s", (LISTING,)):
        world.index = world.source(LISTING)
    world.serve(world.index, html(*lines, links=links, title=title))
    return world.index


# -- step 1: issuer identity ------------------------------------------------


def test_issuer_identity_is_staged_from_the_literal_name_only(world):
    listing(world, "Northwind Platinum Credit Card")
    result = world.discover(cards())
    assert result.issuer_identities == 1 and result.pages == 1 and result.candidates == 0
    (fact,) = world.facts("issuer")
    assert (fact["entity_id"], fact["field"], fact["value"]) == (
        "northwind",
        "identity",
        {"name": "Northwind Bank"},
    )
    assert fact["status"] == "staging" and fact["tier"] == 2 and fact["citation_verified"]
    assert fact["citation_quote"] == "Northwind Bank" and fact["source_id"] == world.index
    # A later reading does not stage it twice.
    world.next_night()
    listing(world, "Northwind Platinum Credit Card", "New this month")
    assert world.discover(cards()).issuer_identities == 0
    assert len(world.facts("issuer")) == 1


def test_no_issuer_identity_when_the_page_does_not_print_the_name(world):
    world.issuer("tidewater", "Tidewater Small Finance Bank", "Tidewater", ("tidewater.example",))
    sid = world.source("https://tidewater.example/cards", "tidewater")
    # "Tidewaters" and "tidewater" are not the name as a word.
    world.serve(sid, html("Tidewaters tidewater cards", title="Our cards"))
    result = world.discover(cards())
    assert result.pages == 1 and result.issuer_identities == 0
    assert world.facts("issuer") == []


# -- steps 2 and 3: what the model is given -----------------------------------


def test_message_holds_this_issuers_anchors_and_cards_only(world):
    world.issuer("tidewater", "Tidewater Bank", "Tidewater", ("tidewater.example",), size_rank=1)
    world.product("tidewater-opal-credit", "Tidewater Opal Credit Card", issuer="tidewater")
    listing(
        world,
        "Northwind Platinum Credit Card",
        links={
            "Platinum": "/cards/platinum",
            "Partner offer": "https://tidewater.example/cards/opal",
            "Elsewhere": "https://elsewhere.test/x",
        },
    )
    world.product("northwind-gold-credit", "Northwind Gold Credit Card")
    world.discover(cards())
    (call,) = world.llm.calls
    assert call.schema == REPLY_SCHEMA and call.schema_name == SCHEMA_NAME
    assert PLATINUM_URL in call.user and "Northwind Gold Credit Card" in call.user
    assert "tidewater.example" not in call.user and "elsewhere.test" not in call.user
    assert "Tidewater Opal" not in call.user
    # The reply schema has no id for the model to fill.
    item = REPLY_SCHEMA["properties"]["cards"]["items"]["properties"]
    assert sorted(item) == ["co_brand", "kind", "name", "networks", "product_url", "quote"]


# -- step 4: guards ---------------------------------------------------------------


def test_items_the_page_does_not_back_are_dropped(world):
    listing(
        world,
        "Northwind Platinum Credit Card with RuPay",
        "Northwind Gold Debit Card",
        links={"Platinum": "/cards/platinum"},
    )
    result = world.discover(
        cards(
            card(
                "Northwind Platinum Credit Card",
                url=PLATINUM_URL,
                quote="Northwind Platinum Credit Card with RuPay",
                network="rupay",
            ),
            card("Northwind Gold Debit Card", "debit", quote="Northwind  Gold\u00a0Debit Card"),
            card("Northwind Titanium Credit Card", quote="Northwind Titanium Credit Card"),
            card("Northwind Onyx Credit Card", quote="Northwind Gold Debit Card"),
            card("Northwind Gold Debit Card", "prepaid"),
            card("northwind gold debit card", "debit", quote="northwind gold debit card"),
            {"name": 7},
            "not an object",
        )
    )
    assert result.candidates == 2 and result.dropped_items == 6
    products = world.products()
    assert sorted(products) == ["northwind-gold-debit", "northwind-platinum-credit"]
    assert products["northwind-platinum-credit"]["network"] == "rupay"
    assert products["northwind-platinum-credit"]["product_url"] == PLATINUM_URL
    assert all(p["lifecycle"] == "candidate" for p in products.values())


def test_product_url_must_be_an_anchor_of_the_page(world):
    listing(
        world,
        "Northwind Platinum Credit Card",
        "Northwind Gold Credit Card",
        "Northwind Jade Credit Card",
        "Northwind Onyx Credit Card",
        links={"Platinum": "/cards/platinum", "All cards": "/cards/all"},
    )
    world.discover(
        cards(
            card("Northwind Platinum Credit Card", url=PLATINUM_URL),
            card("Northwind Gold Credit Card", url=f"https://{HOST}/cards/gold"),  # made up
            # One link claimed by two cards is nobody's own page.
            card("Northwind Jade Credit Card", url=f"https://{HOST}/cards/all"),
            card("Northwind Onyx Credit Card", url=f"https://{HOST}/cards/all"),
        )
    )
    urls = {i: p["product_url"] for i, p in world.products().items()}
    assert urls == {
        "northwind-platinum-credit": PLATINUM_URL,
        "northwind-gold-credit": None,
        "northwind-jade-credit": None,
        "northwind-onyx-credit": None,
    }
    values = {f["entity_id"]: f["value"] for f in world.facts()}
    assert values["northwind-gold-credit"]["product_url"] is None


# -- steps 5 and 6: match or mint ----------------------------------------------


def test_candidate_row_and_identity_fact(world):
    listing(world, "Blue Kettle Cafe Northwind Credit Card on Mastercard")
    result = world.discover(
        cards(
            card(
                "Blue Kettle Cafe Northwind Credit Card",
                network="mastercard",
                co_brand="Blue Kettle Cafe",
                quote="Blue Kettle Cafe Northwind Credit Card on Mastercard",
            )
        )
    )
    assert result.candidates == 1 and result.matched_existing == 0
    (row,) = world.products().values()
    assert row["id"] == "northwind-blue-kettle-cafe-credit"
    assert (row["lifecycle"], row["card_kind"], row["network"], row["co_brand"]) == (
        "candidate",
        "credit",
        "mastercard",
        "Blue Kettle Cafe",
    )
    assert row["short_name"] == "Blue Kettle Cafe Northwind Credit Card"
    (fact,) = world.facts()
    assert fact["entity_id"] == row["id"] and fact["field"] == "identity"
    assert fact["value"] == {
        "issuer_id": "northwind",
        "name": "Blue Kettle Cafe Northwind Credit Card",
        "kind": "credit",
        "network": "mastercard",
        "product_url": None,
        "network_quote": "Blue Kettle Cafe Northwind Credit Card on Mastercard",
        "network_url": LISTING,
    }
    assert fact["status"] == "staging" and fact["status_reason"] is None
    assert fact["citation_verified"] and fact["citation_page"] == 1 and fact["tier"] == 2
    assert fact["citation_quote"] == "Blue Kettle Cafe Northwind Credit Card on Mastercard"
    assert world.conflicts() == []


def test_id_collision_gets_a_suffix(world):
    world.issuer()
    # Other rows already hold the ids code would mint first.
    world.product("northwind-platinum-credit", "Something Else Entirely", lifecycle="rejected")
    world.product("northwind-platinum-credit-2", "Another Thing", network="rupay")
    listing(world, "Northwind Platinum Credit Card")
    result = world.discover(cards(card("Northwind Platinum Credit Card")))
    assert result.candidates == 1
    assert "northwind-platinum-credit-3" in world.products()


def test_exact_name_alias_or_url_match_mints_nothing(world):
    world.issuer()
    world.product("nw-plat", "Northwind Platinum Credit Card")
    world.product("nw-gold", "Northwind Aurum Credit Card", aliases=["Gold", "Northwind Gold"])
    world.product("nw-jade", "Northwind Jade Credit Card", url=f"https://{HOST}/cards/jade")
    world.product("nw-old", "Northwind Onyx Credit Card", lifecycle="rejected")
    listing(
        world,
        "PLATINUM Credit Card",
        "Gold Card",
        "The Emerald",
        "Onyx Credit Card",
        "Platinum Debit Card",
        links={"Emerald": "/cards/jade"},
    )
    result = world.discover(
        cards(
            card("PLATINUM Credit Card"),
            card("Gold Card"),
            card("The Emerald", url=f"https://{HOST}/cards/jade"),
            card("Onyx Credit Card"),  # refused before: never minted again
            card("Platinum Debit Card", "debit"),  # another kind is another card
        )
    )
    assert result.matched_existing == 4 and result.candidates == 1
    assert sorted(world.products()) == [
        "northwind-platinum-debit", "nw-gold", "nw-jade", "nw-old", "nw-plat",
    ]  # fmt: skip
    # Listed cards printed under another name get a rename fact; the rejected one nothing.
    renamed = sorted(f["entity_id"] for f in world.facts() if f["entity_id"].startswith("nw-"))
    assert renamed == ["nw-gold", "nw-jade", "nw-plat"] and result.renames == 3
    assert world.conflicts() == []


def test_matched_candidate_gains_missing_network_and_url_once(world):
    listing(world, "Northwind Platinum Credit Card")
    world.discover(cards(card("Northwind Platinum Credit Card")))
    (fact,) = world.facts()
    assert fact["status_reason"] == "network_unknown"  # the flag of a candidate with no network
    assert world.products()["northwind-platinum-credit"]["network"] is None
    # Reconcile sends the fact to review; it waits there in 'conflict'.
    world.conn.execute("UPDATE extracted_facts SET status = 'conflict'")
    world.conn.commit()

    world.next_night()
    listing(
        world,
        "Northwind Platinum Credit Card",
        "A Visa card",
        links={"Platinum": "/cards/platinum"},
    )
    result = world.discover(
        cards(
            card(
                "Northwind Platinum Credit Card",
                networks={"visa": "A Visa card"},
                url=PLATINUM_URL,
            )
        )
    )
    assert result.matched_existing == 1 and result.candidates == 0
    row = world.products()["northwind-platinum-credit"]
    assert (row["network"], row["product_url"], row["lifecycle"]) == (
        "visa",
        PLATINUM_URL,
        "candidate",
    )
    (fact,) = world.facts()  # the same name again stages no second fact
    assert fact["status_reason"] is None and fact["status"] == "conflict"
    assert fact["value"]["network"] == "visa"
    assert fact["value"]["network_quote"] == "A Visa card"


def test_near_match_is_a_candidate_flagged_as_possible_duplicate(world):
    world.issuer()
    world.product("nw-regalia", "Northwind Regalia Credit Card")
    listing(world, "Northwind Regalia Gold Credit Card", "Northwind Jade Credit Card")
    result = world.discover(
        cards(card("Northwind Regalia Gold Credit Card"), card("Northwind Jade Credit Card"))
    )
    assert result.candidates == 2 and result.possible_duplicates == 1
    facts = {f["entity_id"]: f for f in world.facts()}
    flagged = facts["northwind-regalia-gold-credit"]
    assert flagged["status"] == "conflict" and facts["northwind-jade-credit"]["status"] == "staging"
    (conflict,) = world.conflicts()
    assert conflict["fact_id"] == flagged["id"] and conflict["status"] == "open"
    assert conflict["kind"] == "needs_review"
    assert conflict["detail"] == "possible_duplicate_product: nw-regalia"


def test_siblings_on_the_same_page_are_not_flagged(world):
    world.issuer()
    world.product("nw-regalia", "Northwind Regalia Credit Card")
    listing(world, "Northwind Regalia Credit Card", "Northwind Regalia Gold Credit Card")
    result = world.discover(
        cards(card("Northwind Regalia Credit Card"), card("Northwind Regalia Gold Credit Card"))
    )
    assert (result.matched_existing, result.candidates, result.possible_duplicates) == (1, 1, 0)
    assert world.conflicts() == []


# -- step 7: not_listed ------------------------------------------------------------

BOTH = (card("Northwind Platinum Credit Card"), card("Northwind Gold Credit Card"))
ONE = cards(card("Northwind Platinum Credit Card"))


def test_not_listed_only_after_two_changed_readings(world):
    listing(world, "Northwind Platinum Credit Card", "Northwind Gold Credit Card")
    world.discover(cards(*BOTH))
    world.approve("northwind-platinum-credit")
    world.approve("northwind-gold-credit")

    world.next_night()  # first changed reading without Gold
    listing(world, "Northwind Platinum Credit Card", "Now with more rewards")
    result = world.discover(ONE)
    assert result.not_listed == 0 and world.conflicts() == []

    world.next_night()  # the page did not change: no reading, no call
    assert world.discover().calls == 0 and world.conflicts() == []

    world.next_night()  # second changed reading without Gold
    listing(world, "Northwind Platinum Credit Card", "Now with even more rewards")
    result = world.discover(ONE)
    assert result.not_listed == 1
    (conflict,) = world.conflicts()
    gold = next(f for f in world.facts() if f["entity_id"] == "northwind-gold-credit")
    assert conflict["fact_id"] == gold["id"] and conflict["detail"] == "not_listed"
    assert conflict["kind"] == "needs_review" and conflict["status"] == "open"
    # Nothing is withdrawn.
    assert gold["status"] == "published"
    assert world.products()["northwind-gold-credit"]["lifecycle"] == "listed"

    world.next_night()  # a third reading does not open a second flag
    listing(world, "Northwind Platinum Credit Card", "Rewards, rewards")
    assert world.discover(ONE).not_listed == 0
    assert len(world.conflicts()) == 1


def test_a_card_that_comes_back_is_not_flagged(world):
    listing(world, "Northwind Platinum Credit Card", "Northwind Gold Credit Card")
    world.discover(cards(*BOTH))
    world.approve("northwind-gold-credit")
    world.next_night()
    listing(world, "Northwind Platinum Credit Card")
    world.discover(ONE)
    world.next_night()
    # The model misses it this time, but the page still prints the name.
    listing(world, "Northwind Platinum Credit Card", "Back: Northwind Gold Credit Card")
    result = world.discover(ONE)
    assert result.not_listed == 0 and world.conflicts() == []


# -- step 8 and the budgets ----------------------------------------------------------


def test_unchanged_page_costs_no_call(world):
    listing(world, "Northwind Platinum Credit Card")
    assert world.discover(ONE).calls == 1
    world.next_night()
    result = world.discover()  # no reply scripted: a call would raise and count as failed
    assert (result.calls, result.pages, result.partial_reason) == (0, 0, None)
    assert world.llm.calls == []
    # Fetch stored the same text under new bytes (markup noise): still no call.
    page = html("Northwind Platinum Credit Card").replace(b"<main>", b'<main data-build="2">')
    world.serve(world.index, page)
    assert world.discover().calls == 0


def three_issuers(world):
    for n, (issuer, rank) in enumerate([("meridian", 2), ("lakeshore", 9), ("tidewater", 5)]):
        world.issuer(issuer, f"{issuer.title()} Bank", issuer.title(), (f"{issuer}.example",), rank)
        sid = world.source(f"https://{issuer}.example/cards", issuer)
        world.serve(sid, html(f"{issuer.title()} Classic Credit Card", title=f"Bank {n}"))


def test_call_cap_leaves_pages_for_the_next_night_largest_issuer_first(world):
    three_issuers(world)
    reply = [
        cards(card(f"{i} Classic Credit Card")) for i in ("Lakeshore", "Tidewater", "Meridian")
    ]
    result = world.discover(*reply[:2], discover_max_calls=2)
    assert (result.calls, result.pages, result.pending_pages) == (2, 2, 1)
    assert "DISCOVER_MAX_CALLS (2) reached" in result.partial_reason
    assert sorted(world.products()) == ["lakeshore-classic-credit", "tidewater-classic-credit"]
    # The next night reads only what was left.
    world.next_night()
    result = world.discover(reply[2], discover_max_calls=2)
    assert (result.calls, result.pages, result.partial_reason) == (1, 1, None)
    assert "meridian-classic-credit" in world.products()


def test_cost_cap_stops_starting_pages(world):
    three_issuers(world)

    def costly(call):
        world.llm.usage.add({"cost": 0.75})
        world.llm.usage.calls -= 1  # the fake counts the reply itself below
        return LLMResult(cards(), "fake/model", 0, 0)

    world.llm.responder = costly
    result = world.discover(llm_max_cost_usd=1.0)
    assert (result.calls, result.pages, result.pending_pages) == (2, 2, 1)
    assert "LLM_MAX_COST_USD (1) reached" in result.partial_reason
    assert result.model_usage.cost_usd == 1.5 and result.model_usage.calls == 2


def test_a_page_that_always_fails_does_not_keep_the_stage_from_the_others(world):
    """The largest issuer's page gets a bad reply every night, one call allowed a night."""
    three_issuers(world)
    good = {
        i: cards(card(f"{i} Classic Credit Card")) for i in ("Lakeshore", "Tidewater", "Meridian")
    }

    def reply(call):
        name = next(i for i in good if i in call.user)
        return {"nonsense": True} if name == "Lakeshore" else good[name]

    world.llm.responder = reply
    for _ in range(3):
        world.discover(discover_max_calls=1, now=at(world))
        world.next_night()
    assert sorted(world.products()) == ["meridian-classic-credit", "tidewater-classic-credit"]

    # Alone in the queue it is tried, and after three failures in a row it waits a week.
    failing = "SELECT discover_failures, discover_after FROM sources WHERE issuer_id = 'lakeshore'"
    for _ in range(2):
        assert world.discover(now=at(world)).failed_pages == 1
        world.next_night()
    [row] = world.rows(failing)
    assert row["discover_failures"] == 3 and row["discover_after"] is not None
    result = world.discover(now=at(world))
    assert (result.calls, result.held_pages, result.partial_reason) == (0, 1, None)
    # Its turn comes again, and a good reading clears the count.
    for _ in range(7):
        world.next_night()
    world.llm.responder = lambda call: good["Lakeshore"]
    assert world.discover(now=at(world)).pages == 1
    assert world.rows(failing) == [{"discover_failures": 0, "discover_after": None}]


def test_an_outage_is_not_held_against_the_page(world):
    three_issuers(world)
    world.discover(LLMError("no credit", status=402))
    assert {
        r["discover_failures"] for r in world.rows("SELECT discover_failures FROM sources")
    } == {0}


def test_cost_and_time_are_checked_between_the_parts_of_a_page(world):
    listing(world, *[f"Northwind Card {n} Credit Card" for n in range(30)])

    def costly(call):
        return cards()

    world.llm.responder, world.llm.cost = costly, 0.6
    result = world.discover(llm_max_cost_usd=1.0, max_chunk_chars=300)
    assert result.calls == 2 and (result.pages, result.pending_pages) == (0, 1)
    assert "LLM_MAX_COST_USD" in result.partial_reason
    ticks = [0.0]

    def slow(call):
        ticks[0] += 10
        return cards()

    world.llm.responder = slow
    result = world.discover(max_chunk_chars=300, clock=lambda: ticks[0], deadline=5.0)
    assert result.calls == 1 and result.pending_pages == 1
    assert "RUN_TIME_LIMIT_S" in result.partial_reason
    # The page was never marked read, so a night with room reads it whole.
    world.llm.responder, world.llm.cost = (lambda call: cards()), 0.0
    assert world.discover(max_chunk_chars=300).pages == 1


def test_a_model_that_states_no_cost_still_reaches_the_cost_cap(world):
    three_issuers(world)
    world.llm.cost = None
    result = world.discover(cards(), cards(), cards(), llm_max_cost_usd=0.03)
    assert result.calls == 2 and "LLM_MAX_COST_USD" in result.partial_reason


def test_at_the_database_ceiling_the_stage_does_nothing_and_is_partial(world):
    listing(world, "Northwind Platinum Credit Card")
    result = world.discover(database_max_mb=1)
    assert result.calls == 0 and "DATABASE_MAX_MB" in result.partial_reason
    assert world.products() == {}


def test_columns_this_code_does_not_know_are_ignored(world):
    """After `make rollback` the older scraper runs on the newer schema (H1)."""
    listing(world, "Northwind Platinum Credit Card")
    for table in ("sources", "raw_documents", "issuers", "card_products", "extracted_facts"):
        world.conn.execute(f"ALTER TABLE {table} ADD COLUMN added_later text")
    world.conn.commit()
    result = world.discover(cards(card("Northwind Platinum Credit Card")))
    assert (result.pages, result.candidates, result.failed_pages) == (1, 1, 0)


def test_model_failure_leaves_the_page_pending_and_does_not_raise(world):
    three_issuers(world)
    result = world.discover(
        cards(card("Lakeshore Classic Credit Card")),
        LLMError("no credit", status=402),  # every request would fail: stop
    )
    assert (result.pages, result.failed_pages, result.pending_pages) == (1, 1, 1)
    assert "stopped: LLMError: no credit" in result.partial_reason
    assert sorted(world.products()) == ["lakeshore-classic-credit"]
    # A malformed reply fails that page only.
    world.next_night()
    result = world.discover({"nonsense": True}, cards(card("Meridian Classic Credit Card")))
    assert (result.pages, result.failed_pages, result.pending_pages) == (1, 1, 0)
    assert "meridian-classic-credit" in world.products()
    unread = world.rows("SELECT issuer_id FROM sources WHERE discovered_text_sha256 IS NULL")
    assert [r["issuer_id"] for r in unread] == ["tidewater"]


def test_script_shell_and_inactive_listing_pages_are_not_read(world):
    three_issuers(world)
    world.conn.execute(
        "UPDATE sources SET fetch_state = 'needs_render' WHERE issuer_id = 'meridian'"
    )
    world.conn.execute("UPDATE sources SET active = false WHERE issuer_id = 'tidewater'")
    world.conn.commit()
    result = world.discover(cards())
    assert (result.calls, result.pages, result.partial_reason) == (1, 1, None)


# -- part 2: cards' own pages, without a model -------------------------------------------


def card_with_page(world, *lines, links=None, approve=True):
    """A card whose own page (an anchor of the listing) prints `lines`: a listed one, or
    a candidate when not `approve`."""
    listing(
        world,
        "Northwind Platinum Credit Card",
        "Issued on Visa",
        links={"Platinum": "/cards/platinum"},
    )
    result = world.discover(
        cards(
            card(
                "Northwind Platinum Credit Card",
                networks={"visa": "Issued on Visa"},
                url=PLATINUM_URL,
            )
        )
    )
    # The night the card is found, before anybody confirmed it (P63).
    assert result.sources_added == 1
    if approve:
        world.approve("northwind-platinum-credit")
    (src,) = world.rows("SELECT * FROM sources WHERE role = 'product'")
    assert (src["url"], src["origin"], src["tier"], src["cadence"]) == (
        PLATINUM_URL, "discovered", 2, "monthly",
    )  # fmt: skip
    assert src["card_product_id"] == "northwind-platinum-credit" and src["discovered_from"] is None
    world.serve(src["id"], html(*lines, links=links, title="Platinum"))
    return src["id"]


def test_links_are_harvested_by_keyword_from_the_cards_own_page(world):
    page = card_with_page(
        world,
        "Northwind Platinum Credit Card",
        links={
            "Most Important Terms and Conditions": "/docs/platinum-mitc.pdf",
            "Fees and charges": "/cards/platinum/fees",
            "Download": "/docs/key-fact-statement.pdf",
            "Lounge list": "https://elsewhere.test/lounges.pdf",  # not the issuer's host
            "Apply now": "/apply",  # no keyword
            "Listing": LISTING,  # a source already
        },
    )
    result = world.discover()
    assert result.sources_added == 3 and result.calls == 0
    found = world.rows("SELECT * FROM sources WHERE discovered_from IS NOT NULL ORDER BY url")
    assert [(s["url"], s["tier"], s["source_type"], s["format"]) for s in found] == [
        (f"https://{HOST}/cards/platinum/fees", 2, "issuer_page", "html"),
        (f"https://{HOST}/docs/key-fact-statement.pdf", 1, "issuer_document", "pdf"),
        (f"https://{HOST}/docs/platinum-mitc.pdf", 1, "issuer_document", "pdf"),
    ]
    for s in found:
        assert (s["origin"], s["role"], s["cadence"]) == ("discovered", "document", "monthly")
        assert s["discovered_from"] == page and s["card_product_id"] == "northwind-platinum-credit"
        assert s["issuer_id"] == "northwind" and s["active"]
    # The same page again adds nothing.
    assert world.discover().sources_added == 0


def test_harvest_stops_at_the_cap_and_never_duplicates_a_shared_document(world):
    links = {f"Terms {n}": f"/docs/terms-{n}.pdf" for n in range(20)}
    card_with_page(world, "Northwind Platinum Credit Card", links=links)
    result = world.discover()
    # The card's own page is one of its 6 discovered sources.
    assert result.sources_added == 5
    n = world.rows(
        "SELECT count(*) AS n FROM sources WHERE card_product_id = %s AND origin = 'discovered'",
        ("northwind-platinum-credit",),
    )[0]["n"]
    assert n == 6

    # A second card whose page links the same documents: they stay one source each.
    world.product("nw-gold", "Northwind Gold Credit Card")
    gold = world.source(
        f"https://{HOST}/cards/gold", role="product", card="nw-gold", origin="discovered"
    )
    shared_links = {"Terms 0": "/docs/terms-0.pdf", "Gold fees": "/docs/gold-fees.pdf"}
    world.serve(gold, html("Gold", links=shared_links))
    assert world.discover(discover_max_sources_per_product=3).sources_added == 1
    shared = world.rows(
        "SELECT card_product_id FROM sources WHERE url = %s", (f"https://{HOST}/docs/terms-0.pdf",)
    )
    assert [r["card_product_id"] for r in shared] == ["northwind-platinum-credit"]


def test_candidate_network_is_filled_only_when_its_page_names_exactly_one(world):
    listing(
        world,
        "Northwind Platinum Credit Card",
        "Northwind Gold Credit Card",
        "Northwind Jade Credit Card",
        links={"Platinum": "/cards/platinum", "Gold": "/cards/gold", "Jade": "/cards/jade"},
    )
    names = ("Platinum", "Gold", "Jade")
    result = world.discover(
        cards(
            *(
                card(f"Northwind {n} Credit Card", url=f"https://{HOST}/cards/{n.lower()}")
                for n in names
            )
        )
    )
    # A candidate with no network gets its own page fetched, so the network can be read.
    assert result.candidates == 3 and result.sources_added == 3
    pages = {
        s["card_product_id"]: s["id"]
        for s in world.rows("SELECT * FROM sources WHERE role = 'product'")
    }
    world.serve(
        pages["northwind-platinum-credit"], html("This card is issued on RuPay.", title="Platinum")
    )
    world.serve(
        pages["northwind-gold-credit"],
        html("Accepted at all Visa and RuPay merchants.", title="Gold"),
    )
    world.serve(pages["northwind-jade-credit"], html("Great rewards.", title="Jade"))
    result = world.discover()
    assert result.networks_filled == 1 and result.calls == 0
    networks = {i: p["network"] for i, p in world.products().items()}
    assert networks == {
        "northwind-platinum-credit": "rupay",
        "northwind-gold-credit": None,
        "northwind-jade-credit": None,
    }
    reasons = {f["entity_id"]: f["status_reason"] for f in world.facts()}
    assert reasons["northwind-platinum-credit"] is None
    assert reasons["northwind-gold-credit"] == "network_unknown"


def text_of(world, source_id):
    return world.rows(
        "SELECT 1 FROM raw_document_pages rp JOIN sources s ON s.last_sha256 = rp.document_sha256"
        " WHERE s.id = %s AND rp.text ~ '[^[:space:]]'",
        (source_id,),
    )


FEES_URL = f"https://{HOST}/cards/platinum/fees"


def test_a_candidates_page_and_documents_are_read_before_anyone_confirms_it(world):
    """P63: found, then its own page, then the documents linked there; no model call."""
    page = card_with_page(
        world,
        "Northwind Platinum Credit Card",
        links={"Fees and charges": "/cards/platinum/fees"},
        approve=False,
    )
    result = world.discover()
    assert (result.sources_added, result.calls) == (1, 0) and text_of(world, page)
    (doc,) = world.rows("SELECT * FROM sources WHERE role = 'document'")
    assert (doc["url"], doc["card_product_id"]) == (FEES_URL, "northwind-platinum-credit")
    world.serve(doc["id"], html("Annual fee Rs 499", title="Fees"))
    assert not text_of(world, doc["id"])
    assert world.discover().calls == 0 and text_of(world, doc["id"])
    assert world.products()["northwind-platinum-credit"]["lifecycle"] == "candidate"


def test_an_unreadable_document_of_a_candidate_stays_without_text(world):
    card_with_page(world, "Platinum", links={"Fees": "/docs/fees.pdf"}, approve=False)
    world.discover()
    (doc,) = world.rows("SELECT id FROM sources WHERE role = 'document'")
    world.serve(doc["id"], b"%PDF-1.4 broken")
    result = world.discover()
    assert result.failed_pages == 0 and not text_of(world, doc["id"])


def test_a_shared_document_goes_to_the_card_that_is_listed(world):
    card_with_page(world, "Platinum", links={"Fees": "/cards/platinum/fees"}, approve=False)
    world.discover()

    def owner():
        return world.rows(
            "SELECT card_product_id, active FROM sources WHERE url = %s", (FEES_URL,)
        )[0]

    # Another candidate that links it leaves it alone; once listed, that card has it.
    world.product("nw-gold", "Northwind Gold Credit Card", lifecycle="candidate")
    gold = world.source(
        f"https://{HOST}/cards/gold", role="product", card="nw-gold", origin="discovered"
    )
    world.serve(gold, html("Gold", links={"Fees": "/cards/platinum/fees"}))
    assert world.discover().sources_added == 0
    assert owner()["card_product_id"] == "northwind-platinum-credit"
    world.reject("northwind-platinum-credit")
    world.discover()
    assert owner() == {"card_product_id": "northwind-platinum-credit", "active": False}
    world.conn.execute("UPDATE card_products SET lifecycle = 'listed' WHERE id = 'nw-gold'")
    world.conn.commit()
    assert world.discover().sources_added == 1
    assert owner() == {"card_product_id": "nw-gold", "active": True}
    assert world.discover().sources_added == 0


def test_nothing_of_a_rejected_card_is_fetched_any_more(world):
    card_with_page(world, "Platinum", links={"Fees": "/cards/platinum/fees"}, approve=False)
    world.discover()
    active = "SELECT role FROM sources WHERE active AND role <> 'index' ORDER BY role"
    assert [r["role"] for r in world.rows(active)] == ["document", "product"]
    world.reject("northwind-platinum-credit")
    world.discover()
    assert world.rows(active) == []
    world.undo_reject("northwind-platinum-credit")
    world.discover()
    assert [r["role"] for r in world.rows(active)] == ["document", "product"]


def test_a_product_url_no_stored_page_backs_never_becomes_a_source(world):
    world.issuer()
    # Typed into the row by something other than discover, with no cited page behind it.
    world.product("nw-plat", "Northwind Platinum Credit Card", url=f"https://{HOST}/cards/platinum")
    world.product("nw-gold", "Northwind Gold Credit Card", url="https://elsewhere.test/gold")
    result = world.discover()
    assert result.sources_added == 0 and world.rows("SELECT 1 FROM sources") == []


# -- property: every discovered URL is an anchor of a stored issuer page -----------------

WORDS = ["Platinum", "Gold", "Jade", "Onyx", "Opal", "Regal", "Travel", "Cashback", "Prime", "Zen"]
HOSTS = [HOST, f"www.{HOST}", "elsewhere.test", f"{HOST}.evil.test", f"cdn.{HOST}"]
PATHS = ["cards/{w}", "docs/{w}-mitc.pdf", "docs/{w}-terms", "apply/{w}", "docs/fees-{w}.pdf"]


def test_no_discovered_source_url_that_is_not_an_issuer_page_anchor(world):
    rng = random.Random(20261225)
    world.issuer()
    world.index = world.source(LISTING)
    for rnd in range(4):
        names = rng.sample(WORDS, 5)
        links = {
            f"{w} {k}": (
                f"https://{rng.choice(HOSTS)}/{rng.choice(PATHS).format(w=w.lower())}?r={rnd}{k}"
            )
            for w in names
            for k in range(3)
        }
        world.next_night()
        world.serve(world.index, html(*(f"Northwind {w} Credit Card" for w in names), links=links))
        # A hostile model: URLs from the page, from other hosts, and invented ones.
        own = [u for u in links.values() if u.split("/")[2] in (HOST, f"www.{HOST}")]
        choices = [*links.values(), *own, *own, f"https://{HOST}/invented/x", "https://evil.test/x"]
        world.discover(
            cards(*(card(f"Northwind {w} Credit Card", url=rng.choice(choices)) for w in names))
        )
        for card_id in world.products():
            world.approve(card_id)
        world.discover()
        unfetched = world.rows(
            "SELECT id FROM sources WHERE role = 'product' AND last_sha256 IS NULL"
        )
        for src in unfetched:
            extra = {
                f"{w} terms {k}": f"https://{rng.choice(HOSTS)}/docs/{w.lower()}-terms-{k}.pdf"
                for w in rng.sample(WORDS, 3)
                for k in range(2)
            }
            world.serve(src["id"], html("Card details", links=extra))
        world.discover()

    allowed: set[str] = set()
    for doc in world.rows(
        "SELECT d.content, d.content_type, s.url FROM source_fetches f"
        " JOIN raw_documents d ON d.sha256 = f.document_sha256 JOIN sources s ON s.id = f.source_id"
    ):
        anchors = parse_anchors(bytes(doc["content"]), doc["content_type"], doc["url"], [HOST])
        allowed |= {a.url for a in anchors}
    discovered = world.rows("SELECT url FROM sources WHERE origin = 'discovered'")
    assert len(discovered) >= 5
    for src in discovered:
        assert src["url"] in allowed
        assert src["url"].split("/")[2] in (HOST, f"www.{HOST}")
    urls = [p["product_url"] for p in world.products().values()]
    assert all(u is None or u in allowed for u in urls)
