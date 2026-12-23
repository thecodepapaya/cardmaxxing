# Gaps: senders and formats not confirmed

Last updated: 2026-12-23

Nothing below is in `senders.json` or `templates/` unless stated. No sender header was invented; a header appears in `senders.json` only when a message carrying it was seen in a public source, or (RBL, Amex, Standard Chartered, IDBI) when it is also listed for that bank in a published DLT header list.

## Overlap with sibling libraries

- **SBI Card.** The brief assigned SBI Card here, but `db/seeds/templates/library/sbicard.json` already holds the spend (with merchant, and with available limit), payment-received and e-statement templates. Duplicates were removed from this library; only `sbicard-cc-reversal-v1` remains. SBICRD is repeated in `senders.json` with the same values as the sibling registry.
- **Federal Bank, Scapia, Jupiter Edge.** `db/seeds/templates-more/banks` covers Federal Bank (FEDBNK, FEDSCP) and Jupiter Edge (JTEDGE). This library adds only formats it does not have: debit card purchase, two cash deposit machine wordings, and the FEDSMS credit. FEDBNK is repeated in `senders.json` with the same values.

## Issuers with no template

| Issuer | What is known | Why no template |
|---|---|---|
| American Express India (AMEXIN, MYAMEX registered) | Spend alerts read "Alert: You've spent INR X on your AMEX card ** 91234 at MERCHANT on 20 August 2025 ...". | **Spec gap.** Amex prints the last five digits of the 15-digit card. `card_last4` must be exactly four digit-isolated digits (template-format.md 7.1), so the last four cannot be taken out of "91234", and `spend` requires an instrument. A spend template is impossible without a spec change (for example a `card_last5` field, or allowing card_last4 to take the last four of a longer masked suffix). Statement text ("statement ... has been generated. Total spent INR X") reports spend, not a due amount, so it is not a `statement_generated` template either. Other Amex headers in the DLT list (AMEXBK, AMEXBP, AMEXBT, AMEXEP, AMEXSR, AXPOPS, AXPVPN, AEITSM, MIAMEX, EXCLCK) have no known purpose and are not registered. |
| Standard Chartered credit cards (SCBANK registered for accounts) | sc.com lists card transaction, payment and limit alerts, but no wording. Only Pakistan card SMS (sender 9220) were found. | No Indian card SMS text found. FROMSC is in the DLT list for Standard Chartered but its use is unknown; not registered. |
| Scapia Federal credit card (FEDSCP, registered by the banks library) | "Your txn of ₹X at MERCHANT on your Scapia Federal Visa credit card was successful", "We've received your payment of ₹X towards your Scapia Federal credit card". | No card digits are printed, and `spend`/`payment_received` require an instrument. Would need the phone to attribute the message by sender (one card per header), which the spec does not provide. |
| Jupiter Edge CSB credit card (JTEDGE, banks library) | "₹100.00 paid from your Edge CSB Bank RuPay Credit Card to MERCHANT on 2026-05-29T17:55:25.123456+05:30 IST". | Same: no card digits. Left to the banks library. |
| Uni Cards, Kiwi, other co-brands | No sender header or SMS text found. Uni cards issued with Yes Bank or SBM may arrive from the partner bank's header. | Unknown. |

## Formats not covered for covered issuers

