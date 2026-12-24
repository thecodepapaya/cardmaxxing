"""Anchors of a stored page. Deterministic, no model.

Every URL discover ever stores is an anchor parsed here from a page fetch
stored, on a host the issuer registry lists for that issuer. The model may pick
one of these anchors; it never supplies a URL (server-interfaces.md 4.4).
"""

from __future__ import annotations

import re
from collections.abc import Collection, Iterable
from dataclasses import dataclass
from urllib.parse import unquote, urldefrag, urljoin, urlsplit

from bs4 import BeautifulSoup

from scraper.extract.text import detect_format

MAX_URL_CHARS = 2000
MAX_TEXT_CHARS = 200

# What a link to a card's terms, fees or benefits says, in its text or file name
# (server-interfaces.md 4.4). Generic words; no bank's or card's name.
SOURCE_KEYWORDS: tuple[str, ...] = (
    "mitc",
    "most important terms",
    "terms",
    "t&c",
    "fees",
    "charges",
    "key fact",
    "lounge",
    "milestone",
    "reward",
    "benefit",
)
_SEPARATORS = re.compile(r"[\s_\-+.]+")
_CHARSET = re.compile(r"charset\s*=\s*\"?([A-Za-z0-9_.:-]+)", re.I)


@dataclass(frozen=True)
class Anchor:
    text: str
    url: str


def _charset(content_type: str | None) -> str | None:
    m = _CHARSET.search(content_type or "")
    return m.group(1) if m else None


def host_allowed(host: str | None, domains: Collection[str]) -> bool:
    """True when `host` is one of `domains`; a leading ``www.`` on either side is
    not a different host."""
    if not host:
        return False
    host = host.lower().rstrip(".")
    bare = host.removeprefix("www.")
    return any(host == d or bare == d.removeprefix("www.") for d in domains)


def clean_url(href: str, base_url: str) -> str | None:
    """The absolute http(s) URL `href` points at, without its fragment; None for
    anything else (mailto:, javascript:, a URL with a user name, an over-long one)."""
    href = (href or "").strip()
    if not href or href.startswith("#"):
        return None
    try:
        url, _ = urldefrag(urljoin(base_url, href))
        parts = urlsplit(url)
        host = parts.hostname
        _ = parts.port  # raises ValueError for a malformed port
    except ValueError:
        return None
    if parts.scheme not in ("http", "https") or not host:
        return None
    if parts.username is not None or parts.password is not None:
        return None
    if len(url) > MAX_URL_CHARS or any(c.isspace() or ord(c) < 32 for c in url):
        return None
    return url


def _port(url: str) -> int | None:
    """The port a URL names, None when it is the scheme's own."""
    parts = urlsplit(url)
    return None if parts.port == {"http": 80, "https": 443}.get(parts.scheme) else parts.port


def parse_anchors(
    content: bytes, content_type: str | None, base_url: str, domains: Collection[str]
) -> list[Anchor]:
    """(text, absolute URL) of every ``<a href>`` of an HTML page whose host is one
    of `domains` (on the scheme's own port, or the page's own host and port), in page order, one per URL (the first with text wins). A page
    that is not HTML has none. A link to the page itself is left out.
    """
    try:
        if detect_format(content, content_type, None) != "html":
            return []
    except Exception:
        return []
    try:
        soup = BeautifulSoup(content, "html.parser", from_encoding=_charset(content_type))
    except Exception:
        return []
    base = base_url
    base_tag = soup.find("base", href=True)
    if base_tag is not None:
        base = clean_url(str(base_tag["href"]), base_url) or base_url
    self_url = clean_url(base_url, base_url)
    found: dict[str, str] = {}
    for tag in soup.find_all("a", href=True):
        url = clean_url(str(tag["href"]), base)
        if url is None or url == self_url:
            continue
        if not host_allowed(urlsplit(url).hostname, domains):
            continue
        if _port(url) is not None and urlsplit(url).netloc != urlsplit(base_url).netloc:
            continue
        text = " ".join(tag.get_text(" ").split()) or " ".join(
            str(tag.get("title") or tag.get("aria-label") or "").split()
        )
        text = text[:MAX_TEXT_CHARS]
        if url not in found or (text and not found[url]):
            found[url] = text
    return [Anchor(text, url) for url, text in found.items()]


def file_name(url: str) -> str:
    path = urlsplit(url).path.rstrip("/")
    return unquote(path.rsplit("/", 1)[-1])


def is_pdf(url: str) -> bool:
    return urlsplit(url).path.lower().endswith(".pdf")


def _searchable(text: str) -> str:
    return " ".join(_SEPARATORS.sub(" ", text.lower()).split())


def keyword_of(anchor: Anchor, keywords: Iterable[str] = SOURCE_KEYWORDS) -> str | None:
    """The first keyword the anchor's text or its URL's file name holds, else None.
    Hyphens, underscores and dots in either count as spaces."""
    haystacks = (_searchable(anchor.text), _searchable(file_name(anchor.url)))
    for keyword in keywords:
        needle = _searchable(keyword)
        if any(needle in h for h in haystacks):
            return keyword
    return None
