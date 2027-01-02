# scraper

The nightly CardMaxxing catalog pipeline. It fetches issuer and network documents, discovers the cards each issuer lists on its own site, extracts cited facts through OpenRouter, reconciles them by source tier, publishes them, merges lounge lists, builds a catalog snapshot, and assembles and signs the data pack phones download. The contract is [docs/specs/server-interfaces.md](../docs/specs/server-interfaces.md) section 4.

Python 3.15, managed with [uv](https://docs.astral.sh/uv/). The Go API owns database migrations; the scraper refuses to run until `0009_pack`, `0010_stepped_fetch`, `0011_reset_confirmed_cards`, `0012_header_list`, `0013_lounge_lists` and `0014_same_lounge` are recorded in `schema_migrations`.

Fetch stores every raw document, PDF or HTML, exactly as served under the sha256 of its bytes, so citations always point at exact bytes. For HTML it also records the sha256 of the page's normalised main text in `sources.last_text_sha256` (migration `0002`); that hash alone decides whether the page counts as `new`, so navigation or timestamp noise does not trigger re-extraction. Noisy-but-unchanged bytes are still stored and recorded in `source_fetches`, while `sources.last_sha256` keeps naming the document the current facts came from. Tier 4 (community) pages are never stored: a stub holding the URL and the text hash stands in for them.

Fetch is polite and bounded (server-interfaces.md 4.4):

- `robots.txt` is fetched once per host and night, and a longer `Crawl-delay` in it is honoured. Its rules are not enforced (`FETCH_OBEY_ROBOTS=false`, the default; the owner's decision, decisions.md D100): every source is requested whatever robots.txt says or when it cannot be read, `stats.fetch.robots_ignored` counts the requests it forbids, and a source an earlier night set `disallowed` is switched on again. With `FETCH_OBEY_ROBOTS=true` it is obeyed for our user agent and `*`: a disallowed URL is not requested and its source becomes inactive with `fetch_state = 'disallowed'`; a robots.txt that cannot be fetched holds that host back for the night; a 404 means allowed.
- Budgets: `FETCH_HOST_DELAY_S` between two requests to one host, at most `FETCH_MAX_PER_HOST` requests to a host and `FETCH_MAX_REQUESTS` in all per night, and at most `FETCH_MAX_STORE_MB` of new documents. What does not fit stays due; banks' listing pages are taken first and pages known only from a sitemap last; within each group sources go by `priority`, then fewest failures, then oldest first, with every fourth place for the one due longest. At `DATABASE_MAX_MB` fetch and discover do nothing and the run is `partial`.
- A 403, 429, time-out or connection error is not retried. After 3 failed nights in a row, whatever the failure, the source waits 7 days; after 6 it is `blocked` and inactive until the owner turns it on again (deploy/README.md). One user agent.
- A redirect is followed only on the source's own host or the issuer's `domains`, never to a private address or an unusual port. A page may be 5 MB and a PDF 20 MB.
- A page with under 200 characters of text is a script shell: `fetch_state = 'needs_render'`, never sent to the model.
- HTML whose normalised text did not change is not stored again; PDFs are unchanged only when their bytes are.

## Stepped fetch

With `SCRAPINGBEE_API_KEY`, a bank's page our own request does not bring is asked for through ScrapingBee, first without JavaScript (1 credit), then with it (5), then, if it is still refused, through the premium proxy without (10) and with JavaScript (25), and only then recorded as not fetched (`fetch/scrapingbee.py`; server-interfaces.md 4.4, "Stepped fetch"; decisions.md D110, D112, P64, P77). Without a key nothing changes.

- A 404 or 410 never goes further. A script shell goes straight to the JavaScript step. A PDF never does.
- No cap on credits unless `SCRAPINGBEE_MAX_CREDITS` is set. When the account has none left, the rest of the run goes on without it.
- A new page climbs in order. The step that read it is saved: from then on the free request, then that step, with the cheaper paid ones tried again every 84 days (every third paid night). Two pages of a site that agree save it for the site's new pages.
- Premium comes only after the cheaper steps failed, and never for a page that is only a script shell. `SCRAPINGBEE_PREMIUM=false` turns it off. Premium credits that brought nothing: rest until the next month's paid night, `blocked` after the third time.
- `SCRAPINGBEE_MONTHDAY=1` keeps the paid steps to one night a month (a day 1 to 28). On the others a page that needs one waits (`waits_paid`), which is no failure. `scraper fetch --paid` and `scraper run --paid` have them on any night; so has `--retry-failed`.
- A page read this way is fetched at most once a week and, on the paid night's schedule, once a month, with the free direct request first and then the step that last worked.
- Tests use a fake account (`tests/fetch/test_stepped_fetch.py`). Never point a test at the real one: it spends credits.
- `uv run scraper fetch --retry-failed` asks once, now, for every page that is `blocked`, `needs_render`, failing or waiting for a paid night. `--issuer ID` narrows it to one bank (repeatable), `--dry-run` only lists them. Run it after installing a key.

## Sitemaps

At the end of fetch each bank's sitemap is walked, about once a week and without a model (`fetch/sitemaps.py`; server-interfaces.md 4.4, "Sitemaps"; decisions.md P47).

- It uses the stage's own fetcher, so every politeness rule above holds, and `SITEMAP_MAX_REQUESTS` requests kept back for it (`0` turns it off). A walk that fails is tried again after two weeks and costs no source anything.
- Path rules that name no bank (`core/cardpaths.py`) keep the pages that look like one card's own. What one bank files differently is data: `db/seeds/issuers/sitemaps.json`.
- Kept pages become sources (`role = 'sitemap'`), read from the next night on after everything else, at most `SITEMAP_MAX_PAGES_PER_ISSUER` a bank. Extract never reads them.
- Discover reads each once (`discover/pagename.py`): the name is the part of the page's heading that says what its address says, quoted. The page is tied to the card it belongs to, proposes a candidate, or is set aside.

## Discover

`scraper/discover` reads each issuer's listing pages (`sources.role = 'index'`, from the issuer registry seed) and proposes the cards they name. Nobody types a card, and the code holds no list of banks or cards.

- An unchanged page costs no model call (`sources.discovered_text_sha256`).
- The model returns names, kinds and quotes only. Code drops an item whose quote or name is not literally on the page, and a network whose own quote is not on the page, does not name it, or does not stand in or under the card's own line (the card is then kept without it); a product link must be one of the page's own anchors on the issuer's `domains`.
- Code decides whether an item is a card the issuer already has (same link, or same name or alias after folding). Only a clean miss mints an id, `<issuer>-<name>-<credit|debit>`, as a `candidate` row with a staged `identity` fact. A near match is minted too, flagged `possible_duplicate_product`.
- The owner can confirm a card only once a page or document of its own has been read (P63), so everything in the next point is done for candidates too. Their pages are fetched after everything else, then their documents, and only while the database has room (three quarters and half of `DATABASE_MAX_MB`); at most 5 a bank and night go to ScrapingBee; extract reads them after the card is listed.
- Candidates reach a snapshot only after the owner confirms them on the review page (`/discovered`) and publish lists them.
- Without a model: a card's own page becomes a source, links on it to terms, fees and benefits become sources (at most `DISCOVER_MAX_SOURCES_PER_PRODUCT` a card, never a URL that is already a source), and the networks that stored listing pages and cards' own pages state in a line about the card are read (`networks.py`). On the card's own page these also count (P79): the network inside the card's name, the page address's words when the page prints them, a "Card Platform" or "Card Type" row, and a few fixed sentences. Adverts, tiles of other cards, menu lines, network offers, UPI companion cards and image `alt` text do not. A candidate's network whose recorded line no longer counts is taken back (`networks_cleared`), never one the owner set.
- The terms, fees and benefits documents linked from a card's own page are read for its network too (P85, `document_networks`), after the pages and for fewer forms: the card's full name with the network in or right after it, its table row, "<card> is issued on the N network", and, in a paper about this card alone, "this card is issued on …" and a row "Card network: N". Lounge and offer papers state nothing. When the document no longer states the network, it is taken back unless the owner set it.
- One row per card and network (P45): a candidate with no network takes the first one stated, each further one becomes a candidate `<id>-<network>`. A network the card, or the same name with a network in it, already has is never proposed again, so a second run changes nothing. It runs on stored pages every night, so it also covers cards found earlier.
- `DISCOVER_MAX_CALLS`, `LLM_MAX_COST_USD` and its share of the run's time bound it; what is left is read on a later night and the run is `partial`. A page that fails goes behind the others, and after 3 failures in a row waits 7 days. A model failure never fails the run from here.

## What counts as a benefit

A benefit rule must say what the cardholder gets: a rate, a number of uses, or a named reward or waiver. `not_a_benefit` in `scraper/reconcile/benefits.py` decides, without a model (catalog-schema.md 3, "What a rule must give").

- Extract refuses a rule that is only an exclusion ("No reward points on rent"), names no reward, or states no rate: counted in `stats.extract.invalid`, logged as `extract.invalid_fact`.
- Extract holds what code cannot settle exactly (an airport, a card or a list it does not know, a condition no key can state) with the printed words, for the owner: `stats.extract.held`, logged as `extract.held`; the reasons are in server-interfaces.md 4.4. New lounge lists count in `new_lounge_lists`.
- The snapshot leaves out the ones already published: counted in `stats.snapshot.not_benefits`, logged as `snapshot.not_a_benefit`, removed in the changelog as a `correction`. The card itself stays.
- `same_benefit`, next to it, finds one benefit under two series; publish withdraws the certain ones (server-interfaces.md 4.4).

## Layout

| Path | What |
|---|---|
| `scraper/core/config.py` | `Settings`, `load_settings` (environment variables) |
| `scraper/core/db.py` | `connect`, `require_schema`, `transaction`, typed `fetch_all` / `fetch_one` / `select_rows` |
| `scraper/core/models.py` | Pipeline types (`Run`, `ChangedDocument`, stage results) and one `*Row` dataclass per table |
| `scraper/core/runs.py` | `start_run`, `finish_run`, `night_of` (Asia/Kolkata) |
| `scraper/core/deadline.py`, `order.py` | How the stages share the run's time; the work order's share for what waited longest |
| `scraper/core/llm.py` | `LLMClient` protocol, `OpenRouterClient` (JSON-schema structured output, retries) |
| `scraper/core/fakes.py` | `FakeLLMClient` for tests |
| `scraper/core/keys.py` | Ed25519 key loading and generation |
| `scraper/core/log.py` | JSON logging to stderr |
| `scraper/core/cli.py` | The `scraper` command |
| `scraper/fetch`, `discover`, `extract`, `reconcile`, `publish`, `lounges`, `headers` | The stages |
| `scraper/headers/lists.py`, `entity_rules.json` | Reading the operators' list of SMS headers and what is derived from it; shared with `tools/sender-headers/gen.py`, so standard library only and nothing newer than Python 3.9 |
| `scraper/headers/parts.py` | Which two sender parts are in force: tonight's, or the committed ones (`parts_in_force`) |
| `scraper/pack` | The data pack ([docs/specs/data-pack.md](../docs/specs/data-pack.md)): canonical JSON, checks of its parts, manifest, signature, the bundle in `data/pack/`. `assemble.py` is the last stage: newest snapshot, templates and the files of `PACK_DIR` become one signed pack. `released/` is the snapshot of what the app reads, taken again with every change of a format until a release has users (D117); `compat.py` checks every pack against it |
| `scraper/fx` | Daily exchange rates to the rupee for the pack part `fx_rates` (data-pack.md 15): one request a night to the European Central Bank; no rates that night fails nothing (`fx.fetch_failed` in the log, and on the review page's Runs). `pack/fx_rates.py` has the part's rules |
| `scraper/extract/stated.py` | Whether a rule's numbers, kind and names are printed where it says |
| `scraper/extract/reading.py` | Whether a count, period and spend condition are the rule's own, and what the document says that the rule leaves out |
| `scraper/extract/lounge_lists.py` | Lounge lists, their rooms and card links: from printed words to the rows they mean |
| `scraper/extract/mcc.py` | Merchant category codes: reads `data/pack/mcc.json` (`PACK_DIR`), checks codes against quotes, maps them to spend categories (data-pack.md 9) |
| `scraper/core/codes.py` | Where a merchant code stands in a quote (not an amount or a phone number), and the cuts of a long quote that show every code |

## The header list (D111)

`headers` looks at the access providers' list of SMS headers every night: one HEAD request, a download (76 MB, deleted once read) only when its size is new or a week has passed under new names, and new pack parts only when their content changed. No model. Off unless `HEADER_LIST_REFRESH=true`, which Compose sets. A refused list or a site that is down never fails the night; the reason is in `stats.headers` and on `/runs`. Rules: server-interfaces.md 4.4, headers.

- **"no header any more for <bank>"**: the bank's registered name changed. Correct `db/seeds/senders/aliases.json` ([its README](../db/seeds/senders/README.md)) and deploy.
- **Any other reason, and the list is right**: `scraper headers --accept`, then `scraper pack` (or wait for the night). It is the measure from then on. A file that is broken or has another layout cannot be accepted: that needs a change of `lists.py`.

## Commands

```sh
uv sync
uv run scraper run                # all stages for tonight (alias: nightly)
uv run scraper fetch              # one stage: fetch | discover | extract | reconcile | publish | lounges | headers | snapshot
uv run scraper fetch --retry-failed --dry-run   # pages whose last fetch failed; drop --dry-run to ask for them now
uv run scraper requeue --source 12 --source 31 --dry-run   # which documents; drop --dry-run to do it
uv run scraper pack               # a new data pack now, if anything changed (no run record)
uv run scraper rollback --to 3 --reason "bad card rules"   # then packs
uv run scraper keygen --key-id prod-2027-01
uv run scraper pack-bundle --check   # the data pack the app ships (../data/README.md); drop --check to rewrite its manifest
uv run scraper fx-rates           # bring ../data/pack/fx_rates.json up to date (then pack-bundle)
uv run python -m scraper --help   # same CLI
```

`run` does fetch, discover, extract, reconcile, publish, lounges, headers, snapshot, pack, in that order, inside one `pipeline_runs` row for the night. It stops at the first failing stage and records the run as failed. Fetch, discover and extract share `RUN_TIME_LIMIT_S` (`scraper/core/deadline.py`) and stop 30 minutes before it, so the later stages always have time. When discover or extract gets through only some of its work, the later stages still run and the run is recorded as `partial`. `LLM_MAX_COST_USD` is one cap over discover and extract: extract is told what discover spent tonight, also when the two are run as single stages. A single-stage command reuses tonight's row and merges its stats in. Exit codes: 0 success, 1 a stage failed, 2 bad configuration, 3 partial.

Extract keeps its state per document in `document_extractions` (migration `0004`), so documents left over by a failed or partial run are taken up by the next one without being fetched again. A document that failed 3 times is left alone until its content changes. `scraper requeue --source ID` makes a source's current document pending again, whether it failed or succeeded; the next `run` or `extract` then pays for that document only (one model call per 24,000 characters or so). Nothing is ever requeued automatically. A listing page (`role = 'index'`) is discover's and cannot be requeued. A card's own page and documents wait, without using an attempt, until the card is `listed`; they are extracted on the first run after that. On the VM, from `/opt/cardmaxxing`: `docker compose --profile jobs run --rm scraper requeue --source ID --dry-run`.

`sources.id` differs between databases, so look it up. The sources with the most quotes that failed the citation check:

```sql
SELECT s.id, s.url, count(*) FROM extracted_facts f JOIN sources s ON s.id = f.source_id
 WHERE f.status = 'conflict' AND NOT f.citation_verified GROUP BY s.id ORDER BY count(*) DESC;
```

The rules are in server-interfaces.md 4.4.

## Environment

| Variable | Needed for | Default |
|---|---|---|
| `DATABASE_URL` | everything except `keygen`, `pack-bundle`, `pack-refresh` and `fx-rates` | |
| `OPENROUTER_API_KEY` | `run`, `discover`, `extract` | |
| `OPENROUTER_BASE_URL` | | `https://openrouter.ai/api/v1` |
| `OPENROUTER_MODEL` | | `openai/gpt-6-luna` |
| `SNAPSHOT_SIGNING_KEY` | `run`, `pack`, `rollback` | base64 of the 32-byte Ed25519 seed |
| `SNAPSHOT_KEY_ID` | `run`, `pack`, `rollback` | |
| `PACK_DIR` | `run`, `extract`, `pack`, `rollback`: the committed parts of the data pack | `data/pack` of this repository, from any working directory; the image sets its own |
| `FX_RATES_URL` | `run`: the exchange rates, in the ECB's XML form | the ECB's last 90 days |
| `SCRAPER_USER_AGENT` | | `cardmaxxing-scraper/1.0` |
| `SCRAPER_ENABLE_PLAYWRIGHT` | `1` renders HTML through Playwright, if installed | off |
| `FETCH_MAX_REQUESTS` | HTTP requests a night, robots.txt included | `800` |
| `FETCH_MAX_PER_HOST` | HTTP requests a night to one host | `60` |
| `FETCH_HOST_DELAY_S` | seconds between two requests to one host | `5` |
| `FETCH_OBEY_ROBOTS` | `true` enforces the sites' robots.txt rules; `false` requests every source regardless (D100) | `false` |
| `FETCH_MAX_STORE_MB` | MB of new documents stored a night, counted before compression | `100` |
| `SCRAPINGBEE_API_KEY` (or `_FILE`) | the paid fetch steps | none: they are skipped |
| `SCRAPINGBEE_BASE_URL` | | `https://app.scrapingbee.com/api/v1` |
| `SCRAPINGBEE_MAX_CREDITS` | credits a night at most; `0` is no cap | `0` |
| `SCRAPINGBEE_PREMIUM` | the premium proxy steps | `true` |
| `SCRAPINGBEE_MONTHDAY` | the one night of the month with paid steps, 1 to 28 | none: every night |
| `DATABASE_MAX_MB` | database size at which fetch and discover add nothing more | `800` |
| `DISCOVER_MAX_CALLS` | model calls a night for listing pages | `30` |
| `DISCOVER_MAX_SOURCES_PER_PRODUCT` | sources discover may add for one card | `6` |
| `SITEMAP_MAX_REQUESTS` | requests a night for banks' sitemaps, out of `FETCH_MAX_REQUESTS`; `0` for none, else 20 or more | `80` |
| `SITEMAP_MAX_PAGES_PER_ISSUER` | pages known only from one bank's sitemap, asked for a night | `8` |
| `SITEMAP_MAX_PAGES` | the same over all banks | `80` |
| `EXTRACT_MAX_CALLS` | model calls a night for extract | `150` |
| `LLM_MAX_COST_USD` | model cost a night, discover and extract together | `2.00` |
| `RUN_TIME_LIMIT_S` | seconds a run may take; `0` for no limit. `nightly.sh` sets it from `NIGHTLY_TIMEOUT` | `10800` |
| `LOG_LEVEL` | | `info` |

## Tests and lint

```sh
uv run ruff check
uv run ruff format --check
uv run pytest tests/core          # or tests/<area>, or everything
```

Database tests use the `pg_conn`, `pg_url` and `settings` fixtures from `tests/conftest.py`. Each test gets a fresh database cloned from a template that has `db/migrations` (and `db/seeds`, if present) applied the way the Go API applies them. The server is a throwaway `postgres:19` Docker container, removed when the session ends. To use an existing server instead (for example a CI service container), set `SCRAPER_TEST_DATABASE_URL` to a URL that may create databases. Without Docker or that variable, database tests are skipped.

Tests never call OpenRouter or any other paid API: use `FakeLLMClient`, or give `OpenRouterClient` an `httpx.Client` built on `httpx.MockTransport`. Every SMS, card number and name in tests is synthetic.
