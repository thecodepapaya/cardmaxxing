# The user's cards

Last updated: 2026-12-23

These seed the source registry and test the rules schema. Kept in its own note so it can be left out if the repo is opened.

| # | Card | Type | Network | Status |
|---|---|---|---|---|
| 1 | ICICI Amazon Pay | Credit | Visa | |
| 2 | ICICI Coral | Credit | RuPay | UPI-capable |
| 3 | HDFC Millennia | Credit | Visa | |
| 4 | HDFC Millennia | Debit | Visa | |
| 5 | Axis MY Zone | Credit | Mastercard | |
| 6 | AU ixigo | Credit | Visa | |
| 7 | HDFC Bank UPI Credit Card | Credit | RuPay | Digital only, lives in the HDFC app. No physical card. |
| 8 | Uni Card (Yes Bank) | Credit | Mastercard | |
| 9 | HSBC Advance | Debit | | |

## What this list tells us about the design

- Two debit cards, so the catalog and benefits engine must cover debit cards, not only credit.
- A digital-only card, so the catalog cannot assume a physical card exists.
- Two RuPay credit cards, so UPI-on-credit-card spend will occur and must be attributed to the card.
- Six issuers (ICICI, HDFC, Axis, AU, Yes Bank, HSBC), plus co-brand terms for Amazon, ixigo and Uni, so the source registry starts with those.
