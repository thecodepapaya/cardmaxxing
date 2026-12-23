# Lounge seed

Seed data for the merged lounge database (decision D8): airport and railway lounges in India, which access programmes admit each one, and where every list came from. Shaped for the lounge tables in `db/migrations/0001_init.sql` (`lounge_programmes`, `sources`, `lounges`, `lounge_aliases`, `programme_lounges`) and the lounge section of `docs/specs/catalog-schema.md`.

All lists were read on **2026-12-23**. Gaps and open questions are in [GAPS.md](GAPS.md).

## Files

| File | What it is |
|---|---|
| `sources.json` | Programmes, and one entry per published list: URL, date read, sha256 of the bytes read, effective date, whether it is a primary source |
| `lists/*.csv` | One row per listing, transcribed from the source document. Columns: `ref` (row number or lounge code in the source), `raw_name`, `raw_terminal` (the source's own terminal/location text), `kind`, `location_code`, `location_name`, `city`, `terminal` (normalised: `T1`, `PF16`, or empty), `zone`, `canonical_name` (only when the merged name differs from `raw_name`), `note` |
| `build_seed.py` | Validates the inputs, merges listings into lounges, writes the two outputs below. Standard library only |
| `lounges_seed.sql` | Generated. The SQL to load. Never edit by hand |
| `merged-lounges.csv` | Generated. The merged lounge database, for review |
| `load.sh` | Applies `lounges_seed.sql` to a migrated database in one transaction |
| `verify.sh` | Starts a throwaway Postgres container, applies `db/migrations`, loads the seed twice, checks counts and constraints, removes the container |
| `test_build_seed.py` | Unit tests for the builder and invariants of the committed data |

## Use

```sh
cd db/seeds/lounges
python3 build_seed.py                   # after editing sources.json or lists/
python3 -m unittest test_build_seed     # tests
./verify.sh                             # needs Docker
DATABASE_URL=postgres://... ./load.sh   # load into a real database
```

The seed is safe to apply more than once: every insert skips rows that already exist. It contains no `BEGIN`/`COMMIT`, so it can run inside the API's migration runner transaction.

**Wiring into the API:** the API's runner applies `SEEDS_DIR/*.sql` only, not subdirectories (server-interfaces.md 3.2), so it will not pick up `db/seeds/lounges/lounges_seed.sql` by itself. Either copy it to a top-level seed file (for example `db/seeds/30_lounges.sql`) or run `load.sh` once after migrations.

## Sources

| Programme id | List | Kind | Lounges | Verification |
|---|---|---|---|---|
| `visa-india-domestic-lounges` | [Visa India participating airport lounges PDF](https://www.visa.co.in/content/dam/VCOM/regional/ap/india/global-elements/documents/in-participating-airport-lounges.pdf), main "Domestic Lounge Programme" table | network | 83 | primary |
| `visa-india-domestic-lounges-scb` | Same PDF, second table headed "Domestic Lounge Programme StandardChartered Bank" | network | 60 | primary |
| `sbi-card-domestic-lounges` | [SBI Card lounge benefits PDF](https://www.sbicard.com/sbi-card-en/assets/docs/pdf/lounge-benefits.pdf), "List of participating Domestic Airport Lounges - w.e.f. 10 Jan'26" | issuer | 16 | primary |
| `sbi-card-irctc-railway-lounges` | [SBI Card railway lounge programme FAQ](https://www.sbicard.com/sbi-card-en/assets/docs/pdf/personal/cards/railway-lounge-programme-faq.pdf) | issuer | 5 | primary |
| `rbl-irctc-executive-lounges` | [RBL Bank IRCTC Executive Lounge list](https://webassets.rbl.bank.in/document/credit-cards/irctc-executive-lounge-list.pdf) | issuer | 5 of 10 | primary |
| `bobcard-irctc-railway-lounges` | [RuPay IRCTC BOBCARD lounge program](https://media.bobcard.co.in/media/ur3maxhv/rupay-irctc-bobcard-lounge-program.pdf) | issuer | 6 | primary |
| `mastercard-india-lounges` | none: no current Mastercard-published list found | network | 0 | |

Corroborating documents read the same day (not loaded as lists): IRCTC's press release on executive lounges ([PDF](https://irctc.com/assets/images/Press%20Releas%20on%20Executive%20lounge%20_Eng.pdf), September 2021: executive lounges at New Delhi Platforms 1 and 16, Agra, Jaipur, Sealdah, Ahmedabad, Madurai), IRCTC's [New Delhi lounge FAQ](https://www.irctctourism.com/LoungeHTML/Lounge_FAQS_NDLS.htm) (Platform 1 lounge "temporary closed for maintenance from 20-Jan-26"), and RBL's [IRCTC lounge programme FAQ](https://webassets.rbl.bank.in/document/credit-cards/irctc-cc-complimentary-railway-lounge-access.pdf).

Every list here is the card network's or the issuer's own document, so nothing is marked unverified at list level. Facts we added that the lists do not state are flagged in the row's `note`:

- **Location codes.** The lists name cities and airports, not IATA or station codes. We assigned the codes. For the Visa list, the lounge codes (`BLR9`, `DEL01`, …) start with the IATA code in almost every case, which corroborates them. The station codes (`NDLS`, `JP`, `AGC`, `ADI`, `MDU`, `SDAH`, `ASN`) are standard Indian Railways codes but were not checked against an official Indian Railways list.
- **Bhogapuram (`VTZ`).** The Visa list uses lounge codes `VOX01`/`VOX02`. The IATA code `VTZ` moved to the new Bhogapuram airport in August 2026; that comes from press reports and airline releases, so it is unverified.

Lists found but not loaded because they are out of date: Axis Bank's Mastercard list ("Valid till 31st December 2024"), RBL's debit card lounge list ("Updated as on 1st September 2025", before DreamFolks left domestic airport lounges), and IDFC FIRST's RuPay domestic list (names Plaza Premium lounges at Hyderabad and gives a Hyderabad address for a Bengaluru lounge).

## What changed in 2025 and 2026

Checked on 2026-12-23. Where only press reports support a point, it says so.

- **DreamFolks left domestic airport lounges in September 2025.** DreamFolks told the stock exchanges that domestic airport lounge services to its clients were discontinued, a few days after Travel Food Services ended its contract (press reports, September 2025). Banks moved elsewhere: IDFC FIRST to Elite Assist (a Travel Food Services subsidiary) from mid-September 2025, and some issuers to Adani Digital at Adani-run airports (press reports). DreamFolks is still named in 2026 issuer terms for *railway* lounges: RBL's IRCTC terms say usage is recorded "via DreamFolks provided System", and IDFC FIRST's railway lounge terms authorise cards on "DreamFolks electronic terminals". So a card's railway access can still run through DreamFolks while its airport access does not.
- **Networks and issuers now publish their own lists.** Visa India's list is organised by lounge operator rather than aggregator (Encalm, Travel Club, Adani, 080, Primus and others). SBI Card's list is stated to be "managed by network partners" (Mastercard, RuPay, Visa) and was cut to 16 lounges from 10 January 2026, together with a cut from 8 to 4 visits a year on its fee-1,499 cards.
- **Voucher-based access.** HDFC Bank moved debit card lounge access from card swipes to digital vouchers from 10 January 2026 and raised the quarterly spend gate (press reports; the catalog seed cites HDFC's debit card lounge page for the voucher programme). HDFC's RuPay Platinum debit card FAQ describes spend-based vouchers from April 2026. Several HDFC credit cards (for example Millennia, per the catalog seed's sources) issue lounge vouchers on quarterly milestones. For the app this means the voucher SMS, not a small card swipe, is the signal of a lounge entitlement or visit (architecture.md event type "lounge voucher issued").
- **RuPay Platinum debit cards.** Press reports say NPCI told issuers to end unconditional lounge access on RuPay Platinum debit cards from 1 April 2026; RuPay Select keeps it. rupay.co.in refused every automated request (HTTP 403), so this is not confirmed from NPCI directly.
- **Railway lounges.** IRCTC runs executive lounges at a handful of stations; cards admit you through issuer programmes (IRCTC co-brand cards from SBI, RBL, BOBCARD, HDFC; ICICI and AU have their own lists in the catalog seed). New Delhi Platform 1 was closed for maintenance from 20 January 2026 per IRCTC's FAQ; the lounge is still seeded as `active`, because the closure is stated as temporary.

## Naming and merging

Merging follows server-interfaces.md 4.4: the same lounge across lists is matched on kind, location code, terminal and `normalise_lounge_name(name)`, and lounge ids are `<code>-<terminal or x>-<normalised name>`. Three choices go beyond the spec; each is visible in the data:

1. **Same name, same terminal, different zone.** The table's identity (`lounges_identity_uq`) has no zone, but Hyderabad T1, Delhi T3, Goa (Mopa) T1, Bhogapuram, Pune and Chandigarh each have a domestic and an international lounge under one name. The builder names the international one `<name> (International)`; its aliases keep the raw name with `match_method = 'manual'`.
2. **Two outlets with one name in one zone** (Amritsar's two domestic Costa Coffee outlets, Guwahati's two "The Lounge" rooms, Delhi T3's Encalm arrival lounge) get a qualifier taken from the source's own address column, set in `canonical_name`.
3. **Railway terminals are platforms**: `PF1`, `PF16`. New Delhi has two IRCTC lounges (Platforms 1 and 16) that would otherwise collide. Where a list says only "Executive lounge" at a station whose IRCTC lounge is confirmed by IRCTC, the listing is mapped to "IRCTC Executive Lounge" (`manual` alias).

Other normalisations: Mumbai `T1B`/`T1C` are recorded as `T1`; "Domestic Terminal", "Main Terminal", "NA" and similar become no terminal. A few rows in the Visa list contradict themselves (terminal column against name or address); the fix and the reason are in the row's `note`.

Aliases store the source's raw terminal text in `raw_terminal` (for Visa rows: `Terminal 1 | Domestic | HYD01`, so the lounge code keeps every row distinct). `programme_lounges.effective_from` is the list's effective date where it states one (SBI: 2026-01-10), else NULL. `programme_lounges.fact_id` is NULL: these rows come from seeds, not from published facts.

## Relation to the rest of the system

- `lounge_programmes` and `sources` are seed-owned (server-interfaces.md 4.3), so this directory writing them is normal. The catalog seed (`db/seeds/catalog`) owns `rupay-lounge` and `priority-pass`; this seed does not redefine them.
- `lounges`, `lounge_aliases` and `programme_lounges` are normally written by the scraper's lounges stage. Seeding them gives the database a starting state; the stage then matches new listings against these rows and aliases. The new `sources` rows point the nightly fetch at the same documents, with `last_sha256` left empty so the first fetch stores them.
- No `card_programmes` rows: those link card products (another seed's data) to rule series. Card seeds can link to the programme ids above.
- No personal data anywhere: lounge names, operators, airports and stations only.
