# Gaps

Last updated: 2026-12-23

What could not be confirmed while building this seed library. "Seen" means the header or wording appeared in public material read on 2026-12-23: news coverage of the TRAI header suffix rules, and the public test fixtures of the open-source PennyWise AI SMS parser. Those fixtures may themselves be edited or partly invented by their authors, so even `active` templates need confirming against a real inbox.

## Senders

| Sender | Status | Note |
|---|---|---|
| `SBIUPI` | registered, `confirmed: false` | Widely reported as SBI's UPI header, not seen in a public source this session. |
| Uni Card (Yes Bank) | not registered | No header or message format found. Uni Card alerts may come from Yes Bank (`YESBNK`) or from Uni's own header. This is one of the user's cards; capture a real alert. |
| HDFC Bank UPI Credit Card (RuPay, digital only) | `HDFCBK` assumed | Its UPI spend wording is reconstructed (`hdfc-cc-upi-spend-v1`, candidate). One co-branded HDFC RuPay card format was seen (`hdfc-cc-upi-txn-v1`). |
| `HDFC-BK` style headers (`JM-HDFC-BK`) | not registered | Seen once. Normalisation (template-format.md 5.1) turns `JM-HDFC-BK` into `HDFC-BK`, which fails `^[A-Z0-9]{2,20}$`, so such messages are treated as from an invalid sender. Possibly a spec gap; reported, not worked around. |
| `INDUSIND` (8 characters) | not registered | Seen in one parser's tests as `AD-INDUSIND-S`; bank headers are normally 6 characters. |
| `HDFCCC`, `AXISCC`, `ICICIC`, `KOTAKC`, `SBIPSG`, `SBMSMS` and similar | not registered | Card-specific or legacy headers mentioned informally; none confirmed. |
| PhonePe (`PHONPE`) | not registered | PhonePe sends SMS only for its wallet ("paid ... via PhonePe wallet"). Wallet messages carry no card or account digits, so they cannot satisfy the instrument rule of template-format.md 3; a wallet instrument would need a spec change. Registering the sender would send every wallet SMS to backend templating, where it would fail. |
| Google Pay, Paytm, BHIM, Amazon Pay, CRED | not registered | They do not send UPI transaction SMS; the debited bank does, and those bank formats are covered here. Paytm Payments Bank stopped taking deposits in 2024. |

The header suffix convention (`-S` service, `-T` transactional, `-P` promotional, `-G` government, added by DLT platforms from 6 May 2025) is confirmed by several reports. Sources disagree on whether bank alerts carry `-S` or `-T`; the samples here use both, and normalisation drops the suffix either way.

## Formats kept as `candidate` (reconstructed, unconfirmed)

| Template | Event |
|---|---|
| `hdfc-cc-upi-spend-v1` | UPI spend on an HDFC RuPay credit card |
| `hdfc-cc-payment-received-v1` | HDFC credit card payment received |
| `hdfc-cc-statement-v1` | HDFC statement generated |
| `hdfc-cc-due-reminder-v1` | HDFC due reminder |
| `hdfc-cc-reward-points-v1` | HDFC reward points credited |
| `icici-acct-upi-credit-v1` | ICICI UPI credit to an account |
| `icici-cc-statement-v1` | ICICI statement generated |
| `icici-cc-due-reminder-v1` | ICICI due reminder |
| `icici-cc-lounge-voucher-v1` | ICICI lounge voucher issued |
| `axis-upi-debit-v1`, `axis-upi-credit-v1` | Axis multi-line UPI debit and credit |
| `yes-cc-due-reminder-v1` | Yes Bank due reminder (seen only as a negative example in a parser's tests) |
| `sbi-upi-debit-v1` | SBI UPI debit ("Dear UPI user") |
| `sbicard-statement-v1` | SBI Card statement generated |

## Not covered at all

- **Statement and due messages for Axis, AU, HSBC, Kotak (statement), IDFC FIRST, IndusInd**: no wording found.
- **Lounge notices other than the ICICI candidate**: none found. Lounge visits are mostly visible as a small verification charge and its refund (`kotak-cc-refund-v1` covers Kotak's "from Airport Lounge refunded").
- **Reward points for banks other than HDFC (candidate)**: none found.
- **HSBC debit card spends**: the alert masks all but two card digits (`XXXXX71xx`), so no instrument can be captured; a negative sample documents this.
- **AU account alerts with an unmasked account number** (`A/c 1234567890`) are not matched: the instrument would be a full account number, which these templates deliberately do not capture.
- **HDFC debit card spends, ATM withdrawals for banks other than ICICI, fee, EMI and terms-change notices**: not attempted in this first library.

## Spec notes

- The API migration runner reads only top-level `db/seeds/*.sql`, so `db/seeds/templates/seed.sql` is not applied at start-up. A top-level seed file (or a runner change) is needed; until then use `load.sh`.
- Issuer ids are not fixed by any spec. `seed.sql` adds issuers only when none with the same id or name exists, and senders attach by id, then by name, so a catalog seed with different ids still works as long as the names match.
