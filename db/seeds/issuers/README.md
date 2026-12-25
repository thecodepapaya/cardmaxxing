# Issuer registry

Last updated: 2026-12-25

The list of card issuers the server knows, and where each one lists its cards. It holds issuers, never cards (decisions.md P37): the scraper's `discover` stage finds the cards on the listing pages named here, and the owner confirms them on the review page. Contract: server-interfaces.md 4.4 (discover, "Inputs") and section 6.

## Files

| File | What it is |
|---|---|
| `registry.json` | The hand-edited input: 58 entries and 7 skipped banks. |
| `rbi_bankwise.csv` | The regulator's table the registry is checked against: Reserve Bank of India, "Bank-wise ATM/POS/Card Statistics", August 2026 (revised), from https://rbi.org.in/ScriptS/ATMView.aspx?atmid=186, retrieved 2026-12-25. 63 banks; 62 have cards outstanding (40 credit, 60 debit). The source and month are also in the file's first lines. |
| `registry.py` | Reads and validates the registry, computes `size_rank`, writes the SQL. Run through `python3 db/seeds/build.py`. |
| `sitemaps.json` | Hand-edited: what a bank's sitemap files differently ("Sitemap rules" below). |
| `check_rbi.py` | Fails when a bank in the table with cards outstanding is neither in the registry nor in `skipped` with a reason. `build.py --check` runs the same check. |
| `check_urls.py` | Fetches every website and listing page with the scraper's user agent and, with `--write`, records what answered. Needs the network; no test runs it. |

Generated from them, at the top level of `db/seeds`: `0310_issuer_registry.sql` (issuers, their type, domains and size rank, the index sources), `0314_index_sources_update.sql` (moved, added and since confirmed index sources, for databases that applied `0310` earlier), `0315_issuer_sitemap_rules.sql` (from `sitemaps.json`) and `0311_blocked_sources_inactive.sql` (the sources `catalog/catalog_seed.json` records as `blocked` become inactive, unless this database has already fetched one). Tests: `db/seeds/tests/test_issuers.py`.

## An entry

```json
{
  "id": "northwind",
  "name": "Northwind Bank Limited",
  "short_name": "Northwind Bank",
  "issuer_type": "private",
  "rbi_name": "NORTHWIND BANK LTD",
  "website": "https://www.northwind.example",
  "domains": ["www.northwind.example", "northwind.example"],
  "index_sources": [
    {"url": "https://www.northwind.example/cards/credit", "covers": "credit", "found_via": "home page link",
     "http_status": 200, "result": "ok", "verified": true, "checked_on": "2026-12-25"}
  ]
}
```

- `id`, `name`, `short_name`: permanent once seeded. For an issuer an earlier seed file creates, they must equal that file's values, and the build fails if they do not; `0310` never renames a row.
- `issuer_type`: `public`, `private`, `foreign`, `small_finance`, `payments`, `nbfc`, `cooperative` or `rrb`. For a bank, the group the regulator's table lists it under. `null` only for an entry that is not an issuer (one exists, see below).
- `rbi_name`: the bank's name exactly as the regulator's table prints it, or `null` for an issuer the table has no row for. `counted_under` names the table row that reports a card company's cards (its parent bank).
- `domains`: the lower-case host names discover may keep links on. A link on any other host is dropped, so list every host the issuer publishes cards on, with and without `www`.
- `index_sources`: one to three listing pages, each on one of `domains`. `covers` is `credit`, `debit` or `cards` (both). An entry with none needs a `no_index_reason`.
- `found_via`, `http_status`, `result`, `verified`, `checked_on`: how the address was found and what answered the scraper's user agent on that day. `check_urls.py --write` fills the last four.
- **`verified: true` means this is the bank's page for its cards**, and the source is seeded active. Either the page answered (`result` `ok`), or the site refused the request (a refusal, no answer, a redirect loop) and `confirmed_by` says what else shows the address is right, such as the page's title in a web search limited to the bank's domains, and on which day (the build wants a date; it cannot judge the evidence). A 404 or 410, a host that does not resolve or a redirect to another site is never verified (decisions.md P46). The fetcher records a refusal itself and backs off (3 failed nights: 7 days; 6: `blocked` and off).
- **`verified: false`: the right page is not established.** It is seeded with `active = false`, and its description says why.
- `former_urls`: addresses this source had before. The seeds give the existing row the new address, so its fetches and facts stay.
- `size_rank` is not typed: it is the decile (0 to 9) of the issuer's cards outstanding among the banks of the table. It only orders work.

