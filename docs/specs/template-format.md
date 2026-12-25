# SMS template format

Status: binding contract, format version 1
Last updated: 2026-12-25 (5.1: any suffix letter, inner hyphens; 7.1: card and account endings from longer runs; P35, proposed, engines not yet changed)
Owners: this file, [template.schema.json](template.schema.json), and the conformance fixtures in [fixtures/templates/](fixtures/templates/).

This document defines the SMS parsing template: what it contains, the regex dialect it uses, how a phone picks and applies templates, how values are converted, the placeholder vocabulary used when scrubbing, how long a template lives on the phone, and how templates are versioned for delta sync.

Three components must agree on it:

- The **Go API**, which stores templates, validates generated templates and serves them.
- The **Kotlin engine** on the phone, which runs them.
- The **template generator** (backend templating through OpenRouter), whose output must pass the validator.

Both the Go validator and the Kotlin engine must pass every fixture in `fixtures/templates/`. When this text and a fixture disagree, that is a bug in this spec; report it rather than coding around it.

Key words: **must**, **must not** and **may** are normative. Sections marked *informative* are not.

## 1. Product rules this format serves

- SMS processing is local first. Only the scrubbed text of a message that no template matched may leave the phone.
- The server stores no personal data. A template and its `scrubbed_sample` contain none.
- A value counts only if it appears literally in the SMS (section 8).
- Templates never replace one another. Several can be live for one sender at once.

## 2. The template object

A template is one JSON object. [template.schema.json](template.schema.json) (JSON Schema draft 2020-12) is the structural definition; this section adds the meaning and the rules a schema cannot express.

```json
{
  "format_version": 1,
  "id": "hdfc-cc-card-spend-v1",
  "version": 1001,
  "senders": ["HDFCBK"],
  "event_type": "spend",
  "rail": "card",
  "funding_source": "credit_card",
  "pattern": "^Spent Rs\\.(?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) On HDFC Bank Card (?<card>[0-9]{4}) At (?<merchant>.+?) On (?<date>[0-9]{4}-[0-9]{2}-[0-9]{2}):(?<time>[0-9]{2}:[0-9]{2}:[0-9]{2})",
  "fields": {
    "amount":     { "group": "amt" },
    "card_last4": { "group": "card" },
    "merchant":   { "group": "merchant" },
    "txn_date":   { "group": "date", "format": "yyyy-MM-dd" },
    "txn_time":   { "group": "time", "format": "HH:mm:ss" }
  },
  "priority": 100,
  "status": "active",
  "origin": "curated",
  "description": "HDFC credit card swipe or online spend."
}
```

| Property | Type | Required | Mutable | Meaning |
|---|---|---|---|---|
| `format_version` | integer, `1` | yes | no | Version of this contract. A phone ignores templates with a `format_version` it does not know. |
| `id` | string `^[a-z0-9][a-z0-9-]{2,63}$` | yes | no | Stable identity. Never reused. A changed pattern or field map is a new template with a new `id`. |
| `version` | integer ≥ 1 | yes | assigned by server | Dataset sequence number of this record's latest change (section 11). |
| `senders` | array of strings `^[A-Z0-9]{2,20}$`, 1 to 50 items, unique | yes | yes | Normalised sender ids (section 5) the template applies to. |
| `event_type` | enum, section 3 | yes | no | The event this template produces. |
| `rail` | enum or `null`, section 4 | yes | no | Payment rail, fixed by the template. |
| `funding_source` | enum, section 4 | yes | no | Funding source, fixed by the template. |
| `pattern` | string, 1 to 1000 code points | yes | no | Regex in the dialect of section 6. |
| `fields` | object, section 7 | yes | no | Canonical field name to capture group, with a format for dates and times. |
| `priority` | integer 0 to 1000 | yes | yes | Higher is tried first. Curated templates normally use 100; a more specific variant uses a higher number. |
| `status` | `candidate`, `active` or `withdrawn` | yes | yes | Server-side status, section 10. |
| `origin` | `curated` or `generated` | yes | no | Hand-written or produced by backend templating. |
| `description` | string, at most 500 code points | no | yes | Free text for reviewers. No personal data. |
| `scrubbed_sample` | string, at most 2000 code points | no | no | For generated templates: the scrubbed text it was written from (section 9). Contains placeholders only, never personal values. |

No other properties are allowed. Unknown properties make a template invalid (rule T01).

Mutable means the server may change it in a later `version` of the same `id`. Everything else is fixed for the life of the `id`.

## 3. Event types and their fields

Event type values:

| Value | Meaning |
|---|---|
| `spend` | Money out: purchase, UPI payment, ATM withdrawal. |
| `refund` | Refund or reversal of an earlier spend. |
| `payment_received` | Money in: a credit card bill payment received, or a credit to a bank account. |
| `statement_generated` | A credit card statement was generated. |
| `due_reminder` | Reminder that a payment is due. |
| `balance_update` | A message whose purpose is to report a balance, limit or outstanding. |
| `fee_charged` | A fee or charge: annual fee, late fee, forex markup, and so on. |
| `emi_conversion` | A purchase or balance converted to EMIs. |
| `reward_points_credited` | Reward points credited. |
| `lounge_voucher_issued` | A lounge access voucher was issued. |
| `terms_change` | A notice that card or account terms change. |

"Instrument" below means the field group `{card_last4, account_suffix}`: at least one of them must be present.

