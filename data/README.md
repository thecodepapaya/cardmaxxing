# data

Last updated: 2026-12-25

`pack/` is the data pack the app ships: the floor a newer pack from the API replaces as a whole. The contract is [docs/specs/data-pack.md](../docs/specs/data-pack.md).

```sh
cd scraper
uv run scraper pack-bundle            # rewrite pack/manifest.json after any change below
uv run scraper pack-bundle --check    # fail on a stale manifest or a part that breaks its rules
uv run scraper pack-refresh --api URL --keys 'keyId=base64'   # catalog and templates from the live pack
```

Neither command needs a database or a signing key. `tools/spec-check` checks the same things without Python, and the signed fixture pack of `docs/specs/fixtures/pack/`.

## Files

| File | Comes from | To change it |
|---|---|---|
| `pack/manifest.json` | `pack-bundle`: unsigned, canonical | Never by hand |
| `pack/bank_senders.json` | `tools/sender-headers/gen.py` | [its README](../tools/sender-headers/README.md) |
| `pack/sender_headers.bin` | the same | the same |
| `pack/catalog.json` | production, canonical | `pack-refresh` |
| `pack/templates.json` | production, canonical | `pack-refresh` |
| `pack/mcc.json` | edited by hand: one entry a line, `codes` by `code`, `ranges` by `from`, no overlap | Edit, then `pack-bundle` |
| `pack/merchant_rules.json` | edited by hand | Edit, then `pack-bundle` |
| `pack/scrub_rules.json` | edited by hand | Edit, then `pack-bundle`; fixtures and the API's copy change with it ([scrub-check.md](../docs/specs/scrub-check.md)) |
| `production-pack.json` | `pack-refresh`: the signed manifest as production served it; not packaged | Never by hand. Not there yet |

While `docs/specs/scrub-check/scrub-check.json` and the app's `merchant-rules.json` still exist, spec-check fails when `scrub_rules.json` or `merchant_rules.json` says something else (the latter has `format` where the old file has `version`): change both.

## Where the bundled catalog and templates come from

Made by hand on 2026-12-25 (data-pack.md 12), before production served a pack:

- `catalog.json`: `GET /v1/catalog/5`, the latest snapshot (generated 2026-12-25T08:09:18Z), in canonical form. Before the conversion, its size, SHA-256 and signature were checked against the key `prod-2027-01`.
- `templates.json`: `GET /v1/templates?since_version=0` (dataset version 130): the 115 active templates, none withdrawn, sorted by id, without `description` and `scrubbed_sample`. Every one is a hand-written template of `db/seeds/` with the same pattern; none was written from a user's message.

Until `production-pack.json` exists, nothing proves these two came from production, the manifest is version 1 of 2026-01-01, and a release build fails. After the server's deploy: `pack-refresh`, read the diff (git keeps it for good, so look for a name or number in a new template's pattern), commit.

## Merchant category codes (`pack/mcc.json`)

The file holds the example entries of the fixture pack; the real table is not filled in yet. When it is, record here which public manual it came from, its edition and the day it was read (data-pack.md 9). Numbers are facts; names are our own words.
