# Seed SMS templates

Last updated: 2026-12-23

The sender registry and the first library of curated SMS parsing templates, in the format of [docs/specs/template-format.md](../../../docs/specs/template-format.md). Every sample message here is synthetic: card digits, account digits, references, names, merchants, UPI ids and phone numbers are invented.

## Layout

| Path | What it is | Edited by hand |
|---|---|---|
| `senders.json` | Issuers the senders need, the sender registry (normalised DLT headers, kind, whether confirmed, headers seen) and the header suffix convention | yes |
| `library/<bank>.json` | Template objects, `{"library_format": 1, "templates": [...]}` | yes |
| `samples/<bank>.json` | Sample messages with the template each must match and its expected fields; negatives have `template_id: null` and must match nothing | yes |
| `fixtures/*.json` | One conformance fixture per sample, in the format of `docs/specs/fixtures/templates` (spec section 13); carries the templates tried, in trial order | no, generated |
| `seed.sql` | Idempotent SQL: issuers (only if missing), senders, templates | no, generated |
| `../0150_sms_senders_templates.sql` | Copy of `seed.sql` at the top level of `db/seeds`, where the API runner applies it; written by `generate -publish` | no, generated |
| `checker/` | Go tool: an independent implementation of the spec (normalisation, dialect, T01 to T11, conversion, order of trial) plus `check`, `generate`, `load`, `jvm-cases` | yes |
| `load.sh` | Checks the library, then loads `seed.sql` into `DATABASE_URL` and verifies every row | yes |
| `verify-postgres.sh` | Throwaway Postgres container: migrations and seed twice; then with the real catalog seed before and after, asserting no duplicate issuers and senders on catalog issuer ids | yes |
| `GAPS.md` | Senders and formats that could not be confirmed | yes |

## Status of templates

Formats seen in public sample messages are `active`. Formats reconstructed from memory of the bank's wording are `candidate`: they are stored and visible on the review page, but never sent to phones until someone confirms them against a real message and activates them (template-format.md 10 and 11). GAPS.md lists them.

**Not yet on phones:** every statement-generated, lounge and reward-points template is a candidate, and due reminders are active only for Kotak. Until those are confirmed and activated, phones get no statement, lounge or reward-points parsing from this library.

## Commands

```
cd db/seeds/templates/checker
go run . check        # schema + T02..T11 for every template, every sample, generated files current, spec fixtures
go run . generate     # after editing senders.json, library/ or samples/
go run . generate -publish   # also write ../0150_sms_senders_templates.sql for the API runner
go test ./...         # the above, plus tests that the checker catches broken samples and templates
go run . jvm-cases | ../../../../.tools/jdk/Contents/Home/bin/java JvmCheck.java   # java.util.regex captures the same groups
DATABASE_URL=postgres://... ../load.sh
../verify-postgres.sh
```

## How seed.sql reaches the database

The API's migration runner applies `db/seeds/*.sql` (top level only, once each, server-interfaces.md 3.2). `go run . generate -publish` writes the same SQL as `db/seeds/0150_sms_senders_templates.sql`; once that file exists, `go run . check` fails if it drifts from `seed.sql`. Because seeds run once, a change after that file is deployed needs a new numbered seed file. `load.sh` loads `seed.sql` by hand. Everything is `ON CONFLICT DO NOTHING`.

Issuers for HDFC, ICICI, Axis, AU, YES and HSBC use the catalog seed's ids and exact names (`db/seeds/catalog`), and `check` compares them, so the two seeds load in either order without duplicate issuers. Samples use only invented digits: `check` rejects card or account digits outside an approved fake list and 12-digit references outside `6123456789NN` / `600000NNNNNN`.

## Adding a template

1. Add the template to `library/<bank>.json` with a new `id` and an unused `version`; patterns start with `^`.
2. Add at least one synthetic sample with its expected fields to `samples/<bank>.json`.
3. `go run . generate && go run . check`.
