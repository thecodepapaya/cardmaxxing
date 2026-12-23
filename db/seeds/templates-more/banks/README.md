# Bank-account, UPI and partner-bank templates

Curated SMS templates (docs/specs/template-format.md, format version 1) and sender registry entries for banks not covered by `db/seeds/templates/`: PNB, Canara, Union Bank of India, Bank of India, Indian Bank, Central Bank of India, UCO, Bandhan, Equitas, Federal Bank (partner bank of Jupiter and Fi), and the Jupiter Edge CSB RuPay credit card. Sender entries without templates: Indian Overseas Bank, Airtel Payments Bank, India Post Payments Bank and the Scapia Federal card. What could not be confirmed is in [GAPS.md](GAPS.md).

| Path | What it is |
|---|---|
| `senders.json` | **Source.** Issuers and sender registry, in the same shape as `db/seeds/templates/senders.json`. `confirmed` is true only when a message with that header was seen; `seen_as` lists the raw headers. |
| `templates/<issuer>.json` | **Source.** A JSON array of template objects, exactly as in `template.schema.json`. `version` is 1 in the files; the database trigger assigns the real one. |
| `samples/<issuer>.json` | **Source.** Synthetic SMS with the template that must win and the fields it must produce. `template_id: null` marks a negative sample (OTP, promotion, notice) that must not match anything. |
| `fixtures/*.json` | Generated. One conformance fixture per positive sample, in the format of `docs/specs/fixtures/templates/`. |
| `banks.sql` | Generated. Inserts issuers, senders and templates, `ON CONFLICT DO NOTHING`. A sender's issuer is taken from an existing issuer with the same name if one was seeded under another id. |
| `tools/check/` | Stand-alone Go module (stdlib only, RE2 as in the spec). Validates rules T01 to T11, runs every sample through the order of trial against the whole library, and writes the generated files. Its engine is tested against all of `docs/specs/fixtures/templates/`, valid and invalid. |
| `tools/schema_check.py` | JSON Schema (draft 2020-12) validation of every template against `template.schema.json`. |
| `verify.sh` | All of the above plus `banks.sql` applied twice on a throwaway Postgres after `0001_init.sql`. |

## Commands

```sh
cd db/seeds/templates-more/banks/tools/check
go test ./...                 # engine against the spec fixtures
go run . -root ../..          # check sources; fails if generated files are stale
go run . -root ../.. -write   # regenerate fixtures/ and banks.sql

# from the repository root
uv run --no-project --python 3.12 --with jsonschema python db/seeds/templates-more/banks/tools/schema_check.py
db/seeds/templates-more/banks/verify.sh
```

## Adding a format

1. Add the template to `templates/<issuer>.json` with a new `id`. Never change the pattern or fields of an existing `id`; a changed pattern is a new template.
2. Add at least one positive sample to `samples/<issuer>.json`. All values must be invented. Add a negative sample for any look-alike message (OTP, offer) you know of.
3. `go run . -root ../.. -write`, then `verify.sh`.
4. Seeds run once (server-interfaces.md 3.2). A new template that has to reach a database where `banks.sql` already ran needs a new seed file.

## Loading

`server-interfaces.md` 3.2 applies only `SEEDS_DIR/*.sql`, not subdirectories, so the API will not load `banks.sql` from here on its own. Until the runner recurses or the integration step copies or links it to the top level, apply it with `psql -v ON_ERROR_STOP=1 -1 -f banks.sql` after the migrations. It must run after any seed that creates the same issuers under other ids if those should win, and it needs nothing else: it inserts its own issuers.