| Event type | Required (all) | Required (at least one of each set) | Optional |
|---|---|---|---|
| `spend` | `amount` | instrument | `currency`, `merchant`, `vpa`, `upi_ref`, `txn_ref`, `txn_date`, `txn_time`, `available_balance`, `available_limit`, `total_outstanding` |
| `refund` | `amount` | instrument | same as `spend` |
| `payment_received` | `amount` | instrument | same as `spend` |
| `statement_generated` | `total_due` | none | `card_last4`, `account_suffix`, `currency`, `minimum_due`, `due_date`, `statement_date`, `available_limit` |
| `due_reminder` | `due_date` | none | `card_last4`, `account_suffix`, `currency`, `total_due`, `minimum_due` |
| `balance_update` | none | instrument; and `{available_balance, available_limit, total_outstanding}` | `currency`, `txn_date`, `txn_time` |
| `fee_charged` | `amount` | instrument | `currency`, `fee_description`, `txn_ref`, `txn_date`, `txn_time`, `available_balance`, `available_limit` |
| `emi_conversion` | `amount` | instrument | `currency`, `merchant`, `emi_tenure_months`, `emi_amount`, `txn_ref`, `txn_date` |
| `reward_points_credited` | `points` | none | `card_last4`, `account_suffix`, `points_balance`, `txn_date` |
| `lounge_voucher_issued` | none | none | `card_last4`, `account_suffix`, `voucher_code`, `voucher_count`, `valid_until`, `txn_date` |
| `terms_change` | none | none | `card_last4`, `account_suffix`, `effective_date`, `product_name` |

A template's `fields` must use only field names listed for its event type, must map every required field, and must map at least one field of each required set (rule T06). It may leave out any optional field. Whether a mapped field actually has a value is decided per message (section 8.2, `required_missing`).

For `spend`, `amount` is the transaction amount. For `fee_charged`, it is the fee. For `emi_conversion`, it is the principal converted. `merchant` is the payee or merchant as printed; for `payment_received` it is the payer as printed, and for `refund` the merchant refunding.

## 4. Rail and funding source

The payment rail and the funding source are separate properties of the template, not captured fields. A given SMS format always describes one combination.

`rail`: `card`, `upi`, `bank_transfer` (NEFT, IMPS, RTGS), `atm`, `other`, or `null`.

`funding_source`: `credit_card` or `bank_account`. A debit card is `funding_source: bank_account` with `card_last4` set to the debit card digits.

Rules (rule T07):

1. `rail` must be non-null for `spend`, `refund` and `payment_received`, and must be `null` for every other event type.
2. `rail: atm` is allowed only with `event_type: spend` and `funding_source: bank_account`.
3. When `funding_source` is `credit_card`, the template must not map `account_suffix`, and must not map `available_balance`.
4. When `funding_source` is `bank_account`, the template must not map `available_limit`, `total_outstanding`, `total_due`, `minimum_due`, `statement_date` or `due_date`.

Examples:

| SMS describes | rail | funding_source | instrument field |
|---|---|---|---|
| Credit card swipe or online purchase | `card` | `credit_card` | `card_last4` |
| UPI payment from a RuPay credit card | `upi` | `credit_card` | `card_last4` |
| UPI payment from a bank account | `upi` | `bank_account` | `account_suffix` |
| Debit card purchase | `card` | `bank_account` | `card_last4` |
| ATM withdrawal | `atm` | `bank_account` | `account_suffix` or `card_last4` |
| Credit card bill payment received | `other`, or the rail the SMS names | `credit_card` | `card_last4` |

UPI events are deduplicated by `upi_ref` downstream. Templates for `rail: upi` should map `upi_ref` whenever the SMS carries one.

## 5. Input normalisation

Both engines run the same two normalisations before any matching. All lengths in this spec count Unicode code points.

### 5.1 Sender id

The raw sender address (for example `AD-HDFCBK-S`) becomes a normalised id. Its parts are the regulator's `XY-ABCDEF-Z`: provider and service area, the header, the message type (TRAI header portal, smsheader.trai.gov.in; the code tables are in phone-data-model.md 8.5):

1. Remove leading and trailing U+0020 and U+0009. Convert ASCII letters to upper case.
2. If the result matches `^[A-Z0-9]{2}-(.+)$`, keep only the captured part (drops the operator and circle prefix).
3. If the result matches `^(.+)-([A-Z])$`, keep only the first captured part (drops the category suffix the operator adds). The letter is the header's *category*. Any single letter is dropped, not a fixed list: `S`, `T`, `P` and `G` are the ones in use, and a new one must not make a bank's header invalid (P35).
4. Remove every remaining `-` (a header registered with an inner hyphen, `JM-HDFC-BK`).
5. If the result does not match `^[A-Z0-9]{2,20}$`, the sender is invalid and no template applies.

Examples: `AD-HDFCBK-S` → `HDFCBK`; `VM-ICICIT` → `ICICIT`; `jd-axisbk-t` → `AXISBK`; `AD-HDFCBK-X` → `HDFCBK`; `JM-HDFC-BK` → `HDFCBK`; `+919000000001` → invalid.

Until 2026-12-25 step 3 dropped only `-[STPG]` and step 4 did not exist; an engine built before that treats the two new examples as invalid, which only means no template applies there.

A template applies to a message only if the normalised id is in its `senders`. Promotional (`-P`) senders normalise to the same id as transactional ones; templates reject promotional text by pattern, not by sender. The template engines ignore the category. The phone's sender filter, which runs before any template, uses it: a `P` message is dropped unread, and so is one whose id has no letter or a run of 7 or more digits (phone-data-model.md 8.5).

