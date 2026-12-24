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
| `../0300_sms_senders_templates.sql` | Idempotent SQL for this library merged with `db/seeds/templates-more`: issuers (only if missing), senders, templates, each once. Written by `db/seeds/build.py` | no, generated |
| `checker/` | Go tool: an independent implementation of the spec (normalisation, dialect, T01 to T11, conversion, order of trial) plus `check`, `generate`, `load`, `jvm-cases` | yes |
| `load.sh` | Kept for existing callers: checks the library, loads every seed through `db/seeds/load.sh`, then verifies every row of this library | yes |
| `verify-postgres.sh` | Kept for existing callers: the library check, `db/seeds/verify.sh`, then `load.sh` on a second throwaway database | yes |

Senders and formats that could not be confirmed are in [db/seeds/GAPS.md](../GAPS.md).

## Status of templates

Formats seen in public sample messages are `active`. Formats reconstructed from memory of the bank's wording are `candidate`: they are stored and visible on the review page, but never sent to phones until someone confirms them against a real message and activates them (template-format.md 10 and 11). ../GAPS.md lists them.

**Not yet on phones:** every statement-generated, lounge and reward-points template is a candidate, and due reminders are active only for Kotak. Until those are confirmed and activated, phones get no statement, lounge or reward-points parsing from this library.

## Commands

```
cd db/seeds/templates/checker
go run . check        # schema + T02..T11 for every template, every sample, fixtures current, spec fixtures
go run . generate     # after editing senders.json, library/ or samples/ (fixtures)
python3 ../../build.py       # then regenerate the SQL seed ../0300_sms_senders_templates.sql
go test ./...         # the above, plus tests that the checker catches broken samples and templates
go run . jvm-cases | java JvmCheck.java   # java.util.regex captures the same groups (`. dev/android-env.sh` from the repo root puts a JDK on PATH)
DATABASE_URL=postgres://... ../load.sh
../verify-postgres.sh
```

## How this library reaches the database

`db/seeds/build.py` writes this library, merged with `db/seeds/templates-more`, to `db/seeds/0300_sms_senders_templates.sql`. Every loader (the API's migration runner, `db/seeds/load.sh`, the API image) applies it after the catalog seed. The API applies a seed file once (server-interfaces.md 3.2), so a change after deployment needs a new numbered seed file, or a run of `db/seeds/load.sh`, which re-applies every file. Everything is idempotent.

Issuers for HDFC, ICICI, Axis, AU, YES and HSBC use the catalog seed's ids and exact names (`db/seeds/catalog`), and `check` compares them, so no duplicate issuers arise; the merged seed leaves those six issuer rows to the catalog seed and loads after it. Samples use only invented digits: `check` rejects card or account digits outside an approved fake list and 12-digit references outside `6123456789NN` / `600000NNNNNN`.

## Adding a template

1. Add the template to `library/<bank>.json` with a new `id` and an unused `version`; patterns start with `^`.
2. Add at least one synthetic sample with its expected fields to `samples/<bank>.json`.
3. `go run . generate && go run . check`, then `python3 db/seeds/build.py`.