| Issuer | Format | Reason |
|---|---|---|
| SBI Card | "We have received payment of Rs.X via BBPS & the same has been credited to your SBI Credit Card. Your available limit is Rs.Y." (also "via RuPay Debit Card") | No card digits; instrument required. Kept as a negative sample. |
| SBI Card | "Dear SBI Cardholder, payment of Rs. X for your SBI Credit Card has been successfully processed. ref no : ..." | No card digits. |
| SBI Card | Bill Pay Alert for a linked biller ("you have a new Jio Postpaid bill ... for Rs. X due by dd-Mon-yyyy") | A biller's bill, not a card statement or due reminder. |
| SBI Card | Spend alerts sent over RCS in Unicode "Mathematical Sans-Serif" letters | The canonical text is not Unicode-normalised (5.2), so the ASCII pattern cannot match those letters. Needs a separate template written in those code points, or a spec change. |
| BOBCARD | "BOBCARD **NNNN statement for ... is ready ... no payment due ... Min. due: Rs X" | Seen only as a regular-expression rule in another project, not as message text. |
| BOBCARD | Due reminders | No text found. |
| OneCard | Payment received ("Hola! that was sweet. We have received payment against your OneCard for Rs.X on dd Mon yyyy.") and reversals | No card digits. Kept as negative samples. |
| OneCard | `onecard-cc-card-ending-v1` ("You've made a booking of Rs. X on MERCHANT on card ending XXNNNN", "You've fueled up for ...") | Known only from an open-source parser's documentation comments, not from a captured message. Seeded with status `candidate` (priority 90), so it stays out of the shared feed until a captured message confirms it and a reviewer sets it `active`. |
| RBL Bank | Payment received, statement, due reminder, UPI-on-RuPay-card spend | Only one masked spend message was found. RBL's card-alert header is RBLCRD per press reports of BP-RBLCRD (2021); the template also lists RBLBNK in case card alerts arrive from it. |
| Standard Chartered | UPI credits, debit card spends, balance alerts | No text found. |
| IDBI Bank | AutoPay mandate debit ("Your account has been successfully debited with Rs X on dd-Mon-yy towards MERCHANT for AutoPay MANDATE, RRN N") | No account digits. Kept as a negative sample. |
| IDBI Bank | Debit card, ATM, NEFT/IMPS, credit card | No text found. IDBIDL (in the DLT list) has no known purpose; not registered. |
| Federal Bank | "Debited Rs X from a/c XXNNNN on 24JUN2026 21:35 via NEFT to PAYEE.Ref N.Bal Rs Y" | Federal sends this and "PAYEE has received Rs X from your A/c NNNN via NEFT ..." for the same transfer, and the banks library already templates the second. Adding the first would record every NEFT transfer twice, since only UPI events are deduplicated by reference. |
| Federal Bank | "Rs 1500 withdrawn@ LOCATION on 21JAN26 17:59 Bal Rs Y Ref N" (ATM) and "Rs X debited via UPI on ... to VPA ..." | No account or card digits. |
| slice | "Rs. X has been credited to your A/c xxNNNN from PAYER on dd-Mon-yy via RTGS (Ref ID: ...)" | Seen once; different word order from the IMPS/UPI credits. Not templated yet. |
| slice | Card repayment ("Repayment of Rs.X received for the slice credit card"), autopay bill paid, transfer from the slice account to the card | No card digits, or not an event the spec models. |
| slice | SLCBNK header | Known from an open-source parser's sender rule ("e.g. VA-SLCBNK-S"), not from a captured message. Registered with `"confirmed": false` because the slice templates are shared across its headers; drop it if it proves wrong. |

## Spec observations

- BOBCARD: UPI spends on a RuPay BOBCARD send the same text as card spends ("ALERT: INR X spent on your BOBCARD ending NNNN at MERCHANT ..."), so `bobcard-cc-spend-v1` cannot tell them apart and records both as rail `card`. Where UPI-on-RuPay credit earns differently, a UPI spend may get the wrong reward or benefit result. If a distinguishing token is found later, add a rail `upi` template with a higher priority.
- 7.1 `card_last4` cannot express issuers that print five masked digits (Amex). See above.
- 3: `spend`, `refund` and `payment_received` require an instrument. Several card-first brands (Scapia, Jupiter Edge, OneCard payments, SBI Card BBPS payments) print none, so their messages always fall through to the LLM or review path.
- server-interfaces.md 3.2 loads only top-level `SEEDS_DIR/*.sql`; `cards.sql` (like `banks.sql` and `db/seeds/templates/seed.sql`) needs the integration step to place it.
