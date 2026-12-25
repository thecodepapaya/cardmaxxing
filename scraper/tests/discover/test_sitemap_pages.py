"""Discover on the pages fetch found in a bank's sitemap (server-interfaces.md 4.4):
no model, stable ids, one card once. Banks and cards are invented."""

from __future__ import annotations

import psycopg
import pytest

from scraper.core.fakes import FakeLLMClient
from tests.discover.conftest import HOST, LISTING, card, cards, html

pytestmark = pytest.mark.db

SITEMAP = f"https://{HOST}/sitemap.xml"


def sitemap_page(world, path: str, *lines: str, title: str, issuer="northwind", host=HOST) -> int:
    """A page the walk registered and the next night's fetch stored."""
    sid = world.conn.execute(
        "INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id, role, origin,"
        " sitemap_url) VALUES (%s, 2, 'issuer_page', 'html', 'monthly', %s, 'sitemap',"
        " 'discovered', %s) RETURNING id",
        (f"https://{host}{path}", issuer, f"https://{host}/sitemap.xml"),
    ).fetchone()["id"]
    world.conn.commit()
    world.serve(sid, html(*lines, title=title))
    return sid


def aurora(world, **kw) -> int:
    return sitemap_page(
        world, "/credit-cards/aurora-credit-card", title="Northwind Aurora Credit Card", **kw
    )


def snapshot(world) -> dict:
    tables = {
        "card_products": "id",
        "extracted_facts": "id",
        "conflicts": "id",
        "sources": "id",
    }
    return {t: world.rows(f"SELECT * FROM {t} ORDER BY {k}") for t, k in tables.items()}


def source(world, sid: int) -> dict:
    return world.rows("SELECT * FROM sources WHERE id = %s", (sid,))[0]


def test_a_sitemap_page_is_a_candidate_named_by_the_page_without_the_model(world):
    world.issuer()
    sid = aurora(world)
    result = world.discover()
    assert (result.calls, result.candidates, result.sitemap_candidates) == (0, 1, 1)
    (product,) = world.products().values()
    assert product["id"] == "northwind-aurora-credit"
    assert (product["name"], product["lifecycle"], product["network"]) == (
        "Northwind Aurora Credit Card", "candidate", None,
    )  # fmt: skip
    (fact,) = world.facts()
    assert fact["value"] == {
        "issuer_id": "northwind",
        "name": "Northwind Aurora Credit Card",
        "kind": "credit",
        "network": None,
        "product_url": f"https://{HOST}/credit-cards/aurora-credit-card",
        "sitemap_url": SITEMAP,
    }
    assert fact["citation_quote"] == "Northwind Aurora Credit Card" and fact["source_id"] == sid
    assert (fact["status"], fact["tier"]) == ("staging", 2)
    s = source(world, sid)
    assert (s["role"], s["card_product_id"], s["sitemap_url"]) == (
        "product",
        product["id"],
        SITEMAP,
    )


def test_a_second_run_changes_nothing(world):
    world.issuer()
    aurora(world)
    sitemap_page(world, "/credit-cards/travel-credit-card", title="Travel Credit Cards")
    world.discover()
    world.discover()
    before = snapshot(world)
    world.next_night()
    result = world.discover()
    assert (result.candidates, result.sitemap_pages) == (0, 0)
    assert snapshot(world) == before


def test_the_network_is_read_by_the_rules_every_page_has(world):
    world.issuer()
    aurora_page = aurora(world, *())
    world.serve(
        aurora_page, html("This card is issued on RuPay.", title="Northwind Aurora Credit Card")
    )
    result = world.discover()
    assert result.networks_filled == 1
    assert world.products()["northwind-aurora-credit"]["network"] == "rupay"
    assert world.facts()[0]["value"]["sitemap_url"] == SITEMAP


def test_listing_page_first_then_sitemap_is_one_card(world):
    world.issuer()
    world.serve(
        world.source(LISTING),
        html("Northwind Aurora Credit Card", links={"Aurora": "/credit-cards/aurora-credit-card"}),
    )
    world.discover(
        cards(card("Northwind Aurora Credit Card", url=f"https://{HOST}/credit-cards/aurora-credit-card"))
    )  # fmt: skip
    world.conn.execute("DELETE FROM sources WHERE role = 'product'")
    world.conn.commit()
    # The same page, spelled as the sitemap spells it.
    sid = sitemap_page(
        world, "/credit-cards/aurora-credit-card/", title="Northwind Aurora Credit Card"
    )
    result = world.discover()
    assert (result.candidates, result.sitemap_matched) == (0, 1)
    assert list(world.products()) == ["northwind-aurora-credit"]
    assert source(world, sid)["card_product_id"] == "northwind-aurora-credit"
    assert "sitemap_url" not in world.facts()[0]["value"]