### 5.2 Canonical text

The SMS body becomes the canonical text, the only text a pattern ever sees:

1. Replace every maximal run of characters from the set W with a single U+0020.
2. Remove a leading and a trailing U+0020, if present.

W is exactly: U+0009 to U+000D, U+0020, U+0085, U+00A0, U+1680, U+2000 to U+200A, U+2028, U+2029, U+202F, U+205F, U+3000.

Nothing else changes: no case folding, no Unicode normalisation, no removal of other characters. Line breaks become spaces, so the canonical text contains no line terminator and no whitespace other than single U+0020. If the canonical text is empty, no template matches.

The literal-presence rule (section 8) is checked against the canonical text.

## 6. Regex dialect

Patterns use a subset that behaves the same in Go `regexp` (RE2 syntax), in `java.util.regex` on the JVM, and in `java.util.regex` on Android, which is backed by ICU. Engines must not rewrite patterns. Each engine compiles the pattern string as is, with no flags:

- Go: `regexp.Compile(pattern)`. Not `regexp.CompilePOSIX`, and no prefix.
- Kotlin: `java.util.regex.Pattern.compile(pattern)` with flags `0`. Do not use `kotlin.text.Regex` options.

Consequences of having no flags: matching is case-sensitive, `.` matches any code point except line terminators (the canonical text has none, so `.` matches any character in it), and `^` and `$` mean start and end of the whole text.

### 6.1 Grammar

The pattern must match this grammar in full (rule T02). Any construct not listed is forbidden.

```
pattern      = [ "^" ] alternation [ "$" ]
alternation  = sequence { "|" sequence }
sequence     = { piece }
piece        = atom [ quantifier ]
atom         = literal | escape | "." | class | group
group        = "(?:" alternation ")"
             | "(?<" name ">" alternation ")"
name         = lower { ascii-letter | digit }          ; ^[a-z][a-zA-Z0-9]{0,31}$
quantifier   = ( "*" | "+" | "?" | "{" n "}" | "{" n ",}" | "{" n "," m "}" ) [ "?" ]
n, m         = decimal integer without leading zeros, 0 <= n <= m <= 100
literal      = any code point except: the metacharacters . ^ $ | ? * + ( ) [ ] { } \
               ; characters of W other than U+0020 ; U+0000-U+001F ; U+007F
escape       = "\" one-of  . ^ $ | ? * + ( ) [ ] { } \ - /
class        = "[" [ "^" ] class-item { class-item } "]"
class-item   = class-char [ "-" class-char ]               ; range: first <= second by code point
class-char   = any code point except  [ ] \ - ^ & { }  , U+0000-U+001F, U+007F, and W other than U+0020
             | "\" one-of  [ ] \ - ^ & { } . $ | ? * + ( ) /
```

Notes on the grammar:

- `^` may appear only as the first character of the pattern and `$` only as the last. Neither may appear inside a group or after `|`.
- Group names must match `^[a-z][a-zA-Z0-9]{0,31}$`. Java does not allow `_` in group names. Each name may appear only once.
- Unnamed capturing groups `( … )` are forbidden. Use `(?: … )`.
- Inside a class, `[ ] \ - ^ & { }` must always be escaped (except a leading `^` for negation and `-` between two class-chars as a range). This rules out Java's nested classes and `&&` intersection, and ICU's set operators.
- Literal `{` and `}` must be escaped everywhere. Go and Java disagree on a bare `{`.
- Non-ASCII literals, such as `₹` (U+20B9), are allowed as is.

Forbidden, and why:

| Construct | Reason |
|---|---|
| `\d \w \s \b \B \D \W \S` | ICU treats them as Unicode classes, RE2 as ASCII. Write `[0-9]`, `[A-Za-z0-9]`, a single space. |
| `\p{…}`, `\P{…}`, `[[:alpha:]]` | Classes differ between engines. |
| `\A \z \Z \G \Q…\E`, `\x…`, `\u…`, `\0…`, `\n \t \r \f \v \e \a`, `\k<…>`, `\1` and other backreferences | Not in both engines, or not needed after canonicalisation. |
| `(?=` `(?!` `(?<=` `(?<!` lookaround | RE2 has none. |
| `(?>` atomic groups, possessive `*+ ++ ?+ {n,m}+` | RE2 has none. |
| `(?i)` and any inline flag, `(?P<name>…)`, `(?#…)` comments | Forbidden; patterns are compiled without flags. |
| `{,m}` | Literal in Go, error in Java. |

### 6.2 Extra static rules

All checked by the validator, rule T02 unless stated:

1. Counted quantifiers have `m <= 100` (and `n <= 100`).
2. Inside a group quantified with `*`, `+`, `{n,}` or `{n,m}` (`m > 1`), there must be no `*`, `+` or `{n,}` quantifier at any depth. This rules out catastrophic backtracking such as `(?:[0-9,]+)+` in the Java engine. `(?:,[0-9]{2,3})*` is allowed. A fixed repeat count `{n}` (and `?`) does not make a group repeated, so `(?:[0-9]+){3}` is allowed, while `(?:[0-9]+){1,3}` and `(?:[0-9]+){3,3}` are not; the bound `n` still counts towards rule 3.
3. When counted quantifiers nest, the product of their upper bounds must not exceed 1000. An upper bound of 0 (`{0}`, `{0,0}`) counts as 1.
4. The pattern must not match the empty string (rule T11).
5. The pattern must compile (rule T03). Each implementation checks with its own engine: the Go validator with `regexp.Compile`, the Kotlin engine with `Pattern.compile`. A grammar-conforming pattern always compiles in both; this rule guards against implementation slips.

