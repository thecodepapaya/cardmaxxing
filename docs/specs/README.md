# Specs

Last updated: 2026-12-25

Binding contracts between components. The design and its reasons live in [docs/notes/](../notes/); these files turn it into exact interfaces. Code against the spec, not against another component's code. If a spec is wrong or missing something, report it; do not work around it silently.

## Index

| Spec | Owns |
|---|---|
| [server-interfaces.md](server-interfaces.md) | Go package layout, `Register` and `Deps`, env vars, review page routes, Python stage signatures and which tables each reads and writes, the fact entity types and fields, how database rows become snapshot fields, who signs snapshots |
| [../../api/openapi.yaml](../../api/openapi.yaml) | Public HTTP API |
| [../../db/migrations/0001_init.sql](../../db/migrations/0001_init.sql) | Postgres schema |
| [catalog-schema.md](catalog-schema.md), [catalog.schema.json](catalog.schema.json) | Catalog snapshot document, signature envelope, changelog entries, benefits engine semantics and explanation strings |
| [template-format.md](template-format.md), [template.schema.json](template.schema.json) | SMS template object, regex dialect, event types, sender normalisation, field conversion, scrubbing placeholders, template lifetime and delta-sync semantics, validator rules T01 to T11 |
| [scrub-check.md](scrub-check.md), [scrub-check/scrub-check.json](scrub-check/scrub-check.json), [scrub-check.schema.json](scrub-check.schema.json) | The one "is this text really scrubbed?" rule set, loaded by both the phone's last check before upload and the server's check on `POST /v1/templates/generate` (D68) |
| [phone-data-model.md](phone-data-model.md) | Kotlin core model types (mirrors of both JSON schemas), interfaces between phone modules, parse order, balance and billing-cycle rules, Room entities |
| [data-pack.md](data-pack.md), [data-pack/manifest.schema.json](data-pack/manifest.schema.json) | **Specified, not built (D105), except merchant codes in the scraper (D106).** The data pack: manifest, parts, canonical bytes, signing, compatibility, assembly, API behaviour, the bundled pack, install and floor on the phone, merchant category codes |
| [lounges-and-benefits.md](lounges-and-benefits.md), [data-pack/lounges.schema.json](data-pack/lounges.schema.json) | **Specified, not built (D108).** The data pack part `lounges`, how cards are tied to lounge lists, premium benefits (golf, concierge, insurance and others), spending abroad, work packages |
| [fixtures/](fixtures/) | Shared test fixtures: `benefits/` (benefits engine vectors), `catalog/` (signed sample snapshot, tampered copy, test key), `templates/` (conformance cases, `invalid/` validator cases), `scrub/` (scrubbed-text check cases, run by the Go and Kotlin tests), `generic/` (about 990 generated messages from invented banks for sender admission and the structural extractor; written by `tools/sms-fixture-gen`, never edited by hand). All synthetic |

Precedence: a spec owns the shapes listed against it. Where two specs disagree, the owner of that shape wins and the other is fixed.

One object, one definition:

| Object | Defined by | Mirrored in |
|---|---|---|
| SMS template | template.schema.json + template-format.md | `sms_templates` columns (0001_init.sql), openapi `Template` (a `$ref` to the schema), Go `templates.Template`, Kotlin `SmsTemplate` |
| Event types, `rail`, `funding_source`, template `status`, `origin` | template.schema.json | `sms_templates` CHECKs, Kotlin `EventType`, `Rail`, `FundingSource`, `TemplateStatus`, `TemplateOriginKind` |
| Normalised sender id `^[A-Z0-9]{2,20}$` | template-format.md 5.1 | template `senders`, catalog `sender.key`, `senders.id`, openapi `sender_id` |
| Catalog snapshot | catalog.schema.json + catalog-schema.md | Kotlin `CatalogSnapshot`; built from the database per server-interfaces.md 4.4 |
| Signature envelope | catalog-schema.md 6 | openapi `SignatureEnvelope` and `CatalogMeta`, `catalog_snapshots` columns, Kotlin `SignatureEnvelope` |
| Scrubbed-text check rules | scrub-check/scrub-check.json + scrub-check.md | `api/internal/scrubcheck/scrub-check.json` (byte copy for `go:embed`, checked by test and spec-check), Java resource `scrub-check.json` of `core-parsing` (packaged from docs/specs at build time, read by `scrub/ScrubRules`) |
| Changelog entry | catalog.schema.json `$defs/changelog_entry` | openapi `ChangelogEntry.changes`, `catalog_snapshots.changelog`, Kotlin `ChangelogEntry` |
| Pack manifest, signed file, and the parts `bank_senders`, `templates`, `merchant_rules`, `mcc` (target) | data-pack/manifest.schema.json + data-pack.md | `packs`, `pack_parts`, `pack_contents`; openapi `SignedPack`; Kotlin `Pack` |

## Directory ownership

