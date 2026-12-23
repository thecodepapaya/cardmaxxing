# Catalog seed

Seed data for the nine cards in `docs/notes/user-cards.md`: issuers, card products, spend categories, lounge programmes, the source registry, and candidate benefit rules with citations.

| File | What |
|---|---|
| `catalog_seed.json` | **Source of truth, edited by hand.** Every fact carries citations (source key, page, literal quote) and a `verified` flag. |
| `01xx_catalog_*.sql` | Generated. Inserts into `spend_categories`, `issuers`, `card_products`, `lounge_programmes` and `sources` (`ON CONFLICT DO NOTHING`). |
| `catalog_facts.generated.json` | Generated. Benefit rules in the catalog-schema shape, plus grace days, fees and card programmes, each with citation URLs. These are not loaded into the database, because an `extracted_facts` row needs the raw document it cites, and only the scraper stores raw documents. Use this file to check the scraper's first extractions and in review. |
| `seedtool.py` | `check` validates the seed and confirms the generated files are current. `generate` rewrites them. `load --database-url URL` applies the SQL once each, recorded as `seed:catalog/<name>` in `schema_migrations`, then verifies the rows. |
| `verify.sh` | End-to-end check: throwaway Postgres in Docker, migrations applied, seeds loaded twice, tests run. |
| `GAPS.md` | Everything left out or marked unverified, and why. |

```sh
uv run --no-project --python 3.12 --with jsonschema --with "psycopg[binary]" python db/seeds/catalog/seedtool.py check
db/seeds/catalog/verify.sh
```

Validation covers the following:

- Each rule is checked against `docs/specs/catalog.schema.json` (`$defs/benefit_rule`) in its snapshot shape.
- Cross-reference rules 3 to 7 and 9 of `catalog-schema.md` are checked: series consistency and non-overlap, one quota series per type, no `statement_cycle` on debit cards, no category both eligible and excluded, `upi_capable` only on RuPay credit, and card programme series.
- The tier is derived from the source type.
- A `verified` fact must cite a tier 1 to 3 source that was fetched (`url_status: ok`).

Every quote in the seed was checked against the text of the document it cites, downloaded on 2026-12-23. Tier 4 (`community`) sources are the co-brand partners' own sites (ixigo, Uni). They are registered as change signals only.

**Note for the API's migration runner:** `server-interfaces.md` 3.2 applies only `SEEDS_DIR/*.sql`, not files in subdirectories. These files live in `db/seeds/catalog/`, so the API will not apply them until either the runner recurses into subdirectories or the files are copied or linked to the top level. Until then, `seedtool.py load` applies them.