The fixtures were checked on the JVM (OpenJDK 21 and 25) and in Go. Android's ICU-backed `java.util.regex` is the reason for the stricter rules above. The Kotlin engine should also run the fixtures in an instrumented test on a device or emulator, because Robolectric and plain JVM unit tests use the OpenJDK engine, not ICU.

### 6.3 How a pattern is applied

- The engine searches the canonical text once: Go `FindStringSubmatchIndex`, Java `Matcher.find()` from index 0. Only that first, leftmost match is used. If its field conversion fails, the template does not match; the engine does not retry at a later position.
- Both engines choose among alternatives and quantifier lengths with leftmost-first (backtracking) preference, so captures are identical.
- A group that did not take part in the match, or captured an empty string, yields no value. Go reports index `-1`, Java `null`; both mean "absent".
- A pattern should start with `^` when the format starts predictably. That is the main defence against OTP and promotional messages that quote an amount.

## 7. Field map and typed conversion

`fields` maps a canonical field name to `{ "group": <name> }`, plus `"format"` for date and time fields. The type of each field is fixed by its name:

| Field | Type | Notes |
|---|---|---|
| `amount` | amount | Transaction amount, fee, refund, payment or EMI principal. |
| `currency` | currency | Only when the SMS names a currency next to `amount`. The phone reads the currency from the message at the amount, whether or not it is captured (phone-data-model.md 8.8). |
| `card_last4` | last4 | Last 4 card digits. From a longer printed ending (some cards print 5), its last 4 (7.1). |
| `account_suffix` | account_suffix | Last 3 to 6 digits of a bank account. From a longer printed run, its last 4 (7.1). |
| `upi_ref` | ref | UPI reference (RRN). |
| `txn_ref` | ref | Any other transaction reference. |
| `vpa` | vpa | UPI id of the counterparty. |
| `merchant` | text | Merchant, payee or payer as printed. |
| `txn_date` | date | |
| `txn_time` | time | |
| `available_balance` | amount | Bank account balance. |
| `available_limit` | amount | Credit card available limit. |
| `total_outstanding` | amount | Credit card outstanding. |
| `total_due` | amount | Statement total due. |
| `minimum_due` | amount | Minimum amount due. |
| `due_date` | date | |
| `statement_date` | date | |
| `fee_description` | text | For example "annual fee". |
| `emi_tenure_months` | integer | |
| `emi_amount` | amount | Monthly instalment. |
| `points` | integer | Points credited. |
| `points_balance` | integer | |
| `voucher_code` | ref | |
| `voucher_count` | integer | |
| `valid_until` | date | |
| `effective_date` | date | When a terms change takes effect. |
| `product_name` | text | Card or account product as printed. |

Validator rules:

- Every `group` must exist in the pattern (rule T04).
- Every named group in the pattern must be used by exactly one field (rule T05).
- `format` is required for date and time fields and forbidden otherwise (rule T01 via schema; format content rule T08).

### 7.1 Conversion of each type

`raw` is the captured substring of the canonical text. Conversion produces the field's value. If conversion fails for any field, the template does not match the message (outcome `conversion_failed`), whether the field is required or optional.

**Digit isolation.** For types amount, integer, last4 and account_suffix, the captured span must be digit-isolated in the canonical text:

- the code point just before the span is not an ASCII digit, and is not `.` or `,` that is itself preceded by an ASCII digit;
- the code point just after the span is not an ASCII digit, and is not `.` or `,` that is itself followed by an ASCII digit.

This stops a pattern from taking `500` out of `5000` or `1,500.75`. A failed check is a conversion failure.

**amount.** `raw` must match `^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)(?:\.[0-9]{1,2})?$` and have at most 13 digits before the decimal point. Indian grouping (`1,23,456.78`) and western grouping (`123,456.78`) are both accepted; grouping is not otherwise checked. Remove commas. The value is an integer in hundredths of the currency unit (paise for INR): integer part × 100 plus the fraction, where one fraction digit means tens (`500.5` → `50050`). Output: JSON integer. The currency prefix (`Rs.`, `INR`, `₹`) and any `/-` suffix are not part of `raw`; patterns put them outside the group.

**integer.** `raw` must match `^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)$`, at most 15 digits. Remove commas. Output: JSON integer.

**last4.** `raw` must match `^[0-9]{4,8}$`. Output: string, the last 4 digits of `raw`. A bank that prints five or more digits of a card ("ending 91234") is read as the card ending in the last four (P35); a card is still known everywhere by 4 digits. Until 2026-12-25 `raw` had to be exactly 4 digits.

**account_suffix.** `raw` must match `^[0-9]{3,18}$`. Output: string: `raw` itself when it has 3 to 6 digits (as before), else its last 4 digits. So `XXXXXXXX00012345` gives `2345`.

For both, digit isolation applies to the whole of `raw`: the derived value is always the end of a literally present, digit-isolated run, never digits cut from the middle of a number. A pattern that wants only 4-digit endings keeps `[0-9]{4}`; nothing changes for it.

**ref.** `raw` must match `^[A-Za-z0-9]{4,40}$`. Output: string, as captured.

**vpa.** `raw` must match `^[A-Za-z0-9][A-Za-z0-9._-]{0,255}@[A-Za-z][A-Za-z0-9.]{1,63}$`. Output: string, ASCII letters converted to lower case.

