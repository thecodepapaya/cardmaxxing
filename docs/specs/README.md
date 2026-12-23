# Specs

Last updated: 2026-12-23

Binding contracts between components. The design and its reasons live in [docs/notes/](../notes/); these files turn it into exact interfaces. Code against the spec, not against another component's code. If a spec is wrong or missing something, report it; do not work around it silently.

## Index

| Spec | Owns |
|---|---|
| [server-interfaces.md](server-interfaces.md) | Go package layout, `Register` and `Deps`, env vars, review page routes, Python stage signatures and which tables each reads and writes, who signs snapshots |
| [../../api/openapi.yaml](../../api/openapi.yaml) | Public HTTP API |
| [../../db/migrations/0001_init.sql](../../db/migrations/0001_init.sql) | Postgres schema |
| [catalog-schema.md](catalog-schema.md), [catalog.schema.json](catalog.schema.json) | Catalog snapshot document, signature envelope, changelog entries |
| [template-format.md](template-format.md), [template.schema.json](template.schema.json) | SMS template object, regex dialect, event types, sender normalisation, scrubbing placeholders, template lifetime and delta-sync semantics |
| [fixtures/](fixtures/) | Shared test fixtures: `benefits/`, `catalog/`, `templates/`. All synthetic |

Precedence: a spec owns the shapes listed against it. Where two specs disagree, the owner of that shape wins and the other is fixed.

## Directory ownership

Authoritative. Each directory has one owning component; nobody else writes in it.

| Directory | Contents |
|---|---|
| `db/migrations/`, `db/seeds/` | Postgres schema and seed data. The Go API applies both at start-up (server-interfaces.md 3.2). |
| `api/` | One Go module. `cmd/server` (main, wiring), `internal/platform` (config, db pool, migrations runner, http helpers), `internal/catalog`, `internal/templates`, `internal/templating`, `internal/openrouter`, `internal/ratelimit`, `internal/review`. Each feature package exposes a `Register` function that the server wiring calls. |
| `scraper/` | One uv Python project, package name `scraper`: `scraper/core` (config, db, models, llm client, cli), `scraper/fetch`, `scraper/extract`, `scraper/reconcile`, `scraper/publish`, `scraper/lounges`. Tests under `scraper/tests/<area>/`. |
| `app/` | One Gradle build, Kotlin and Jetpack Compose. JVM-only modules: `core-model`, `core-parsing`, `core-domain`, `core-benefits`. Android module `app` with packages `data`, `sms`, `llm`, `net`, `ui`. |
| `deploy/` | Docker Compose, Dockerfiles, cron, backup script. |
| `docs/specs/` | Contracts and shared fixtures. |

## Rules every spec and fixture follows

- No personal data. Every SMS, card number, account number, name, merchant and UPI id in a spec or fixture is invented.
- SMS processing is local first. Only the scrubbed text of an unmatched message may leave the phone.
- The server stores no personal data.
- An LLM-extracted amount or card number counts only if it appears literally in the SMS.
- The benefits engine is deterministic and uses no LLM.