Authoritative. Each directory has one owning component; nobody else writes in it.

| Directory | Contents |
|---|---|
| `db/migrations/`, `db/seeds/` | Postgres schema and seed data. The Go API applies both at start-up (server-interfaces.md 3.2). |
| `api/` | One Go module. `cmd/server` (main, wiring), `internal/platform` (config, db pool, migrations runner, http helpers), `internal/catalog`, `internal/templates`, `internal/templating`, `internal/openrouter`, `internal/ratelimit`, `internal/review`. Each feature package exposes a `Register` function that the server wiring calls. `api/openapi.yaml` belongs to the contracts. |
| `scraper/` | One uv Python project, package name `scraper`: `scraper/core` (config, db, models, llm client, cli), `scraper/fetch`, `scraper/discover`, `scraper/extract`, `scraper/reconcile`, `scraper/publish`, `scraper/lounges`. Tests under `scraper/tests/<area>/`. |
| `app/` | One Gradle build, Kotlin and Jetpack Compose. JVM-only modules: `core-model`, `core-parsing`, `core-domain`, `core-benefits`, `core-merchant`. Android module `app` with packages `data`, `sms`, `llm`, `net`, `ui`. |
| `deploy/` | Docker Compose (entry: root `compose.yaml`), Dockerfiles, systemd timer, nightly, backup, restore and deploy scripts; runbook in `deploy/README.md`. |
| `tools/` | Cross-component test tools: the Go modules `spec-check` and `fake-openrouter`, and the Python script `sms-fixture-gen`, which writes `fixtures/generic/`. |
| `tests/` | End-to-end tests across components (`tests/e2e`). |
| `docs/specs/` | Contracts and shared fixtures. |
| `data/` (target, D105) | The bundled data pack, `data/pack/`: files edited by hand, files written by the generator, and the production pack they were refreshed from. Read by the app build and the scraper image. |

## Rules every spec and fixture follows

- No personal data. Every SMS, card number, account number, name, merchant and UPI id in a spec or fixture is invented.
- SMS processing is local first. Only the scrubbed text of an unmatched message may leave the phone.
- The server stores no personal data.
- An LLM-extracted amount or card number counts only if it appears literally in the SMS.
- The benefits engine is deterministic and uses no LLM.

## Reconciliation, 2026-12-23

The three contract sets were checked against each other and against docs/notes/decisions.md. Every template fixture validates against template.schema.json, and an independent Go implementation of template-format.md (sender normalisation, canonical text, order of trial, retirement, conversion, rehydration) reproduces every `expected` object; every catalog fixture and benefits fixture catalog validates against catalog.schema.json and the cross-reference rules; the sample snapshot's signature verifies and the tampered copy fails; openapi.yaml validates as OpenAPI 3.1; 0001_init.sql applies cleanly in one transaction on Postgres 18 and its triggers behave as described.

Changes implementers must follow:

1. `senders.id` pattern is `^[A-Z0-9]{2,20}$` (was `{3,11}`), the same as both JSON schemas.
2. `issuers.short_name` and `card_products.short_name` are NOT NULL; the product short name may be up to 40 characters (catalog limit).
3. New column `card_products.aliases text[] NOT NULL DEFAULT '{}'` (snapshot `product.aliases`).
4. `lounges.city` is NOT NULL, and CHECK `lounges_zone_iff_airport`: airport lounges have a zone, railway lounges none (catalog rule 8). The lounges stage opens a `needs_review` conflict (detail `incomplete_listing`) for a new listing it cannot satisfy this with, and sets `location_name` = `city`.
5. New table `spend_categories (id, name, created_at, updated_at)`, written by seeds, read by the snapshot builder.
6. server-interfaces.md 4.4 now fixes the fact entity types and fields (`issuer.typical_grace_days`, `card_product.fees`, `benefit_rule.rule`, `lounge_listing.listing`, `card_programme.rule_series`), the rule id `<series>.v<fact id>`, and how database rows become snapshot fields: database ranges are half-open and the snapshot's inclusive (`effective_to − 1 day`), a NULL `effective_from` renders as `2000-01-01`, how citations are attached, what is left out, and that seed-only changes also trigger a build.
7. Generation (`POST /v1/templates/generate`): when the model's pattern equals a stored template, `InsertCandidate` adds the requesting `sender_id` to that row's senders; when that row is `withdrawn` the API answers 502 `invalid_model_output`.
8. A template returned directly to a phone is stored with the status it arrived with (normally `candidate`, `active` if the same pattern was already reviewed): template-format.md 11 and phone-data-model.md 8.

Open, not resolved here:

- Q1 in decisions.md (where the six-month clock lives) is still the working assumption: on the phone.
- A sync response containing an `event_type` or other enum value the app does not know fails decoding of the whole page in the Kotlin model; only `format_version` is versioned. Acceptable for v1 because the server and app ship together.
