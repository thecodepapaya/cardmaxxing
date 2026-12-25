# Product scope

Last updated: 2026-12-25

The app is called **CardMaxxing** (package `dev.thecodepapaya.cardmaxxing`, D73). A personal spend and card-benefits tracker for India, Android only, for one user. Its repo is public. It covers credit cards, debit cards and UPI.

## Core features

1. **Cards held.** The user picks their card products manually from a catalog. A card or bank the catalog lacks can be added by hand and is tracked in full, without benefits until the catalog lists it (P36, built 2026-12-25, not confirmed by the owner).
2. **Cards detected from SMS.** A bank SMS gives the bank and the last four digits, never the card variant. A newly seen card prompts the user to map it to a catalog product. This works for any bank's messages, and a card the list does not have is a valid answer, under any bank the app knows (P34, P36, D114). A bank the phone has not seen before is read from its second payment message (P41).
3. **Spend tracking** per card, from SMS.
   - **UPI spend** too, through the same SMS pipeline and templates.
   - **Debit cards** are in scope: they have no billing cycle but do carry spend-gated benefits.
4. **Balance tracking** for cards and UPI-linked accounts, kept locally from balance SMS and the transaction ledger.
5. **Billing date estimation** from SMS, and everything that follows from knowing the cycle (see below).
6. **Cumulative benefits across cards.** Example: "3 airport and 1 railway lounge visits this month: 2 from card X, 1 from card Y, 1 railway visit unlocked by last quarter's spend."
7. **Staying current.** Card rules update as banks devalue cards or change terms. The server finds each bank's cards on the bank's own listing pages; they appear in the app after the owner confirms them (P37).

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
- Forex markup comparison for travel, subscription detection, add-on cards.

## Known hard problems

- Refunds, reversals and EMI conversions
- Duplicate events: one UPI payment can produce more than one SMS, and a bank and a shop can both report one payment
- UPI on a RuPay credit card is credit card spend, and must be attributed to the card, not the bank account
- Merchant name normalisation
- SMS carries no merchant category code, so categories must be inferred from the merchant name. Reward exclusions (rent, fuel, wallets, utilities) depend on the category.
- Benefit periods differ by rule: calendar month, quarter, statement cycle, card anniversary year.
- Lounge visits are hard to observe. Access is moving from card swipe to vouchers, so the voucher SMS is the likely signal, with a one-tap manual log as fallback.