**text.** Remove leading and trailing U+0020. If nothing is left, the field is absent. Otherwise it must be at most 120 code points. Output: string.

**currency.** If `raw`, with ASCII letters lower-cased, is `rs`, `rs.`, `inr` or `₹`, output `"INR"`; `$` and `us$` give `"USD"`, `€` gives `"EUR"`, `£` gives `"GBP"`. `¥` is an error, because it is two currencies. Otherwise `raw` must match `^[A-Za-z]{3}$`; output it in upper case.

- `currency` speaks of `amount` alone, which is then in hundredths of that unit; balances and limits are in INR. An amount with three decimals (KWD, BHD, OMR) does not convert, and the message goes to review.
- **A foreign amount must say so (D107).** The phone reads the currency from the message itself (phone-data-model.md 8.8), and a template must agree with what it reads: rule T10 also fails one that leaves a foreign mark beside `amount` uncaptured, or calls a rupee amount foreign. A *mark* is a code of the scrubber's list (`ForeignCurrency.CODES` on the phone; words like `try` are not in it) or one of `$ € £ ¥` with the letters printed before it (`US$`, `S$`), at most one space from the figure. The amount's own mark in `scrubbed_sample` is the one before `{AMT}`, else the one after it.
  - Own mark foreign: `currency` must capture exactly that mark. So `S$` and `¥`, which have no conversion, get no template.
  - Own mark `Rs`, `Rs.`, `INR` or `₹`: `currency` is absent or converts to `INR`.
  - Two amounts in one message (`USD {AMT} (INR {AMT})`, `INR {AMT} USD {AMT}`): either may be `amount`, by its own mark. Only an amount with a mark on both sides, the first of them straight after another figure (the second one of `{AMT} USD {AMT} INR`), is refused, because its own mark cannot be told; the first one can be used.
- The phone's template engine does not convert the symbols until the app's part of the data pack is built; a template that captures one does not match there, and the structural extractor reads the message.

**date.** Parse `raw` with the field's `format` (section 7.2). Output: string `YYYY-MM-DD`.

**time.** Parse `raw` with the field's `format` (section 7.3). Output: string `HH:MM:SS`, 24-hour; seconds are `00` when the format has none.

### 7.2 Date formats

A date format is a sequence of tokens and literals. Tokenise left to right, always taking the longest token that fits, in this order: `MONTH`, `MMMM`, `yyyy`, `MMM`, `MON`, `mon`, `dd`, `MM`, `yy`, `d`, `M`. Any other character must be one of the literals space, `-`, `/`, `.`, `,`, `'`.

| Token | Parses | Renders (section 9.3) |
|---|---|---|
| `dd` | exactly 2 digits, 01 to 31 | zero-padded |
| `d` | 1 or 2 digits, 1 to 31 | no padding |
| `MM` | exactly 2 digits, 01 to 12 | zero-padded |
| `M` | 1 or 2 digits, 1 to 12 | no padding |
| `MMM`, `MON`, `mon` | 3 ASCII letters, an English month abbreviation (`Jan` … `Dec`), any case | `Dec`, `DEC`, `dec` |
| `MMMM`, `MONTH` | a full English month name, any case | `December`, `DECEMBER` |
| `yy` | exactly 2 digits; year = 2000 + value | 2 digits |
| `yyyy` | exactly 4 digits | 4 digits |
| literal | exactly that character | itself |

`d` and `M` take two digits when two digits follow, otherwise one. Parsing must consume all of `raw`; leftover characters are a failure. The resulting calendar date must exist (no 31 April, 29 February only in leap years) in the proleptic Gregorian calendar of ISO 8601, where `0000` is a valid year.

Format rules (rule T08): exactly one day token, exactly one month token, at most one year token. `d` and `M` must not be followed directly by a numeric token (`d`, `dd`, `M`, `MM`, `yy`, `yyyy`).

**Year inference.** When the format has no year token, let `R` be the calendar date of the message's `received_at` in India Standard Time (UTC+05:30, no daylight saving). Build the date with each of the years `R.year − 1`, `R.year` and `R.year + 1`, dropping those that do not exist. Choose the one with the smallest absolute distance in days from `R`; on a tie, the earlier date. This gives the past date for a transaction and the coming date for a due date.

### 7.3 Time formats

Tokens, longest first: `HH`, `hh`, `mm`, `ss`, `H`, `h`, `a`. Literals: `:`, `.`, space.

| Token | Parses |
|---|---|
| `HH` | exactly 2 digits, 00 to 23 |
| `H` | 1 or 2 digits, 0 to 23 |
| `hh` | exactly 2 digits, 01 to 12 |
| `h` | 1 or 2 digits, 1 to 12 |
| `mm` | exactly 2 digits, 00 to 59 |
| `ss` | exactly 2 digits, 00 to 59 |
| `a` | `AM` or `PM`, any case |

Format rules (rule T08): exactly one hour token and exactly one `mm`, at most one `ss`; `a` is present if and only if the hour token is `h` or `hh`; `H` and `h` must not be followed directly by a numeric token. With `a`, 12 AM is hour 00 and 12 PM is hour 12.

## 8. Matching

### 8.1 Inputs

- the raw sender address, the raw body, and `received_at` (an instant with offset);
- the mode: `new` for the first processing of a message, including inbox backfill; `reparse` for re-running stored messages (D54, or after the parser changes);
- the phone's templates and their local state (section 10).

### 8.2 Order of trial

