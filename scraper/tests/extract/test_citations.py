from scraper.extract.citations import (
    REASON_EMPTY_QUOTE,
    REASON_NOT_IN_DOCUMENT,
    REASON_NOT_ON_PAGE,
    REASON_PAGE_NOT_IN_DOCUMENT,
    citation_problem,
    normalise,
    verify_citation,
)

PAGES = {
    1: "Northwind Aurora Credit Card\nMost Important Terms",
    2: "Annual fee: Rs. 1,000 plus\n   applicable taxes.\u00a0Waived on spends of Rs. 1,50,000.",
    3: "2 complimentary domestic lounge visits per calendar quarter",
}


def test_normalise_collapses_whitespace_only():
    assert normalise("  a\t\tb\n\nc\u00a0d\u2009e  ") == "a b c d e"
    assert normalise("Rs.1,000") == "Rs.1,000"  # punctuation untouched


def test_exact_quote_on_cited_page():
    assert verify_citation("Northwind Aurora Credit Card", PAGES, 1)


def test_whitespace_differences_are_tolerated():
    assert verify_citation("Annual fee: Rs. 1,000 plus applicable taxes.", PAGES, 2)
    assert verify_citation("taxes. Waived on spends", PAGES, 2)  # NBSP in the document


def test_case_must_match():
    assert not verify_citation("annual fee: rs. 1,000", PAGES, 2)


def test_punctuation_must_match():
    assert not verify_citation("Annual fee Rs 1000", PAGES, 2)
    assert not verify_citation("Annual fee: Rs. 1000 plus", PAGES, 2)


def test_fabricated_quote_fails():
    assert not verify_citation("Annual fee: Rs. 500 plus applicable taxes", PAGES, 2)
    assert citation_problem("Lifetime free card", PAGES, None) == REASON_NOT_IN_DOCUMENT


def test_wrong_page_fails_but_any_page_passes_when_page_is_none():
    quote = "2 complimentary domestic lounge visits"
    assert citation_problem(quote, PAGES, 1) == REASON_NOT_ON_PAGE
    assert verify_citation(quote, PAGES, None)


def test_page_outside_document():
    assert citation_problem("Most Important Terms", PAGES, 9) == REASON_PAGE_NOT_IN_DOCUMENT


def test_empty_quote_never_verifies():
    assert citation_problem("   ", PAGES, None) == REASON_EMPTY_QUOTE


def test_unicode_nfc_equivalence():
    pages = {1: "Caf\u00e9 Lounge, Terminal 2"}  # precomposed
    assert verify_citation("Cafe\u0301 Lounge", pages, 1)  # decomposed
    assert not verify_citation("Cafe Lounge", pages, 1)  # accents are not dropped
