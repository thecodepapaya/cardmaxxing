# Benefits engine fixtures

Acceptance tests for `BenefitsEngine` ([phone-data-model.md](../../phone-data-model.md) section 8.4). Semantics and explanation templates: [catalog-schema.md](../../catalog-schema.md) section 4. All issuers, cards, merchants and amounts are synthetic.

## File format

Each `NN-name.json` decodes with `CoreJson` into `BenefitsFixture` (phone-data-model.md section 9):

| Field | Meaning |
|---|---|
| `name`, `description` | What the case covers. |
| `as_of` | The evaluation date (India). |
| `catalog` | A complete catalog snapshot, valid against [catalog.schema.json](../../catalog.schema.json) and the cross-reference rules. |
| `instruments` | `Instrument` objects. |
| `statement_days` | Instrument id to statement day, as the billing cycle estimator would supply. |
| `events` | `Event` objects, discriminated by `type`. Already deduplicated. |
| `expected` | The exact `EntitlementState`. Compare with `==`, explanations included. |

## Cases

| # | Covers |
|---|---|
| 01 | Calendar month, quota without a gate; voucher SMS and manual log both count as use; last month's voucher does not. |
| 02 | Calendar quarter, previous-period gate met (railway lounge); a 23:10 IST spend on 30 Sep stays in Q3. |
| 03 | Previous-period gate missed; a spend at 00:20 IST on 1 Oct (30 Sep in UTC) belongs to Q4. |
| 04 | Current-period gate not yet met: `locked`, amount still to spend. |
| 05 | Current-period gate met, one of two used. |
| 06 | Calendar year milestones: one achieved, one in progress; paise in amounts. |
| 07 | Statement cycle cashback hitting its cap; statement day 31 clamped to 30 Nov; category eligibility; rent excluded. |
| 08 | Statement cycle cashback under the cap; refund subtracts spend and cashback; per-transaction flooring; a spend after as-of ignored. |
| 09 | Card anniversary year fee waiver; excluded fuel and wallet loads; payments are not spend; a null category counts. |
| 10 | UPI spend not counted (`upi_spend_counts: false`) on a RuPay UPI credit card; rent excluded. |
| 11 | UPI spend counted; tiny amount floors to zero cashback; null category counts; fuel excluded. |
| 12 | Rule change on an effective date, evaluated before it: old rule applies. |
| 13 | Same catalog and events, evaluated after it: new rule applies to a gate measured over a period under the old rule. |
| 14 | Combining across four cards, credit and debit, monthly and quarterly; an exhausted card; a locked railway rule; a bank account and an unmapped card ignored; totals. |
| 15 | Reward points: per-transaction flooring, merchant accelerator with a points cap. |
| 16 | `needs_setup` for a statement-cycle rule without a statement day and an anniversary rule without a card-since date; `info` shape. |
| 17 | Statement cycle with a previous-cycle gate; anniversary on 29 Feb clamped to 28 Feb. |
| 18 | Rules that are not benefits (only an exclusion, only a description) and a repeat of a benefit under another series: nothing is added to case 08. |
| 19 | Unlimited visits, no gate, no period; logged visits change nothing. |
| 20 | Unlimited, locked by a gate over the previous 3 calendar months. |
| 21, 22 | That gate on a quarterly quota: met, with spends either side of midnight IST at the window's edge; locked again a month later in the same quarter. |
| 23 to 25 | A second limit per quarter within a yearly quota: it binds; it is used up; a tie, where it does not bind. |
| 26, 27 | The limit's quarter begins before the card year; the same with no card start date. |
| 28 | Two golf rules: a mark that names its rule, and one that names none and counts nowhere. |
| 29 | Only foreign spends earn; one with no rupee value yet counts 0 and is reported in `unconverted`. |
| 30 | Described benefits (insurance) and a repeat. |
| 31 | One count for both airport types; a voucher that names the domestic one counts on it. |
| 32 | A total over a limited and an unlimited card. |

Cases 19 to 32 (D108) follow [lounges-and-benefits.md](../../lounges-and-benefits.md) section 4. The engine does not compute them yet: they wait for its work package 5.

Period types: calendar month (01, 10, 11, 14, 15), calendar quarter (02 to 05, 12 to 14), calendar year (06, 16), statement cycle (07, 08, 16 to 18), card anniversary year (09, 16, 17).

## Provenance

Cases 19 to 32 come from a second reference implementation, which reproduces 01 to 18 exactly; their explanations were written in the spec first.

The expected outputs were computed by an independent reference implementation of catalog-schema.md section 4 and checked by hand. Every catalog in these files was validated against catalog.schema.json and the cross-reference rules, and each of 01 to 18 decodes into the Kotlin types of phone-data-model.md and re-encodes to identical JSON. If an implementation disagrees with a fixture, check the spec first; a fixture that contradicts the spec is a bug to report, not to code around.
