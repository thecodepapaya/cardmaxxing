import pytest

from scraper.extract.chunking import chunk_pages
from scraper.extract.text import Page


def test_small_document_is_one_chunk():
    chunks = chunk_pages([Page(1, "alpha"), Page(2, "beta")], max_chars=100)
    assert len(chunks) == 1
    assert chunks[0].pages == (1, 2)
    assert chunks[0].render() == "=== Page 1 ===\nalpha\n\n=== Page 2 ===\nbeta"


def test_pages_are_packed_up_to_the_limit():
    pages = [Page(i, "x" * 40) for i in range(1, 6)]
    chunks = chunk_pages(pages, max_chars=100)
    assert [c.pages for c in chunks] == [(1, 2), (3, 4), (5,)]
    assert all(c.size <= 100 for c in chunks)


def test_large_page_is_split_and_keeps_its_page_number():
    paragraphs = [f"Paragraph {i} " + "y" * 50 for i in range(10)]
    big = "\n\n".join(paragraphs)
    chunks = chunk_pages([Page(1, "intro"), Page(2, big), Page(3, "outro")], max_chars=150)
    assert len(chunks) > 3
    assert all(c.size <= 150 for c in chunks)
    page2 = [p for c in chunks for p in c.parts if p.number == 2]
    assert len(page2) > 1
    # Nothing is lost: every paragraph lands in some part of page 2.
    joined = "\n\n".join(p.text for p in page2)
    for para in paragraphs:
        assert para in joined


def test_unbreakable_text_is_hard_split():
    chunks = chunk_pages([Page(1, "z" * 250)], max_chars=100)
    assert [c.size for c in chunks] == [100, 100, 50]
    assert all(c.pages == (1,) for c in chunks)


def test_empty_pages_are_skipped():
    chunks = chunk_pages([Page(1, "  "), Page(2, "text")], max_chars=100)
    assert [c.pages for c in chunks] == [(2,)]
    assert chunk_pages([Page(1, "")]) == []


def test_bad_limit():
    with pytest.raises(ValueError):
        chunk_pages([Page(1, "a")], max_chars=0)
