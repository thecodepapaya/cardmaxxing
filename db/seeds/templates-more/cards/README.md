# Credit card issuer and card-first brand templates

Curated SMS templates (docs/specs/template-format.md, format version 1) and sender registry entries for credit card issuers and card-first brands not covered by `db/seeds/templates/` or `db/seeds/templates-more/banks/`: BOBCARD, OneCard (all partner banks), RBL Bank credit cards, slice (credit card and savings account), Standard Chartered India accounts, IDBI Bank, extra Federal Bank formats (debit card purchase, cash deposit machine, FEDSMS credit) and the SBI Card reversal/cashback credit. American Express is registered as a sender without templates. What could not be confirmed is in [GAPS.md](GAPS.md).

| Path | What it is |
|---|---|
| `senders.json` | **Source.** Issuers and sender registry, in the same shape as `db/seeds/templates/senders.json`. SBICRD and FEDBNK are shared with the sibling libraries and repeated with identical values. |
| `templates/<issuer>.json` | **Source.** A JSON array of template objects, exactly as in `template.schema.json`. `version` is 1 in the files; the database trigger assigns the real one. |
| `samples/<issuer>.json` | **Source.** Synthetic SMS with the template that must win and the fields it must produce. `template_id: null` marks a negative sample (OTP, promotion, notice, a message with no card or account digits) that must not match. |
| `fixtures/*.json` | Generated. One conformance fixture per sample, in the format of `docs/specs/fixtures/templates/`. Positive fixtures hold the template under test; negative ones hold every template of this library for that sender. |
| `cards.sql` | Generated. Inserts issuers, senders and templates, `ON CONFLICT DO NOTHING`. A sender's issuer is taken from an existing issuer with the same name if one was seeded under another id. Loads before or after `db/seeds/templates/seed.sql` and `db/seeds/templates-more/banks/banks.sql`. |
| `tools/check/` | Stand-alone Go module (stdlib only, RE2 as in the spec). Validates rules T01 to T09 and T11, runs every sample through the order of trial against the whole library and against the union with the sibling libraries, and writes the generated files. Its engine is tested against all of `docs/specs/fixtures/templates/` (the T10 rehydration fixture is skipped: no template here has a `scrubbed_sample`). |
| `tools/schema_check.py` | JSON Schema (draft 2020-12) validation of every template, in `templates/` and in `fixtures/`, against `template.schema.json`. |
| `verify.sh` | All of the above plus `cards.sql` applied twice on a throwaway Postgres after `0001_init.sql`. |

## Commands

```sh
cd db/seeds/templates-more/cards/tools/check
go test ./...                 # engine against the spec fixtures, library, generated files, siblings
go run . -root ../..          # check sources only
go run . -root ../.. -write   # regenerate fixtures/ and cards.sql

# from the repository root
uv run --no-project --python 3.12 --with jsonschema python -I db/seeds/templates-more/cards/tools/schema_check.py
db/seeds/templates-more/cards/verify.sh
```

## Adding a format

1. Add the template to `templates/<issuer>.json` with a new `id`. Never change the pattern or fields of an existing `id`; a changed pattern is a new template.
2. Add at least one positive sample to `samples/<issuer>.json`. All values must be invented. Add a negative sample for any look-alike message (OTP, offer, notice) you know of.
3. `go run . -root ../.. -write`, then `verify.sh`.
4. Seeds run once (server-interfaces.md 3.2). A new template that has to reach a database where `cards.sql` already ran needs a new seed file.

## Loading

`server-interfaces.md` 3.2 applies only `SEEDS_DIR/*.sql`, not subdirectories, so the API will not load `cards.sql` from here on its own. Until the runner recurses or the integration step copies or links it to the top level, apply it with `psql -v ON_ERROR_STOP=1 -1 -f cards.sql` after the migrations. It needs nothing else: it inserts its own issuers and senders.
