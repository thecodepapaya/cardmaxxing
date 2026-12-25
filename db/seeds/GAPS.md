# Seed data: gaps and unverified items

Last updated: 2026-12-25

This is the one list of what the seed data in `db/seeds` does not cover, what it covers without confirmation, and what needs a person to check. It merges the separate lists the five seed sets kept (catalog, lounges, templates, templates-more/banks, templates-more/cards). Everything was researched on 2026-12-23, the lounge lists again on 2026-12-25. Nothing below was guessed into a figure, a sender header or a template.

How to read it:

- **Unverified** means it is in the seed but rests on one source, on a reconstruction, or on an assumption. Check it against a real source or a real (redacted) message.
- **Missing** means it was looked for and left out.
- `candidate` templates are stored and visible on the review page but never reach phones until someone confirms the wording and sets them `active` (template-format.md 10, 11).
- "Seen" means the header or wording appeared in public material: news coverage of the TRAI header suffix rules, the public test fixtures of the open-source PennyWise AI and bank-sms-parser projects, and a published DLT header list (December 2022). That material may itself be edited, so even `active` templates need confirming against a real inbox. Every sample value in this repository is invented.

Sections: [All issuers](#all-issuers) · [Issuer registry](#issuer-registry) · [By issuer](#by-issuer) · [Card networks and lounge programmes](#card-networks-and-lounge-programmes) · [Spec and scraper gaps](#spec-and-scraper-gaps) · [Resolved in integration](#resolved-in-integration)

## All issuers

- **No statement, lounge or reward-points parsing reaches phones yet.** Every statement-generated template, the only lounge-voucher template and the only reward-points template are `candidate`. Due reminders are `active` only for Kotak. 15 templates are `candidate` in all; they are listed under their issuers below.
- **Header suffix.** The DLT suffix convention (`-S` service, `-T` transactional, `-P` promotional, `-G` government, from 6 May 2025) is confirmed by several reports. Sources disagree on whether bank alerts carry `-S` or `-T`. Normalisation drops the suffix either way.
- **Seeded lounges need the owner's confirmation.** Every seeded `programme_lounges` row has `fact_id` NULL. The data pack leaves such a row out until the owner confirms it on the review page (`/lounges`, decisions.md D70); it is then cited from the list it was transcribed from (`0210_lounge_seed_documents.sql` and `0316_lounge_lists.sql`: the sha256 and date recorded when the list was read, and the transcribed name as the quote). A scraped listing fact can also back a row, as before. Unconfirmed rows are never published.
- **No `card_programmes` rows are seeded.** Which card uses which lounge list, and under which rule series, comes from `card_programme` facts, or from the owner setting and confirming the mapping on the review page (D70), which needs a published lounge rule of that card. The Visa, SBI Card, RBL and BOBCARD programmes match no catalog card until one of those exists. For example, whether HDFC Millennia, AU ixigo and HSBC (Visa cards) use Visa's list is not stated in any document read.
- **Catalog modelling limits** (affect verified rules too):
  1. "All spend except X" is not expressible, so every "1% on other spends" rule also matches the accelerated merchants (Amazon Pay, HDFC Millennia credit, HDFC UPI RuPay).
  2. Mutually exclusive variants (Amazon Pay Prime against non-Prime) need a per-user variant field.
  3. Domestic and international spend cannot be told apart, so no international earn rate is modelled.
  4. Per-transaction bands (fuel waiver minimum and maximum, HDFC UPI CashPoints minimum ₹100) are not modelled.
  5. One cap shared across several rules (HDFC Millennia debit) is not expressible.
  6. `eligible_merchants` uses the phone's normalised merchant form; SMS strings such as `AMAZON PAY INDIA` need the phone's alias map to match `amazon`.
  7. The engine's gate is "at least"; Coral's fee waiver says "over ₹1.5 lakh".
  8. Categories follow each issuer's own terms (D86), but some terms cannot be expressed: a per-category spend cap on earning (ICICI caps utility, insurance, grocery and department store, and transportation spend per statement cycle on Coral); education paid through third-party apps (HDFC excludes it, the phone sees only the app); parts of a key (HDFC Millennia debit excludes parking, postal and court-fee MCCs but not the rest of `transport` and `government`); and HDFC debit's "Business Services" MCCs, which have no key. Millennia credit's terms contradict themselves on gift cards in the 1% rate (page 1, 20 Jul 2026, and page 2 count them; page 3 does not); the seed follows the newer page.
- **Derived values** (verified, computed from the quote): ICICI grace days 18 and HDFC 20 are the low ends of the stated ranges (18–48, 20–50). The Coral milestone ladder is expanded from one sentence. Amazon Pay "1% on all other spends" is 1 point per ₹100. HDFC UPI RuPay "3% CashPoints" is 3 points per ₹100 (the issuer's worked example confirms it).
- **Formats seen once.** Every template in `templates-more` rests on one source. Each has priority 100 (or 90) and can be withdrawn without affecting the others.

## Issuer registry

Added 2026-12-25 (`issuers/registry.json`, `0310_issuer_registry.sql`, `0311_blocked_sources_inactive.sql`, `0314_index_sources_update.sql`; decisions.md P37). Checked on that day from one machine, with the scraper's user agent.

- **18 of 97 index sources refuse the scraper.** They are active, because a web search limited to the bank's domain returned each as its card page (`confirmed_by` in `registry.json`); nobody read the pages themselves. Nothing is discovered for these pages until a fetch gets through. Each failed night counts: 3 nights, then once a week, and at 6 failures (about 3 weeks) they turn `blocked` and inactive (deploy/README.md, "Turn a source on again"). Federal's are `needs_render` instead: asked once a week, never blocked. They cost under 40 requests and about 4 minutes a night, and do not make a run `partial`. Another network, such as the VM, may be answered differently.

  | Issuer | What answered | Sources |
  |---|---|---|
  | BOI | refused (bot challenge) | 2 |
  | Bank of Maharashtra | no answer (time-out; perhaps only from this network) | 2 |
  | CSB | refused (bot challenge) | 2 |
  | Federal Bank | refused (bot challenge, HTTP 200) | 3 |
  | KVB | refused (403) | 2 |
  | South Indian Bank | refused (bot challenge) now and then; the credit card page answered | 1 |
  | YES BANK | no answer | 2 |
  | Equitas | refused the scraper's user agent; a browser's user agent gets the page | 2 |
  | ESAF Bank | refused (403) | 2 |

- **Paid fetch on production, 2026-12-25 (ScrapingBee trial, 869 of 1,000 credits used that day).** The table above is the state before it. A full pass read 1,093 pages: 995 by our own request, 32 with the 1-credit step, 66 with JavaScript (5 credits); 52 are still script shells. Federal Bank's card pages opened with the 1-credit step (22 read), but its three listing pages (`/credit-cards`, `/cards`, `/debit-cards`) and KVB's two did not open with any step, premium proxy with JavaScript included (Radware and Imperva block pages; 169 credits for 8 pages). They rest four weeks. NSDL Payments Bank's page fails on its TLS certificate chain, before any paid step. The per-bank table of that day is on the VM in `deploy/state/bee/round2-by-bank.txt`.
- **A 200 answer is not proof of a usable page.** A source counts as verified when the page answered HTTP 200 on the issuer's domain and was not a challenge or error page. Nobody read each page to confirm it lists every card. Some answer with little text and need a browser to render (seen: DBS credit cards and SBI Card, whose HTML holds no text; slice and Jio Payments Bank hold little); fetch marks those `needs_render`.
- **Coverage per issuer is one to three pages.** Business, corporate, prepaid, forex and NRI card pages are left out. A bank whose listing is split over more pages than that is covered in part. No credit card listing was found for: Central Bank (its credit card page names no card), SBI, Nainital Bank, Airtel PB, Fino Payments Bank, IPPB, Jio Payments Bank, NSDL Payments Bank, Capital SFB, Jana Bank, Shivalik Bank (most issue none of their own; the table shows which have credit cards outstanding). No debit card listing was found for: Amex, slice, SBI Card, BOBCARD. HSBC India's debit card page is already a hand-typed document source (`0140`), so it cannot also be an index source, and discover does not read it. CSB's credit card source is the page of its Edge cards, not a listing.
- **Listing pages that show another issuer's cards.** Bank of Baroda's home page labels its credit cards "BOBCARD Ltd", so its credit card listing probably shows BOBCARD's cards, and some banks list co-branded cards another company issues (seen in page titles: Punjab & Sind Bank "PSB SBI Co-branded Credit Card", Karnataka Bank "Co-Branded Credit Card"). Discover will propose those under the bank; the owner rejects them in review. Not read page by page.
- **Names of the 26 new issuers** expand the regulator's table name (for example "CITY UNION BANK LTD." to "City Union Bank Limited"). The exact legal form was not checked against a second source. Names of the 32 existing issuers are unchanged, including the short forms the SMS seed chose ("Bandhan Bank", "Federal Bank").
- **Card companies (NBFCs).** `sbi-card` and `bobcard` are in the registry as `nbfc`. No public regulator list of card-issuing NBFCs was found, so this group is not checked by `check_rbi.py`, and any other card-issuing NBFC is missing. Their size rank uses the parent bank's credit card count, because the regulator's table reports their cards there.
- **Outside the regulator's table:** regional rural banks and co-operative banks. None is in the registry. Many issue RuPay debit cards. Add one when a user holds its card.
- **Skipped banks of the table** (in `registry.json` `skipped`):

  | Bank | Reason |
  |---|---|
  | CITI BANK | 281,242 credit cards and no debit cards in the table. Its India address redirects to a corporate page with no card listing (fetched 2026-12-25). Unverified, from memory: its consumer cards were sold to Axis Bank in 2023 and what remains are commercial cards. |
  | BANK OF BAHRAIN & KUWAIT B.S.C. | Foreign bank branch with 1,545 debit cards and no credit cards in the table. No card listing page was looked for. Add it when a user holds one of its cards. |
  | BARCLAYS BANK PLC | Foreign bank branch with 433 debit cards and no credit cards in the table. No card listing page was looked for. Add it when a user holds one of its cards. |
  | DOHA BANK Q.P.S.C. | Foreign bank branch with 23,668 debit cards and no credit cards in the table. No card listing page was looked for. Add it when a user holds one of its cards. |
  | KEB HANA BANK | Foreign bank branch with 2,135 debit cards and no credit cards in the table. No card listing page was looked for. Add it when a user holds one of its cards. |
  | KOOKMIN BANK | Foreign bank branch with 424 debit cards and no credit cards in the table. No card listing page was looked for. Add it when a user holds one of its cards. |
  | WOORI BANK | Foreign bank branch with 991 debit cards and no credit cards in the table. No card listing page was looked for. Add it when a user holds one of its cards. |

- **The table itself:** August 2026 (revised), the newest month on the regulator's page on 2026-12-25. One figure is printed with a decimal (RBL Bank debit cards, 1592307.91) and is rounded down. Group names come from the table's headings.
- **Hand-typed sources recorded as blocked are now inactive** (`0311`): the AU ixigo product page, the Uni key fact statement, and the two RuPay lounge pages. They were refetched every night before.
- **`size_rank`, `issuer_type` and `domains` of an issuer change only through a seed.** `0310` fills them once per database; the owner has no review page for them.

## By issuer

### Airtel Payments Bank

- Sender `AIRBNK` registered, **unconfirmed** (named in a parser only). No templates: both known formats carry no account or card digits, so no instrument can be mapped.

### American Express India

- Senders `AMEXIN`, `MYAMEX` registered. **No templates.** Amex prints the last five digits of the card ("AMEX card ** 91234"), and `card_last4` must be exactly four digit-isolated digits (template-format.md 7.1). A spend template needs a spec change. Statement texts report spend, not a due amount.
- Other DLT headers (AMEXBK, AMEXBP, AMEXBT, AMEXEP, AMEXSR, AXPOPS, AXPVPN, AEITSM, MIAMEX, EXCLCK) have no known purpose and are not registered.

### AU Small Finance Bank (catalog: AU ixigo credit card)

- **Missing (catalog):** domestic airport lounge rule (2 a quarter; spend threshold not published), railway lounge rule (8 a year; no per-period quota or gate figure), international lounge rule (1 a year via Priority Pass, Visa variant; period not stated, so no Priority Pass `card_programmes` row), MITC, KFS and terms PDF URLs, AU grace days. au.bank.in returned 403 to every page except one PDF.
- **Unverified (catalog):** all `au-ixigo-credit.*` rules and fees. The source is the co-brand partner's site (ixigo.com), registered as tier 4 `community`: a change signal only, never a citation. The au.bank.in product page source is `blocked`.
- **Missing (templates):** statement and due messages; account alerts with an unmasked account number (`A/c 1234567890`) are deliberately not matched.
- **Lounges:** the DreamFolks railway page used for `au-railway` lists three Asansol lounges as Non-Operational; left out (RBL and ICICI still list them).

### Axis Bank (catalog: Axis MY Zone credit card)

- **Missing (catalog):** reward earn rate (EDGE REWARD points per spend; the product page read on 2026-12-24 states "four EDGE REWARD points for every ₹200" and its exclusions, including gift cards and "Bridge Fees, Road Fees and Tolls", so it can now be seeded); joining and annual fee for the Mastercard variant (only "₹NIL (Limited period offer on Visa Network)" is published); MITC PDF URL; Axis grace days.
- **Unverified (catalog):** `axis-my-zone-credit.dom-lounge.v1`. Axis measures ₹50,000 over the previous three calendar months (rolling) and waives the gate for new cards; the seed models the previous calendar quarter.
- **Candidate templates:** `axis-upi-debit-v1`, `axis-upi-credit-v1` (multi-line UPI debit and credit, reconstructed).
- **Missing (templates):** statement and due messages; ATM withdrawals.
- **Lounges:** Axis's own programme is two lists now, Set A (`axis-domestic-airport`, 11 entries, 12 rooms) and Set B (`axis-domestic-airport-set-b`, 20 entries, 21 rooms). The Olympus, Primus and Horizon footnote (an 080 lounge at Bengaluru T1 instead of the BLR Domestic Lounge, now the 080 Domestic Lounge - East) is not seeded: set it as an exception of the card's link on `/lounges`. Of Axis's December 2026 Mastercard list 70 rows are loaded; rows 21, 22, 57 and 58 are arrival lounges with no agreed zone. Axis's Mastercard corporate list is marked "Valid till 31st December 2024" and was not used.

### Bandhan Bank, Bank of India, Canara Bank, Central Bank of India, Equitas, Indian Bank, Punjab National Bank, UCO Bank, Union Bank of India

All templates for these banks rest on one source each. Statement, due-reminder, balance-enquiry and refund wordings were found for none of them. Specific items:

- **Bank of India, Union Bank, Bandhan:** headers `BOIBNK`, `UBOI`, `BANDHN` are accepted by a parser's sender check but were never seen on a message. Not registered.
- **Central Bank of India (`CENTBK`):** the one sample seen printed the amount as `Rs. 5.000` (three decimals), probably a masking artefact. The template accepts normal amounts; confirm with a real message.
- **Indian Bank (`INDBNK`):** ATM withdrawal ("Rs. 700 withdrawn from ATM at ...") carries no account or card digits; the credit format that shows 8 account digits (`A/c XXX00001234`) cannot be templated (long account numbers, below).
- **Punjab National Bank (`PNBSMS`):** the ATM-withdrawal and debit-card formats (`Rs.700.00,02-12-2026 ...`) fail digit isolation, so no template can read them (spec issue below). The `XXXXXXXX00001234` account form cannot be templated; the `XX1234` form is. The autopay mandate notice is a negative sample. `PNBBNK` is not registered (parser only).
- **UCO Bank (`UCOBNK`):** `Rs..50` (no integer part) is rejected by the amount type; kept as a negative sample.

### Bank of Maharashtra

- **Missing:** no sender header or wording found (bank pages confirm SMS alerts exist). Not registered; no templates.

### BOBCARD

- **Missing (templates):** statement ("BOBCARD **NNNN statement ... is ready", seen only as a regex rule in another project, not as message text) and due reminders.
- **Unverified:** UPI spends on a RuPay BOBCARD send the same text as card spends, so `bobcard-cc-spend-v1` records both as rail `card`. If UPI earns differently, a UPI spend may get the wrong reward result.
- **Lounges:** the RuPay IRCTC BOBCARD railway list mentions covid-era takeaway rules and may be older than it looks; undated.

### CSB Bank (Jupiter Edge credit card)

- Sender `JTEDGE` is confirmed and has one template, `jupiter-edge-cc-upi-spend-v1` ("Rs.X debited to your Edge CSB Bank RuPay Credit Card ending NNNN ...").
- **Missing (templates):** the other spend wording, "₹100.00 paid from your Edge CSB Bank RuPay Credit Card to MERCHANT on ...", prints no card digits, and `spend` requires an instrument (spec gap below). Payment, statement and due messages: no text found.

### DBS Bank India

- **Missing:** a parser accepts any sender containing "DBS" and shows only fragments. Not registered; no templates.

### Federal Bank (with Fi, Jupiter and Scapia)

- `FEDBNK` is registered once (the banks and cards libraries both listed it with identical values).
- **Missing (templates):** UPI debit without account digits (negative sample); ATM withdrawal ("Rs 1500 withdrawn@ ...", no digits); the NEFT debit "Debited Rs X from a/c XXNNNN ... via NEFT" (deliberately left out: Federal also sends "PAYEE has received Rs X ..." for the same transfer, which is templated, and only UPI events are deduplicated by reference); statement, due and balance replies (the missed-call balance reply was seen only masked, with an `SBA` prefix of unknown digit count).
- **Unverified:** a truncated UPI handle (`sampleshop@o`) is captured as `merchant`, not `vpa`.
- **Fi:** header `FEDFIB` appears in a parser's list with no message, "FIMONY" only in an unverified list. Not registered. Fi account alerts are covered only if they come from `FEDBNK`.
- **Jupiter savings accounts:** no Jupiter-specific account header confirmed; covered only if alerts come from `FEDBNK`.
- **Scapia Federal credit card (`FEDSCP`):** registered, no template. Spend and payment texts print no card digits.

### HDFC Bank (catalog: Millennia credit, Millennia debit, UPI RuPay credit)

- **Missing (catalog):** HDFC UPI RuPay joining and renewal fee (only the waiver threshold is seeded); HDFC Millennia debit fees (the page states an annual fee of ₹500 but no joining fee, and a `card_product` fee fact needs both) and the 5% PayZapp/SmartBuy rate (portal-only, invisible in SMS).
- **Unverified (catalog):** `hdfc-millennia-debit.cashback-*` (the 400-point cap is shared across features; 1 point = ₹1 is inferred from "up to ₹4,800 a year").
- **Candidate templates:** `hdfc-cc-upi-spend-v1` (UPI spend on the HDFC Bank UPI Credit Card, reconstructed from memory; one co-branded HDFC RuPay format, `hdfc-cc-upi-txn-v1`, was seen and is active), `hdfc-cc-payment-received-v1`, `hdfc-cc-statement-v1`, `hdfc-cc-due-reminder-v1`, `hdfc-cc-reward-points-v1`.
- **Missing (templates):** debit card spends; ATM withdrawals; fee, EMI and terms-change notices.
- **Senders:** `HDFC-BK` style headers (`JM-HDFC-BK`, seen once) normalise to `HDFC-BK`, which fails `^[A-Z0-9]{2,20}$`, so such messages are treated as from an invalid sender (spec gap). `HDFCCC` (informal) not registered.
- **Lounges:** the HDFC debit page's Chennai T1 Travel Club row does not say which of the two T1 Travel Club lounges (A or B) it means; left out.

### HSBC India (catalog: HSBC Advance debit card)

- **Missing (catalog):** every benefit and fee. No Advance page exists on hsbc.bank.in. The network (Visa) is cited from HSBC's general debit card page; worth a glance at the physical card.
- **Missing (templates):** debit card spends (the alert masks all but two card digits, `XXXXX12xx`, so no instrument; a negative sample documents it); statement and due messages.

### ICICI Bank (catalog: Amazon Pay credit, Coral RuPay credit)

- **Missing (catalog):** Amazon Pay's 2% on digitally fulfilled categories (depends on how a payment is made inside Amazon).
- **Unverified (catalog):** `icici-amazon-pay-credit.amazon-prime.v1` (figure confirmed, but it overlaps the non-Prime series; swap the flags for a Prime member). `icici-coral-rupay-credit.dom-lounge.v1`, `.fee-waiver.v1`, `.milestone-*` assume UPI spend counts toward the gates (ICICI says only that UPI earns points). `icici-coral-rupay-credit.fuel-surcharge.v1` is HPCL-only, on ICICI machines, for ₹400 to ₹4,000; modelled as all fuel. No rupee value per point is stated, so no paise rate is claimed. Coral's 1-point "Utility and Insurance" rate (and the 2-point retail rule that excludes them) lists `utilities` only: the page does not say whether telecom, DTH or broadband count as utility (D85), so recharges currently match the 2-point retail rule.
- **Candidate templates:** `icici-acct-upi-credit-v1`, `icici-cc-statement-v1`, `icici-cc-due-reminder-v1`, `icici-cc-lounge-voucher-v1`.
- **Missing (templates):** reward points; lounge notices other than the candidate.
- **Senders:** `ICICIC` (informal) not registered.
- **Lounges:** four ICICI rows marked `*` are complimentary only for Diamant, Emeralde Private Metal and Times Black (080 VIP Lounge ×3 at Bengaluru, Prive Lounge at Delhi T1); loaded under `icici-domestic-airport` with the restriction in the note. ICICI's list gives a month, no day. Rows that contradict themselves are loaded as the terminal or zone column states, with a note: Calicut (column T1, address T2), Lucknow Budweiser (column International, address Domestic), Siliguri Take Off Bar (column Domestic, address International), Delhi Prive Lounge (column T1, address T2), Noida international (address repeats the domestic text). ICICI marks Mumbai T1C Travel Club temporarily closed; still `active`.

### IDBI Bank

- **Missing (templates):** the AutoPay mandate debit carries no account digits (negative sample); no text found for debit card, ATM, NEFT/IMPS or credit card alerts. `IDBIDL` (DLT list) has no known purpose; not registered.

### IDFC FIRST Bank

- **Missing (templates):** statement and due messages. Issuer website not recorded.

### India Post Payments Bank

- Sender `IPBMSG` registered, **unconfirmed**. Only fragments of the wording were found; no templates.

### Indian Overseas Bank

- Sender `IOBCHN` registered, **unconfirmed** (parser list only). No templates: the one known format masks the account to two digits (`XXXXX00`) and gives no card digits.

### IndusInd Bank

- **Missing (templates):** statement and due messages. `INDUSIND` (8 characters, seen once as `AD-INDUSIND-S`) not registered; bank headers are normally 6 characters. Issuer website not recorded.

### Kotak Mahindra Bank

- **Missing (templates):** statement messages. `KOTAKC` (informal) not registered. Lounge visits are visible only as a small verification charge and its refund (`kotak-cc-refund-v1` covers "from Airport Lounge refunded").

### OneCard

- **Candidate template:** `onecard-cc-card-ending-v1` ("You've made a booking of Rs. X on MERCHANT on card ending XXNNNN"), known only from a parser's documentation comments.
- **Missing:** payment received and reversals print no card digits (negative samples).

### Paytm Payments Bank

- **Missing:** headers PAYTMB, PYTMBK, IPAYTM appear only in unverified hobby repositories. Not registered. The bank stopped taking deposits in 2024.

### RBL Bank

- **Unverified:** `RBLCRD` as the card-alert header rests on press reports of BP-RBLCRD (2021); the spend template also lists `RBLBNK`. Only one masked spend message was found.
- **Missing (templates):** payment received, statement, due reminder, UPI-on-RuPay-card spend.
- **Lounges:** the RBL IRCTC list's Bhopal Platform 1 row is left out (Bhopal has two major stations, and ICICI's only Bhopal Platform 1 entry has a different name). The list is undated.

### SBI (State Bank of India)

- Sender `SBIUPI` registered, **unconfirmed** (widely reported, not seen in a public source).
- **Candidate template:** `sbi-upi-debit-v1` ("Dear UPI user").
- **Missing (templates):** ATM withdrawals; statement and due messages. `SBIPSG`, `SBMSMS` (informal) not registered.

### SBI Card

- `SBICRD` and the `sbi-card` issuer are registered once (the templates and cards libraries both listed them with identical values). Spend, payment-received and statement templates live in `templates/library/sbicard.json`; `templates-more/cards` adds only the reversal.
- **Candidate template:** `sbicard-statement-v1`.
- **Missing (templates):** BBPS and RuPay-debit payments ("credited to your SBI Credit Card", no card digits; negative sample); "payment ... successfully processed" (no digits); Bill Pay alerts for linked billers (not a card statement); spend alerts sent over RCS in Unicode "Mathematical Sans-Serif" letters (the canonical text is not Unicode-normalised, so the ASCII pattern cannot match).
- **Lounges:** SBI Card's domestic lists are dated "w.e.f. 10 Jan'26". Set A is from the PDF (16 lounges), Set B from its [lounge page](https://www.sbicard.com/en/personal/benefits/airport-lounge-access.page) (29 of 30; row 30, the "Airr Lounge" at Visakhapatnam, is at the old airport, closed since the move to Bhogapuram). The railway FAQ gives no platform for Madurai; PF1 comes from the RBL, ICICI and DreamFolks lists (`inferred`).

### slice

- Sender `SLCBNK` registered, **unconfirmed** (one parser's sender rule only).
- **Missing (templates):** the RTGS credit (seen once, different word order); card repayment, autopay bill paid, and transfers from the slice account to the card (no card digits, or not a modelled event).

### Standard Chartered

- `SCBANK` registered for accounts. **Missing:** no Indian card SMS text found (only Pakistan card SMS); no UPI credit, debit card or balance alert text. `FROMSC` (DLT list) has unknown use; not registered.
- **Lounges:** loaded from the "Domestic Lounge Programme StandardChartered Bank" table of Visa's PDF (58 of 60; two arrival lounges left out, see Visa).

### Ujjivan Small Finance Bank

- **Missing:** only unverified third-party sender lists. Not registered; no templates.

### YES BANK and Uni Card

- **Missing (catalog):** every Uni Card rule, fee and grace day. uni.cards refused fetches and yes.bank.in timed out; third-party sites disagree on the fee (₹399 or ₹499). The uni.cards KFS source is `blocked`.
- **Missing (senders):** Uni Card alerts may come from `YESBNK` or from Uni's own header; neither is confirmed. **This is one of the user's cards: capture a real alert.**
- **Candidate template:** `yes-cc-due-reminder-v1` (seen only as a negative example in a parser's tests).
- **Missing (templates):** statement messages.

### Payment apps (PhonePe, Google Pay, Paytm, BHIM, Amazon Pay, CRED)

- Not registered. They do not send UPI transaction SMS; the debited bank does. PhonePe's wallet SMS carry no card or account digits, so they cannot satisfy the instrument rule (template-format.md 3) and would only fail in backend templating.

## Card networks and lounge programmes

| Programme | Gap |
|---|---|
| Visa | No India lounge page exists, so no network programme row is in the catalog seed. The lounge seed uses Visa's participating-lounges PDF (undated): 80 of 83 rows in the main table, 58 of 60 in the Standard Chartered table. Left out: `BLR12` (080 Arrival, Bengaluru T2) and `BOM07`/`BOM08` (Aviserv East/West, Mumbai T2), whose zone is not stated. `JAI01` is T2 in the main table and T1 in the Standard Chartered table (loaded as T2). `MAA02` and `DEL02` terminal columns contradict the name or address (loaded as T2). `GOI02` repeats the domestic lounge's address. |
| Mastercard | Its own file (`specials.priceless.com`) and mastercard.co.in answer 403. The seed has two Mastercard lists as J&K Bank prints them: 63 of 67 rows (World debit) and 25 rows (Platinum debit). Left out: arrival lounges with no agreed zone (`BLR205`, `BOM07`), `VTZ01` (the closed airport), and Delhi T2, marked "Non - Operational" in both. `airport.mastercard.com` is run by the company behind Priority Pass: one lounge page and its India index were opened on 2026-12-25 before that was seen, nothing was taken from it, and it needs the owner's yes (Q30). |
| RuPay (`rupay-lounge`) | rupay.co.in returned 403 for the lounges page and terms PDF (sources `blocked`), so the programme has no lounges. Bank-hosted RuPay lists predate the April 2026 changes, but for HDFC's RuPay debit page, which is loaded as HDFC's own list. |
| American Express | The Platinum Travel (16) and Platinum Reserve (23) lists are loaded. Left out: rows marked not available or non-operational, and three that do not say which room (Bengaluru T1 "080" and "TFS Intl BLR (Now Domestic)", Chennai T1 Travel Club). |
| Diners Club | Its own site was not checked. HDFC's Diners lists are from 2023 (below). |
| Priority Pass (`priority-pass`) | Not read: the owner said "skip" (decisions.md Q30). The programme has no lounges; the phone links its finder. |
| DreamFolks | Not a programme here: it left domestic airport lounges in September 2025. It appears only as the operator of railway programmes. Its other pages were not read (an aggregator's site: the owner said "skip", Q30). |
| Visa Airport Companion, Mastercard Travel Pass, other international programmes | Not researched. |
| IRCTC railway lounges | New Delhi Platform 1 is "temporary closed for maintenance from 20-Jan-26"; still `active`. Station codes assigned from general knowledge and not checked against an official list: `BYNR`, `CHI`, `KHED`, `KRMI`, `THVM`, `UD`, `DWK` (a wrong code only sends a later scraped listing to review). Sealdah Platform 8 (ICICI, RBL, DreamFolks) and Platform 1 (BOBCARD) are kept apart. |

**Bank lists that could not be read** (2026-12-25): HDFC's PDFs on the old hdfcbank.com address (Infinia, BizPower, BizBlack, HOG) time out; indusind.com's old address does not answer (its new one is loaded); Bandhan's answers 404; South Indian Bank's 403; Kotak Solitaire's and Utkarsh's pages print no list.

**Lists found but out of date, not loaded:** HDFC Diners Privilege (June 2023), Diners Black (October 2023) and commercial cards (September 2023); Kotak Set A and B (May 2023); IDFC FIRST (July 2023); BOBCARD RuPay (2024); IDBI RuPay (January 2019); Canara Mastercard (July 2024) and Visa (February 2024); Equitas Mastercard, 61 lounges (February 2025). A card of these banks has visits and no list until the bank prints a new one.

**Lounges abroad** are out of scope (decisions.md Q29). **IndusInd:** left out are the arrival lounges `BLR105`, `BLR205`, `BLR206`, `BOM07`, `BOM08` and `DEL05`, whose zone is not stated. **Pune's Earth Lounge** is left out of PhonePe Ultimo's and IndusInd's Amex lists: domestic in one, international or non-operational in the others. **HDFC Tata Neu's** headings say 18 and 12 lounges, its tables print 21 and 15; the tables are loaded.

**Possible duplicate lounges kept apart** (no list says they are one room; a reviewer can merge any pair with a `manual` alias): ICICI's and Mastercard's Kolkata Travel Club lounges in T2 against Visa's and SBI's in T1 (codes `CCU03` and `CCU04` stand for T2 on Mastercard's list and for T1 on Visa's); ICICI's O’Vetra International at Trichy T1 against Visa's at T2; ICICI's two domestic Elysian lounges in Pune against Visa's and SBI's single Elysian Lounge; ICICI's "Adani lounge - Premium Loyalty" against Visa's Adani Lounge at Ahmedabad T1; ICICI's Adani Silver Lounge against Visa's Adani Lounge at Navi Mumbai; SBI's "Adani East Lounge" against Visa's "Adani Silver Lounge" at Mumbai T2; Plaza Premium against Primus at Chandigarh (codes `IXC01` and `IXC02` are used for both names); the Adani Lounge at Jaipur T1 against The Lounge at T2.

**Merges made on judgement** are flagged `name` or `terminal` in the `inferred` column of `lounges/merged-lounges.csv`, with the reason in the note. Delhi T3 domestic "Encalm Lounge" rows from SBI, ICICI, Axis and HDFC are matched to Visa's departure lounge (`DEL03`), not the arrival lounge (`DEL05`); the scraper's matcher sends these listings to review, correctly.

## Sources a bank's robots.txt used to keep us from

Checked 2026-12-25 from a developer's machine with the scraper's user agent. Settled the same day by the owner (decisions.md D100, closing Q26): `robots.txt` rules are no longer enforced (`FETCH_OBEY_ROBOTS=false`, the default), so these 13 sources are fetched like any other. The list is kept because they are the ones that go off again if `FETCH_OBEY_ROBOTS=true` is ever set.

- **Disallowed by the rules (8 hand-typed PDF sources).** Fetched now; each is counted in `/runs` `stats.fetch.robots_ignored`. A night that obeyed set them `disallowed` and inactive; the next run with the default turns them on again by itself.

  | Host and rule | Sources (`catalog/catalog_seed.json` key) |
  |---|---|
  | `www.icici.bank.in`, `Disallow: *.pdf` | `icici-amazon-pay-tnc`, `icici-amazon-pay-mitc`, `icici-mitc-cc`, `icici-cc-tnc`, `icici-domestic-lounge-list`, `icici-railway-lounge` |
  | `www.hsbc.bank.in`, `Disallow: /*.pdf$` | `hsbc-debit-card-tnc`, `hsbc-debit-card-guide` |

  The two ICICI lounge lists are also the documents behind the seeded `icici-domestic-airport` and `icici-railway` lounges, which can now get scraped updates.
- **robots.txt unreadable (Axis).** `https://www.axis.bank.in/robots.txt` answers 301 to `/error`, which redirects to itself. That no longer holds the host: `axis-my-zone-page`, `axis-my-zone-tnc`, `axis-lounge-programme` and Axis's two listing pages are fetched (the pages answer 200). The loop is still asked once a night (6 requests of the host's budget) and the host is named in `stats.fetch.robots_unreadable`.
- **Moved (fixed).** `info.dreamfolks.in` now answers 301 to `info.dreamfolks.com` for the page and for `robots.txt`; the scraper follows no redirect off a source's own host when the source has no issuer. `0312_moved_source_urls.sql` moves the `au-railway` list's row to the `.com` URL (same nine outlets). No other active seeded URL (hand-typed sources, lounge lists, verified listing pages) redirects off its host.
- **Not reachable from the machine that checked** (connection refused; unknown from the VM): `media.bobcard.co.in`, `www.bobcard.co.in`, `nsdlpayments.bank.in`, `www.capital.bank.in`.

## Spec and scraper gaps

For the spec and scraper owners; nothing here was worked around in the seed.

1. **Digit isolation against `amount,date`** (template-format.md 7.1). PNB prints `Rs.700.00,02-12-2026`; the amount is never digit-isolated. Suggestion: treat `,` as a group separator only when followed by exactly 2 or 3 digits and then a non-digit.
2. **Long account numbers.** Several banks print 8 or more digits after a mask (`XXXXXXXX00001234`); `account_suffix` allows 3 to 6 and digit isolation forbids capturing the tail.
3. **Five-digit card suffixes** (Amex): `card_last4` cannot express them.
4. **Messages with no instrument.** `spend`, `refund` and `payment_received` require one; Scapia, Jupiter Edge, OneCard payments and SBI Card BBPS payments print none, so they always fall through to the LLM or review.
5. **Sender normalisation** (5.1): `JM-HDFC-BK` normalises to `HDFC-BK`, which fails the sender pattern.
6. **Section 9.2 example class** `[A-Za-z0-9._-]` breaks the 6.1 grammar (an unescaped `-` that is not a range). The conformance fixtures correctly use `[A-Za-z0-9._\-]`. Resolved on 2026-12-25: section 9.2 has the escaped form.
7. **Unicode letters** (5.2): canonical text is not Unicode-normalised, so RCS messages in "Mathematical Sans-Serif" letters need separate templates.
8. **Citations for seeded lounges** (server-interfaces.md 4.4): resolved by D70. An owner-confirmed seeded row is cited from its seed document record (`seed_documents`) with the alias's raw name as the quote.
9. **Lounge identity has no zone:** resolved on 2026-12-25 for `lounges_identity_uq` (migration 0005) and the stage's lookup. `lounge_aliases_identity_uq` still has none. The seed keeps its "(International)" names and alias qualifiers, because published lounge ids must not change.
10. **Railway platforms.** The schema has no platform field; the seed writes `PF<n>` as the terminal. The scraper's `normalise_terminal("Platform 16")` returns None, so a railway listing matches only if extraction writes `PF16`.
11. **Lounge name normaliser** (`scraper/scraper/lounges/normalise.py`) drops non-ASCII characters (`O’Vetra` → `ovetra`); the spec and the seed turn them into a space (`o vetra`). Shared test vector: `"O\u2019Vetra Domestic Lounge"` → `"o vetra domestic lounge"`.
12. **Seeds run once** (server-interfaces.md 3.2). After a database has applied a seed file, the API never re-applies it, so a later edit to a seed needs a new numbered file (`db/seeds/load.sh` re-applies every file, so it does pick up additions).

## Resolved in integration

- **Seed placement.** Every set used to keep its SQL in a subdirectory, which the API runner (top-level `SEEDS_DIR/*.sql` only) never applies. All seed SQL is now generated at the top level of `db/seeds` (`0100`–`0140` catalog, `0200` lounges, `0300` SMS), and `db/seeds/load.sh` is the single loader. See README.md.
- **Duplicates across the template libraries.** Issuers `sbi-card` and `federal`, senders `SBICRD` and `FEDBNK`, and the six catalog banks' issuer rows were listed in two places; each is now emitted once. `build.py` fails if two copies ever disagree, or if two libraries carry the same template id or the same regex for the same event type. No template was a duplicate; several live templates per sender are kept.
- **Issuer ids.** All sets use the catalog's ids and names for the six catalog banks (`hdfc`, `icici`, `axis`, `au`, `yes`, `hsbc`); `build.py` checks it.
