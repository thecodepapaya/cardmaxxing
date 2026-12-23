"""Raw document bytes to plain text per page.

PDF: one entry per page, numbered from 1, using pypdf's layout mode so table
rows stay on one line with their cells in order. A PDF with no extractable text
on any page is treated as scanned and fails with ScannedPDFError: there is no
OCR, and guessing would break the citation check.

HTML: one page (page 1) holding the main content only: <main>, else <article>,
else the element with role="main", else <body>, with scripts, styles,
navigation, headers, footers, asides and forms removed. Table rows are written
one per line with cells separated by " | ".
"""

from __future__ import annotations

import io
import re
from dataclasses import dataclass

from bs4 import BeautifulSoup, NavigableString, Tag
from pypdf import PdfReader
from pypdf.errors import PdfReadError

from scraper.core.log import get_logger

log = get_logger(__name__)


class DocumentTextError(Exception):
    """The document's text could not be extracted."""


class ScannedPDFError(DocumentTextError):
    """The PDF has no text layer (most likely a scan). OCR is not supported."""


class UnsupportedDocumentError(DocumentTextError):
    """The bytes are neither a PDF nor HTML."""


@dataclass(frozen=True)
class Page:
    number: int  # 1-based
    text: str


def detect_format(content: bytes, content_type: str | None, declared: str | None) -> str:
    """Return 'pdf' or 'html'. The bytes win over the declared format, because
    a source registered as PDF that now serves an HTML error page must not be
    parsed as a PDF."""
    head = content[:1024].lstrip()
    if head.startswith(b"%PDF-"):
        return "pdf"
    lowered = head.lower()
    if lowered.startswith((b"<!doctype html", b"<html", b"<?xml", b"<head", b"<body")) or (
        b"<html" in lowered
    ):
        return "html"
    ctype = (content_type or "").split(";")[0].strip().lower()
    if ctype == "application/pdf":
        return "pdf"
    if ctype in ("text/html", "application/xhtml+xml"):
        return "html"
    if declared in ("pdf", "html"):
        return declared
    raise UnsupportedDocumentError(f"unsupported document type {content_type!r}")


def extract_pages(content: bytes, content_type: str | None, declared: str | None) -> list[Page]:
    fmt = detect_format(content, content_type, declared)
    if fmt == "pdf":
        return extract_pdf_pages(content)
    return extract_html_pages(content, content_type)


# ---------------------------------------------------------------------------
# PDF
# ---------------------------------------------------------------------------

_TRAILING_SPACES = re.compile(r"[ \t]+\n")
_MANY_BLANK_LINES = re.compile(r"\n{3,}")


def _tidy(text: str) -> str:
    # Postgres text cannot hold NUL, and it is never meaningful in a document.
    text = text.replace("\x00", "")
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    text = _TRAILING_SPACES.sub("\n", text)
    text = _MANY_BLANK_LINES.sub("\n\n", text)
    return text.strip()


def _page_text(page) -> str:
    # Layout mode keeps a table row on one line with its cells left to right,
    # which is what makes tables quotable. Fall back to plain mode if the
    # layout engine chokes on an unusual page.
    try:
        text = page.extract_text(extraction_mode="layout")
    except Exception as exc:  # pypdf raises a variety of errors on odd pages
        log.debug("extract.pdf_layout_fallback", extra={"error": str(exc)})
        text = page.extract_text()
    return _tidy(text or "")


def extract_pdf_pages(content: bytes) -> list[Page]:
    try:
        reader = PdfReader(io.BytesIO(content), strict=False)
        if reader.is_encrypted:
            # An owner-password-only PDF opens with the empty user password.
            try:
                if not reader.decrypt(""):
                    raise DocumentTextError("PDF is encrypted with a user password")
            except NotImplementedError as exc:
                raise DocumentTextError(f"PDF encryption not supported: {exc}") from exc
        pages = [Page(i, _page_text(p)) for i, p in enumerate(reader.pages, start=1)]
    except DocumentTextError:
        raise
    except (PdfReadError, ValueError, KeyError, TypeError, OSError) as exc:
        raise DocumentTextError(f"PDF could not be read: {exc}") from exc
    if not pages:
        raise DocumentTextError("PDF has no pages")
    if not any(p.text.strip() for p in pages):
        raise ScannedPDFError(
            f"PDF has no extractable text on any of its {len(pages)} page(s); "
            "it looks scanned and OCR is not supported"
        )
    return pages


