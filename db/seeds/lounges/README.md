# Lounge seed

Seed data for the merged lounge database (decision D8): airport and railway lounges in India, which access programmes admit each one, and where every list came from. Shaped for the lounge tables in `db/migrations/0001_init.sql` (`lounge_programmes`, `sources`, `lounges`, `lounge_aliases`, `programme_lounges`) and the lounge section of `docs/specs/catalog-schema.md`.

The first lists were read on **2026-12-23**, those of `0316` on **2026-12-25** (Axis Set B on 2026-12-23). Gaps and open questions are in [db/seeds/GAPS.md](../GAPS.md).

## What this seed is, and what it is not

**Seeded lounges do not reach the phone by themselves.** The snapshot builder leaves out every lounge programme with no citation, and every lounge with no cited `programme_lounges` row (server-interfaces.md 4.4). Every `programme_lounges` row here has `fact_id` NULL, so a row is cited only once the owner confirms it on the internal review page (`/lounges`, decisions.md D70) or a published fact backs it. A confirmed row is cited from `../0210_lounge_seed_documents.sql` or `../0316_lounge_lists.sql`, which this script also writes: the list's URL, the sha256 of the bytes read and the read date, with the row's `raw_name` as the quote.

What the seed does give (decision P3, "a starting point before the scraper has run"):

1. **Source registration.** Every list is a `sources` row (or already one in `db/seeds/catalog`). The nightly fetch picks them up, and extract turns each lounge into a `lounge_listing` fact with a literal quote.
2. **A matching baseline.** When those facts are published, the lounges stage matches each one against the seeded `lounges` and `lounge_aliases`. It then upserts the seeded `programme_lounges` row with the fact's id and dates, because the seeded row overlaps the fact's period (`stage._upsert_dated`). From then on the lounge carries a citation and is published. Without the seed, the stage would build the merged database from scratch on the first night, and every cross-list merge decision recorded here would be lost.
3. **A reviewed merge.** `merged-lounges.csv` is the merged database for a person to read, with every judgement flagged.

`ScraperCompatibilityTest` in `test_build_seed.py` checks point 2 against the scraper's own matcher (see "Matching the scraper" below).

4. **Owner-confirmable rows.** Each seeded row can be confirmed or rejected by the owner on the review page; confirmed rows are published with the seed-document citation above (D70). Unconfirmed rows never are.

## Files

