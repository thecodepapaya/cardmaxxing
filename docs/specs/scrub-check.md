# Scrubbed-text check

Last updated: 2026-12-23

One rule set answers "is this text really scrubbed?" for both ends of `POST /v1/templates/generate` (D68):

- the phone: the parse pipeline before it asks for consent (`DefaultParsePipeline.safeToUpload`, core-parsing) and the last check before upload (`net/ScrubbedPayloadGuard`, app), both through one interpreter, `scrub/ScrubRules` in core-parsing;
- the server's check before it stores or forwards anything, `internal/scrubcheck` (api).

The rules are data, not code: [scrub-check/scrub-check.json](scrub-check/scrub-check.json), structure in [scrub-check.schema.json](scrub-check.schema.json). Both sides load that one file and run a small generic interpreter over it. Neither side may add, drop or reorder a text rule in code. To change a rule, edit the JSON, add fixtures, and run both test suites.

> **Target, not built yet (D105):** the file moves to `data/pack/scrub_rules.json` and is the `scrub_rules` part of the data pack, so the phone can get a newer one. The active pack's rules are then the ones that apply (D107); without valid rules nothing is sent. The server always applies its own embedded copy, and answers 409 `scrub_rules_outdated` when a text fails and the phone used other rules. [data-pack.md](data-pack.md) section 8.
>
> **Target, foreign amounts (D107):** `USD 25.00` and `$25` are treated like `Rs 25`. One more rule, `foreign_amount` (`reject_match`, `unscrubbed_text`): one of the scrubber's currency codes, after a non-letter, or `$`, `€`, `£` or `¥`, then an optional space, then a digit. Codes are written as letter classes like `currency_amount`, with `ſ` for s and the Kelvin sign `K` for k. Today the scrubber hides digits after a code but not after a symbol, and digits before a foreign code only when they have decimals. It must hide all of these first, so scrubber, rule, fixtures and the server's copy change in one commit. Digits *before* a code (`25 USD`) are the scrubber's job alone, as `25 INR` is.

## 1. How the file reaches each side

| Side | How |
|---|---|
| Go API | `api/internal/scrubcheck/scrub-check.json` is a byte-for-byte copy, embedded with `go:embed` (which cannot leave the module). Refresh it with `cd api && go generate ./internal/scrubcheck`. `TestEmbeddedCopyMatchesSpec` and `tools/spec-check` fail while it differs. |
| Android app | `app/core-parsing/build.gradle.kts` adds `docs/specs/scrub-check/` as a Java resource directory, so the file ships in the core-parsing jar, and from there in the APK, as the resource `scrub-check.json`. The directory holds only that file. `ScrubRules.shared` parses it once, on first use. The upload path calls `ScrubbedPayloadGuard.preload()` on the IO dispatcher first. |

## 2. The file

```json
{
  "format_version": 1,
  "description": "...",
  "pattern_input": ["fold_decimal_digits", "pad_with_spaces"],
  "rules": [ { "id": "...", "kind": "...", "reason": "...", "message": "...", ... } ]
}
```

An implementation must refuse a file with another `format_version`, an unknown step or an unknown rule kind. It must never skip a rule it does not understand.

### 2.1 Pattern input

The steps of `pattern_input` turn the text into the string that every `require_match` and `reject_match` pattern runs on. They apply in order:

| Step | Meaning |
|---|---|
| `fold_decimal_digits` | Every code point of Unicode general category Nd outside `0`–`9` becomes `0`. Go: `unicode.Is(unicode.Nd, r)`. Kotlin: `Character.getType(cp) == DECIMAL_DIGIT_NUMBER`. Digits in any script then count as `[0-9]`. |
| `pad_with_spaces` | One U+0020 is added before and after. A rule can then write "start of text or a non-letter" as `[^A-Za-z_]`, because the dialect has no `\b`, lookbehind or inner `^`. |

`max_code_points` and `forbid_code_points` ignore these steps and see the text as received.

### 2.2 Rules

Rules run in file order. The first broken rule is the verdict, and a text that breaks none is accepted.

| Kind | Extra key | Broken when |
|---|---|---|
| `require_match` | `pattern` | the pattern does not match anywhere in the pattern input |
| `reject_match` | `pattern` | the pattern matches anywhere in the pattern input |
| `max_code_points` | `max` | the text has more than `max` code points |
| `forbid_code_points` | `code_points` (`"U+XXXX"` or `"U+XXXX-U+YYYY"`) | any code point of the text is in a listed range |

