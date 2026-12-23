# Existing apps

Last updated: 2026-12-23

Conclusion: no single app found covers the full scope. Several cover parts, and SaveSage comes closest.

Caveat: this comes from web searches of app listings, forum posts and vendor pages on 2026-12-23. Nothing was tested hands-on, so feature claims are unverified. CRED was not checked properly; one search returned nothing relevant.

## Who covers what

| App | What it does | Where it falls short |
|---|---|---|
| SaveSage | Manages multiple cards, tracks reward points and expiry, has an AI "which card to use" assistant. Founder mentions a lounge access tracker. Reads SMS (mandatory on Android) and optionally email. | A forum user said the lounge section just says "check bank for more details". No confirmation of milestone tracking. App Store reviews complain about the paywall. |
| CheQ (Wisor) | Recommends the best card per purchase from linked-card transaction data. | Recommender and bill payment; no cumulative benefits tracking found. |
| axio (formerly Walnut) | Detects cards from SMS, tracks spend and dues. | Knows nothing about card variants or benefits. |
| Card Perks | Says it tracks remaining lounge visits per quarter. | Appears to be a web tool; unclear whether it reads spend automatically. |
| EQUIS, CardExpress lounge checkers | Check lounge eligibility against quarterly spend criteria. | Manual calculators, one card at a time. |
| CardTrail, Card Insider | Maintain card databases: fees, lounge rules, milestones, devaluations. | Content and comparison sites, not personal trackers. |
| Bank apps (HDFC, SBI YONO, Amex) | Authoritative remaining visits and milestone progress. | One issuer each; no cross-card view. |

## The gap this project fills

1. **Cumulative, cross-card entitlements,** with the reason each one is available.
2. **Spend-gated unlock tracking driven by real transactions,** not a manual calculator.
3. **Dated rule changes applied to the user's own cards.**
4. **Privacy.** The main complaint about SaveSage and axio is giving a third party the whole SMS inbox or mailbox.

## Findings that affect the design

- **Lounge access is moving to vouchers.** One source says HDFC moved most cards from card-swipe to voucher-based access from January 2026. Detecting a visit from a small swipe charge is therefore unreliable; the voucher SMS or email is the better signal.
- **Lounge networks are in flux.** Sources conflict on whether DreamFolks still handles domestic lounges after September 2025. The catalog must model which network or app each card's access runs through, not just a visit count.

## Suggested next step

Try SaveSage and Card Perks for a week before building, to see exactly where they are thin.

## Sources

- [SaveSage on the App Store](https://apps.apple.com/in/app/id6736468204)
- [SaveSage feedback thread, TechnoFino](https://technofino.in/community/threads/feedback-on-savesage-club.34718/post-859974)
- [CheQ Wisor, YourStory](https://yourstory.com/2025/11/cheqs-ai-powered-wisor-pick-right-credit-card)
- [Managing money with axio](https://axio.co.in/blogs/managing-money-with-axio)
- [Best apps to track credit card spends in India, CardTrail](https://cardtrail.in/basics/credit-card-spend-tracking-apps-india/)
- [Credit card milestone benefits guide, CardTrail](https://cardtrail.in/rewards/credit-card-milestone-benefits-india/)
- [Card Perks lounges](https://cardperks.co.in/lounges)
- [EQUIS lounge tracker](https://equis.in/tools/lounge-tracker)
- [CardExpress lounge access checker](https://cardexpress.in/check-lounge-access)
- [Airport lounge access India 2026 guide, CardAdvisor](https://cardadvisor.in/articles/airport-lounge-access-india-guide)
- [How to check lounge access, EaseMoney](https://easemoney.in/credit-card/check-airport-lounge-access-credit-card/)
- [Card Insider on the App Store](https://apps.apple.com/us/app/id1609557864)
