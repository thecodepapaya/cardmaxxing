# Bank-account, UPI and partner-bank templates

Curated SMS templates (docs/specs/template-format.md, format version 1) and sender registry entries for banks not covered by `db/seeds/templates/`: PNB, Canara, Union Bank of India, Bank of India, Indian Bank, Central Bank of India, UCO, Bandhan, Equitas, Federal Bank (partner bank of Jupiter and Fi), and the Jupiter Edge CSB RuPay credit card. Sender entries without templates: Indian Overseas Bank, Airtel Payments Bank, India Post Payments Bank and the Scapia Federal card. What could not be confirmed is in [GAPS.md](GAPS.md).

| Path | What it is |
|---|---|
| `senders.json` | **Source.** Issuers and sender registry, in the same shape as `db/seeds/templates/senders.json`. `confirmed` is true only when a message with that header was seen; `seen_as` lists the raw headers. |
| `templates/<issuer>.json` | **Source.** A JSON array of template objects, exactly as in `template.schema.json`. `version` is 1 in the files; the database trigger assigns the real one. |
| `samples/<issuer>.json` | **Source.** Synthetic SMS with the template that must win and the fields it must produce. `template_id: null` marks a negative sample (OTP, promotion, notice) that must not match anything. |
| `fixtures/*.json` | Generated. One conformance fixture per positive sample, in the format of `docs/specs/fixtures/templates/`. |
| `banks.sql` | Generated. Inserts issuers, senders and templates, `ON CONFLICT DO NOTHING`. An issuer is skipped when one with the same id exists or an existing issuer has this name as its name or short name; a sender's issuer resolves by id, then name, then short name. Issuer names use the short form of `db/seeds/templates/senders.json` ("Federal Bank"). |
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
2. Add at least one positive sample to `samples/<issuer>.json`. All values (account and card digits, amounts, balances, times, references, names) must be invented, never copied or lightly edited from a source message; keep only the bank's fixed wording. Add a negative sample for any look-alike message (OTP, offer) you know of.
3. `go run . -root ../.. -write`, then `verify.sh`.
4. Seeds run once (server-interfaces.md 3.2). A new template that has to reach a database where `banks.sql` already ran needs a new seed file.

## Loading

`server-interfaces.md` 3.2 applies only `SEEDS_DIR/*.sql`, not subdirectories. The integration step that does the loading is `deploy/api.Dockerfile`: it flattens `db/seeds` in a fixed order (catalog, lounges, templates, templates-more/banks, templates-more/cards), prefixing each file with its position, so `banks.sql` becomes `40_templates-more-banks_banks.sql` and runs after the catalog and curated-template seeds. The file keeps its unnumbered name because that prefix, not the file name, sets the order, and renaming it would make an existing database run it again under a new seed name. Outside the image, apply it with `psql -v ON_ERROR_STOP=1 -1 -f banks.sql` after the migrations and after the catalog seeds. It must run after them: the catalog inserts issuers with `ON CONFLICT (id) DO NOTHING`, so a catalog issuer whose name this file already inserted under another id would fail on `issuers.name UNIQUE`.

`verify.sh` also checks the fallback: with `federal-bank` ("The Federal Bank Limited", short name "Federal Bank") and `canara-bank` already present, no duplicate issuer is created and `FEDBNK` and `CANBNK` point at the existing ids.
