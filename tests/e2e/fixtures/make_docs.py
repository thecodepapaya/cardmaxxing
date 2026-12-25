"""Writes the synthetic issuer documents the e2e harness serves.

Everything here is invented: "E2E Test Bank", "Northwind Bank", "Meadowlark Bank" and their cards
do not exist, and no text comes from a real document. The PDFs are minimal,
hand-assembled PDF 1.4 files (Helvetica, one text line per Tj) so that the
output is byte-for-byte deterministic and pypdf extracts the lines verbatim.

Run:  python3 tests/e2e/fixtures/make_docs.py   (stdlib only)
The e2e harness also calls build_all() to check the committed files are current.
"""

from __future__ import annotations

import gzip
import sys
from pathlib import Path

DOCS = Path(__file__).resolve().parent / "docs"

# Quotes the canned model replies cite. Each must appear on one line of its page.
TERMS_GRACE_QUOTE = "The payment due date is 20 days after the statement date."
TERMS_LOUNGE_QUOTE = (
    "Cardholders get 2 complimentary domestic airport lounge visits every calendar quarter."
)
TERMS_GOLF_QUOTES = [
    "Golf: 4 complimentary rounds every calendar year, at most 1 in a month.",
    "Golf needs spends of Rs. 50,000 in the previous 3 calendar months.",
]
FEES_QUOTE = "Annual fee: Rs. 499 plus taxes."
PRODUCT_QUOTE = "New cardholders receive welcome vouchers after their first spend."

TERMS_PAGES = [
    [
        "E2E Test Bank - Orbit Credit Card",
        "Most Important Terms and Conditions (synthetic test document)",
        "Document code E2E-DOC-TERMS",
        "All names in this document are fictional.",
        TERMS_LOUNGE_QUOTE,
        *TERMS_GOLF_QUOTES,
    ],
    [
        "Payment due date",
        TERMS_GRACE_QUOTE,
        "Interest applies to amounts unpaid after the due date.",
    ],
]

FEES_PAGES = [
    [
        "E2E Test Bank - Orbit Credit Card",
        "Schedule of charges (synthetic test document)",
        "Document code E2E-DOC-FEES",
        "FAKE-OPENROUTER-MODE:fabricated-citation",
        FEES_QUOTE,
    ],
]

PRODUCT_HTML = f"""<!DOCTYPE html>
<html lang="en">
<head><meta charset="utf-8"><title>Orbit Credit Card - E2E Test Bank</title></head>
<body>
<nav><a href="/">Home</a></nav>
<main>
<h1>Orbit Credit Card</h1>
<p>Synthetic product page for end-to-end tests. Page code E2E-DOC-PRODUCT.</p>
<p>{PRODUCT_QUOTE}</p>
<p>All names on this page are fictional.</p>
<p>The Orbit Credit Card is an invented card of an invented bank. This paragraph exists so
that the page has enough text to be read as a page and not as an empty script shell.</p>
</main>
<footer>E2E Test Bank is not a real bank.</footer>
</body>
</html>
"""

# --- Northwind Bank: an invented bank nobody typed a card for (P37). -------------------
# Its listing page names three cards. The canned discovery reply
# (fixtures/model/scraper/40-northwind-cards.json) copies these names; code mints the ids.
NORTHWIND_NAME = "Northwind Bank"
SUMMIT_NAME = "Northwind Summit Credit Card"  # Visa; its page links its terms
HARBOR_NAME = "Northwind Harbor Debit Card"  # RuPay
BREEZE_NAME = "Northwind Breeze Credit Card"  # the listing states no network; its page does
BREEZE_FEES_QUOTE = "Annual fee: Rs. 750 plus taxes."

# A card's own page counts for the owner only with some text about fees, benefits or terms
# (P63), so each page says what it lacks. No figure, no network, no fact.
CARD_PAGE_NOTE = """<p>A bank's page lists fees and charges, rewards, lounge visits and offers here. This page
only says that such things exist, so that it is long enough to be taken for a card's page, and
names none of them: no amount, no rate, no date and no partner. Whoever reads it learns nothing
about any real card, and a test that finds a fact in this paragraph has found a mistake.</p>"""

NORTHWIND_CARDS_HTML = f"""<!DOCTYPE html>
<html lang="en">
<head><meta charset="utf-8"><title>Cards - {NORTHWIND_NAME}</title></head>
<body>
<nav><a href="/">Home</a></nav>
<main>
<h1>{NORTHWIND_NAME} cards</h1>
<p>Synthetic listing page for end-to-end tests. Page code E2E-DOC-NORTHWIND-CARDS.</p>
<p>All names on this page are fictional. The bank and its cards do not exist.</p>
<ul>
<li><p><a href="/northwind-summit.html">{SUMMIT_NAME}</a></p>
<p>On the Visa network, for people who travel.</p></li>
<li><p><a href="/northwind-harbor.html">{HARBOR_NAME}</a></p>
<p>On the RuPay network, for everyday spends.</p></li>
<li><p><a href="/northwind-breeze.html">{BREEZE_NAME}</a></p>
<p>No joining fee in the first year.</p></li>
</ul>
<p><a href="https://elsewhere.example/partner-card.html">A partner's card on another site</a></p>
</main>
<footer>{NORTHWIND_NAME} is not a real bank.</footer>
</body>
</html>
"""