1. Normalise the sender (5.1). If invalid, no template matches.
2. Compute the canonical text (5.2). If empty, no template matches.
3. Candidates are the templates whose `senders` contain the normalised id.
4. Sort candidates by `priority` descending, then by `id` ascending (byte order). This order is total and the same on every phone.
5. Try each in order. For each, the outcome is one of:
   - `skipped_withdrawn`: `status` is `withdrawn`. Never used, in either mode.
   - `skipped_retired`: mode is `new` and the template is retired as of `received_at` (section 10).
   - `no_pattern_match`: the pattern does not match the canonical text.
   - `conversion_failed`: some field's conversion failed (7.1).
   - `required_missing`: a required field, or every field of a required set, is absent (section 3).
   - `matched`: none of the above. Stop here.
6. The first `matched` template wins. Templates after it are not tried. No values are merged across templates.

`candidate` and `active` templates are both used. A phone holds a `candidate` only when the server sent it to that phone directly (D55).

### 8.3 Result

A match produces:

```json
{
  "template_id": "hdfc-cc-card-spend-v1",
  "template_version": 1001,
  "event_type": "spend",
  "rail": "card",
  "funding_source": "credit_card",
  "fields": { "amount": 12345678, "card_last4": "4821", "merchant": "ACME ELECTRONICS",
              "txn_date": "2026-12-21", "txn_time": "14:32:05" }
}
```

`fields` contains exactly the fields that are present after conversion. Absent fields are left out, not set to `null`.

### 8.4 Literal-presence rule

A value counts only if it appears literally in the SMS (D20). For template matches this holds by construction, because every raw value is a substring of the canonical text, and digit isolation (7.1) makes sure a number is not cut out of a longer one.

The on-device LLM path, and the phone's deterministic structural extractor (phone-data-model.md 8.6), must meet the same bar using the same functions. For each value they return, they must also return the raw substring it was read from. The value is accepted only if:

1. the raw substring is non-empty and occurs in the canonical text (exact code-point comparison, case-sensitive);
2. for types amount, integer, last4 and account_suffix, at least one occurrence is digit-isolated;
3. converting the raw substring with the field's type (and, for dates and times, a format) gives exactly the value the LLM claimed.

An `amount`, `card_last4` or `currency` that fails these checks makes the whole extraction fail; other fields that fail are dropped. For `currency` on this path the raw substring is the mark at the amount, which may also be a symbol or a name (`$`, `US$`, `€`, "US dollars"), read by phone-data-model.md 8.8. An amount claimed with no currency, or as INR, fails when another currency's mark is beside it, or when no mark is and the message has a figure in another currency. Template matches are not checked for this; the phone's `EventFactory` reads the currency from the message.

For `card_last4` and `account_suffix` the raw substring is the whole printed run and the claimed value is its conversion (7.1): `raw` `91234`, value `1234`. A claim whose raw substring is only part of a longer digit run fails rule 2.

## 9. Scrubbed text and placeholders

When no template matches and the on-device LLM cannot help, the phone scrubs the canonical text and sends it to the backend, which returns a template. Scrubbing replaces each sensitive value with a placeholder and leaves everything around it as it was: currency prefixes, masking characters such as `XX`, punctuation and wording.

### 9.1 Vocabulary

A placeholder is `{NAME}` or `{NAME:format}`. Names:

| Placeholder | Replaces | Typical field |
|---|---|---|
| `{AMT}` | The digits of an amount, without the currency prefix: `Rs.1,234.56` → `Rs.{AMT}` | `amount`, `total_due`, `minimum_due`, `emi_amount` |
| `{BAL}` | The digits of an amount labelled as balance, limit or outstanding | `available_balance`, `available_limit`, `total_outstanding` |
| `{CARD4}` | Card digits shown in the SMS: `XX1234` → `XX{CARD4}` | `card_last4` |
| `{ACCT}` | Account digits shown in the SMS: `A/c XX345` → `A/c XX{ACCT}` | `account_suffix` |
| `{REF}` | A reference number or code | `upi_ref`, `txn_ref`, `voucher_code` |
| `{DATE:fmt}` | A date; `fmt` uses the tokens of 7.2: `21-Dec-26` → `{DATE:dd-MMM-yy}` | date fields |
| `{TIME:fmt}` | A time; `fmt` uses the tokens of 7.3 | `txn_time` |
| `{NAME}` | A person's name | `merchant` (person-to-person UPI), or not captured |
| `{VPA}` | A UPI id | `vpa` |
| `{MERCHANT}` | A merchant or payee name | `merchant` |
| `{NUM}` | Any other number the scrubber hides, such as points | `points`, `points_balance`, `emi_tenure_months`, `voucher_count` |
| `{PHONE}` | A phone number | not captured |
| `{EMAIL}` | An email address | not captured |
| `{URL}` | A link, which can carry a personal token | not captured |

A date or time keeps its shape in the format, so a template can be written for it. The format is not personal data.

Only `DATE` and `TIME` take a format, and they require a valid one (7.2, 7.3). `{DATE}`, `{DATE:}`, a `DATE` or `TIME` format that fails rule T08, and a format on any other name (`{AMT:x}`, `{NUM:}`) are malformed: rehydration (9.3) fails with rule T10. Braces around anything that is not one of the names above (`{FOO}`, `{amt}`) are not a placeholder and are plain text.

After scrubbing, the text must contain no run of 4 or more digits. Any longer digit run the scrubber cannot classify becomes `{NUM}`. The full check that scrubbed text must pass, on the phone before upload and again on the server, is the shared rule set of [scrub-check.md](scrub-check.md).

