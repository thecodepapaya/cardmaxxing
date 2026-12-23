"""Turn an HTML page into stable main text.

An HTML document is stored under the sha256 of its exact bytes; the sha256 of
this text (sources.last_text_sha256) decides only whether the page meaningfully
changed, so navigation, scripts, footers, cookie banners and "last updated"
stamps must not leak into it. Uses only the standard library parser.
"""

from __future__ import annotations

import hashlib
import re
import unicodedata
from html.parser import HTMLParser

# Elements whose whole subtree is dropped. Deliberately conservative: header, footer,
# aside, form and button can carry real fee and benefit text, so they are not here.
_SKIP = {
    "script",
    "style",
    "noscript",
    "template",
    "svg",
    "canvas",
    "iframe",
    "nav",
    "select",
    "head",
    "title",
    "meta",
    "link",
}
# header/footer are page chrome only as direct children of body (or the document root).
_PAGE_LEVEL_CHROME = {"header", "footer"}
_ROOTS = {"body", "html"}
_CHROME_ROLES = {"navigation", "banner", "contentinfo"}
_VOID = {
    "br",
    "hr",
    "img",
    "input",
    "meta",
    "link",
    "area",
    "base",
    "col",
    "embed",
    "source",
    "track",
    "wbr",
    "param",
}
# Elements that start and end a line of text.
_BLOCK = {
    "p",
    "div",
    "section",
    "article",
    "main",
    "ul",
    "ol",
    "li",
    "table",
    "tr",
    "h1",
    "h2",
    "h3",
    "h4",
    "h5",
    "h6",
    "blockquote",
    "pre",
    "dl",
    "dt",
    "dd",
    "figure",
    "figcaption",
    "caption",
    "thead",
    "tbody",
    "tfoot",
    "br",
    "hr",
    "details",
    "summary",
}
_CELL = {"td", "th"}
# Whole class/id tokens that mark page chrome. Compound names such as card-header or
# table-header are content and must not match, so tokens are compared exactly.
_CHROME_TOKENS = frozenset(
    {
        "nav",
        "navbar",
        "navigation",
        "main-nav",
        "global-nav",
        "site-nav",
        "breadcrumb",
        "breadcrumbs",
        "cookie",
        "cookies",
        "cookie-banner",
        "cookie-consent",
        "cookie-notice",
        "consent",
        "popup",
        "modal",
        "newsletter",
        "skip-link",
        "site-header",
        "site-footer",
    }
)
# Short lines that are only a "last updated"-style stamp. The remainder must be a bare
# date or time (checked in _is_volatile), so real sentences that begin the same way stay.
_STAMP_PREFIX = re.compile(
    r"^(last\s+(updated|modified|reviewed)|page\s+(generated|last\s+updated)|updated(\s+on)?|"
    r"generated\s+(on|at)|current\s+(date|time))\b[\s:.\-]*(?P<rest>.*)$",
    re.I,
)
_COPYRIGHT_ONLY = re.compile(r"^(copyright|\u00a9)\s*(\(c\)\s*)?\d{4}\.?$", re.I)
_DATE_WORDS = re.compile(
    r"\b(jan(uary)?|feb(ruary)?|mar(ch)?|apr(il)?|may|jun(e)?|jul(y)?|aug(ust)?|sep(t(ember)?)?|"
    r"oct(ober)?|nov(ember)?|dec(ember)?|mon(day)?|tue(s(day)?)?|wed(nesday)?|thu(r(s(day)?)?)?|"
    r"fri(day)?|sat(urday)?|sun(day)?|at|on|of|utc|gmt|ist|am|pm|\d{1,2}(st|nd|rd|th))\b",
    re.I,
)
_VOLATILE_MAX = 80
_WS = re.compile(r"[^\S\n]+")


