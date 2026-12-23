"""Split a document's pages into chunks small enough for one model call.

Pages are kept whole and packed together while they fit. A single page larger
than the limit is split on paragraph, then line, then hard character
boundaries; every piece keeps its page number, so citations still point at the
right page. The citation check always runs against the full page text, so a
quote that straddles a split still verifies if the model reproduces it.
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass

from scraper.extract.text import Page

DEFAULT_MAX_CHARS = 24_000


@dataclass(frozen=True)
class Chunk:
    index: int
    parts: tuple[Page, ...]  # page number with (part of) its text

    @property
    def pages(self) -> tuple[int, ...]:
        seen: list[int] = []
        for p in self.parts:
            if p.number not in seen:
                seen.append(p.number)
        return tuple(seen)

    def render(self) -> str:
        """Text sent to the model, each part headed by its page number."""
        return "\n\n".join(f"=== Page {p.number} ===\n{p.text}" for p in self.parts)

    @property
    def size(self) -> int:
        return sum(len(p.text) for p in self.parts)


def _split_text(text: str, limit: int) -> list[str]:
    if len(text) <= limit:
        return [text]
    for sep in ("\n\n", "\n", " "):
        pieces = text.split(sep)
        if len(pieces) == 1:
            continue
        out: list[str] = []
        current = ""
        for piece in pieces:
            candidate = piece if not current else current + sep + piece
            if len(candidate) <= limit:
                current = candidate
                continue
            if current:
                out.append(current)
            if len(piece) > limit:
                out.extend(_split_text(piece, limit))
                current = ""
            else:
                current = piece
        if current:
            out.append(current)
        return out
    return [text[i : i + limit] for i in range(0, len(text), limit)]


def chunk_pages(pages: Sequence[Page], max_chars: int = DEFAULT_MAX_CHARS) -> list[Chunk]:
    if max_chars < 1:
        raise ValueError("max_chars must be positive")
    parts: list[Page] = []
    for page in pages:
        if not page.text.strip():
            continue
        parts.extend(Page(page.number, t) for t in _split_text(page.text, max_chars) if t.strip())

    chunks: list[Chunk] = []
    current: list[Page] = []
    size = 0
    for part in parts:
        if current and size + len(part.text) > max_chars:
            chunks.append(Chunk(len(chunks), tuple(current)))
            current, size = [], 0
        current.append(part)
        size += len(part.text)
    if current:
        chunks.append(Chunk(len(chunks), tuple(current)))
    return chunks
