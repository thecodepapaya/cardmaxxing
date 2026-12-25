# Catalog seed

Seed data for the nine cards in `docs/notes/user-cards.md`: issuers, card products, spend categories, lounge programmes, the source registry, and candidate benefit rules with citations. These nine are the only hand-typed cards: every other bank comes from the issuer registry ([../issuers/README.md](../issuers/README.md)) and its cards from the scraper's `discover` stage (decisions.md P37).

| File | What |
|---|---|
| `catalog_seed.json` | **Source of truth, edited by hand.** Every fact carries citations (source key, page, literal quote) and a `verified` flag. |
| `../01xx_catalog_*.sql` | Generated, at the top level of `db/seeds` where every loader applies them first. Inserts into `spend_categories`, `issuers`, `card_products`, `lounge_programmes` and `sources` (`ON CONFLICT DO NOTHING`). Spend categories are split by `added_by`: the original list in `0100`, the D85 additions in `0101`, the D86 additions in `0102` (`CATEGORY_FILES` in `seedtool.py`), so databases seeded before a later addition still receive it. |
| `catalog_facts.generated.json` | Generated. Benefit rules in the catalog-schema shape, plus grace days, fees and card programmes, each with citation URLs. These are not loaded into the database, because an `extracted_facts` row needs the raw document it cites, and only the scraper stores raw documents. Use this file to check the scraper's first extractions and in review. |
| `seedtool.py` | `check` validates the seed and confirms the generated files are current. `generate` rewrites them. `load --database-url URL` applies only these files, once each, recorded as `seed:<name>` in `schema_migrations` as the API records them, then verifies the rows. To load every seed use `db/seeds/load.sh`. |
| `verify.sh` | End-to-end check: throwaway Postgres in Docker, migrations applied, seeds loaded twice, tests run. |
| `../GAPS.md` | Everything left out or marked unverified, and why, for all seed sets. |

```sh
uv run --no-project --python 3.15 --with jsonschema --with "psycopg[binary]" python db/seeds/catalog/seedtool.py check
db/seeds/catalog/verify.sh
```

Validation covers the following:

- Each rule is checked against `docs/specs/catalog.schema.json` (`$defs/benefit_rule`) in its snapshot shape.
- Each card programme is checked against `$defs/card_programme` in its snapshot shape, with citations and dates. A product network may carry `network_citations`.
- A card product fact is only the full `fees` object; partial fee facts are rejected.
- Cross-reference rules 3 to 7 and 9 of `catalog-schema.md` are checked: series consistency and non-overlap, one quota series per type, no `statement_cycle` on debit cards, no category both eligible and excluded, `upi_capable` only on RuPay credit, and card programme series.
- The tier is derived from the source type.
- A `verified` fact must cite a tier 1 to 3 source that was fetched (`url_status: ok`).

Every quote in the seed was checked against the text of the document it cites, downloaded on 2026-12-23. Tier 4 (`community`) sources are the co-brand partners' own sites (ixigo, Uni). They are registered as change signals only.

**Loading.** The SQL files sit at the top level of `db/seeds` (`0100`–`0140`, including `0101` and `0102`), so the API's migration runner applies them as `seed:<name>` before the lounge (`0200`, `0210`), SMS (`0300`) and issuer-registry (`0310`, `0311`) seeds, which depend on them. `0311` switches off the sources `catalog_seed.json` records as `blocked`. `python3 db/seeds/build.py` regenerates every seed file, these included.
