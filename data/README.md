# data

Last updated: 2026-12-25

`pack/` is the data pack the app ships: the floor a newer pack from the API replaces as a whole. The contract is [docs/specs/data-pack.md](../docs/specs/data-pack.md).

```sh
cd scraper
uv run scraper pack-bundle            # rewrite pack/manifest.json after any change below
uv run scraper pack-bundle --check    # fail on a stale manifest or a part that breaks its rules
uv run scraper pack-refresh --api URL --keys 'keyId=base64'   # catalog, rates, lounges and templates from the live pack
uv run scraper fx-rates               # newer exchange rates from the ECB; then pack-bundle
```

None of these needs a database or a signing key. `tools/spec-check` checks the same things without Python, and the signed fixture pack of `docs/specs/fixtures/pack/`.

## Files

| File | Comes from | To change it |
|---|---|---|
| `pack/manifest.json` | `pack-bundle`: unsigned, canonical | Never by hand |
| `pack/bank_senders.json` | `tools/sender-headers/gen.py`; on the server a newer list read at night replaces it (D111) | [its README](../tools/sender-headers/README.md) |
| `pack/sender_headers.bin` | the same | the same |
| `pack/catalog.json` | production, canonical | `pack-refresh` |
| `pack/lounges.json` | production, canonical | `pack-refresh` |
| `pack/templates.json` | production, canonical | `pack-refresh` |
| `pack/fx_rates.json` | the European Central Bank's reference rates, crossed to the rupee | `scraper fx-rates`, or `pack-refresh` |
| `pack/mcc.json` | edited by hand: one entry a line, `codes` by `code`, `ranges` by `from`, no overlap | Edit, then `pack-bundle` |
| `pack/merchant_rules.json` | edited by hand | Edit, then `pack-bundle` |
| `pack/scrub_rules.json` | edited by hand | Edit, then `pack-bundle`; fixtures and the API's copy change with it ([scrub-check.md](../docs/specs/scrub-check.md)) |
| `production-pack.json` | `pack-refresh`: the signed manifest as production served it; not packaged | Never by hand. Not there yet |

The app takes the pack from here at build time (`core-model` packages `data/pack/` as resources); no copy lives under `app/`.

## Where the bundled catalog, lounges and templates come from

Made by hand on 2026-12-25 (data-pack.md 12), before production served a pack:

- `catalog.json`: `GET /v1/catalog/5` (a route since removed), the latest snapshot (generated 2026-12-25T08:09:18Z), in canonical form. Before the conversion, its size, SHA-256 and signature were checked against the key `prod-2027-01`. Then `lounges`, `lounge_programmes` and `datasets` were taken out, which are no longer in a catalog (D108).
- `lounges.json`: only the one list that a card link of that catalog names (`axis-domestic-airport`), and no lounges. The 26 lounges of the snapshot are left out: all are on ICICI's list, which no card links to. The first `pack-refresh` brings production's.
- `templates.json`: `GET /v1/templates?since_version=0` (also removed; dataset version 130): the 115 active templates, none withdrawn, sorted by id, without `description` and `scrubbed_sample`. Every one is a hand-written template of `db/seeds/` with the same pattern; none was written from a user's message.

