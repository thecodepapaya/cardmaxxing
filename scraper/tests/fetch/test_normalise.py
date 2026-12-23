from scraper.fetch.normalise import html_main_text, normalise_text, sha256_hex

PAGE = """<!doctype html><html><head><title>Card</title><script>var t = Date.now();</script>
<style>.a{color:red}</style></head><body>
<nav><a href="/">Home</a><a href="/cards">Cards</a></nav>
<div class="cookie-banner">We use cookies</div>
<main>
<h1>Example Platinum Card</h1>
<p>Domestic lounge access: 8 visits per year.</p>
<table><tr><th>Fee</th><td>Rs.&nbsp;2,500</td></tr><tr><th>Waiver</th><td>Spend 4,00,000</td></tr></table>
<p>Last updated: @@STAMP@@</p>
</main>
<footer>(c) 2026 Example Bank. All rights reserved. @@STAMP@@</footer>
</body></html>"""


def test_chrome_is_dropped_and_content_kept():
    text = html_main_text(PAGE.replace("@@STAMP@@", "1 Jan 2026"))
    assert "Example Platinum Card" in text
    assert "Domestic lounge access: 8 visits per year." in text
    assert "Fee | Rs. 2,500" in text
    assert "Home" not in text and "cookies" not in text and "Date.now" not in text
    assert "Example Bank" not in text


def test_timestamps_do_not_change_the_hash():
    a = html_main_text(PAGE.replace("@@STAMP@@", "1 Jan 2026 10:00"))
    b = html_main_text(PAGE.replace("@@STAMP@@", "23 Dec 2026 23:59"))
    assert a == b
    assert sha256_hex(a.encode()) == sha256_hex(b.encode())


def test_real_content_change_changes_the_text():
    a = html_main_text(PAGE.replace("@@STAMP@@", "x"))
    b = html_main_text(PAGE.replace("@@STAMP@@", "x").replace("8 visits", "4 visits"))
    assert a != b


def test_whitespace_and_markup_noise_is_irrelevant():
    a = html_main_text(
        "<main><p>Hello   world,\n this is   a long enough sentence for the main block to count as real content here.</p></main>"
    )
    b = html_main_text(
        "<main><p>Hello world, this is a long enough sentence for the main block to count as real content here.</p>\n\n</main>"
    )
    assert a == b


def test_page_without_main_uses_whole_body():
    text = html_main_text("<body><div><h2>Offers</h2><p>Five percent back</p></div></body>")
    assert text == "Offers\nFive percent back"


def test_unclosed_and_nested_skipped_elements():
    text = html_main_text("<body><nav><ul><li>a<li>b</ul></nav><p>kept<br>line two</body>")
    assert text == "kept\nline two"


def test_normalise_text_nfc_and_blank_lines():
    assert normalise_text("cafe\u0301\r\n\r\n  a \u00a0 b  \n") == "caf\u00e9\na b"


CONTENT_PAGE = """<body><nav>Site menu</nav><header><a>Brand</a></header><main>
<div class="card-header">Joining fee Rs 999 plus taxes for the primary card.</div>
<table><thead class="table-header"><tr><th>Benefit</th><th>Limit</th></tr></thead>
<tbody><tr><td>Lounge</td><td>4</td></tr></tbody></table>
<aside>Lounge access limited to 2 visits per quarter.</aside>
<form><label>Annual fee waiver on spends above Rs 3,00,000</label><button>Apply</button></form>
<p>Updated on 1 Jan 2027 the reward rate rises to 2 percent for all cardholders.</p>
<p>Last updated benefits apply to all cardholders from 1 Jan 2027.</p>
<p>Last updated: 23 Dec 2026, 10:15 IST</p>
</main><footer>Footer links</footer></body>"""


def test_compound_chrome_names_and_nested_elements_survive():
    text = html_main_text(CONTENT_PAGE)
    assert "Joining fee Rs 999 plus taxes" in text
    assert "Benefit | Limit" in text
    assert "Lounge access limited to 2 visits per quarter." in text
    assert "Annual fee waiver on spends above Rs 3,00,000" in text
    assert "Updated on 1 Jan 2027 the reward rate rises to 2 percent" in text
    assert "Last updated benefits apply to all cardholders from 1 Jan 2027." in text


def test_real_chrome_and_pure_stamps_still_dropped():
    text = html_main_text(CONTENT_PAGE)
    assert "Site menu" not in text and "Brand" not in text and "Footer links" not in text
    assert "23 Dec 2026" not in text
