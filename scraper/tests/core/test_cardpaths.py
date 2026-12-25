"""Which sitemap URLs look like one card's own page. Banks and cards are invented."""

from __future__ import annotations

import pytest

from scraper.core.cardpaths import (
    SiteRules,
    card_page,
    card_pages,
    https,
    on_site,
    slug_words,
    url_key,
)

BANK = "https://www.northwind.example"


@pytest.mark.parametrize(
    ("path", "kind"),
    [
        ("/credit-cards/aurora-credit-card", "credit"),
        ("/cards/debit-card/aurora", "debit"),
        ("/personal/cards/credit-cards/aurora-plus-credit-card.html", "credit"),
        ("/en/personal/retail-cards/aurora.aspx", None),
        ("/personal/cards/aurora-debit-card", "debit"),
        ("/aurora-credit-card", "credit"),
        ("/credit-card/AuroraPrivateCreditCard", "credit"),
        ("/credit-cards/products/aurora", "credit"),
        # The page's own words win over its section's.
        ("/credit-cards/aurora-debit-card", "debit"),
    ],
)
def test_a_cards_own_page_is_kept_with_the_kind_its_path_says(path, kind):
    page = card_page(BANK + path)
    assert page is not None and page.kind == kind


@pytest.mark.parametrize(
    "path",
    [
        "/",
        "/about-us",
        "/credit-cards",
        "/credit-cards/",
        "/personal/cards/debit-cards",
        "/credit-cards/travel-credit-cards",  # a section of its own
        "/credit-cards/fees-and-charges",
        "/credit-cards/block-credit-card",
        "/credit-cards/credit-card-for-students",
        "/credit-cards/add-on-card",
        "/credit-cards/terms.pdf",
        "/credit-cards/offers/aurora-credit-card",
        "/blog/aurora-credit-card",
        "/blogs/credit-cards/aurora",
        "/loans/credit-cards/aurora",
        "/credit-cards/aurora-gift-card",
        "/cards/prepaid-cards/aurora",
        "/cards/forex-card/aurora",
        "/hi/credit-cards/aurora-credit-card",
        "/credit-cards/aurora-credit-card?utm_source=x",
        "/credit-cards/how-to-apply-for-an-aurora-credit-card",
        "/credit-cards/" + "aurora-" * 100 + "credit-card",
    ],
)
def test_other_pages_are_not(path):
    assert card_page(BANK + path) is None


def test_a_banks_own_rules_add_and_take_away():
    rules = SiteRules.of(
        {
            "include": [{"path": "/plastic/*/show", "kind": "credit"}],
            "exclude": ["/credit-cards/tcs-*", "/index.php/**"],
        }
    )
    assert card_page(f"{BANK}/plastic/aurora/show") is None
    assert card_page(f"{BANK}/Plastic/Aurora/show", rules).kind == "credit"
    assert card_page(f"{BANK}/plastic/a/b/show", rules) is None  # * is one segment
    assert card_page(f"{BANK}/credit-cards/tcs-aurora-credit-card") is not None
    assert card_page(f"{BANK}/credit-cards/tcs-aurora-credit-card", rules) is None
    assert card_page(f"{BANK}/index.php/credit-cards/aurora", rules) is None
    assert SiteRules.of(None) == SiteRules() and SiteRules.of({"off": "why"}).off


def test_one_page_per_card_whatever_the_order():
    urls = [
        f"{BANK}/nri/personal/credit-cards/aurora-credit-card",
        f"{BANK}/credit-cards/aurora-credit-card",
        f"{BANK}/debit-cards/aurora-debit-card",
        f"{BANK}/credit-cards/skyline-credit-card",
    ]
    want = {urls[1], urls[2], urls[3]}
    assert {p.url for p in card_pages(urls)} == want
    assert {p.url for p in card_pages(reversed(urls))} == want


def test_a_one_word_card_under_a_partners_segment_is_told_by_both():
    one = f"{BANK}/credit-cards/skyline-air/platinum-credit-card"
    two = f"{BANK}/credit-cards/tripbazaar/platinum-credit-card"
    assert slug_words(one) == ["skyline", "air", "platinum"]
    assert slug_words(f"{BANK}/credit-cards/platinum-credit-card") == ["platinum"]
    assert len(card_pages([one, two])) == 2


def test_url_key_and_https():
    assert (
        url_key("http://northwind.example/Cards/Aurora.html")
        == url_key(f"{BANK}/cards/aurora/")
        == "northwind.example/cards/aurora"
    )
    assert https("http://northwind.example/a") == "https://northwind.example/a"
    assert https("http://northwind.example:8080/a") == "http://northwind.example:8080/a"


@pytest.mark.parametrize(
    ("url", "ok"),
    [
        (f"{BANK}/a", True),
        ("https://northwind.example/a", True),
        ("https://cards.northwind.example/a", False),
        ("https://northwind.example.evil.example/a", False),
        ("https://user@northwind.example/a", False),
        ("https://northwind.example:8443/a", False),
        ("https://northwind.example:bad/a", False),
        ("ftp://northwind.example/a", False),
        ("javascript:alert(1)", False),
        ("/cards/aurora", False),
    ],
)
def test_only_the_issuers_own_hosts(url, ok):
    assert on_site(url, ["northwind.example"], BANK) is ok