def test_a_listed_card_without_a_page_gains_it_by_name(world):
    world.issuer()
    world.product("nw-aurora", "Aurora")
    sid = aurora(world)
    result = world.discover()
    assert (result.candidates, result.sitemap_matched) == (0, 1)
    assert source(world, sid)["card_product_id"] == "nw-aurora"
    assert list(world.products()) == ["nw-aurora"] and world.facts() == []


def test_sitemap_first_then_listing_page_is_one_card_known_from_both(world):
    world.issuer()
    aurora(world)
    world.discover()
    world.next_night()
    world.serve(world.source(LISTING), html("Northwind Aurora Credit Card"))
    result = world.discover(cards(card("Northwind Aurora Credit Card")))
    assert (result.candidates, result.matched_existing) == (0, 1)
    assert list(world.products()) == ["northwind-aurora-credit"]
    (fact,) = world.facts()
    assert (fact["value"]["sitemap_url"], fact["value"]["listing_url"]) == (SITEMAP, LISTING)


def test_an_unsettled_name_is_marked_and_the_listing_page_settles_it(world):
    world.issuer()
    sitemap_page(
        world, "/credit-cards/aurora-credit-card", title="Get Aurora Horizon Credit Card today"
    )
    result = world.discover()
    assert (result.sitemap_candidates, result.sitemap_unclear) == (1, 1)
    (product,) = world.products().values()
    # The id comes from the address, which does not change; the name is the page's own.
    assert product["id"] == "northwind-aurora-credit"
    assert product["name"] == "Get Aurora Horizon Credit Card today"
    assert world.facts()[0]["value"]["name_check"] == "name"

    world.next_night()
    url = product["product_url"]
    world.serve(
        world.source(LISTING),
        html("Northwind Aurora Horizon", links={"Aurora": "/credit-cards/aurora-credit-card"}),
    )
    world.discover(cards(card("Northwind Aurora Horizon", url=url)))
    (product,) = world.products().values()
    assert (product["id"], product["name"]) == (
        "northwind-aurora-credit",
        "Northwind Aurora Horizon",
    )
    (fact,) = world.facts()
    assert fact["value"]["name"] == "Northwind Aurora Horizon"
    assert "name_check" not in fact["value"] and fact["value"]["listing_url"] == LISTING
    assert fact["citation_quote"] == "Northwind Aurora Horizon"


def test_a_kind_of_card_is_marked_for_the_owner(world):
    world.issuer()
    sitemap_page(world, "/credit-cards/travel-credit-card", title="Travel Credit Card")
    assert world.discover().sitemap_unclear == 1
    assert world.facts()[0]["value"]["name_check"] == "category"


def test_a_rejected_card_stays_rejected(world):
    world.issuer()
    first = aurora(world)
    world.discover()
    world.conn.execute("UPDATE card_products SET lifecycle = 'rejected'")
    world.conn.execute(
        "UPDATE extracted_facts SET status = 'rejected', review_decision = 'rejected',"
        " reviewed_at = now()"
    )
    world.conn.commit()
    world.next_night()
    # Under the same address in another spelling, and by name under another address.
    again = sitemap_page(
        world, "/credit-cards/aurora-credit-card.html", title="Northwind Aurora Credit Card"
    )
    other = sitemap_page(
        world, "/cards/aurora-credit-card", "New.", title="Northwind Aurora Credit Card"
    )
    result = world.discover()
    assert result.candidates == 0 and result.networks_filled == 0
    assert not source(world, first)["active"]  # nobody waits for it any more
    assert [p["lifecycle"] for p in world.products().values()] == ["rejected"]
    assert not source(world, again)["active"] and not source(world, other)["active"]


def test_a_rejection_taken_back_has_the_page_read_again_and_mints_nothing(world):
    world.issuer()
    sid = aurora(world)
    world.discover()
    world.reject("northwind-aurora-credit")
    world.next_night()
    world.discover()
    assert not source(world, sid)["active"]
    world.undo_reject("northwind-aurora-credit")
    world.next_night()
    # The same card under a second address, and its own page changed.
    sitemap_page(world, "/cards/aurora-credit-card", "New.", title="Northwind Aurora Credit Card")
    world.serve(sid, html("Now better", title="Northwind Aurora Credit Card"))
    assert world.discover().candidates == 0
    assert source(world, sid)["active"]
    assert [p["lifecycle"] for p in world.products().values()] == ["candidate"]
    (fact,) = world.facts()
    assert (fact["status"], fact["review_decision"]) == ("staging", None)


