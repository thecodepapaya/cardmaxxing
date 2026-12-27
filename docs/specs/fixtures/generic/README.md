# Generic SMS fixtures ("any bank, any card")

A generated matrix of synthetic bank messages for [phone-data-model.md](../../phone-data-model.md) 8.5 (sender admission) and 8.6 (structural extractor), and [template-format.md](../../template-format.md) 5.1 and 7.1. Every message is composed by `tools/sms-fixture-gen/gen.py` from invented names (Northwind, Tidewater, Meridian and Lakeshore Bank; ACME STORE, Blue Kettle Cafe) and the sample digits of template-format.md 9.3. None is, or is derived from, a real SMS.

**Do not edit these files.** Change the generator, run it, and commit both:

```sh
python3 tools/sms-fixture-gen/gen.py            # write
python3 tools/sms-fixture-gen/gen.py --check    # fail when the files differ from a fresh run
```

`tools/spec-check` runs `--check` and also checks the shape, the consistency rules below, literal presence of every extracted value, and that nothing looks like real data. The Kotlin tests run every case through the phone's code. Where a case and the spec text disagree, that is a bug in the spec (8.6, "Conformance").

## Files

| File | Cases | What varies |
|---|---|---|
| `headers.json` | 104 | {no prefix, `XY-`} × {6 letters, 3 to 9 letters, letters and digits, inner hyphen} × {no suffix, `-S`, `-T`, `-P`, `-G`, `-X`} × {upper, lower}, one message; then a phone number, a `+91` number, short codes, empty, blank, a lone suffix, a header that is too long |
| `amounts.json` | 40 | {`Rs.`, `Rs`, `INR`, `₹`, trailing `INR`} × {no decimals, 2 decimals, Indian grouping, western grouping} × {space, none} |
| `endings.json` | 115 | `XX4321`, `x4321`, `*4321`, `**4321`, `ending 4321`, `ending with 4321`, a 5-digit card ending, `A/c XX778`, `A/c no. XXXXXXXX5566`, a 16-character masked account, a 12-digit run, and no tail |
| `transactions.json` | 212 | spent, debited, paid, sent, withdrawn, purchase, credited, received, refunded, reversed × credit card, debit card, account, UPI with a reference, UPI on a credit card, NEFT, IMPS, ATM × amount first, ending first, merchant first; with and without date, time, balance or limit, reference, UPI id, footer, bank sign-off |
| `bills.json` | 60 | statement generated, due on, minimum due, pay by; balance, limit and outstanding messages |
| `declined-types.json` | 24 | fee, EMI and reward points: stored, never answered by the structural extractor |
| `unanswerable.json` | 30 | two amounts, two tails (also a transfer that calls neither end or both ends "your"), two directions, a credit card beside an account balance, a figure in another currency that can be read two ways, two sums in two currencies, no tail: stored when the sender is known, extractor answers null |
| `footers.json` | 18 | a payment with a line after it about an EMI offer, points or cashback to come; a card of no stated kind: answered from the payment's own sentence |
| `bank-alerts.json` | 272 | the common shapes of Indian bank alerts, from banks nobody listed: card spend, POS, ATM, UPI, NEFT and IMPS, card payment received, statement, reminder; with greetings, dispute lines ("Not you? Call …", "SMS BLOCK …", a link), balance lines and run-together sentences; the passive, thanking and noun forms ("has been used for", "Thank you for using", "Cash withdrawal of"); a transfer naming two endings; shops named with a word that decides elsewhere (POINTS, FEE, DECLINED, APPLY NOW); an offer after the payment. Every payment is admitted and read |
| `other-currencies.json` | 58 | payments, refunds and cash in other currencies (8.8): code or symbol, before or after, `14,50` and `1.234,56`, a rupee limit or an exchange rate beside; with the rupees stated they are the amount |
| `no-currency-mark.json` | 59 | figures with no currency mark (8.8, D118): the amount beside the verb, a labelled balance or limit, admitted from an unknown sender only when another figure has a mark; then the near misses (EMIs, days, points, a percentage, a date, a reference, an ending, `1.234`, `1,23`), which give nothing |
| `other-side.json` | 84 | what senders that are no bank (telecom, insurer, fund, bill-payment app, utility, wallet, lender, shop, cab) write about the user's card or account, in every directory: told from the other side, dropped by the body test and never answered; worded like a bank, answered, and left to the rule for whose card it is (8.7); money moved in a wallet with no card or account in it, never kept |
| `negatives.json` | 138 | codes with an amount, every failed and not-yet marker of 8.5, mandates, offers (also one that says "credited to your A/c"), shop order confirmations, a personal number: nothing stored |