How the scrubber decides between `{AMT}` and `{BAL}`, or recognises names, belongs to the scrubber's own spec; this section fixes only the vocabulary and the meaning. Text that only looks like a placeholder in the original SMS is left alone; it is too rare to handle.

### 9.2 A template written from scrubbed text must match the original

The template is run against the original canonical text on the phone, never against the scrubbed text. So:

1. Each placeholder in the scrubbed text must be matched in the pattern by a capture group or by a general sub-pattern, never by the placeholder text. A pattern that contains a placeholder is invalid (rule T09): remove every `\` from the pattern; if the result contains `{` followed by one of the names above followed by `}` or `:`, reject.
2. Text outside placeholders is copied into the pattern as literals (escaped where the grammar requires).
3. Sub-patterns for placeholders must accept every value of the type, not the sample: for example `[0-9,]+(?:\.[0-9]{1,2})?` for `{AMT}`, `[0-9]{4}` for `{CARD4}`, `[0-9]{3,6}` for `{ACCT}`, `[A-Za-z0-9]+` for `{REF}`, `.+?` for `{MERCHANT}` and `{NAME}` (followed by the next literal), `[A-Za-z0-9._\-]+@[A-Za-z0-9.]+` for `{VPA}` (a `-` in a class is escaped, 6.1).
4. The phone tests the returned template against the original SMS (D43). It passes only if the outcome is `matched`. A failure sends the SMS to the review queue.

### 9.3 Rehydration check on the server

The server cannot see the original, so before storing or returning a generated template it rehydrates `scrubbed_sample` twice, once with sample set A and once with B, by replacing every placeholder with the sample value below. Every occurrence of the same placeholder name gets the same value. Dates and times are rendered with the placeholder's own format (7.2 table, last column; times render `HH hh mm ss` zero-padded, `H h` unpadded, `a` as `AM` or `PM`). Both rehydrated texts must produce `matched` with this template (rule T10), using sender = the template's first sender, mode `new`, `received_at` = `2026-12-15T12:00:00+05:30`, and fresh local state (`first_seen_at` = that `received_at`, `last_matched_at` = `null`).

| Placeholder | Set A | Set B |
|---|---|---|
| `{AMT}` | `1,234.56` | `50` |
| `{BAL}` | `98,765.43` | `7,00,000.00` |
| `{CARD4}` | `4321` | `9087` |
| `{ACCT}` | `5566` | `778` |
| `{REF}` | `600112345678` | `700298765431` |
| `{DATE:fmt}` | 2026-11-05 | 2027-01-28 |
| `{TIME:fmt}` | 09:05:07 | 21:47:30 |
| `{NAME}` | `TEST USER` | `Sample Person` |
| `{VPA}` | `merchant01@ybl` | `sample.payee-2@oksbi` |
| `{MERCHANT}` | `ACME STORE` | `Blue Kettle Cafe Pvt Ltd` |
| `{NUM}` | `125` | `2,400` |
| `{PHONE}` | `9000000001` | `18000000002` |
| `{EMAIL}` | `user@example.com` | `x.y@example.org` |
| `{URL}` | `https://example.com/a1` | `https://example.org/b/2` |

Each rehydrated match must also give back the sample values: a field captured where `{AMT}` stood must convert to 123456 (A) and 5000 (B), and so on. A template that copied a sample value as a literal fails one of the two sets. Exactly, for each field present in the match other than types text and currency:

1. its capture must span exactly one placeholder's sample value in the canonical text, no more and no less;
2. that placeholder must fit the field: `amount` only `{AMT}`; `available_balance`, `available_limit` and `total_outstanding` only `{BAL}`; other amount and integer fields `{AMT}`, `{BAL}` or `{NUM}`; last4 `{CARD4}`; account_suffix `{ACCT}`; ref `{REF}`; vpa `{VPA}`; date `{DATE:…}`; time `{TIME:…}`;
3. the field's value must equal the conversion (7.1, with the field's format) of that sample value on its own.

Text and currency fields are not checked against placeholders, but `currency` must fit the mark beside `amount` (7.1, currency); a text field may capture wording the scrubber left in place.

## 10. Template lifetime on the phone

The phone keeps, for each template `id`, local state the server never sees:

- `first_seen_at`: when the phone first stored any version of this `id`. Set once.
- `last_matched_at`: the latest `received_at` of any message this template matched, or `null`.

**Retirement.** Let `reference = last_matched_at` if not null, else `first_seen_at`. A template is retired as of instant `t` when `t − reference > 183 days` (183 × 86 400 seconds, exactly). Six months is fixed at 183 days so that Go and Kotlin agree; calendar-month arithmetic differs between them.

**Use.**

- Mode `new`: a template retired as of the message's `received_at` is skipped. Using `received_at` rather than the wall clock makes the result deterministic and keeps inbox backfill working: old messages backfilled at install are older than `first_seen_at`, so no template counts as retired for them.
- Mode `reparse`: retired templates are tried like any other. Re-parsing old messages therefore still uses formats the bank has stopped sending.
- `withdrawn` templates are never used, in either mode.

**Update.** After a `matched` outcome in either mode, set `last_matched_at = max(last_matched_at, received_at)`. A match on a recent message brings a retired template back to life; a match on an old message cannot extend its life.

**Nothing is deleted.** A newer template never replaces an older one; both stay and are ordered by section 8.2. The phone keeps retired templates for re-parsing. The server keeps every template forever; withdrawal is a status, not a deletion.

