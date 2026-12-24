# scraper

The nightly CardMaxxing catalog pipeline. It fetches issuer and network documents, extracts cited facts through OpenRouter, reconciles them by source tier, publishes them, merges lounge lists, and builds a signed catalog snapshot. The contract is [docs/specs/server-interfaces.md](../docs/specs/server-interfaces.md) section 4.

Python 3.15, managed with [uv](https://docs.astral.sh/uv/). The Go API owns database migrations; the scraper refuses to run until `0005_duplicate_benefits_lounge_zone` (and so every earlier migration) is recorded in `schema_migrations`.

Fetch stores every raw document, PDF or HTML, exactly as served under the sha256 of its bytes, so citations always point at exact bytes. For HTML it also records the sha256 of the page's normalised main text in `sources.last_text_sha256` (migration `0002`); that hash alone decides whether the page counts as `new`, so navigation or timestamp noise does not trigger re-extraction. Noisy-but-unchanged bytes are still stored and recorded in `source_fetches`, while `sources.last_sha256` keeps naming the document the current facts came from. Tier 4 (community) pages are never stored: a stub holding the URL and the text hash stands in for them.

## Layout

| Path | What |
|---|---|
| `scraper/core/config.py` | `Settings`, `load_settings` (environment variables) |
| `scraper/core/db.py` | `connect`, `require_schema`, `transaction`, typed `fetch_all` / `fetch_one` / `select_rows` |
| `scraper/core/models.py` | Pipeline types (`Run`, `ChangedDocument`, stage results) and one `*Row` dataclass per table |
| `scraper/core/runs.py` | `start_run`, `finish_run`, `night_of` (Asia/Kolkata) |
| `scraper/core/llm.py` | `LLMClient` protocol, `OpenRouterClient` (JSON-schema structured output, retries) |
| `scraper/core/fakes.py` | `FakeLLMClient` for tests |
| `scraper/core/keys.py` | Ed25519 key loading and generation |
| `scraper/core/log.py` | JSON logging to stderr |
| `scraper/core/cli.py` | The `scraper` command |
| `scraper/fetch`, `extract`, `reconcile`, `publish`, `lounges` | The stages |

## Commands

```sh
uv sync
uv run scraper run                # all stages for tonight (alias: nightly)
uv run scraper fetch              # one stage: fetch | extract | reconcile | publish | lounges | snapshot
uv run scraper requeue --source 12 --source 31 --dry-run   # which documents; drop --dry-run to do it
uv run scraper rollback --to 3 --reason "bad lounge list"
uv run scraper keygen --key-id prod-2027-01
uv run python -m scraper --help   # same CLI
```

`run` does fetch, extract, reconcile, publish, lounges, snapshot, in that order, inside one `pipeline_runs` row for the night. It stops at the first failing stage and records the run as failed. When extract gets through only some of its documents, the later stages still run and the run is recorded as `partial`. A single-stage command reuses tonight's row and merges its stats in. Exit codes: 0 success, 1 a stage failed, 2 bad configuration, 3 partial.

Extract keeps its state per document in `document_extractions` (migration `0004`), so documents left over by a failed or partial run are taken up by the next one without being fetched again. A document that failed 3 times is left alone until its content changes. `scraper requeue --source ID` makes a source's current document pending again, whether it failed or succeeded; the next `run` or `extract` then pays for that document only (one model call per 24,000 characters or so). Nothing is ever requeued automatically. On the VM, from `/opt/cardmaxxing`: `docker compose --profile jobs run --rm scraper requeue --source ID --dry-run`.

`sources.id` differs between databases, so look it up. The sources with the most quotes that failed the citation check:

```sql
SELECT s.id, s.url, count(*) FROM extracted_facts f JOIN sources s ON s.id = f.source_id
 WHERE f.status = 'conflict' AND NOT f.citation_verified GROUP BY s.id ORDER BY count(*) DESC;
```

The rules are in server-interfaces.md 4.4.

## Environment

| Variable | Needed for | Default |
|---|---|---|
| `DATABASE_URL` | everything except `keygen` | |
| `OPENROUTER_API_KEY` | `run`, `extract` | |
| `OPENROUTER_BASE_URL` | | `https://openrouter.ai/api/v1` |
| `OPENROUTER_MODEL` | | `openai/gpt-6-luna` |
| `SNAPSHOT_SIGNING_KEY` | `run`, `snapshot`, `rollback` | base64 of the 32-byte Ed25519 seed |
| `SNAPSHOT_KEY_ID` | `run`, `snapshot`, `rollback` | |
| `SCRAPER_USER_AGENT` | | `cardmaxxing-scraper/1.0` |
| `SCRAPER_ENABLE_PLAYWRIGHT` | `1` renders HTML through Playwright, if installed | off |
| `LOG_LEVEL` | | `info` |

## Tests and lint

```sh
uv run ruff check
uv run ruff format --check
uv run pytest tests/core          # or tests/<area>, or everything
```

Database tests use the `pg_conn`, `pg_url` and `settings` fixtures from `tests/conftest.py`. Each test gets a fresh database cloned from a template that has `db/migrations` (and `db/seeds`, if present) applied the way the Go API applies them. The server is a throwaway `postgres:19` Docker container, removed when the session ends. To use an existing server instead (for example a CI service container), set `SCRAPER_TEST_DATABASE_URL` to a URL that may create databases. Without Docker or that variable, database tests are skipped.

Tests never call OpenRouter or any other paid API: use `FakeLLMClient`, or give `OpenRouterClient` an `httpx.Client` built on `httpx.MockTransport`. Every SMS, card number and name in tests is synthetic.
