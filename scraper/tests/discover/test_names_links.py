"""Names, ids and anchors: the parts of discover that need no database."""

from __future__ import annotations

from scraper.discover.links import (
    Anchor,
    clean_url,
    host_allowed,
    is_pdf,
    keyword_of,
    parse_anchors,
)
from scraper.discover.names import (
    mint_id,
    name_key,
    near_match,
    networks_named,
    short_name,
)

ISSUER = ("Northwind Bank", "Northwind")


def test_name_key_drops_issuer_and_generic_words():
    assert name_key("Northwind Bank Platinum Credit Card", ISSUER) == "platinum"
    assert name_key("Northwind Platinum", ISSUER) == "platinum"
    assert name_key("PLATINUM  credit card", ISSUER) == "platinum"
    assert name_key("Blue Kettle Caf\u00e9 Northwind Credit Card", ISSUER) == "blue kettle cafe"
    # A name made only of those words keeps them, so it still has a key.
    assert name_key("Northwind Credit Card", ISSUER) == "northwind credit card"


def test_near_match_is_one_token_either_way():
    assert near_match(["regalia"], ["regalia", "gold"])
    assert near_match(["regalia", "gold"], ["regalia"])
    assert not near_match(["regalia"], ["regalia"])
    assert not near_match(["travel", "gold"], ["travel", "silver"])  # one swapped, not one more
    assert not near_match(["gold"], ["silver"])
    assert not near_match(["a", "b", "c"], ["a"])


def test_networks_are_named_as_words():
    assert networks_named("Powered by RuPay. A VISA Signature variant exists.") == ["visa", "rupay"]
    assert networks_named("American Express and Master Card") == ["mastercard", "amex"]
    assert networks_named("Advisable for visas and dinersclub") == []


def test_mint_id_shape_collision_and_length():
    assert mint_id("northwind", "Northwind Platinum Credit Card", "credit", ISSUER, ()) == (
        "northwind-platinum-credit"
    )
    taken = {"northwind-platinum-credit", "northwind-platinum-credit-2"}
    third = mint_id("northwind", "Platinum", "credit", ISSUER, taken)
    assert third == "northwind-platinum-credit-3"
    long = mint_id("northwind", "Very " * 40 + "Long", "debit", ISSUER, ())
    assert len(long) == 80 and long.endswith("-debit") and long.startswith("northwind-very-")
    again = mint_id("northwind", "Very " * 40 + "Long", "debit", ISSUER, {long})
    assert len(again) <= 80 and again.endswith("-2") and again != long
    assert mint_id("northwind", "\u2605\u2605", "credit", ISSUER, ()) == "northwind-card-credit"


def test_short_name_drops_issuer_prefix_and_fits():
    assert short_name("Northwind Bank Platinum Credit Card", ISSUER) == "Platinum Credit Card"
    assert short_name("Platinum Northwind Card", ISSUER) == "Platinum Northwind Card"
    assert short_name("Northwind", ISSUER) == "Northwind"
    assert len(short_name("Northwind " + "Extraordinarily " * 6, ISSUER)) <= 40


def test_host_allowed_is_the_registry_list_only():
    domains = ["northwind.example", "cards.northwind.example"]
    assert host_allowed("northwind.example", domains)
    assert host_allowed("WWW.northwind.example", domains)
    assert host_allowed("cards.northwind.example", domains)
    assert not host_allowed("evil-northwind.example", domains)
    assert not host_allowed("northwind.example.evil.test", domains)
    assert not host_allowed("other.northwind.example", domains)
    assert not host_allowed(None, domains)


def test_clean_url_refuses_what_is_not_a_plain_http_link():
    base = "https://northwind.example/cards/"
    assert clean_url("platinum#fees", base) == "https://northwind.example/cards/platinum"
    assert clean_url("/a b", base) is None
    for bad in ("mailto:x@northwind.example", "javascript:void(0)", "#top", "", "tel:123",
                "https://user:pw@northwind.example/x", "ftp://northwind.example/x"):  # fmt: skip
        assert clean_url(bad, base) is None


def test_parse_anchors_keeps_only_the_schemes_port_or_the_pages_own():
    links = b"""<html><body>
      <a href="/a">A</a>
      <a href="https://northwind.example:443/b">B</a>
      <a href="https://northwind.example:8443/c">C</a>
      <a href="http://northwind.example:5432/d">D</a></body></html>"""

    def urls(page: str) -> list[str]:
        return [a.url for a in parse_anchors(links, "text/html", page, ["northwind.example"])]

    assert urls("https://northwind.example/cards") == [
        "https://northwind.example/a",
        "https://northwind.example:443/b",
    ]
    # A page that is itself on a port of its own may link to that port.
    assert urls("https://northwind.example:8443/cards") == [
        "https://northwind.example:8443/a",
        "https://northwind.example:443/b",
        "https://northwind.example:8443/c",
    ]


def test_parse_anchors_keeps_only_issuer_hosts():
    page = b"""<html><head><base href="https://northwind.example/cards/"></head><body>
      <nav><a href="/login">Log in</a></nav>
      <a href="platinum">Platinum Card</a>
      <a href="platinum#apply"></a>
      <a href="https://tidewater.example/cards/gold">Tidewater Gold</a>
      <a href="//cdn.elsewhere.test/mitc.pdf">MITC</a>
      <a href="https://www.northwind.example/docs/MITC.pdf"><img alt="x"></a>
      <a href="mailto:care@northwind.example">Write to us</a>
      <a href="https://northwind.example/cards">This page</a>
    </body></html>"""
    anchors = parse_anchors(
        page, "text/html", "https://northwind.example/cards", ["northwind.example"]
    )
    assert anchors == [
        Anchor("Log in", "https://northwind.example/login"),
        Anchor("Platinum Card", "https://northwind.example/cards/platinum"),
        Anchor("", "https://www.northwind.example/docs/MITC.pdf"),
    ]
    assert parse_anchors(b"%PDF-1.4 ...", "application/pdf", "https://northwind.example/a.pdf",
                         ["northwind.example"]) == []  # fmt: skip


def test_keyword_of_reads_text_and_file_name():
    def a(text, url):
        return Anchor(text, f"https://northwind.example/{url}")

    assert keyword_of(a("", "docs/Platinum-MITC.pdf")) == "mitc"
    assert keyword_of(a("Most Important Terms and Conditions", "d/1")) == "most important terms"
    assert keyword_of(a("Download", "docs/key_fact_statement.pdf")) == "key fact"
    assert keyword_of(a("Schedule of Charges", "d/2")) == "charges"
    assert keyword_of(a("T&C apply", "d/3")) == "t&c"
    assert keyword_of(a("Lounge access list", "d/4")) == "lounge"
    assert keyword_of(a("Apply now", "apply")) is None
    assert keyword_of(a("Careers", "terms-free/careers")) is None  # a folder is not the file name
    assert is_pdf("https://northwind.example/docs/A.PDF?v=2")
    assert not is_pdf("https://northwind.example/docs/pdf")
