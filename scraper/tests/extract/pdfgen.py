"""A tiny PDF writer for tests: text lines, ruled tables and image-only pages.

Builds valid PDF 1.4 files by hand so tests need no extra dependency. Text uses
the standard Helvetica font with WinAnsi encoding (ASCII is enough here).
"""

from __future__ import annotations

from dataclasses import dataclass, field


@dataclass
class PdfPage:
    lines: list[str] = field(default_factory=list)
    table: list[list[str]] | None = None  # rows of cells, drawn with ruled borders
    image_only: bool = False  # a "scanned" page: one grey image, no text


def _esc(s: str) -> str:
    return s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def _content(page: PdfPage) -> bytes:
    ops: list[str] = []
    if page.image_only:
        ops.append("q 400 0 0 500 100 200 cm /Im1 Do Q")
        return "\n".join(ops).encode("latin-1")
    y = 760
    if page.lines:
        ops.append(f"BT /F1 11 Tf 14 TL 72 {y} Td")
        for line in page.lines:
            ops.append(f"({_esc(line)}) Tj T*")
        ops.append("ET")
        y -= 14 * len(page.lines) + 30
    if page.table:
        col_w, row_h, x0 = 150, 20, 72
        ncols = max(len(r) for r in page.table)
        for r, row in enumerate(page.table):
            top = y - r * row_h
            for c in range(ncols):
                x = x0 + c * col_w
                ops.append(f"{x} {top - row_h} {col_w} {row_h} re S")
                text = row[c] if c < len(row) else ""
                ops.append(f"BT /F1 10 Tf {x + 4} {top - row_h + 6} Td ({_esc(text)}) Tj ET")
    return "\n".join(ops).encode("latin-1")


def make_pdf(pages: list[PdfPage]) -> bytes:
    objects: list[bytes] = []  # object n is objects[n-1]

    def add(body: bytes) -> int:
        objects.append(body)
        return len(objects)

    catalog = add(b"")  # filled in later
    pages_obj = add(b"")
    font = add(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
    pixels = bytes([128, 200, 64, 255])
    image = add(
        b"<< /Type /XObject /Subtype /Image /Width 2 /Height 2 /ColorSpace /DeviceGray "
        b"/BitsPerComponent 8 /Length " + str(len(pixels)).encode() + b" >>\nstream\n"
        + pixels + b"\nendstream"
    )
    kids = []
    for page in pages:
        data = _content(page)
        stream = add(b"<< /Length " + str(len(data)).encode() + b" >>\nstream\n" + data + b"\nendstream")
        kids.append(
            add(
                f"<< /Type /Page /Parent {pages_obj} 0 R /MediaBox [0 0 612 792] "
                f"/Resources << /Font << /F1 {font} 0 R >> /XObject << /Im1 {image} 0 R >> >> "
                f"/Contents {stream} 0 R >>".encode()
            )
        )
    objects[catalog - 1] = f"<< /Type /Catalog /Pages {pages_obj} 0 R >>".encode()
    objects[pages_obj - 1] = (
        f"<< /Type /Pages /Kids [{' '.join(f'{k} 0 R' for k in kids)}] /Count {len(kids)} >>".encode()
    )

    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for n, body in enumerate(objects, start=1):
        offsets.append(len(out))
        out += f"{n} 0 obj\n".encode() + body + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objects) + 1}\n0000000000 65535 f \n".encode()
    for off in offsets:
        out += f"{off:010d} 00000 n \n".encode()
    out += (
        f"trailer\n<< /Size {len(objects) + 1} /Root {catalog} 0 R >>\nstartxref\n{xref}\n%%EOF\n"
    ).encode()
    return bytes(out)