Patterns use the regex dialect of [template-format.md](template-format.md) section 6 and are compiled with no flags: `regexp.Compile` in Go, `Pattern.compile(p, 0)` in Kotlin. Matching is a search (`MatchString` / `Matcher.find()`). Case-insensitivity is written out as classes, including the non-ASCII letters that Go's `(?i)` or Java's `UNICODE_CASE` fold onto ASCII (`ſ` for s, `İ` and `ı` for i), so no engine flag is needed. `tools/spec-check` checks every pattern against the dialect and checks that no pattern matches the empty string.

`reason` is one of `text_empty`, `text_too_long`, `not_canonical`, `unscrubbed_text`. `message` is fixed text for errors and logs, and it never quotes the checked text.

### 2.3 The current rules

| id | Refuses | reason |
|---|---|---|
| `empty` | text with nothing but U+0020 (or nothing at all) | `text_empty` |
| `too_long` | more than 2000 code points | `text_too_long` |
| `digit_run` | four digits in a row, in any script | `unscrubbed_text` |
| `non_canonical_space` | the canonical-text set W of template-format.md 5.2 other than U+0020, plus U+001C–U+001F (Java whitespace) | `not_canonical` |
| `currency_amount` | `Rs`, `Rs.`, `INR` or a common foreign code (USD, EUR, GBP, AED, SGD, JPY, AUD, CAD, CHF, HKD, THB, SAR, QAR, KWD; after a non-letter), or `₹`, `$`, `€`, `£`, `¥`, then an optional space, then a digit | `unscrubbed_text` |
| `at_address` | an e-mail address or UPI id (`x@y`) | `unscrubbed_text` |
| `link` | `http://`, `https://` or `www.` after a non-letter | `unscrubbed_text` |
| `link_domain_path` | a bare domain followed by a path (`sample.example/t`), which the phone scrubber turns into `{URL}` | `unscrubbed_text` |

Each rule refuses only text that the phone's `RuleScrubber` always replaces with a placeholder, so correctly scrubbed text never trips one. A bare domain without a path (`samplebank.example`) is not a link to the scrubber, so it is accepted.

## 3. What each side does with a verdict

- **Phone:** the pipeline queues a message whose scrubbed text fails, before consent is asked. If text still reaches the guard and fails, it throws `UnscrubbedPayloadError` and nothing is sent. Before the text rules, the phone also requires the sender id to be a normalised id (`^[A-Z0-9]{2,20}$`, template-format.md 5.1). That is a request-shape rule, not a text rule; the server checks it while decoding the request.
- **Server:** `text_too_long` answers 422 `text_too_long`. Every other reason answers 422 `unscrubbed_text`. The text is never stored, logged or sent to the model. An empty `scrubbed_text` is already refused as 400 `bad_request` while decoding. The model's template description is dropped when it breaks any `unscrubbed_text` rule; the other reasons are not applied to it.
- The database CHECK (`[0-9]{4,}` on stored text) stays as a last line.

## 4. Conformance fixtures

[fixtures/scrub/](fixtures/scrub/) holds the shared cases (`$defs/fixture_file` of the schema):

```json
{ "fixture_format": 1, "name": "reject", "description": "...",
  "cases": [ { "text": "Rs.500 debited", "expect": "reject", "rule": "currency_amount", "reason": "unscrubbed_text" },
             { "text": "x", "repeat": 2000, "expect": "accept" } ] }
```

- `reject.json` and `accept.json` are written by hand. They include every case of the 2026-12-23 phone/server mismatch.
- `generated.json` comes from the app test `generatedCorpusFixtureIsCurrent`: the first 300 of its 3000 synthetic bank-like messages, which must be refused, and their `RuleScrubber` output, which must be accepted. Regenerate it with `UPDATE_SCRUB_FIXTURES=1 ./gradlew --no-daemon :app:testDebugUnitTest --tests '*ScrubbedPayloadGuardRulesTest*'` (in `app/`). The test fails while the file is stale.

The Go tests (`api/internal/scrubcheck`) and the Kotlin tests (`ScrubRulesConformanceTest` in core-parsing, `ScrubbedPayloadGuardRulesTest` in app, and the instrumented `ScrubFixturesOnDeviceTest`, which runs the cases on Android's ICU regex engine from the androidTest assets) all run every case and assert the same verdict, rule id and reason. Both also fail if some rule has no case that it refuses. `tools/spec-check` validates the files against the schema and checks the rule ids they name.
