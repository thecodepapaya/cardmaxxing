# Bank-account, UPI and partner-bank templates

Curated SMS templates (docs/specs/template-format.md, format version 1) and sender registry entries for banks not covered by `db/seeds/templates/`: PNB, Canara, Union Bank of India, Bank of India, Indian Bank, Central Bank of India, UCO, Bandhan, Equitas, Federal Bank (partner bank of Jupiter and Fi), and the Jupiter Edge CSB RuPay credit card. Sender entries without templates: Indian Overseas Bank, Airtel Payments Bank, India Post Payments Bank and the Scapia Federal card. What could not be confirmed is in [db/seeds/GAPS.md](../../GAPS.md).

| Path | What it is |
|---|---|
| `senders.json` | **Source.** Issuers and sender registry, in the same shape as `db/seeds/templates/senders.json`. `confirmed` is true only when a message with that header was seen; `seen_as` lists the raw headers. |
| `templates/<issuer>.json` | **Source.** A JSON array of template objects, exactly as in `template.schema.json`. `version` is 1 in the files; the database trigger assigns the real one. |
| `samples/<issuer>.json` | **Source.** Synthetic SMS with the template that must win and the fields it must produce. `template_id: null` marks a negative sample (OTP, promotion, notice) that must not match anything. |
| `fixtures/*.json` | Generated. One conformance fixture per positive sample, in the format of `docs/specs/fixtures/templates/`. |
| `tools/check/` | Stand-alone Go module (stdlib only, RE2 as in the spec). Validates rules T01 to T11, runs every sample through the order of trial against the whole library, and writes the generated fixtures. Its engine is tested against all of `docs/specs/fixtures/templates/`, valid and invalid. |
| `tools/schema_check.py` | JSON Schema (draft 2020-12) validation of every template against `template.schema.json`. |
| `verify.sh` | All of the above, then `db/seeds/verify.sh` (every seed loaded twice on a throwaway Postgres, the second load changing nothing), a check that every sender and template here is in the database, and the issuer fallback below. |

## Commands

```sh
cd db/seeds/templates-more/banks/tools/check
go test ./...                 # engine against the spec fixtures
go run . -root ../..          # check sources; fails if generated files are stale
go run . -root ../.. -write   # regenerate fixtures/
python3 ../../../../build.py # regenerate the merged SQL seed (from db/seeds/templates-more/banks/tools/check)

# from the repository root
uv run --no-project --python 3.15 --with jsonschema python db/seeds/templates-more/banks/tools/schema_check.py
db/seeds/templates-more/banks/verify.sh
```

## Adding a format

1. Add the template to `templates/<issuer>.json` with a new `id`. Never change the pattern or fields of an existing `id`; a changed pattern is a new template.
2. Add at least one positive sample to `samples/<issuer>.json`. All values (account and card digits, amounts, balances, times, references, names) must be invented, never copied or lightly edited from a source message; keep only the bank's fixed wording. Add a negative sample for any look-alike message (OTP, offer) you know of.
3. `go run . -root ../.. -write`, `python3 db/seeds/build.py`, then `verify.sh`.
4. The API applies a seed file once (server-interfaces.md 3.2). A new template that has to reach a database where `0300_sms_senders_templates.sql` already ran needs a new numbered seed file, or a run of `db/seeds/load.sh`, which re-applies every file.

## Loading

This library has no SQL of its own. `db/seeds/build.py` merges it with `db/seeds/templates` and the other `templates-more` library into `db/seeds/0300_sms_senders_templates.sql`, emitting each issuer, sender and template once and failing if two copies disagree. Every loader applies that file after the catalog seed (`db/seeds/README.md`); load with `db/seeds/load.sh`.

Issuers are skipped when one with the same id exists or an existing issuer has this name as its name or short name; a sender's issuer resolves by id, then name, then short name. `verify.sh` also checks the fallback: with `federal-bank` ("The Federal Bank Limited", short name "Federal Bank") and `canara-bank` already present, no duplicate issuer is created and `FEDBNK` and `CANBNK` point at the existing ids.
