# Gaps

What this seed does not cover, and listings left out on purpose. No lounge was added from memory or from a secondary source. Checked 2026-12-23.

## Programmes with no lounge list

| Programme | Why | What would close it |
|---|---|---|
| Mastercard India lounge programme (`mastercard-india-lounges`) | No Mastercard-published India list found. Mastercard's lounge finder (airport.mastercard.com) needs a login. Bank-hosted copies are old: Axis "Valid till 31st December 2024", IndusInd 2020 to 2021, Bandhan's 2025 URL now returns 404. | A current issuer list for a named Mastercard card (for example SBI Card's Mastercard list, which its lounge page links to) |
| RuPay lounges (`rupay-lounge`, owned by the catalog seed) | rupay.co.in returned HTTP 403 for `/lounges`, `/rupay-exclusive-lounge` and the terms PDF. Bank-hosted RuPay lists found are dated 2022 or predate the April 2026 changes. | A browser-based fetch of rupay.co.in/lounges, or a 2026 issuer list for a RuPay card |
| Priority Pass (`priority-pass`, catalog seed) | The lounge finder is script-driven and has no downloadable list. | A per-airport fetch of the Priority Pass site for Indian airports |
| DreamFolks | Not seeded as a programme. It stopped serving domestic airport lounges in September 2025; it still appears in railway lounge terms (RBL, IDFC FIRST) as the system that records visits, not as a list publisher. | An issuer list that names DreamFolks as the programme |
| Visa Airport Companion, Mastercard Travel Pass and other international programmes | Not researched in this pass. | Issuer terms naming the programme, then the programme's India list |
| Issuer lists already in the catalog seed (ICICI, Axis, AU, HDFC debit) | The catalog seed defines these programmes and their sources; their lounge lists were not transcribed here. | Transcribe each list into `lists/` with the catalog seed's programme id |

## Listings left out

From the RBL IRCTC Executive Lounge list, five outlets name a city that has more than one major station and give a platform that no other source confirms:

| Row | Outlet | City and platform | Why left out |
|---|---|---|---|
| 4 | Executive Lounge | Chennai, Platform 6-7 | Chennai Central or Chennai Egmore |
| 5 | IRCTC Lounge | Delhi, Platform 5 | Delhi Junction or New Delhi; IRCTC's own New Delhi lounges are on Platforms 1 and 16 |
| 7 | IRCTC Executive Lounge | Kolkata, Platform 8 | IRCTC and BOBCARD place the Kolkata lounge at Sealdah Platform 1; Platform 8 may be another station or a different lounge |
| 9 | IRCTC Executive Lounge | Varanasi, Platform 1 | Varanasi Junction or Banaras; IRCTC's opening announcement was seen only in press reports |
| 10 | IRCTC Executive Lounge | Bhopal, Platform 1 | Bhopal Junction or Rani Kamlapati |

## Data questions inside the loaded lists

- **Jaipur `JAI01`.** The Visa main table gives Terminal 2; the Standard Chartered table gives Terminal 1 for the same lounge code. Loaded as T2 in both.
- **Chennai `MAA02` and Delhi `DEL02`.** The Visa main table's terminal column contradicts the lounge name or address (and, for DEL02, the Standard Chartered table). Loaded as T2; see the row notes.
- **Arrival lounges' zone.** Visa lists Bengaluru `BLR12` as "International/ Domestic Arrival" and Mumbai `BOM07`/`BOM08` as "Arrival". The schema needs domestic or international; recorded as `domestic`.
- **Goa (Dabolim) `GOI02`.** Listed as International, but its address repeats the domestic lounge's text.
- **Same room or not?** SBI Card's "The Lounge" (Ahmedabad T1) and "Adani East Lounge" (Mumbai T2, international) are kept as separate lounges from Visa's "Adani Lounge" (AMD01) and "Adani Silver Lounge" (BOM05), because nothing says they are the same room. A reviewer may merge them with a `manual` alias.
- **Delhi T3 domestic.** SBI Card's "Encalm Lounge, Domestic T3" is matched to Visa's departure lounge (`DEL03`), not the arrival lounge (`DEL05`).
- **List dates.** Visa's and both railway issuer lists are undated, so `programme_lounges.effective_from` is NULL. BOBCARD's list still mentions covid-era takeaway rules and may be older than it looks.
- **New Delhi Platform 1.** IRCTC's FAQ says it is "temporary closed for maintenance from 20-Jan-26". Still `active`.

## Spec gaps found

- **Lounge identity has no zone.** `lounges_identity_uq` and the lounges-stage matching (server-interfaces.md 4.4) use kind, location code, terminal and normalised name. Several airports have a domestic and an international lounge with the same name in one terminal (Hyderabad T1, Delhi T3, Goa Mopa T1, Bhogapuram T1, Pune, Chandigarh). This seed works around it with an "(International)" qualifier. The scraper's lounges stage will hit the same collision: an extracted "Encalm Lounge, HYD, T1, international" listing will match the domestic lounge. Suggest adding `zone` to the identity and to the matching key.
- **Seeds in subdirectories are not applied.** `platform.Migrate` reads `SEEDS_DIR/*.sql` only. This file lives in `db/seeds/lounges/` as assigned, so it needs copying to the top level or a recursive runner.
- **Railway terminals.** The schema has no platform field; this seed puts platforms in `terminal` (`PF1`, `PF16`). The scraper's extract prompt should do the same, or railway listings will not match.