## Format

```json
{ "fixture_format": 1, "generator": {"seed": 20261225, "version": 1}, "group": "<file name without .json>",
  "cases": [ { "id": "...", "header": "...", "directory": "listed|template|learned|none",
               "received_at": "...", "body": "...", "expected": { ... } } ] }
```

- `header`: the raw sender address. `body`: the message; it is already canonical text (template-format.md 5.2).
- `directory`: where the phone's directory holds this case's key. `listed`: the catalog registry, kind transactional or service. `template`: named by a stored template that is not withdrawn. `learned`: in `learned_senders`. `none`: in no directory. A runner builds the directory for each case from this and `expected.header.key`.
- The first message of a new sender to pass the gate is only held (8.5, "Confirming a new sender"). For `directory` `none`, `expected` is what happens when the sender has another stored message that passes: the runner puts one there.
- `received_at`: an instant with offset, for year inference (template-format.md 7.2).

`expected` is what the pipeline of 8.1 does, stage by stage. A stage that is not reached reads as "no":

| Key | Meaning |
|---|---|
| `header` | `SenderFilter.parse`: `{"key", "category"}` (`category` is the suffix letter, upper case, or null), or null when the header does not normalise. A phone number without `+` normalises (5.1) and is rejected by the next rule. |
| `verdict` | `SenderFilter.classify`: `known`, `unknown`, `rejected_unregistered`, `rejected_promotional` |
| `admitted` | The admission gate's answer. Null unless `verdict` is `unknown`: the gate is not asked. |
| `likely_event` | True when the event detector was reached (`known`, or `unknown` and admitted) and said yes. False for a rejected or unadmitted message, whatever its text, and for a `learned` sender's message that fails the body test (8.5). |
| `stored` | The raw SMS is stored (step 4 of 8.1). Always equal to `likely_event` here, because no case has a template. |
| `structural` | The structural extractor's answer for a stored message: `{"event_type", "rail", "funding_source", "fields"}`, or null when it must decline. Null when the message is not stored. |

`fields` holds converted values as in template-format.md 8.3: amounts in paise, `card_last4` and `account_suffix` by 7.1 (a longer printed run gives its last four digits), dates `YYYY-MM-DD`, times `HH:MM:SS`. `currency` is there only when the amount is in another currency and the message does not state the rupees (8.8); `amount` is then in hundredths of that currency. The fields are exact: an extractor that returns one more or one fewer fails the case.

## How the messages are kept unambiguous

The expected values are known from how each message was put together, so the wording avoids anything 8.6 could read two ways (`bank-alerts.json`, `other-currencies.json` and `no-currency-mark.json` apart: their wordings are the point, and each expected value is written out by hand):

- In a spend or refund only one of "at", "to", "towards", "for" appears in the sentence with the amount, and only before the merchant; in a payment received only one of "from", "by". A message with no merchant has none of them there. The merchant is followed by " on ", " Ref", " UPI", " Avl", " Bal" or the end of the sentence.
- A date written with a space or without a year (`05 Nov 2026`, `05-Nov`) ends its sentence and has no time after it.
- A credit card message never has an account word or an available balance; a bank account message never has a limit, an outstanding or a due figure.
- Bills label every figure ("Total due", "Amount due", "Min due", "Minimum due").
- Footers ("Not you? Call 18000000002.", "Never share your OTP or PIN with anyone.") and the bank sign-off follow a finished sentence.
- A message with no tail is written `Rs.500`, so a rule that took the dot for a mask would wrongly admit it.

Properties every case holds (8.6): every extracted amount and tail is a literal, digit-isolated substring; a `-P` message is never stored; a negative never yields an event; the same text under any header variant of one key gives the same result.
