# Catalog seed: gaps and unverified items

Researched 2026-12-23. Each item here was left out of the seed, or is in the seed marked `verified: false`. Nothing below was guessed into a figure. Indian bank sites moved to `*.bank.in` domains, so every URL in the seed uses the new domain.

## Left out (no figure found on an issuer page)

| Card | Missing | Why |
|---|---|---|
| AU ixigo | Domestic airport lounge rule (2 a quarter, gated on the previous quarter's spend) | The spend threshold is not published. ixigo's page says to check AU's T&Cs, and AU's site refused automated fetches. |
| AU ixigo | Railway lounge rule (8 a year) | No per-period quota and no gate figure. |
| AU ixigo | International lounge rule (1 a year via Priority Pass, Visa variant) | The period (calendar or card year) is not stated. `card_programmes` has no Priority Pass row for this card because there is no rule series to point at. |
| AU ixigo | MITC, KFS and terms PDF URLs; AU grace days | au.bank.in returned 403 to every page except one PDF. |
| Axis MY Zone | Reward earn rate (EDGE REWARD points per spend) | Not on the product page or in the terms PDFs. |
| Axis MY Zone | Joining and annual fee for the Mastercard variant | The page shows "₹NIL (Limited period offer on Visa Network)" only. |
| Axis MY Zone | MITC PDF URL; Axis grace days | The terms PDF points to `axis.bank.in/mitnc` with no document link. |
| Uni Card (YES BANK) | Every rule, fee and grace day | uni.cards (Cloudflare) refused fetches, and yes.bank.in timed out. No YES BANK-hosted Uni document was found. Third-party sites disagree on the fee (₹399 or ₹499) and the reward form. |
| HSBC Advance debit | Every benefit, fee, and the network | No Advance page exists on hsbc.bank.in (`/advance/` redirects to the personal banking home). The seed assumes **Visa**; confirm from the card. |
| HDFC UPI RuPay | Joining and renewal fee | The page links to a fee page that was not read. Only the waiver threshold is seeded. |
| HDFC Millennia debit | Joining fee; the 5% PayZapp/SmartBuy rate | No joining fee is stated. The 5% rate applies only through HDFC's own portals, which the phone cannot see in an SMS. |
| ICICI Amazon Pay | 2% on digitally fulfilled categories via Amazon Pay | Not expressible: it depends on how a payment is made inside Amazon. |
| Visa and Mastercard | Network lounge programme pages | visa.co.in has no India lounge page, and mastercard.co.in returned 403. No network programme rows are seeded for them. |
| All issuers | Sender ids | Not in scope for this seed. The template seeds own the sender registry. |

## Seeded but `verified: false`

| Rule or fact | Reason |
|---|---|
| `au-ixigo-credit.*` rules and fees | Source is the co-brand partner's site (ixigo.com), registered as tier 4 `community`. That makes it a change signal only, never a citation. |
| `axis-my-zone-credit.dom-lounge.v1` | Axis measures ₹50,000 over the *previous 3 calendar months* (rolling) and waives the gate for new cards. The seed models it as the previous calendar quarter. |
| `icici-coral-rupay-credit.fuel-surcharge.v1` | The waiver is HPCL-only, on ICICI swipe machines, for transactions of ₹400 to ₹4,000. The seed models it as all fuel. |
| `hdfc-millennia-debit.cashback-*` | The 400-point cap is shared across all cashback features per account, which the schema cannot express. 1 point = ₹1 is inferred from "up to ₹4,800 a year". |
| Sources with `url_status` `blocked` | au.bank.in product page, uni.cards KFS, rupay.co.in lounges page and lounge terms PDF. |
| Sources with `url_status` `linked` | Taken from a link on a fetched issuer page, but not fetched themselves. |

## Modelling limits of the catalog schema (affect verified rules too)

1. **"All spend except X" is not expressible.** Every "1% on other spends" rule also matches the accelerated merchants or categories. This affects Amazon Pay, HDFC Millennia credit and HDFC UPI RuPay.
2. **Mutually exclusive variants.** Amazon Pay's 5% (Prime) and 3% (non-Prime) are both seeded. Publish only the one that fits, or the schema needs a variant field.
3. **Domestic versus international rates.** Coral earns 4 points per ₹100 on international spend. Only the domestic 2 points is modelled.
4. **Per-transaction bands.** Fuel waivers apply only within a minimum and maximum transaction amount, and HDFC UPI CashPoints need a transaction of at least ₹100. These bands are not modelled.
5. **One cap across several rules.** HDFC Millennia debit is the case; see above.
6. **Merchant keys.** `eligible_merchants` uses the phone's normalised form (`cult fit`, `tata cliq`), but SMS merchant strings such as `AMAZON PAY INDIA` will not match `amazon` exactly. The phone's normaliser or categoriser needs a merchant alias map.
7. **UPI for the gate.** For Coral's lounge gate, whether UPI spend counts is not stated. `true` is assumed.
8. **Strictness.** Coral's fee waiver says "over ₹1.5 lakh"; the engine's gate is "at least".

## Derived values (verified, but computed from the quote)

- ICICI grace days 18 and HDFC grace days 20 are the low end of the stated interest-free ranges (18–48 and 20–50 days).
- The Coral milestone ladder (₹2 lakh to ₹10 lakh) is expanded from one sentence: "2,000 points on ₹2 lakh … 1,000 for every additional ₹1 lakh … max 10,000 points".
- HDFC UPI RuPay "3% CashPoints" means 3 points per ₹100. The issuer's worked example confirms it: 3% of ₹9,000 = 270.