Until `production-pack.json` exists, nothing proves these three came from production, the manifest is version 1 of 2026-01-01, and a release build fails. Once production serves a pack (`GET /v1/pack/manifest` is no longer 404): `make pack-refresh KEYS='keyId=base64'`, read the diff (git keeps it for good, so look for a name or number in a new template's pattern), commit.

## Exchange rates (`pack/fx_rates.json`)

Source: European Central Bank, euro foreign exchange reference rates. Changed by us: crossed to the rupee, rounded to a millionth, and ten currencies with an official fixed rate added. First made on 2026-12-25 with `scraper fx-rates --history`: 281 days, 2025-11-19 to 2026-12-24. Terms, currencies and format: [data-pack.md](../docs/specs/data-pack.md) section 15.

## Merchant category codes (`pack/mcc.json`)

Hand-edited, and shipped as committed. What the table means and how extract uses it: data-pack.md section 9. The rules a change must keep are tested in `scraper/tests/extract/test_mcc_table.py`. After a change, run `scraper pack-bundle`.

**Sources**, all read on 2026-12-25. Codes are facts taken from them by number; every `name` is our own wording and no text was copied.

| Source | Edition | Used for |
|---|---|---|
| [Visa Merchant Data Standards Manual](https://usa.visa.com/dam/VCOM/download/merchants/visa-merchant-data-standards-manual.pdf), section 2 | October 2026 | Every general code it lists, and the edges of the ranges |
| [Citi, Merchant Category Codes](https://citi.com/tts/solutions/commercial-cards/assets/docs/govt/Merchant-Category-Codes.pdf) | undated | Codes it marks as Mastercard's only, and old codes one processor still carries |
| UnionPay International, [Merchant Category Code Manual](https://www.ktc.co.th/pub/media/sites/cs/assets/support/download/document/UnionPay-International-Merchant-Category-Code-Manual.pdf), as published by KTC | undated | The edges of the ranges |
| JCB, [Merchant Category Code](https://www.ktc.co.th/pub/media/sites/cs/assets/support/download/document/JCB-Merchant-Category-Code.pdf), as published by KTC | undated | 5974, which the lists above leave out |
| Issuers' own lists recorded in [catalog-schema.md](../docs/specs/catalog-schema.md), Spend category | read 2026-12-24 | Codes a bank prints that neither list above has |
| [Kotak, list of MCCs](https://www.kotak.bank.in/content/dam/Kotak/gsfcfiles/credit-cards/list-of-mccs-with-respect-to-revised-fees-and-rewards_june_01_2025.pdf) and [AU, excluded MCCs](https://www.au.bank.in/pdf/commercial-credit-card/Excluded-MCCs-Business-Cashback-Card.pdf) | June 2025; undated | Checking that real exclusion lists resolve |

- **Not read:** Mastercard's own Quick Reference Booklet. Its site refuses automated downloads. A code only Mastercard has, and Citi's list lacks, is therefore missing.
- **Left out:** 6236 in Citi's list, one airline's name among the bank codes.
- **From issuers only**, in neither list: 1361, 4815, 4896, 4897, 4901, 4902, 5412, 5416, 5417, 5555, 6399, 7014, 7407, 8493, 8494, 9313. Their category is the group the bank puts them in, and none is `main`.
- **ICICI also lists 3333 as grocery, 3851 as fuel, and 3886 and 3887 as utility.** The networks use those numbers for airlines and hotels, so the ranges decide.

**Ranges** are the blocks the networks set aside, as UnionPay's manual heads them: airlines 3000 to 3350, car hire 3351 to 3500, hotels 3501 to 3999. Visa's entry for 4511 also calls 3000 to 3350 the airlines' block. Not every number in a block has a company yet: Visa names airlines up to 3308, car hire up to 3441 and hotels up to 3886, with gaps between, and UnionPay leaves out 3998. A number with no company still finds its block's entry. Older lists (Citi's headings: 3000 to 3299, 3300 to 3499, 3500 to 3999) put 3300 to 3350 under car hire; Visa has had airlines there since.

**`category`** follows what each category covers in catalog-schema.md, then the group issuers put the code in (5983 is fuel, 5271 rent). `null` where neither says.

**`main`** asks: if a card's terms name this code and nothing else, do they name the whole category?

- Yes for the shop everybody means by the word (5541 and 5542 fuel, 5411 groceries, 5812 dining, 5912 pharmacy, 5944 jewellery), for a code that is the category (4784 tolls, 6513 rent, 9311 tax), and for the general code of a kind (4814 telecom, 4900 utilities, 9399 government, 8398 donations).
- No for a part: 7523 parking, 5814 fast food, 9222 fines, 4899 cable and DTH.
- No where in doubt. 5262 is only for marketplaces registered with the network, and most online shops have another code. 6381 is an old code of one processor, and lists that have it print 6300 too.
- No category has a main code only because it needs one. Education, travel, transport, healthcare, entertainment and clothing have none: each of their codes is one part (schools, hotels, cabs, hospitals, cinemas, shoes). Terms that print such codes often name the category in words too, and the words count; when they print codes alone, only education is excluded, by its `core` codes (below); for the others the codes are kept and shown.
- **`core`** (D109): a list with all of 8211, 8220, 8241, 8244, 8249 and 8299 names education. Kotak and AU both print exactly these six. 7911, 8493 and 8494 are ICICI's additions and not needed. One missing code means no category. The other categories have no such set that banks agree on.
- 6540 covers wallets and prepaid cards; it stands for `wallet_load`, and `gift_cards` has no code.
