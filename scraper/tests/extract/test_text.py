import pytest

from scraper.extract.citations import verify_citation
from scraper.extract.text import (
    DocumentTextError,
    ScannedPDFError,
    UnsupportedDocumentError,
    detect_format,
    extract_html_pages,
    extract_pages,
    extract_pdf_pages,
)


def test_pdf_text_per_page(make_pdf):
    pdf = make_pdf(
        ["Northwind Aurora Credit Card", "Most Important Terms and Conditions"],
        ["Annual fee: Rs. 1,000 plus applicable taxes"],
    )
    pages = extract_pdf_pages(pdf)
    assert [p.number for p in pages] == [1, 2]
    assert "Most Important Terms and Conditions" in pages[0].text
    assert "Annual fee: Rs. 1,000 plus applicable taxes" in pages[1].text
    assert "Annual fee" not in pages[0].text


def test_pdf_table_rows_are_quotable(make_pdf, pdf_page):
    pdf = make_pdf(
        pdf_page(
            lines=["Participating lounges"],
            table=[
                ["City", "Terminal", "Lounge"],
                ["Bengaluru", "T1", "Sky Lounge (Domestic)"],
                ["Chennai", "T4", "Harbour Rest Lounge"],
            ],
        )
    )
    pages = {p.number: p.text for p in extract_pdf_pages(pdf)}
    # Cells of one row stay on one line, in order, so a row quote verifies.
    assert verify_citation("Bengaluru T1 Sky Lounge (Domestic)", pages, 1)
    assert verify_citation("Chennai T4 Harbour Rest Lounge", pages, 1)


def test_scanned_pdf_fails_clearly(make_pdf, pdf_page):
    pdf = make_pdf(pdf_page(image_only=True), pdf_page(image_only=True))
    with pytest.raises(ScannedPDFError, match="scanned"):
        extract_pdf_pages(pdf)


def test_pdf_with_some_image_pages_keeps_the_text_pages(make_pdf, pdf_page):
    pdf = make_pdf(pdf_page(image_only=True), ["Schedule of charges"])
    pages = extract_pdf_pages(pdf)
    assert pages[0].text == ""
    assert pages[1].text == "Schedule of charges"


def test_broken_pdf():
    with pytest.raises(DocumentTextError):
        extract_pdf_pages(b"%PDF-1.4\nthis is not really a pdf")


HTML = b"""<!doctype html>
<html><head><title>Aurora card</title><style>.x{color:red}</style>
<script>var tracking = "Annual fee: Rs. 99";</script></head>
<body>
<header><nav><a href="/">Home</a> | <a href="/cards">Cards</a></nav></header>
<main>
  <h1>Northwind Aurora Credit Card</h1>
  <p>Annual fee: <b>Rs. 1,000</b> plus
     applicable taxes.</p>
  <div hidden>Old fee: Rs. 750</div>
  <p style="display: none">Hidden promo</p>
  <table>
    <tr><th>Benefit</th><th>Detail</th></tr>
    <tr><td>Domestic lounge</td><td>2 visits per quarter</td></tr>
  </table>
  <!-- internal comment -->
</main>
<aside>Apply now!</aside>
<footer>Copyright Northwind Bank</footer>
</body></html>"""


def test_html_main_content_only():
    [page] = extract_html_pages(HTML, "text/html; charset=utf-8")
    assert page.number == 1
    text = page.text
    assert "Northwind Aurora Credit Card" in text
    assert verify_citation("Annual fee: Rs. 1,000 plus applicable taxes.", {1: text}, 1)
    assert "Domestic lounge | 2 visits per quarter" in text
    for absent in (
        "tracking",
        "Home",
        "Apply now",
        "Copyright",
        "Old fee",
        "Hidden promo",
        "internal comment",
        "color:red",
    ):
        assert absent not in text


def test_html_without_main_uses_body():
    html = b"<html><body><nav>Menu</nav><p>Fuel surcharge waiver of 1%</p></body></html>"
    [page] = extract_html_pages(html)
    assert page.text == "Fuel surcharge waiver of 1%"


def test_html_charset_from_content_type():
    html = "<html><body><p>Caf\u00e9 lounge</p></body></html>".encode("latin-1")
    [page] = extract_html_pages(html, "text/html; charset=ISO-8859-1")
    assert page.text == "Caf\u00e9 lounge"


def test_empty_html_is_an_error():
    with pytest.raises(DocumentTextError):
        extract_html_pages(b"<html><body><script>x()</script></body></html>")


def test_detect_format_trusts_bytes_over_declared(make_pdf):
    assert detect_format(make_pdf(["x"]), "application/octet-stream", "html") == "pdf"
    assert detect_format(b"<!DOCTYPE html><html></html>", "application/pdf", "pdf") == "html"
    assert detect_format(b"plain", "text/html", None) == "html"
    with pytest.raises(UnsupportedDocumentError):
        detect_format(b"\x89PNG....", "image/png", None)


def test_extract_pages_dispatches(make_pdf):
    assert extract_pages(make_pdf(["Hello"]), "application/pdf", "pdf")[0].text == "Hello"
    assert extract_pages(b"<p>Hi</p>", "text/html", "html")[0].text == "Hi"