`skipped` lists banks of the table that are deliberately left out, each with a `reason`.

## Changing it

1. A new issuer: add an entry. Take the address from the bank's own redirect or a link on its site, not from memory. Run `python3 db/seeds/issuers/check_urls.py --only <id> --write`.
2. A new month of the regulator's table: replace `rbi_bankwise.csv` (keep the columns and the source lines), run `python3 db/seeds/issuers/check_rbi.py`, and add or skip each bank it names.
3. `python3 db/seeds/build.py`, `python3 -m unittest discover -s db/seeds/tests`, `db/seeds/verify.sh`.
4. `0310` has been applied wherever the API has started with it. A later change reaches those databases only through `db/seeds/load.sh` or a new numbered seed file (next free: `0316`). `0310` adds missing issuers and index sources and fills `issuer_type`, `domains`, `size_rank` and an empty `website`; it never changes a name, and it never turns a source on or off after inserting it. `0314` does that for index sources: it moves `former_urls`, adds missing pages, and turns on a verified one only while its description still carries the mark it got when seeded inactive and it was never fetched, so one switched off or blocked later stays off. Once `0314` has been applied in production, the next change needs its own new file.
5. To turn on an index source that was seeded inactive, establish the page (it answers, or `confirmed_by`) and rebuild; a seed file is the durable way.

Never add a card or a card's document here. A card's page and documents are found by discover from the listing pages.

## Sitemap rules

The scraper also reads each bank's sitemap for cards' own pages (decisions.md P47; server-interfaces.md 4.4, "Sitemaps"). Its path rules are generic (`scraper/scraper/core/cardpaths.py`). `sitemaps.json` holds only what one bank's site does differently, by issuer id:

- `why` (required): what the site does.
- `sitemaps`: sitemap files to read instead of those robots.txt names (which it may leave out, or name a worldwide index for); https and on the issuer's `domains`.
- `include`: `{"path", "kind"}`: paths that are cards' pages although the generic rules say no. `kind` is `credit` or `debit`.
- `exclude`: paths that are not.
- `off`: a reason not to read this bank's sitemap at all; stands alone.

A pattern is matched in lower case without the page suffix; `*` is any text within one segment, a last `**` any number of segments. Never name a card: a rule says how pages are filed. `build.py` checks the file and writes `0315`, which updates only rules that differ. Once production has applied it, a changed rule needs a new numbered file.

## What is in it, 2026-12-25

- 58 entries: 55 banks of the regulator's table, 2 card companies (`sbi-card`, `bobcard`) and `onecard`, which is not an issuer (a co-brand programme of several banks; the SMS seed created the row, so it stays, with no type, no domains and no index source). 32 of the ids existed before; 26 are new.
- 97 index sources, all active: 79 answered HTTP 200 on their issuer's domain, 18 (9 issuers) refused the scraper and are confirmed by a web search. None is inactive.
- No address was typed from memory. Each website is where the bank's older address redirected, or was confirmed by a fetch; each listing page is a link on the bank's own site, a sibling path that was then fetched, or, for the sites that refuse automated requests, an address on the bank's domain returned by a web search (not fetched). `found_via` says which.

What is unverified or missing is in [../GAPS.md](../GAPS.md#issuer-registry).