class _Extractor(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.parts: list[str] = []
        self._skip_depth = 0
        self._skip_stack: list[str] = []
        self._main_depth = 0
        self._main_parts: list[str] = []
        self._main_stack: list[str] = []
        self.has_main = False
        self._open: list[str] = []  # open non-void elements outside skipped subtrees

    # -- helpers -----------------------------------------------------------
    def _emit(self, text: str) -> None:
        self.parts.append(text)
        if self._main_depth:
            self._main_parts.append(text)

    def _is_chrome(self, tag: str, attrs: list[tuple[str, str | None]]) -> bool:
        if tag in _SKIP:
            return True
        d = dict(attrs)
        if d.get("hidden") is not None or d.get("aria-hidden") == "true":
            return True
        if (d.get("role") or "") in _CHROME_ROLES:
            return True
        if tag in _PAGE_LEVEL_CHROME and (not self._open or self._open[-1] in _ROOTS):
            return True
        tokens = f"{d.get('class') or ''} {d.get('id') or ''}".lower().split()
        return any(t in _CHROME_TOKENS for t in tokens)

    # -- parser hooks ------------------------------------------------------
    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        if self._skip_depth:
            if tag not in _VOID:
                self._skip_stack.append(tag)
                self._skip_depth += 1
            return
        if tag in _VOID and tag not in _SKIP:
            if tag in _BLOCK:
                self._emit("\n")
            return
        if self._is_chrome(tag, attrs):
            if tag not in _VOID:
                self._skip_depth = 1
                self._skip_stack = [tag]
            return
        self._open.append(tag)
        if tag == "main" or dict(attrs).get("role") == "main":
            self.has_main = True
            if not self._main_depth:
                self._main_depth = 1
                self._main_stack = [tag]
            else:
                self._main_depth += 1
                self._main_stack.append(tag)
        elif self._main_depth:
            self._main_stack.append(tag)
        if tag in _BLOCK:
            self._emit("\n")
        elif tag in _CELL:
            self._emit(" | ")

    def handle_startendtag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        if not self._skip_depth and tag in _BLOCK:
            self._emit("\n")

    def handle_endtag(self, tag: str) -> None:
        if self._skip_depth:
            if tag in _VOID:
                return
            # pop to the matching open tag, tolerating sloppy markup
            if tag in self._skip_stack:
                while self._skip_stack:
                    top = self._skip_stack.pop()
                    self._skip_depth -= 1
                    if top == tag:
                        break
            return
        if tag in self._open:
            while self._open and self._open.pop() != tag:
                pass
        if self._main_depth and tag in self._main_stack:
            while self._main_stack:
                top = self._main_stack.pop()
                if top == tag:
                    break
            if not self._main_stack:
                self._main_depth = 0
            else:
                self._main_depth = len(self._main_stack)
        if tag in _BLOCK:
            self._emit("\n")

    def handle_data(self, data: str) -> None:
        if not self._skip_depth:
            # Newlines inside text are source formatting; only block tags make line breaks.
            self._emit(re.sub(r"\s+", " ", data))

    def text(self, prefer_main: bool = True) -> str:
        use_main = prefer_main and self.has_main and len("".join(self._main_parts).strip()) >= 80
        return "".join(self._main_parts if use_main else self.parts)


def _is_volatile(line: str) -> bool:
    if len(line) > _VOLATILE_MAX:
        return False
    if _COPYRIGHT_ONLY.match(line):
        return True
    m = _STAMP_PREFIX.match(line)
    if not m:
        return False
    rest = _DATE_WORDS.sub(" ", m.group("rest"))
    rest = re.sub(r"[\d\s:.,/\-+()]", "", rest)
    return not rest and any(ch.isdigit() for ch in m.group("rest"))


def normalise_text(text: str) -> str:
    """Canonical text: NFC, one space per whitespace run, no blank lines, no volatile lines."""
    text = unicodedata.normalize("NFC", text).replace("\r\n", "\n").replace("\r", "\n")
    text = text.replace("\u00a0", " ").replace("\u200b", "").replace("\ufeff", "")
    lines: list[str] = []
    for raw in text.split("\n"):
        line = _WS.sub(" ", raw).strip()
        line = re.sub(r"^(\| )+|( \|)+$", "", line).strip()
        line = re.sub(r"( \| ){2,}", " | ", line)
        if not line or _is_volatile(line):
            continue
        lines.append(line)
    return "\n".join(lines)


def decode_html(body: bytes, content_type: str | None = None) -> str:
    """Decode with the charset from the header, then a meta tag, then utf-8, then latin-1."""
    candidates: list[str] = []
    if content_type:
        m = re.search(r"charset\s*=\s*[\"']?([\w.-]+)", content_type, re.I)
        if m:
            candidates.append(m.group(1))
    m = re.search(rb"<meta[^>]+charset\s*=\s*[\"']?([\w.-]+)", body[:4096], re.I)
    if m:
        candidates.append(m.group(1).decode("ascii", "ignore"))
    candidates += ["utf-8", "cp1252"]
    for enc in candidates:
        try:
            return body.decode(enc)
        except (UnicodeDecodeError, LookupError):
            continue
    return body.decode("latin-1")


def html_main_text(html: str) -> str:
    parser = _Extractor()
    parser.feed(html)
    parser.close()
    return normalise_text(parser.text())


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()
