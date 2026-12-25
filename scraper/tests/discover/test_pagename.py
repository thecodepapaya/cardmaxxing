"""A card's name read from its own page. Banks and cards are invented."""

from __future__ import annotations

import pytest

from scraper.discover.pagename import CHECK_CATEGORY, CHECK_NAME, read_name
from scraper.extract.text import extract_pages

BANK = "https://northwind.example"
FILLER = "<p>Apply online in a few minutes and enjoy benefits all year round.</p>" * 6


def read(path, h1="", title="", body="", kind="credit", head=""):
    content = (
        f"<html><head><title>{title}</title>{head}</head><body><main>"
        f"{f'<h1>{h1}</h1>' if h1 else ''}<p>{body}</p>{FILLER}</main></body></html>"
    ).encode()
    return read_name(
        BANK + path,
        content,
        extract_pages(content, "text/html", "html"),
        kind=kind,
        issuer_names=("Northwind Bank", "Northwind"),
    )


@pytest.mark.parametrize(
    ("path", "h1", "name"),
    [
        ("/credit-cards/aurora-gold-credit-card", "Aurora Gold Credit Card", "Aurora Gold Credit Card"),
        ("/credit-cards/aurora-gold", "Northwind Bank Aurora Gold Credit Card", "Northwind Bank Aurora Gold Credit Card"),
        ("/credit-cards/aurora-plus-credit-card", "Aurora+ Credit Card", "Aurora+ Credit Card"),
        ("/credit-cards/super-elite-credit-card", "SuperElite Credit Card", "SuperElite Credit Card"),
        ("/credit-cards/aurora-credit-card", "Apply for the Aurora Credit Card", "Aurora Credit Card"),
        ("/credit-cards/aurora-credit-card", "Aurora Credit Card: Fees &amp; Benefits", "Aurora Credit Card"),
    ],
)  # fmt: skip
def test_the_heading_that_says_what_the_address_says_is_the_name(path, h1, name):
    page = read(path, h1)
    assert (page.name, page.kind, page.check) == (name, "credit", None)
    assert name in page.quote  # literally on the page


def test_the_title_counts_when_the_page_prints_the_name():
    title = "Aurora Gold Credit Card | Northwind Bank"
    page = read(
        "/credit-cards/aurora-gold-credit-card",
        h1="Shine brighter",
        title=title,
        body="The Aurora Gold Credit Card gives four lounge visits a year.",
    )
    assert page.name == "Aurora Gold Credit Card" and page.quote.startswith("The Aurora Gold")
    # Only in the title, which is no text of the page: nothing to quote, so no name.
    assert read("/credit-cards/aurora-gold-credit-card", h1="Shine", title=title) is None


def test_a_heading_that_says_something_else_goes_to_the_owner_as_printed():
    page = read("/credit-cards/aurora-credit-card", "Aurora Horizon Credit Card")
    assert (page.name, page.check) == ("Aurora Horizon Credit Card", CHECK_NAME)


def test_a_name_that_may_be_a_kind_of_card_goes_to_the_owner():
    assert read("/credit-cards/travel-credit-card", "Travel Credit Card").check == CHECK_CATEGORY
    # Several cards: no card's page at all.
    assert read("/credit-cards/travel-credit-card", "Travel Credit Cards") is None


@pytest.mark.parametrize(
    ("path", "h1", "kind"),
    [
        ("/credit-cards/aurora-credit-card", "404: Aurora Credit Card not found", "credit"),
        ("/credit-cards/aurora-credit-card", "Welcome to Northwind Bank", "credit"),
        ("/credit-cards/aurora-credit-card", "Aurora Debit Card", "credit"),  # they disagree
        ("/cards/aurora", "Aurora", None),  # nothing says credit or debit
    ],
)
def test_pages_that_name_no_card(path, h1, kind):
    assert read(path, h1, kind=kind) is None


def test_the_page_says_the_kind_when_the_path_does_not():
    assert read("/cards/aurora", "Aurora Debit Card", kind=None).kind == "debit"


def test_json_ld_and_broken_json():
    head = (
        '<script type="application/ld+json">{broken</script>'
        '<script type="application/ld+json">'
        '{"@graph": [{"@type": "Product", "name": "Aurora Gold Credit Card"}]}</script>'
    )
    page = read(
        "/credit-cards/aurora-gold-credit-card",
        h1="Shine",
        head=head,
        body="Get the Aurora Gold Credit Card today.",
    )
    assert page.name == "Aurora Gold Credit Card"