## 11. Versioning and delta sync

> **The server's delta feed is gone (D105);** the points below on the feed are what the app still does until it reads packs. All active templates and the ids of withdrawn ones are the `templates` part of the data pack; how a phone applies them is in [data-pack.md](data-pack.md) section 8. The record's `version`, its immutable properties and the direct answer of D55 stay.

- `version` is a server-assigned integer from one global, strictly increasing sequence shared by all template records. Each insert of a template, and each change to a mutable property (`senders`, `priority`, `status`, `description`), gives the record the next value. Immutable properties never change after insert.
- The **template dataset version** is the largest `version` the server has published. It is separate from the card-rules snapshot version (D52).
- The phone stores the dataset version it has fully applied, starting at 0. It asks for everything newer and receives the full records with `version` greater than its value, in ascending `version` order, and the server's dataset version. The request and response envelope are defined by the API spec; this spec fixes only these semantics.
- The shared feed contains records with status `active` and `withdrawn`, so phones learn about withdrawals. It never contains `candidate` records.
- The phone upserts each record by `id`. An upsert replaces the stored record and keeps the local state (section 10). If the phone sees a different value for an immutable property under a known `id`, it keeps its stored record, ignores the new one, and logs the conflict.
- A template returned directly to the phone that asked for it (D55) arrives with its `version` and normally `status: candidate`; it is `active` when the same pattern was already reviewed. The phone stores it with the status it arrived with. Storing it does not advance the phone's dataset version, so no feed records are skipped. When reviewed and set `active`, the record gets a new `version` and reaches every phone through the feed.
- After a sync that added or changed templates, the phone re-runs stored messages that are unparsed or in the review queue, in mode `reparse` (D54). When a template becomes `withdrawn`, events it produced are re-parsed too.

## 12. Validator rule codes

The Go validator, and the Kotlin engine where it validates, report these codes. Fixtures in `fixtures/templates/invalid/` name the code they expect.

| Code | Rule |
|---|---|
| T01 | Fails [template.schema.json](template.schema.json). |
| T02 | Pattern outside the dialect (6.1, 6.2). |
| T03 | Pattern does not compile in Go or Java. |
| T04 | A field's `group` is not a named group in the pattern. |
| T05 | A named group is unused, or used by more than one field. |
| T06 | Field not allowed for the event type, or a required field (or every member of a required set) cannot be mapped. |
| T07 | Rail and funding-source rules (section 4). |
| T08 | Bad date or time `format`. |
| T09 | Pattern contains a placeholder (9.2). |
| T10 | Rehydration check failed (9.3). Only for templates with `scrubbed_sample`. |
| T11 | Pattern matches the empty string. |

When several rules fail, a validator reports at least the lowest-numbered one. Fixtures expect that lowest code.

## 13. Conformance fixtures

Each file in [fixtures/templates/](fixtures/templates/) (top level) is one test case:

```json
{
  "fixture_format": 1,
  "name": "01-hdfc-credit-card-spend",
  "description": "…",
  "templates": [ { …template… } ],
  "template_state": { "<id>": { "first_seen_at": "…", "last_matched_at": "…" or null } },
  "mode": "new",
  "sender": "AD-HDFCBK-S",
  "received_at": "2026-12-21T14:32:30+05:30",
  "sms": "…",
  "expected": {
    "canonical_text": "…",
    "normalized_sender": "HDFCBK",
    "attempts": [ { "template_id": "…", "outcome": "matched" } ],
    "match": true,
    "result": { …section 8.3 object… },
    "template_state_after": { … }
  },
  "rehydration": [ { "sample_set": "A", "text": "…", "expected_fields": { … } } ]
}
```

- `template_state` is optional. When absent, every template has `first_seen_at` equal to the fixture's `received_at` and `last_matched_at` = `null`, so no template is retired. `mode` defaults to `new`.
- `expected.normalized_sender` is `null` when the sender is invalid.
- `expected.attempts` lists the candidate templates in trial order, each with its outcome, up to and including the first `matched`. Templates whose senders do not include the normalised id are not listed. An implementation must produce the same list.
- `expected.result` is present only when `match` is true.
- `expected.template_state_after`, when present, is the local state after processing.
- `rehydration`, when present, lists the rehydrated texts of the template's `scrubbed_sample` and the fields each must produce (all with the 9.3 settings).
- All SMS text is synthetic. Card digits, account digits, references, names, merchants and UPI ids are invented.
- Fixtures `37-sender-any-suffix-letter`, `38-sender-inner-hyphen`, `39-card-ending-five-digits` and `40-account-long-run` (to be added with the engines' change) cover the 2026-12-25 changes to 5.1 and 7.1 (P35). They use an invented bank.

Files in `fixtures/templates/invalid/` hold `{ "fixture_format": 1, "name", "description", "template", "expected": { "valid": false, "rule": "T0x" } }`. Every template in the top-level fixtures must validate cleanly.

## 14. Examples of patterns (informative)

- Amount after `Rs.`, `Rs ` or `INR `: `(?:Rs\.? ?|INR ?)(?<amt>[0-9,]+(?:\.[0-9]{1,2})?)`
- Masked card: `(?:XX|xx|\*\*)(?<card>[0-9]{4})`
- Merchant up to the next fixed word: `at (?<merchant>.+?) on `
- Optional trailing balance: `(?: Avl Bal:? Rs\.? ?(?<bal>[0-9,]+(?:\.[0-9]{1,2})?))?`