def test_pages_that_are_no_card_are_looked_at_twice_at_most(world):
    world.issuer()
    sid = sitemap_page(world, "/credit-cards/aurora-credit-card", title="Our new site is coming")
    assert world.discover().sitemap_not_cards == 1
    assert source(world, sid)["active"]
    assert world.discover().sitemap_pages == 0  # the same text is not read again
    world.next_night()
    world.serve(sid, html("Something else.", title="Our new site is still coming"))
    assert world.discover().sitemap_not_cards == 1
    assert not source(world, sid)["active"]
    assert world.products() == {}


def test_a_page_that_shows_another_pages_text_is_set_aside(world):
    world.issuer()
    first = aurora(world)
    twin = sitemap_page(
        world, "/credit-cards/skyline-credit-card", title="Northwind Aurora Credit Card"
    )
    result = world.discover()
    assert (result.candidates, result.sitemap_not_cards) == (1, 1)
    assert source(world, first)["role"] == "product" and not source(world, twin)["active"]


def test_siblings_with_their_own_pages_are_not_called_duplicates(world):
    world.issuer()
    aurora(world)
    sitemap_page(
        world, "/credit-cards/aurora-plus-credit-card", title="Northwind Aurora Plus Credit Card"
    )
    result = world.discover()
    assert (result.candidates, result.possible_duplicates) == (2, 0)
    # A card with no page of its own may be this one under an older name.
    world.product("nw-zephyr", "Zephyr Credit Card")
    sitemap_page(
        world, "/credit-cards/zephyr-prime-credit-card", title="Northwind Zephyr Prime Credit Card"
    )
    assert world.discover().possible_duplicates == 1
    assert world.conflicts()[0]["detail"] == "possible_duplicate_product: nw-zephyr"


def test_a_network_in_the_name_is_no_other_card(world):
    """P45: a card on several networks is one row per network, whatever each page calls it."""
    world.issuer()
    page = f"https://{HOST}/credit-cards/aurora"
    world.product("northwind-aurora-credit", "Aurora Credit Card", network="visa", url=page)
    world.product("northwind-aurora-credit-rupay", "Aurora Credit Card", network="rupay")
    world.product("nw-zephyr", "Zephyr", network="rupay", lifecycle="rejected")
    for name in ("aurora", "zephyr"):
        sitemap_page(
            world,
            f"/credit-cards/{name}-rupay-credit-card",
            title=f"Northwind {name.title()} RuPay Credit Card",
        )
    result = world.discover()
    assert result.candidates == 0 and len(world.products()) == 3
    # A name that states no network may be any of the family's: the owner says.
    world.product(
        "nw-lumen", "RuPay Lumen Credit Card", network="rupay", url=f"https://{HOST}/lumen"
    )
    sitemap_page(world, "/credit-cards/lumen-credit-card", title="Northwind Lumen Credit Card")
    assert world.discover().possible_duplicates == 1
    assert world.conflicts()[-1]["detail"] == "possible_duplicate_product: nw-lumen"
    # A network nobody has yet is a card of its own.
    sitemap_page(
        world,
        "/credit-cards/aurora-diners-credit-card",
        title="Northwind Aurora Diners Credit Card",
    )
    result = world.discover()
    assert (result.candidates, result.possible_duplicates) == (1, 0)


def test_one_odd_page_does_not_keep_the_others_from_being_read(world, monkeypatch):
    from scraper.discover import stage

    world.issuer()
    odd = sitemap_page(
        world, "/credit-cards/zephyr-credit-card", title="Northwind Zephyr Credit Card"
    )
    aurora(world)
    real = stage.read_name

    def read_name(url, *args, **kw):
        if "zephyr" in url:
            raise RecursionError("odd page")
        return real(url, *args, **kw)

    monkeypatch.setattr(stage, "read_name", read_name)
    assert world.discover().sitemap_candidates == 1
    assert source(world, odd)["discover_failures"] == 1
    world.discover()
    assert not source(world, odd)["active"]


def test_the_banks_rules_are_asked_again_when_the_page_is_read(world):
    world.issuer()
    world.conn.execute(
        "INSERT INTO issuer_sitemaps (issuer_id, rules) VALUES ('northwind', %s)",
        (psycopg.types.json.Jsonb({"exclude": ["/credit-cards/aurora-*"]}),),
    )
    world.conn.commit()
    sid = aurora(world)
    assert world.discover().candidates == 0
    assert not source(world, sid)["active"]


def test_sitemap_pages_are_never_extracted(world):
    from scraper.extract import pending_documents
    from scraper.extract.state import RequeueError, requeue

    world.issuer()
    sid = sitemap_page(world, "/credit-cards/aurora-credit-card", title="Soon")
    assert pending_documents(world.conn) == []
    with pytest.raises(RequeueError, match="sitemap"):
        requeue(world.conn, [sid])
    assert isinstance(world.llm, FakeLLMClient) and not world.llm.calls
