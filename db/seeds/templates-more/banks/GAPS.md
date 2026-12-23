# Gaps

Everything below was looked for and not confirmed. No sender header here was invented; a header appears in `senders.json` only when a source named it, and `confirmed` is true only when a message with that header was seen.

## Banks with no confirmed sender header

| Bank | What was found | Status |
|---|---|---|
| Bank of Maharashtra | Bank pages confirm SMS alerts exist but give no header or wording. | Not registered. No templates. |
| Ujjivan Small Finance Bank | Only unverified third-party sender lists. | Not registered. No templates. |
| Paytm Payments Bank | Headers PAYTMB, PYTMBK and IPAYTM appear only in small, unverified hobby repositories, with formats that look invented. | Not registered. No templates. |
| Fi (Federal Bank partner) | A header FEDFIB appears in a parser's Federal Bank list with no message, and "FIMONY" only in an unverified list. Fi's account alerts may come from FEDBNK. | FEDFIB not registered. Fi users get FEDBNK templates if the bank sends from FEDBNK. |
| Jupiter savings account (Federal Bank partner) | No Jupiter-specific account header confirmed. The Jupiter Edge CSB RuPay card header JTEDGE is confirmed and has a template. | Account alerts covered only if they come from FEDBNK. |
| DBS Bank India | A parser accepts any sender containing "DBS" and shows only fragments ("debited with INR", "Current Balance is INR"). | Not registered. No templates. |

## Registered senders without templates

| Sender | Why no template |
|---|---|
| IOBCHN (Indian Overseas Bank) | Named in a parser's sender list but never seen on a message. The one known format masks the account with only two digits (`XXXXX00`), which `account_suffix` (3 to 6 digits) cannot take, and no card digits are given, so no instrument can be mapped (rule T06). |
| AIRBNK (Airtel Payments Bank) | Named in a parser. Both known formats ("Airtel Payments Bank a/c is credited with Rs.X. Txn ID: …" and "Rs. X debited from Airtel Payments Bank a/c Txn ID … Bal:…") carry no account or card digits, so no instrument can be mapped. |
| IPBMSG (India Post Payments Bank) | Header pattern `XX-IPBMSG-S/T` named in a parser; only fragments of the wording ("A/C X1234", "Avl Bal Rs.", "for UPI to …", "Info: UPI/CREDIT/…") were found, not a full message. |
| FEDSCP (Scapia Federal credit card) | The one known format, "Yay! We've received your payment of ₹X towards your Scapia Federal credit card.", carries no card digits. |
| PNBBNK, UBOI, BOIBNK, BANDHN | Accepted by a parser's sender check but never seen on a message. Not registered. |

## Formats seen but not templated

| Sender | Format | Reason |
|---|---|---|
| PNBSMS | `A/c XX1234 debited with Rs.700.00,02-12-2026 10:00:00 thru card XX0000 . Out of 5 free txn on PNB ATM…` (ATM withdrawal) | The amount is followed by `,` and a digit, so it fails digit isolation (spec 7.1) and can never convert. See spec issues below. |
| PNBSMS | `Ac XX0000 Debited by ₹125.00,01-01-2026 12:00:00 RRN-… thru Debitcard XXXX0000.Aval Bal INR … CR.-PNB` | Same digit-isolation problem. |
| PNBSMS | `Ac XXXXXXXX00001234 Debited with Rs…` | Account shown with 8 or more digits after the mask; `account_suffix` allows 3 to 6 and digit isolation forbids taking only the last 4. The `XX1234` form of the same message is templated. |
| PNBSMS | Autopay mandate set-up notice | Not a transaction; kept as a negative sample. |
| INDBNK | `Rs. 700 withdrawn from ATM at <branch> on 02/12/2026.Indian Bank` | No account or card digits. |
| INDBNK | `Your A/c XXX00001234 is credited by Rs. 700 Total Bal : … as on:02/12/2026 10:00 -IndianBank` | Account shown with 8 digits; see PNB above. |
| CENTBK | The one sample seen printed the amount as `Rs. 5.000` (three decimals), probably a masking artefact. | The template accepts normal amounts (`Rs. 2,500.00`); a real three-decimal amount would not convert. Confirm with a real message. |
| UCOBNK | `Your UCO Bank A/c XX1234 has been Debited with Rs..50 by Transfer…` | `Rs..50` has no integer part, which the amount type rejects. Kept as a negative sample. |
| FEDBNK | `Rs 150.00 debited via UPI on … to VPA … .Ref No … .Small txns?Use UPI Lite!-Federal Bank` | No account digits. Kept as a negative sample. |
| FEDBNK | UPI payee shown as a truncated handle (`sampleshop@o`) | Captured as `merchant` text, not `vpa`: the truncated domain fails the vpa type. |
| All | Statement generated, due reminders, balance enquiry replies, refunds | No confirmed wording for any of these banks. Federal's missed-call balance reply ("Your available balance for a/c no(s) SBA1234 is INR …") was seen only with masked amounts and an `SBA` prefix whose digit count is unknown. |

Formats whose only evidence is one source (all of them) should be re-checked against real messages before relying on them; every template has `priority` 100 and can be withdrawn without affecting others.

## Spec issues to report

1. **Digit isolation versus PNB's `amount,date` layout** (template-format.md 7.1). PNB prints `Rs.700.00,02-12-2026`. The comma after the amount is followed by a digit, so the amount is never digit-isolated, and no template can read these messages. Suggest: treat `,` as a group separator only when followed by exactly 2 or 3 digits and then a non-digit.
2. **Section 9.2 example class `[A-Za-z0-9._-]` breaks the grammar** of 6.1, which requires `-` inside a class to be escaped unless it is a range. The conformance fixtures correctly use `[A-Za-z0-9._\-]`; the prose example should match, or a generator that copies it will fail T02.
3. **Long account numbers.** Several banks print 8 or more account digits after a mask (`XXXXXXXX00001234`). `account_suffix` allows only 3 to 6 digits and digit isolation forbids capturing the tail, so these messages cannot carry an instrument.
4. **Seed loading** (server-interfaces.md 3.2) applies only top-level `SEEDS_DIR/*.sql`. Resolved for the image by `deploy/api.Dockerfile`, which flattens `db/seeds` in a fixed order (catalog first, this directory fourth). A runner that recursed into subdirectories itself would need the same order.
5. **Issuer ids and names differ between seed sets**: the catalog seed uses short ids and legal names (`hdfc`, "HDFC Bank Limited"), `db/seeds/templates/` long ids and short names (`hdfc-bank`, "HDFC Bank"). This set follows `db/seeds/templates/` for names and matches an existing issuer by id, name or short name, which covers both conventions for the banks here, but a shared id list with the catalog owner would be better. None of this set's banks is in the catalog today.
