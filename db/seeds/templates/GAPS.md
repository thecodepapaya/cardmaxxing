# Gaps

Last updated: 2026-12-23

What could not be confirmed while building this seed library. "Seen" means the header or wording appeared in public material read on 2026-12-23: news coverage of the TRAI header suffix rules, and the public test fixtures of the open-source PennyWise AI SMS parser. Those fixtures may themselves be edited or partly invented by their authors, so even `active` templates need confirming against a real inbox. Their wording was used as a reference only: an earlier version of the samples here reused some of their card digits, account fragments, references and amounts; all of those were replaced with invented values, and `go run . check` now rejects card or account digits outside an approved fake list and 12-digit references outside `6123456789NN` / `600000NNNNNN`.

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

**Consequence for coverage:** candidates never reach phones (template-format.md 11). Every statement-generated template, the only lounge notice and the only reward-points notice are candidates, so this library gives phones **no** statement, lounge or reward-points parsing yet, and due reminders only for Kotak (`kotak-cc-due-reminder-v1`). The brief asked for that coverage; it reaches phones only after someone confirms each wording against a real (redacted) message and sets it `active`. They were not promoted because no real message was available to confirm them.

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
- **HSBC debit card spends**: the alert masks all but two card digits (`XXXXX12xx` in the synthetic sample), so no instrument can be captured; a negative sample documents this.
- **AU account alerts with an unmasked account number** (`A/c 1234567890`) are not matched: the instrument would be a full account number, which these templates deliberately do not capture.
- **HDFC debit card spends, ATM withdrawals for banks other than ICICI, fee, EMI and terms-change notices**: not attempted in this first library.

## Spec notes

- The API migration runner reads only top-level `db/seeds/*.sql` (server-interfaces.md 3.2), so `db/seeds/templates/seed.sql` is not applied at start-up. `go run . generate -publish` writes the same SQL to `db/seeds/0150_sms_senders_templates.sql`, and `go run . check` then keeps it in step. This package may write only inside `db/seeds/templates/`, so the integration step must run `-publish` (or otherwise place the file). The catalog seed has the same placement issue (`db/seeds/catalog/*.sql`). Seeds run once, so a library change after deployment needs a new numbered file.
- Issuer ids are not fixed by any spec. The six banks the catalog seed owns (`hdfc`, `icici`, `axis`, `au`, `yes`, `hsbc`) use the catalog's ids, names, short names and websites exactly; `go run . check` compares them with `db/seeds/catalog/catalog_seed.json`. This package adds only `sbi`, `sbi-card` (same values as `templates-more/cards`), `kotak`, `idfc-first` and `indusind`. The seed and the catalog seed load in either order without duplicates (`verify-postgres.sh` cases 2 and 3).
