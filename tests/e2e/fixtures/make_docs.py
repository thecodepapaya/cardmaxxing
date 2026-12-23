"""Writes the synthetic issuer documents the e2e harness serves.

Everything here is invented: "E2E Test Bank" and the "Orbit" card do not
exist, and no text comes from a real document. The PDFs are minimal,
hand-assembled PDF 1.4 files (Helvetica, one text line per Tj) so that the
output is byte-for-byte deterministic and pypdf extracts the lines verbatim.

Run:  python3 tests/e2e/fixtures/make_docs.py   (stdlib only)
The e2e harness also calls build_all() to check the committed files are current.
"""

from __future__ import annotations

import sys
from pathlib import Path

DOCS = Path(__file__).resolve().parent / "docs"

# Quotes the canned model replies cite. Each must appear on one line of its page.
TERMS_GRACE_QUOTE = "The payment due date is 20 days after the statement date."
TERMS_LOUNGE_QUOTE = (
    "Cardholders get 2 complimentary domestic airport lounge visits every calendar quarter."
)
FEES_QUOTE = "Annual fee: Rs. 499 plus taxes."
PRODUCT_QUOTE = "New cardholders receive welcome vouchers after their first spend."

TERMS_PAGES = [
    [
        "E2E Test Bank - Orbit Credit Card",
        "Most Important Terms and Conditions (synthetic test document)",
        "Document code E2E-DOC-TERMS",
        "All names in this document are fictional.",
        TERMS_LOUNGE_QUOTE,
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
</main>
<footer>E2E Test Bank is not a real bank.</footer>
</body>
</html>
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
    }


def main() -> int:
    DOCS.mkdir(parents=True, exist_ok=True)
    for name, data in build_all().items():
        (DOCS / name).write_bytes(data)
        print(f"wrote {DOCS / name} ({len(data)} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
