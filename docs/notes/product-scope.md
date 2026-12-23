# Product scope

Last updated: 2026-12-23

A personal credit card tracker for India, Android only, for one user. It may be open-sourced later.

## Core features

1. **Cards held.** The user picks their card products manually from a catalog.
2. **Cards detected from SMS.** A bank SMS gives the bank and the last four digits, never the card variant. A newly seen card prompts the user to map it to a catalog product.
3. **Spend tracking** per card, from SMS.
4. **Billing date estimation** from SMS, and everything that follows from knowing the cycle (see below).
5. **Cumulative benefits across cards.** Example: "3 airport and 1 railway lounge visits this month: 2 from card X, 1 from card Y, 1 railway visit unlocked by last quarter's spend."
6. **Staying current.** Card rules update as banks devalue cards or change terms.

## What follows from billing cycle estimation

- Unbilled spend and a predicted statement amount per card
- Reconciliation: predicted versus actual statement amount. A gap means missed SMS, fees or interest.
- Benefit periods that run on the statement cycle instead of the calendar
- Which card has the longest interest-free period today
- A dues calendar across cards, with payment detection
- Utilisation at statement date (the figure reported to credit bureaus)
- Card anniversary, inferred from the annual-fee SMS, which anchors anniversary-year milestones and fee-waiver tracking

## Feature ideas (backlog, not committed)

- **Best card for this purchase,** given merchant and amount, accounting for caps already hit and milestones in progress. Expected to be the most valuable addition.
- **Milestone and fee-waiver nudges,** such as "₹18k more by 31 Mar waives the annual fee".
- **Cap tracker,** such as "cashback cap reached on card X this month, switch to Y".
- **Keep-or-cancel view:** value realised versus annual fee, per card.
- **Reward points:** balance, expiry, best redemption or transfer value.
- **Devaluation feed:** changes affecting the user's own cards, with before and after.
- Forex markup comparison for travel, subscription detection, add-on cards, UPI spends on RuPay credit cards.

## Known hard problems

- Refunds, reversals and EMI conversions
- Duplicate events if more than one channel is ever ingested
- Merchant name normalisation
- SMS carries no merchant category code, so categories must be inferred from the merchant name. Reward exclusions (rent, fuel, wallets, utilities) depend on the category.
- Benefit periods differ by rule: calendar month, quarter, statement cycle, card anniversary year.
- Lounge visits are hard to observe. Access is moving from card swipe to vouchers, so the voucher SMS is the likely signal, with a one-tap manual log as fallback.
