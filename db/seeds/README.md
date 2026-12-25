# Seed data

Last updated: 2026-12-25

Public seed data for the server database: spend categories, issuers, card products, lounge programmes, the source registry, the merged lounge database, the SMS sender registry, curated SMS templates and the issuer registry. No personal data; every sample SMS is synthetic. What is missing or unverified, by issuer: [GAPS.md](GAPS.md).

## Layout

The SQL that loaders apply sits at the top level and is generated. The hand-edited inputs live in one subdirectory per topic.

| Top-level file (applied in this order) | Generated from | By |
|---|---|---|
| `0100_catalog_spend_categories.sql`, `0101_catalog_spend_categories_d85.sql`, `0102_catalog_spend_categories_d86.sql`, `0110_catalog_issuers.sql` … `0140_catalog_sources.sql` | `catalog/catalog_seed.json` | `catalog/seedtool.py generate` |
| `0200_lounges.sql` | `lounges/sources.json`, `lounges/lists/*.csv` | `lounges/build_seed.py` |
| `0210_lounge_seed_documents.sql` | `lounges/sources.json` (each list's `url`, `document_sha256`, `retrieved_on`) | `lounges/build_seed.py` |
| `0300_sms_senders_templates.sql` | `templates/` (`senders.json`, `library/*.json`), `templates-more/banks/` and `templates-more/cards/` (`senders.json`, `templates/*.json`) | `build.py`, which also copies one sample message per template to `api/internal/review/template_examples.json` for the review page |
| `0310_issuer_registry.sql` | `issuers/registry.json`, `issuers/rbi_bankwise.csv` | `build.py` (`issuers/registry.py`) |
| `0311_blocked_sources_inactive.sql` | `catalog/catalog_seed.json` (sources with `url_status` `blocked`) | `build.py` (`issuers/registry.py`) |
| `0312_moved_source_urls.sql` | `lounges/sources.json` (each list's `former_urls`) | `lounges/build_seed.py` |
| `0313_header_list_senders.sql` | `senders/aliases.json`, `senders/issuer_headers.json` (derived from the operators' header list by `tools/sender-headers/gen.py`) | `build.py` (`senders/seed.py`) |
| `0314_index_sources_update.sql` | `issuers/registry.json` (moved, added and since confirmed listing pages, for databases that applied `0310` earlier) | `build.py` (`issuers/registry.py`) |
| `0315_issuer_sitemap_rules.sql` | `issuers/sitemaps.json` (how a bank's sitemap files its cards' pages, where it differs from the generic rules) | `build.py` (`issuers/registry.py`) |
| `0316_lounge_lists.sql` | `lounges/sources.json` (programmes and lists with `"seed": "0316"`), `lounges/lists/*.csv` | `lounges/build_seed.py` |

The order matters: the lounge seed needs the catalog's lounge programmes and sources, `0210` needs the sources of both and migration `0003`, the SMS seed needs the catalog's issuers, and `0310` and `0311` come after every file that creates an issuer or a source (and need migration `0006`). `0312` gives a source whose document moved host its new URL on the same row; `0200` starts with the same statements, so a fresh database and a full reload never see the old URL. `0313` adds the headers the regulator's 2020 list assigns to issuers of the registry ([senders/README.md](senders/README.md), D102); it needs `0310` for the issuers, comes after `0300` so that file's senders keep their kind, and never changes a sender row that exists. `0315` needs migration `0008` and the issuers of `0310` (P47). `0316` adds the lounge lists of 2026-12-25 and splits Axis's list into its two sets (P83); it needs migration `0013`, the issuers of `0310` and everything `0200` and `0210` load.

The issuer registry (`0310`) lists issuers and their card listing pages, never cards: the hand-typed card and source files (`0120`, `0140`) are closed, and new cards come from the scraper's discover stage (decisions.md P37). A listing page whose address is not established is seeded inactive; one that is right but refuses the scraper is active ([issuers/README.md](issuers/README.md)).

Seeded lounges are not published on their own. The owner confirms them on the internal review page (`/lounges`; top-level README, deploy step 9), and a confirmed row is cited from its `seed_documents` row (decisions.md D70, server-interfaces.md 4.4). Each of them raises a clear error if loaded too early.

| Other file | What it is |
|---|---|
| `build.py` | Regenerates every top-level SQL file (`python3 db/seeds/build.py`) or checks they are current (`--check`). Merges the three template libraries into one SMS seed: an issuer, sender or template shared by two libraries is emitted once, and the build fails if the copies disagree, if two libraries use the same template id, or if they use the same regex for the same event type. Several templates per sender are normal and kept. Also validates the issuer registry (against the earlier files' issuers and the regulator's table) and writes `0310`, `0311`, `0314` and `0315`. Fails if any `.sql` file exists outside the generated set. |
| `load.py`, `load.sh` | **The loader.** See below. |
| `verify.sh` | Throwaway Postgres container: loads everything twice and proves the second load changed nothing; also checks the registry's counts, that every index source is on its issuer's domains, that `0313` leaves a retired, a reassigned and an unverified sender as they are, and that `0314` brings a database seeded earlier to the same rows. |
| `tests/test_build.py`, `tests/test_issuers.py`, `tests/test_senders.py` | Unit tests for the merge, the issuer registry, the regulator's sender headers and the SQL they write (`python3 -m unittest discover -s db/seeds/tests`). |
| `GAPS.md` | Everything unverified or missing, grouped by issuer. |
| `senders/` | Which entities of the operators' header list are which issuer, their headers, and the seed writer ([senders/README.md](senders/README.md)). |
| `issuers/` | The issuer registry, the regulator's table it is checked against, and its tools ([issuers/README.md](issuers/README.md)). |
| `catalog/`, `lounges/`, `templates/`, `templates-more/banks/`, `templates-more/cards/` | Inputs, per-topic checkers (schema, samples, conformance fixtures) and their own READMEs. The JSON stays here because the app's conformance tests and `tools/spec-check` read it from these paths. |

## Loading

```sh
DATABASE_URL=postgres://user:pass@host:5432/db db/seeds/load.sh            # a migrated database
DATABASE_URL=postgres://user:pass@host:5432/db db/seeds/load.sh --migrate  # an empty one
PSQL="docker exec -i <container> psql -U postgres -d <db>" db/seeds/load.sh --migrate   # no local psql or uv needed
```

`load.sh` checks the generated files are current (`build.py --check`; skip with `SEEDS_SKIP_CHECK=1`), then applies every top-level `NNNN_*.sql` in lexical order. Each file runs in one transaction together with its `schema_migrations` row, `seed:<file name without .sql>`, which is the name the API's migration runner records. With `--migrate` it first applies the pending `db/migrations/*.sql` the same way the API does. With `DATABASE_URL` the work is done by `load.py` through `uv` and psycopg; with `PSQL` it is piped through psql.

**Idempotent.** Every insert skips rows that already exist, and filters them out before inserting, so a second load changes no row and draws no sequence value (no `sms_templates.version`, `sources.id` or `lounge_aliases.id` is used up). Unlike the API runner, which applies each seed file once, `load.sh` re-applies every file every time, so rows added to a file after it was first applied are picked up too.

The same files reach the database through every other path, unchanged:

- **The API** (`platform.Migrate`, server-interfaces.md 3.2) applies `SEEDS_DIR/*.sql`, default `db/seeds`, once each.
- **The API image** (`deploy/api.Dockerfile`, seeds stage) copies the top-level files as they are; the per-topic subdirectories hold no SQL any more.
- **`tools/spec-check -db` and `tests/e2e`** take the seed files the same way. The scraper's test database applies `db/migrations` only (server-interfaces.md 4.1); the one scraper test that checks the seeded lounges applies these files itself.
- The per-topic `load.sh` and `verify.sh` scripts are kept for existing callers as thin wrappers over `load.sh` and `verify.sh`.

## Changing seed data

1. Edit the inputs in the topic directory and run that topic's checker (see its README).
2. `python3 db/seeds/build.py`, then `db/seeds/verify.sh`.
3. The API applies a seed file only once. Once a database has applied a file, a change to it reaches that database only through `db/seeds/load.sh` or a new numbered file (next free: `0317_...sql`). Pick a number that keeps the dependency order above.
   - Spend categories do this already: a category in `catalog_seed.json` with `"added_by": "D85"` goes into `0101_catalog_spend_categories_d85.sql`, and one with `"added_by": "D86"` into `0102_catalog_spend_categories_d86.sql`, not `0100`. To add more later, give them a new `added_by`, add its file to `CATEGORY_FILES` in `catalog/seedtool.py` (e.g. `0103_...`), and never move a category between files. `api/internal/platform` `TestMigrateRepoSeedsReachAnAlreadySeededDatabase` proves an already-seeded database gets the `0101` and `0102` rows.
