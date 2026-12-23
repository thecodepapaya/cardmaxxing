# Gaps

What this seed does not cover, and listings left out on purpose. No lounge was added from memory or from a secondary source. Checked 2026-12-23.

## Seeded lounges are not in the catalog until the scraper runs

Every seeded `programme_lounges` row has `fact_id` NULL. The snapshot keeps only lounges and programmes with a citation from a published fact (server-interfaces.md 4.4). So none of the 139 seeded lounges, and none of the six seeded programmes, is in a snapshot until the scraper has fetched these sources and published `lounge_listing` facts. The seed registers the sources and gives the lounges stage a merged baseline to match against (README, "What this seed is"). It is not catalog content on its own.

## Programmes with no lounge list

| Programme | Why | What would close it |
|---|---|---|
| Mastercard India lounge programme (`mastercard-india-lounges`) | No Mastercard-published India list found. Mastercard's lounge finder (airport.mastercard.com) needs a login. Bank-hosted copies are old: Axis "Valid till 31st December 2024", IndusInd 2020 to 2021, and Bandhan's 2025 URL now returns 404. | A current issuer list for a named Mastercard card (for example SBI Card's Mastercard list, which its lounge page links to) |
| RuPay lounges (`rupay-lounge`, catalog seed) | rupay.co.in returned HTTP 403 for `/lounges`, `/rupay-exclusive-lounge` and the terms PDF. The bank-hosted RuPay lists found are dated 2022 or predate the April 2026 changes. | A browser-based fetch of rupay.co.in/lounges, or a 2026 issuer list for a RuPay card |
| Priority Pass (`priority-pass`, catalog seed) | The lounge finder is script-driven and has no downloadable list. | A per-airport fetch of the Priority Pass site for Indian airports |
| DreamFolks | Not seeded as a programme. It left domestic airport lounges in September 2025. It appears in 2026 only as the operator of railway programmes (AU's list is a DreamFolks page, loaded under `au-railway`). | An issuer list that names DreamFolks as the programme |
| Visa Airport Companion, Mastercard Travel Pass and other international programmes | Not researched in this pass. | Issuer terms naming the programme, then the programme's India list |

## Which card uses which list

- **No `card_programmes` rows.** The links from card products to these programmes, and the `rule_series` each spends, come from `card_programme` facts through the lounges stage. The Visa, SBI, RBL and BOBCARD programmes seeded here match no catalog card until such a fact exists. The catalog's Visa cards (HDFC Millennia, AU ixigo, HSBC) are an example. Whether they use Visa's list, and under which rule series, is not stated in any document read here. Millennia's own PDF describes vouchers, not the Visa list.
- **Axis Set A and Set B.** Axis assigns each card to Set A (11 list entries, 12 lounges, since one entry names Chennai T1 lounges A and B) or Set B (20 entries, 21 lounges, a superset of Set A). The catalog has one programme, `axis-domestic-airport`, so the union is loaded under it and each row's note says "Sets A and B" or "Set B only". A Set A card is therefore shown 9 lounges too many until the catalog splits the programme (for example `axis-domestic-airport-set-a` and `-set-b`). The footnote exception, where Olympus, Primus and Horizon cards use an 080 lounge in Bengaluru T1 instead of the BLR Domestic Lounge, is not modelled.
- **ICICI starred lounges.** Four ICICI rows are marked `*`: complimentary only for the Diamant, Emeralde Private Metal and Times Black cards (080 VIP Lounge ×3 in Bengaluru and Prive Lounge in Delhi T1). They are loaded under `icici-domestic-airport` like the rest, with the restriction in the note. The same programme-granularity problem applies.

## Listings left out

| List | Row | Outlet | Why left out |
|---|---|---|---|
| Visa main and Standard Chartered tables | `BLR12` | 080 Arrival, Bengaluru T2, "International/ Domestic Arrival" | Zone not stated, and the schema needs one. The zone decides which quota the phone charges |
| Visa main and Standard Chartered tables | `BOM07`, `BOM08` | Aviserv East / West Lounge, Mumbai T2, "Arrival" | Same |
| RBL IRCTC list | 10 | IRCTC Executive Lounge, Bhopal, Platform 1 | Bhopal has two major stations. ICICI's only Bhopal entry on Platform 1 is "The Stuti Luxury Lounge", a different name |
| HDFC debit page | 2 | Travel Club, Chennai T1, domestic | T1 has two Travel Club lounges (A and B); the row does not say which |
| DreamFolks page (AU) | 1 to 3 | Premium, Beverage and Refreshing Lounge, Asansol | Marked Non-Operational on the page (RBL and ICICI still list them) |

The other four RBL rows that an earlier version left out (Chennai, Delhi, Kolkata, Varanasi) are now loaded. ICICI's and DreamFolks' lists give the same outlet, city and platform with the station named, so the station is flagged `location_code` in `inferred`.

## Data questions inside the loaded lists

- **Possible duplicates kept apart.** These pairs may be one room, but no list says so: ICICI's Kolkata Travel Club lounges in T2 against Visa's and SBI's in T1; ICICI's O’Vetra International at Trichy T1 against Visa's at T2; ICICI's two domestic Elysian lounges in Pune (first floor, ground floor) against Visa's and SBI's single Elysian Lounge; ICICI's "Adani lounge - Premium Loyalty" against Visa's Adani Lounge at Ahmedabad T1; ICICI's Adani Silver Lounge against Visa's Adani Lounge at Navi Mumbai; SBI's "Adani East Lounge" against Visa's "Adani Silver Lounge" at Mumbai T2; and Sealdah Platform 8 (ICICI, RBL, DreamFolks) against Platform 1 (BOBCARD). A reviewer can merge any pair with a `manual` alias.
- **Merges we made on our judgement** are flagged `name` or `terminal` in `inferred`, with the reason in the note. Examples: ICICI "080 Lounge" merged into "080 Domestic Lounge" and "080 International Lounge", "Zesto Lounge" into Visa's "Zesto Execustive Lounge", and the single-terminal airports where ICICI says "Terminal 1" and Visa gives none.
- **Rows that contradict themselves**, loaded as the terminal or zone column states, with a note: ICICI Calicut (column T1, address T2), Lucknow Budweiser (column International, address Domestic), Siliguri Take Off Bar (column Domestic, address International), Delhi Prive Lounge (column T1, address T2), Noida international (address repeats the domestic text); Visa `GOI02` (address repeats the domestic lounge's).
- **Jaipur `JAI01`.** The Visa main table gives Terminal 2. The Standard Chartered table gives Terminal 1 for the same lounge code. Loaded as T2 in both (`inferred: terminal` on the second).
- **Chennai `MAA02` and Delhi `DEL02`.** The Visa main table's terminal column contradicts the lounge name or address (and, for DEL02, the Standard Chartered table). Loaded as T2 (`inferred: terminal`).
- **Delhi T3 domestic.** SBI's, ICICI's, Axis's and HDFC's "Encalm Lounge, Domestic T3" rows are matched to Visa's departure lounge (`DEL03`), not the arrival lounge (`DEL05`), because their addresses or context say departure. The arrival lounge has the same raw name, so the scraper's matcher sends these listings to review. Review is correct here: the name alone cannot tell the two lounges apart.
- **SBI railway, Madurai.** The SBI FAQ gives no platform. PF1 comes from the RBL, ICICI and DreamFolks lists (`inferred: name;terminal`).
- **List dates.** Visa's list and the SBI, RBL and BOBCARD railway lists are undated, so `programme_lounges.effective_from` is NULL. ICICI gives a month and no day. BOBCARD's list still mentions covid-era takeaway rules and may be older than it looks.
- **New Delhi Platform 1.** IRCTC's FAQ says it is "temporary closed for maintenance from 20-Jan-26". Still `active`. ICICI marks the Mumbai T1C Travel Club lounge as temporarily closed. Still `active`.
- **Low-confidence station codes.** Assigned from general knowledge of Indian Railways codes and not checked against an official list: `BYNR` (Byndoor), `CHI` (Chiplun), `KHED` (Khed), `KRMI` (Karmali), `THVM` (Thivim), `UD` (Udupi), `DWK` (Dwarka). A wrong code only stops a later scraped listing from matching. The scraper then sends it to review rather than merging it wrongly.

## Spec and scraper gaps found

These are outside this directory. They are listed here for the spec and scraper owners.

- **Citations for seeded rows** (server-interfaces.md 4.4, snapshot). One option for showing seeded lounges before the first scraper run: cite a `programme_lounges` row with NULL `fact_id` from its programme's seed `sources` row (url, sha256 and read date as data). Not adopted; the seed is a matching baseline for now (top of this file).
- **Lounge identity has no zone.** `lounges_identity_uq`, `lounge_aliases_identity_uq`, the stage's alias lookup and `_identity_clash` all ignore zone. Adding `zone` to the lounge identity would remove the "(International)" renaming. Adding it to the alias key would remove the zone qualifiers on aliases.
- **Railway platforms.** The schema has no platform field. This seed writes platforms as terminals `PF<n>`. The scraper's `normalise_terminal("Platform 16")` returns None ("PLATFORM16" is longer than 8 characters), and the extract prompt asks for terminals like "T1". A railway listing therefore matches a seeded lounge only if the extract writes `PF16`. Suggested: teach `normalise_terminal` "Platform N" → `PFN`, say so in catalog-schema.md, and give the prompt a railway example.
- **Name normaliser** (`scraper/scraper/lounges/normalise.py`). It drops every non-ASCII character (`O’Vetra` → `ovetra`). The spec text and this seed turn it into a space (`o vetra`). The O’Vetra listings go to review until the scraper drops only combining marks. Shared test vector: `"O\u2019Vetra Domestic Lounge"` → `"o vetra domestic lounge"`.
- **Seeds in subdirectories are not applied.** `platform.Migrate` reads `SEEDS_DIR/*.sql` only. This seed and `db/seeds/catalog` both live in subdirectories, and this one must run after the catalog seed. Either the runner reads subdirectories in sorted order (recording `seed:<dir>/<file>`), or integration copies this file to a top-level name that sorts after the catalog seed.