# ---------------------------------------------------------------------------
# HTML
# ---------------------------------------------------------------------------

_DROP_TAGS = (
    "script",
    "style",
    "noscript",
    "template",
    "svg",
    "canvas",
    "iframe",
    "nav",
    "header",
    "footer",
    "aside",
    "form",
    "button",
    "dialog",
)
_BLOCK_TAGS = frozenset(
    [
        "address",
        "article",
        "blockquote",
        "dd",
        "details",
        "div",
        "dl",
        "dt",
        "fieldset",
        "figcaption",
        "figure",
        "h1",
        "h2",
        "h3",
        "h4",
        "h5",
        "h6",
        "hr",
        "li",
        "main",
        "ol",
        "p",
        "pre",
        "section",
        "summary",
        "table",
        "tbody",
        "thead",
        "tfoot",
        "tr",
        "ul",
        "caption",
    ]
)
_HIDDEN_STYLE = re.compile(r"display\s*:\s*none|visibility\s*:\s*hidden", re.I)
_CHARSET = re.compile(r"charset\s*=\s*\"?([A-Za-z0-9_.:-]+)", re.I)
_SPACES = re.compile(r"[^\S\n]+")


def _charset(content_type: str | None) -> str | None:
    if not content_type:
        return None
    m = _CHARSET.search(content_type)
    return m.group(1) if m else None


def _main_element(soup: BeautifulSoup) -> Tag:
    for finder in (
        lambda: soup.find("main"),
        lambda: soup.find("article"),
        lambda: soup.find(attrs={"role": "main"}),
        lambda: soup.body,
    ):
        el = finder()
        if isinstance(el, Tag) and el.get_text(strip=True):
            return el
    return soup


def _render(el: Tag, out: list[str]) -> None:
    for child in el.children:
        if isinstance(child, NavigableString):
            if type(child) is NavigableString:  # skip comments, CDATA, doctype
                out.append(str(child))
            continue
        if not isinstance(child, Tag):
            continue
        name = child.name
        if name == "br":
            out.append("\n")
        elif name == "tr":
            cells = [
                " ".join(c.get_text(" ").split())
                for c in child.find_all(("td", "th"), recursive=False)
            ]
            out.append("\n" + " | ".join(c for c in cells if c) + "\n")
        elif name in _BLOCK_TAGS:
            out.append("\n")
            _render(child, out)
            out.append("\n")
        else:
            _render(child, out)


def extract_html_pages(content: bytes, content_type: str | None = None) -> list[Page]:
    try:
        soup = BeautifulSoup(content, "html.parser", from_encoding=_charset(content_type))
    except Exception as exc:  # html.parser is lenient; this is a guard
        raise DocumentTextError(f"HTML could not be parsed: {exc}") from exc
    for tag in soup.find_all(_DROP_TAGS):
        tag.decompose()
    for tag in soup.find_all(True):
        if tag.decomposed:
            continue
        attrs = tag.attrs or {}
        if (
            "hidden" in attrs
            or attrs.get("aria-hidden") == "true"
            or _HIDDEN_STYLE.search(attrs.get("style", "") or "")
        ):
            tag.decompose()
    out: list[str] = []
    _render(_main_element(soup), out)
    lines = (_SPACES.sub(" ", line).strip() for line in "".join(out).split("\n"))
    text = "\n".join(line for line in lines if line).replace("\x00", "")
    if not text:
        raise DocumentTextError("HTML has no text in its main content")
    return [Page(1, text)]