| File | What it is |
|---|---|
| `../0210_lounge_seed_documents.sql` | Generated: one `seed_documents` row per list document (sha256 and read time), the citation basis for owner-confirmed rows |
| `../0316_lounge_lists.sql` | Generated: the lists added on 2026-12-25 (programmes, sources, seed documents, lounges, aliases, memberships), `issuer_id` and `label` for the older programmes, and Axis's split. A database that has `0200` already gets the new lists from it; a fresh one gets both. In `sources.json` its entries come last and carry `"seed": "0316"`; the next addition needs a new file, because a seed file is applied once |
| `sources.json` | Programmes this seed defines, programmes it uses from `db/seeds/catalog` (`external_programmes`), and one entry per published list: URL, date read, sha256 of the bytes read, effective date, whether it is a primary source, and who registers the source document (`source_owner`) |
| `lists/*.csv` | One row per listing, transcribed from the source document. Columns: `ref` (row number or lounge code in the source), `raw_name`, `raw_terminal` (the source's own terminal or platform text, nothing added), `kind`, `location_code`, `location_name`, `city`, `terminal` (normalised: `T1`, `T1B`, `PF16`, or empty), `zone`, `canonical_name` (only when the merged name differs from `raw_name`), `inferred`, `note` |
| `build_seed.py` | Validates the inputs, merges listings into lounges, writes the outputs. Standard library only |
| `../0200_lounges.sql` | Generated, at the top level of `db/seeds`. The SQL to load. Never edit by hand |
| `merged-lounges.csv` | Generated. The merged lounge database, for review, with an `inferred` column per lounge |
| `load.sh` | Kept for existing callers: checks the outputs are current, then loads every seed through `db/seeds/load.sh` |
| `verify.sh` | Starts a throwaway Postgres container and applies `db/migrations`. Checks that `0200_lounges.sql` refuses to load without the catalog seed, then loads every seed twice through `db/seeds/load.sh`, checks counts and constraints, and removes the container |
| `test_build_seed.py` | Unit tests for the builder, invariants of the committed data, and the scraper compatibility test |

## Use

```sh
cd db/seeds/lounges
python3 build_seed.py                   # after editing sources.json or lists/
python3 -m unittest test_build_seed     # tests (skips the scraper compatibility test)
uv run --project ../../../scraper --frozen python -m unittest test_build_seed   # all tests
./verify.sh                             # needs Docker
DATABASE_URL=postgres://... ./load.sh   # load into a real database
```

The seed is safe to apply more than once: every insert skips rows that already exist. It contains no `BEGIN`/`COMMIT`, so it can run inside the API runner's transaction.

**Order: after the catalog seed.** Five of the lists belong to programmes and documents that the catalog seed registers (`icici-domestic-airport`, `icici-railway`, `axis-domestic-airport`, `au-railway`, `hdfc-debit-airport`). This seed does not redefine them. Its first statement raises `lounge seed: apply db/seeds/catalog first` if they are missing.

**Loading.** The SQL is `db/seeds/0200_lounges.sql`, at the top level where the API's migration runner applies it, after the catalog seed (`0100`–`0140`) and before the SMS seed (`0300`). Load everything with `db/seeds/load.sh`.

## Sources

| Programme id | List | Kind | Lounges | Verification |
|---|---|---|---|---|
| `visa-india-domestic-lounges` | [Visa India participating airport lounges PDF](https://www.visa.co.in/content/dam/VCOM/regional/ap/india/global-elements/documents/in-participating-airport-lounges.pdf), main "Domestic Lounge Programme" table | network | 80 of 83 | primary |
| `visa-india-domestic-lounges-scb` | Same PDF, second table headed "Domestic Lounge Programme StandardChartered Bank" | network | 58 of 60 | primary |
| `sbi-card-domestic-lounges` | [SBI Card lounge benefits PDF](https://www.sbicard.com/sbi-card-en/assets/docs/pdf/lounge-benefits.pdf), "List of participating Domestic Airport Lounges - w.e.f. 10 Jan'26" | issuer | 16 | primary |
| `sbi-card-irctc-railway-lounges` | [SBI Card railway lounge programme FAQ](https://www.sbicard.com/sbi-card-en/assets/docs/pdf/personal/cards/railway-lounge-programme-faq.pdf) | issuer | 5 | primary |
| `rbl-irctc-executive-lounges` | [RBL Bank IRCTC Executive Lounge list](https://webassets.rbl.bank.in/document/credit-cards/irctc-executive-lounge-list.pdf) | issuer | 9 of 10 | primary |
| `bobcard-irctc-railway-lounges` | [RuPay IRCTC BOBCARD lounge program](https://media.bobcard.co.in/media/ur3maxhv/rupay-irctc-bobcard-lounge-program.pdf) | issuer | 6 | primary |
| `icici-domestic-airport` (catalog) | [ICICI Bank consolidated domestic airport lounge list](https://www.icici.bank.in/content/dam/icicibank/india/managed-assets/revamp-page-images/docs/pdf/domestic_consolidated_lounge_list-1.pdf), "Last updated on November, 2026" | issuer | 86 | primary |
| `icici-railway` (catalog) | [ICICI Bank Railway Lounge Programme](https://www.icici.bank.in/content/dam/icicibank/icici-assets/personal-banking/railway-lounge-programme.pdf), "Last updated on Dec, 2026" | issuer | 25 | primary |
| `axis-domestic-airport` (catalog) | [Axis Bank domestic airport lounge access program](https://www.axis.bank.in/docs/default-source/default-document-library/axis-bank-airport-lounge-access-program.pdf), Set A | issuer | 12 | primary |
| `axis-domestic-airport-set-b` | The same PDF, Set B | issuer | 21 | primary |
| `hdfc-debit-airport` (catalog) | [HDFC Bank airport lounge access on debit cards](https://www.hdfc.bank.in/debit-cards/services/airport-lounge-access-on-debit-cards) (HTML table) | issuer | 11 of 12 | primary |
| `au-railway` (catalog) | [DreamFolks partner lounges page](https://info.dreamfolks.com/partner-lounges?filter=QXAxaXdab1gvQWRXTE5KRWNXMkNNUT09&service_id=VEhLUGxiZUJ2TkN3OUgyNlJxZUhSQT09), linked as "All cards (Railways)" from [AU's railway lounge PDF](https://www.au.bank.in/pdf/ixigo-railway-lounge.pdf) | aggregator page named by the issuer | 6 of 9 | primary (the issuer's own pointer) |
| `sbi-card-domestic-lounges-set-b` | [SBI Card: Airport lounge access, Set B list of participating Domestic Airport Lounges - w.e.f. 10 Jan'26](https://www.sbicard.com/en/personal/benefits/airport-lounge-access.page) | issuer | 29 of 30 | primary |
| `mastercard-india-lounges` | [Mastercard India Lounge Program (67 Lounge List), as published by Jammu and Kashmir Bank for its World debit card](https://jkb.bank.in/sites/default/files/World%20Debit.pdf) | network, printed by a bank (tier 3) | 63 of 67 | primary (J&K Bank copy) |
| `mastercard-india-lounges-25` | [Mastercard India Lounge Program (25 Lounge List), as published by Jammu and Kashmir Bank for its Platinum debit card](https://jkb.bank.in/sites/default/files/Platinum%20Debit.pdf) | network, printed by a bank (tier 3) | 25 | primary (J&K Bank copy) |
| `axis-mastercard-lounges` | [Axis Bank: Mastercard Airport Lounge List](https://www.axis.bank.in/docs/default-source/default-document-library/lounge-list-mastercard.pdf) | issuer | 70 of 74 | primary |
| `amex-platinum-travel-lounges` | [American Express: Eligible Lounges for American Express Platinum Travel Credit Card](https://www.americanexpress.com/content/dam/amex/in/legal/other-disclosures/Platinum-Travel-Lounge-List.pdf) | issuer | 16 | primary |
| `amex-platinum-reserve-lounges` | [American Express: Eligible Lounges for American Express Platinum Reserve Credit Card](https://www.americanexpress.com/content/dam/amex/in/legal-disclosures/Lounge-list-Platres.pdf) | issuer | 23 | primary |
| `hdfc-tata-neu-infinity-lounges` | [HDFC Bank: Complimentary Domestic Airport Lounge Access, Tata Neu Infinity HDFC Bank Credit Card](https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/tata-neu-infinity-credit-card/pdf/complimentary-domestic-airport-lounge-access-tata-neu-infinity.pdf) | issuer | 21 | primary |
| `hdfc-tata-neu-plus-lounges` | [HDFC Bank: Complimentary Domestic Airport Lounge Access, Tata Neu Plus HDFC Bank Credit Card](https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/tata-neu-plus-hdfc-bank-credit-card/pdfs/complimentary-domestic-airport-lounge-access-tata-neu-plus.pdf) | issuer | 15 | primary |
| `hdfc-phonepe-ultimo-lounges` | [HDFC Bank: PhonePe HDFC Bank Ultimo Credit Card, Complimentary Domestic Airport Lounge Access TnCs](https://www.hdfc.bank.in/content/dam/hdfcbankpws/in/en/personal-banking/discover-products/cards/credit-cards/phonepe-hdfc-bank-ultimo-credit-card/phonepe-ultimo-cc-lounge-access-t-and-cs.pdf) | issuer | 13 | primary |
| `hdfc-rupay-debit-lounges` | [HDFC Bank: Airport Lounge Access on RuPay Debit Cards (lounge table)](https://www.hdfc.bank.in/debit-cards/services/airport-lounge-access-on-rupay-debit-cards) | issuer | 11 | primary |
| `indusind-lounges-indulge-pioneer` | [IndusInd Bank: Credit Cards Domestic Airport Lounge Access Program, first list (Indulge, Pioneer Heritage, Private and Legacy, Crest, Solitaire, Avios Infinite, Club Vistara, Bajaj Tiger)](https://www.indusind.bank.in/content/dam/indusind-corporate/Other/Airport-Lounge-Access-Program.pdf) | issuer | 63 | primary |
| `indusind-lounges-pinnacle-cashin` | [IndusInd Bank: Credit Cards Domestic Airport Lounge Access Program, second list (Pinnacle, Cashin Plus)](https://www.indusind.bank.in/content/dam/indusind-corporate/Other/Airport-Lounge-Access-Program.pdf) | issuer | 32 | primary |
| `indusind-lounges-amex` | [IndusInd Bank: Credit Cards Domestic Airport Lounge Access Program, third list (Amex Credit Card)](https://www.indusind.bank.in/content/dam/indusind-corporate/Other/Airport-Lounge-Access-Program.pdf) | issuer | 41 | primary |

"(catalog)" means the programme and its source document are registered by `db/seeds/catalog`. This seed only adds the lounges. The DreamFolks page is a new `sources` row (tier 3, `lounge_programme_page`), because AU's PDF lists no lounges itself. It was read at `info.dreamfolks.in`, which now redirects to `info.dreamfolks.com`; the list's `former_urls` in `sources.json` records the old URL, and `0312_moved_source_urls.sql` (and the first statement of `0200`) gives the existing row the new one, keeping its id. Use `former_urls` whenever a list's document moves host: the scraper follows no redirect off a source's own host unless it is the issuer's.

Corroborating documents read the same day (not loaded as lists): IRCTC's press release on executive lounges ([PDF](https://irctc.com/assets/images/Press%20Releas%20on%20Executive%20lounge%20_Eng.pdf), September 2021: executive lounges at New Delhi Platforms 1 and 16, Agra, Jaipur, Sealdah, Ahmedabad, Madurai), IRCTC's [New Delhi lounge FAQ](https://www.irctctourism.com/LoungeHTML/Lounge_FAQS_NDLS.htm) (Platform 1 lounge "temporary closed for maintenance from 20-Jan-26"), and RBL's [IRCTC lounge programme FAQ](https://webassets.rbl.bank.in/document/credit-cards/irctc-cc-complimentary-railway-lounge-access.pdf).

Every list here is the card network's or the issuer's own document, or the page the issuer points to, so nothing is marked unverified at list level. Facts that a list does not state are flagged per row:

- **`inferred` column.** A `;` list of `terminal`, `zone`, `name` and `location_code`. Each one names a field of the row that the source does not state, or contradicts, so that we chose the value. The `note` says where the value came from. `merged-lounges.csv` carries the flags into its own `inferred` column (`<programme> <ref>: <fields>`). Typical cases: a list gives "Terminal 1" where the other lists give no terminal number for a one-terminal airport, so the row is kept with no terminal to merge (`terminal`). A list calls a lounge "080 Lounge" and we merged it with "080 Domestic Lounge" (`name`). RBL gives only the city, and the station comes from the ICICI and DreamFolks lists (`location_code`).
- **Location codes.** The lists name cities, airports and stations, not codes. We assigned every IATA and station code. The Visa lounge codes (`BLR9`, `DEL01`, …) start with the IATA code in almost every case, which corroborates them. Station codes are standard Indian Railways codes but were not checked against an official list. The low-confidence ones are named in ../GAPS.md.
- **Bhogapuram (`VTZ`).** The Visa list uses lounge codes `VOX01`/`VOX02`. The IATA code `VTZ` moved to the new Bhogapuram airport in August 2026. That comes from press reports and airline releases, so it is unverified.
- **Arrival lounges with no zone.** Visa lists Bengaluru `BLR12` ("International/ Domestic Arrival") and Mumbai `BOM07`/`BOM08` ("Arrival"). The schema needs domestic or international, and the zone decides which quota the phone charges. They are **left out** (../GAPS.md) rather than given a guessed zone.

Lists found but not loaded because they are out of date: Axis Bank's Mastercard corporate list ("Valid till 31st December 2024"; its December 2026 list is loaded), RBL's debit card lounge list ("Updated as on 1st September 2025", before DreamFolks left domestic airport lounges), and IDFC FIRST's RuPay domestic list (it names Plaza Premium lounges at Hyderabad and gives a Hyderabad address for a Bengaluru lounge). More of them: ../GAPS.md.

## What changed in 2025 and 2026

Checked on 2026-12-23. Where only press reports support a point, it says so.

- **DreamFolks left domestic airport lounges in September 2025.** DreamFolks told the stock exchanges that it had discontinued domestic airport lounge services to its clients, a few days after Travel Food Services ended its contract (press reports, September 2025). Banks moved elsewhere: IDFC FIRST to Elite Assist (a Travel Food Services subsidiary) from mid-September 2025, and some issuers to Adani Digital at Adani-run airports (press reports). DreamFolks still runs *railway* lounge programmes in 2026. AU's railway programme PDF points to a DreamFolks partner-lounge page as its list. RBL's IRCTC terms record usage "via DreamFolks provided System". IDFC FIRST's railway terms authorise cards on "DreamFolks electronic terminals". So a card's railway access can still run through DreamFolks while its airport access does not.
- **Networks and issuers now publish their own lists.** Visa India's list is organised by lounge operator rather than aggregator (Encalm, Travel Club, Adani, 080, Primus and others). SBI Card's list is stated to be "managed by network partners" (Mastercard, RuPay, Visa). It was cut to 16 lounges from 10 January 2026, together with a cut from 8 to 4 visits a year on its fee-1,499 cards. ICICI publishes one consolidated list for Visa, Mastercard, Amex and RuPay variants (updated November 2026). Axis splits its lounges into Set A and Set B by card.
- **Voucher-based access.** HDFC Bank moved debit card lounge access from card swipes to digital vouchers from 10 January 2026 (its own page: physical debit card access "will no longer be accepted", except RuPay debit cards; spend gate raised from Rs 5,000 to Rs 10,000 a quarter). HDFC's RuPay Platinum debit card FAQ describes spend-based vouchers from April 2026. Several HDFC credit cards (for example Millennia, per the catalog seed's sources) issue lounge vouchers on quarterly milestones. For the app, this means the voucher SMS is the signal of a lounge entitlement or visit, not a small card swipe (architecture.md event type "lounge voucher issued").
- **RuPay Platinum debit cards.** Press reports say NPCI told issuers to end unconditional lounge access on RuPay Platinum debit cards from 1 April 2026, while RuPay Select keeps it. rupay.co.in refused every automated request (HTTP 403), so this is not confirmed from NPCI directly.
- **Railway lounges.** IRCTC runs executive lounges at a handful of stations. Cards admit you through issuer programmes: IRCTC co-brand cards from SBI, RBL, BOBCARD and HDFC, plus the ICICI and AU lists loaded here. ICICI's list adds private operators (INEJ Digital Lounge, Namah, Konkan Railway station lounges). IRCTC's FAQ says New Delhi Platform 1 closed for maintenance from 20 January 2026. The lounge is still seeded as `active`, because the closure is stated as temporary. DreamFolks marks the three Asansol outlets Non-Operational for AU; RBL and ICICI still list them.

## Naming and merging

Merging follows server-interfaces.md 4.4: the same lounge across lists is matched on kind, location code, terminal and `normalise_lounge_name(name)`. Lounge ids are `<code>-<terminal or x>-<normalised name>`. Choices beyond the spec, each visible in the data:

1. **Same name, same terminal, different zone.** When this seed was built the table's identity (`lounges_identity_uq`) had no zone. Yet Hyderabad T1, Delhi T3, Goa (Mopa) T1, Bhogapuram, Pune, Chandigarh, Bengaluru T2 (080 VIP), Kolkata T2, Noida and Srinagar each have a domestic and an international lounge under one name. The builder names the international one `<name> (International)`. Its aliases keep the raw name (`match_method = 'manual'`). The stage compares a listing with every alias name of a lounge and rejects a lounge in another zone, so an international listing under the raw name matches the renamed lounge (tested). Zone is part of the identity since migration 0005, but the names stay: ids already loaded must not change.
2. **Two outlets with one name in one zone**: Amritsar's two domestic Costa Coffee outlets, Guwahati's two "The Lounge" rooms, Delhi T3's Encalm arrival lounge, and ICICI's two domestic Elysian lounges in Pune. Each gets a qualifier taken from the source's own address column, set in `canonical_name`.
3. **Terminals as the source writes them.** Mumbai `T1B`/`T1C` stay `T1B`/`T1C`, as the scraper's `normalise_terminal` reads them. "Domestic Terminal", "Main Terminal", "NA" and similar become no terminal. A few rows contradict themselves (terminal column against name or address). The fix is flagged `terminal` in `inferred`, with the reason in the row's `note`.
4. **Railway platforms are terminals written `PF<n>`** (`PF1`, `PF16`). New Delhi has two IRCTC lounges (Platforms 1 and 16) that would otherwise collide. "Platform 6 -7" (Chennai Central) and "NA" give no terminal. A list may say only "Executive lounge" at a station where IRCTC confirms its own lounge. Such a listing is mapped to "IRCTC Executive Lounge" and flagged `name`.
5. **One room under two names** is one lounge when a document says so, never because the names look alike. `0200` once loaded Bengaluru T1's "BLR Domestic Lounge" beside the "080 Domestic Lounge - East": HDFC's Tata Neu lists print "080 Domestic Lounge East (erstwhile BLR Lounge)", and code `BLR104` is the first name on Mastercard's and IndusInd's lists and the second on Visa's. `SAME_ROOMS` in `build_seed.py` names the old id: `0316` moves its rows, names and exceptions to the room that stays, decisions included, and closes it.

**Aliases** store the source's terminal text in `raw_terminal`, and nothing else (for example `Terminal 1`, `Domestic Departure T1c`, `Platform 16`). The stage looks aliases up by (programme, location code, terminal, normalised name), and an alias carries no zone. So where one programme's list has two listings with the same key, neither alias keeps the bare key: the key would be ambiguous and could send a listing to the wrong lounge. Both are qualified instead, with the zone (`Terminal 1 | international`) when that tells them apart, otherwise with the row ref (`Main Terminal | ref 75`). Their names still reach the stage's name comparison, which does check zone.

`programme_lounges.effective_from` is the list's effective date where it states a full one (SBI: 2026-01-10), else NULL. Dates given without a day, or for only part of a list (ICICI's "November, 2026", Axis's 1 June 2023 and 1 November 2024), are in the notes.

## Matching the scraper

`ScraperCompatibilityTest` loads the seed into the scraper's `LoungeIndex` the way `stage._load_index` does. It then plans every seeded listing as an extracted fact, with the terminal written the way the extract prompt asks (`"T1"`). All of them match their own seeded lounge, with two exceptions. Listings the source names identically to another outlet in the same place go to review, which is the right answer (Costa Coffee, The Lounge, Elysian and Delhi T3 Encalm above). The O’Vetra lounges go to review because of a scraper normaliser difference (../GAPS.md). The test also checks that wherever the scraper can read a source's terminal text, it reads it as the seed does.

## Relation to the rest of the system

- `lounge_programmes` and `sources` are seed-owned (server-interfaces.md 4.3), so this directory writing them is normal. The catalog seed (`db/seeds/catalog`) owns `rupay-lounge`, `priority-pass` and the five issuer programmes above. This seed does not redefine them.
- `lounges`, `lounge_aliases` and `programme_lounges` are normally written by the scraper's lounges stage. See "What this seed is" above.
- No `card_programmes` rows. Those link card products to rule series and are written by the lounges stage from `card_programme` facts.
- No personal data anywhere: lounge names, operators, airports and stations only.