NORTHWIND_SUMMIT_HTML = f"""<!DOCTYPE html>
<html lang="en">
<head><meta charset="utf-8"><title>{SUMMIT_NAME}</title></head>
<body>
<main>
<h1>{SUMMIT_NAME}</h1>
<p>Synthetic card page for end-to-end tests. Page code E2E-DOC-NORTHWIND-SUMMIT.</p>
<p>All names on this page are fictional. The bank and the card do not exist.</p>
<p>This page states no fee and no benefit, so reading it gives no facts. It exists to show
that a card's own page is read, and the terms it links are found, before the card is confirmed.</p>
{CARD_PAGE_NOTE}
<p><a href="/northwind-summit-terms.pdf">Terms and conditions</a></p>
</main>
</body>
</html>
"""

NORTHWIND_SUMMIT_TERMS = [
    [
        f"{SUMMIT_NAME} - terms and conditions",
        "Synthetic test document. Document code E2E-DOC-NORTHWIND-SUMMIT-TERMS",
        "All names in this document are fictional. It states no fee and no benefit.",
    ]
]

NORTHWIND_HARBOR_HTML = f"""<!DOCTYPE html>
<html lang="en">
<head><meta charset="utf-8"><title>{HARBOR_NAME}</title></head>
<body>
<main>
<h1>{HARBOR_NAME}</h1>
<p>Synthetic card page for end-to-end tests. Page code E2E-DOC-NORTHWIND-HARBOR.</p>
<p>All names on this page are fictional. The bank and the card do not exist.</p>
<p>This page states no fee and no benefit, so reading it gives no facts.</p>
{CARD_PAGE_NOTE}
</main>
</body>
</html>
"""

NORTHWIND_BREEZE_HTML = f"""<!DOCTYPE html>
<html lang="en">
<head><meta charset="utf-8"><title>{BREEZE_NAME}</title></head>
<body>
<main>
<h1>{BREEZE_NAME}</h1>
<p>Synthetic card page for end-to-end tests. Page code E2E-DOC-NORTHWIND-BREEZE.</p>
<p>All names on this page are fictional. The bank and the card do not exist.</p>
<p>The card is issued on the Mastercard network.</p>
<p>{BREEZE_FEES_QUOTE}</p>
{CARD_PAGE_NOTE}
</main>
</body>
</html>
"""

# "Meadowlark Bank": a bank with no listing page, found through its sitemap alone (P47).
# tests/e2e serves the sitemap files itself (MEADOWLARK_SITEMAPS): they name absolute
# addresses, and the port of the document server is only known then.
MEADOWLARK_NAME = "Meadowlark Bank"
LANTERN_NAME = "Meadowlark Lantern Credit Card"
THISTLE_NAME = "Meadowlark Thistle Debit Card"


def _meadowlark_page(heading: str, *lines: str) -> bytes:
    body = "".join(f"<p>{line}</p>\n" for line in lines)
    return f"""<!DOCTYPE html>
<html lang="en">
<head><meta charset="utf-8"><title>{heading} | {MEADOWLARK_NAME}</title></head>
<body>
<main>
<h1>{heading}</h1>
<p>Synthetic card page for end-to-end tests. All names on this page are fictional.</p>
{body}{CARD_PAGE_NOTE}
<p>The bank and the card do not exist, and no other page of these fixtures links here:
only the bank's sitemap names this address.</p>
</main>
</body>
</html>
""".encode()


MEADOWLARK_PAGES = {
    "credit-cards/lantern-credit-card.html": _meadowlark_page(
        LANTERN_NAME, "The card is issued on the RuPay network."
    ),
    "debit-cards/thistle-debit-card.html": _meadowlark_page(
        THISTLE_NAME, "The card is issued on the Visa network."
    ),
    # Filed like a card, but its heading names several: no card.
    "credit-cards/travel-credit-card.html": _meadowlark_page("Travel Credit Cards"),
}


def _sitemap(root: str, entry: str, urls: list[str]) -> str:
    body = "".join(f"<{entry}><loc>{u}</loc></{entry}>" for u in urls)
    return (
        '<?xml version="1.0" encoding="UTF-8"?>'
        f'<{root} xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">{body}</{root}>'
    )


def meadowlark_sitemaps(base: str) -> dict[str, bytes]:
    """The bank's sitemap index and its files, by path, for a document server at `base`."""
    cards = [f"{base}/{name}" for name in MEADOWLARK_PAGES]
    junk = [f"{base}/credit-cards", f"{base}/credit-cards/fees-and-charges",
            f"{base}/blog/lantern-credit-card", "https://elsewhere.example/credit-cards/foreign-credit-card"]
    index = [f"{base}/maps/blog.xml", f"{base}/maps/cards.xml.gz", "https://elsewhere.example/cards.xml"]
    return {
        "/sitemap.xml": _sitemap("sitemapindex", "sitemap", index).encode(),
        "/maps/cards.xml.gz": gzip.compress(_sitemap("urlset", "url", cards + junk).encode(), mtime=0),
    }


# Served at /robots.txt: it disallows everything under /private/. The scraper
# enforces that only with FETCH_OBEY_ROBOTS=true (decisions.md D100).
ROBOTS_TXT = """User-agent: *
Disallow: /private/
"""

# A page robots.txt forbids. With FETCH_OBEY_ROBOTS=true the scraper must never ask
# for it; when it is read (the default), the canned reply for its page code shows
# up as a fact.
NORTHWIND_PRIVATE_HTML = f"""<!DOCTYPE html>
<html lang="en">
<head><meta charset="utf-8"><title>Offers - {NORTHWIND_NAME}</title></head>
<body>
<main>
<h1>{NORTHWIND_NAME} offers</h1>
<p>Synthetic page for end-to-end tests. Page code E2E-DOC-NORTHWIND-PRIVATE.</p>
<p>All names on this page are fictional. robots.txt disallows this path, so no test run
may request it. A request for it is a failure of the fetch stage.</p>
</main>
</body>
</html>
"""


# Exchange rates in the European Central Bank's form (data-pack.md section 15), invented,
# of a Sunday, a day the bank never quotes: only this file can have put it in a pack.
FX_RATES_DAY = "2026-12-20"
FX_RATES_XML = f"""<?xml version="1.0" encoding="UTF-8"?>
<gesmes:Envelope xmlns:gesmes="http://www.gesmes.org/xml/2002-08-01" xmlns="http://www.ecb.int/vocabulary/2002-08-01/eurofxref">
<Cube><Cube time="{FX_RATES_DAY}"><Cube currency="USD" rate="1.25"/><Cube currency="INR" rate="100"/></Cube></Cube>
</gesmes:Envelope>
"""


def _pdf_escape(s: str) -> str:
    return s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def build_pdf(pages: list[list[str]]) -> bytes:
    """A minimal PDF: catalog, page tree, one Helvetica font, one content stream per page."""
    n = len(pages)
    # Object numbers: 1 catalog, 2 pages, 3 font, then (page, content) pairs.
    objects: dict[int, bytes] = {}
    kids = " ".join(f"{4 + 2 * i} 0 R" for i in range(n))
    objects[1] = b"<< /Type /Catalog /Pages 2 0 R >>"
    objects[2] = f"<< /Type /Pages /Kids [{kids}] /Count {n} >>".encode()
    objects[3] = b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
    for i, lines in enumerate(pages):
        page_no, content_no = 4 + 2 * i, 5 + 2 * i
        ops = ["BT", "/F1 11 Tf", "14 TL", "72 760 Td"]
        for line in lines:
            ops.append(f"({_pdf_escape(line)}) Tj T*")
        ops.append("ET")
        stream = ("\n".join(ops) + "\n").encode("latin-1")
        objects[page_no] = (
            f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
            f"/Resources << /Font << /F1 3 0 R >> >> /Contents {content_no} 0 R >>"
        ).encode()
        objects[content_no] = (
            f"<< /Length {len(stream)} >>\nstream\n".encode() + stream + b"endstream"
        )
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for num in range(1, len(objects) + 1):
        offsets.append(len(out))
        out += f"{num} 0 obj\n".encode() + objects[num] + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objects) + 1}\n".encode()
    out += b"0000000000 65535 f \n"
    for off in offsets:
        out += f"{off:010d} 00000 n \n".encode()
    out += (
        f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n"
    ).encode()
    return bytes(out)


def build_all() -> dict[str, bytes]:
    return {
        "orbit-terms.pdf": build_pdf(TERMS_PAGES),
        "orbit-fees.pdf": build_pdf(FEES_PAGES),
        "orbit-product.html": PRODUCT_HTML.encode("utf-8"),
        "northwind-cards.html": NORTHWIND_CARDS_HTML.encode("utf-8"),
        "northwind-summit.html": NORTHWIND_SUMMIT_HTML.encode("utf-8"),
        "northwind-summit-terms.pdf": build_pdf(NORTHWIND_SUMMIT_TERMS),
        "northwind-harbor.html": NORTHWIND_HARBOR_HTML.encode("utf-8"),
        "northwind-breeze.html": NORTHWIND_BREEZE_HTML.encode("utf-8"),
        "private/northwind-offers.html": NORTHWIND_PRIVATE_HTML.encode("utf-8"),
        "robots.txt": ROBOTS_TXT.encode("utf-8"),
        "fx-rates.xml": FX_RATES_XML.encode("utf-8"),
        **MEADOWLARK_PAGES,
    }


def main() -> int:
    DOCS.mkdir(parents=True, exist_ok=True)
    for name, data in build_all().items():
        (DOCS / name).parent.mkdir(parents=True, exist_ok=True)
        (DOCS / name).write_bytes(data)
        print(f"wrote {DOCS / name} ({len(data)} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
