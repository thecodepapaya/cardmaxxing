# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Status

As of 2026-12-25. History is in [handoff.md](handoff.md); decisions in [docs/notes/decisions.md](docs/notes/decisions.md).

**Built:** Go API, Python scraper, Postgres migrations and seeds, Android app, Compose deploy, CI/CD and app release workflows, contract checker, end-to-end harness. Since 2026-12-24: "any bank, any card" on the phone and the server (P34 to P41, D100) and the foreground SMS import (D99, P33). The repo is public at github.com/thecodepapaya/cardmaxxing, with linear history on `main`.

**In production:** the VM (`/opt/cardmaxxing`) runs `main` through the auto-deploy timer, healthy, and the API is public at https://cardmaxxing.thecodepapaya.dev through its Nginx Proxy Manager proxy host. Migrations 0006 and 0007 and seeds 0310 to 0313 are applied; seed 0314 (P46) deploys with its commit. The nightly and deploy timers are on, the real OpenRouter key is installed, and `NIGHTLY_TIMEOUT=5h` sits inside the nightly unit's 6h30min.

**App releases:** `v0.1.0` to `v0.1.6` (`versionCode` 7) are published as beta pre-releases by `app-release.yml`.

**Data pack (D105 to D107):** one signed set of everything the phone downloads, built on the server and in the app: [docs/specs/data-pack.md](docs/specs/data-pack.md), [data/README.md](data/README.md). The app ships `data/pack/` and replaces it daily with a newer pack from `GET /v1/pack/*`. No app release is protected yet (D117): a format may change in place, and `scraper/scraper/pack/released/`, the snapshot of what the app reads, is taken again in the same commit; the writer refuses to sign a pack that fails it (P87). The bundle is production's pack of 2027-01-01; a release build fails when a bundled part is not in `data/production-pack.json`, so `make pack-refresh` comes before each release. **Now:** `parse_rules` has new lists (P101) that no signed pack has, so the next release needs a deploy first, then `make pack-refresh`; only release builds fail until then.

**Lounges (D108, P70):** every reviewed lounge, its place and the lists (programmes) that name it are the ninth pack part, `lounges`, made by `scraper/scraper/pack/lounges.py` from the lounge tables; only rows the owner confirmed or a published fact backs are in it (D70). The catalog keeps the links from a card's rule to a list, with `zones` and `except`. Extract reads all 22 kinds of benefit (golf, concierge, insurance…), lounge lists, their rooms and card links (P82): the model copies words, and code settles the list, the airport, the card and the rule (`extract/lounge_lists.py`) and checks that every number is printed (`extract/stated.py`) and is the rule's own, with its period and spend condition (`extract/reading.py`); what is not exact is held for the owner. A new list is a `candidate` until the owner answers it on `/lounges` (P86): a yes to it is no yes to its lounges and cards, and "same list as" and "same lounge as" stick through `same_as` (migration `0014`), which extract and the lounges stage follow. The app counts and shows all 22 kinds (`core-benefits`; which rooms a card opens is decided only in `CardLounges`). What is still to build: [docs/specs/lounges-and-benefits.md](docs/specs/lounges-and-benefits.md) section 11.

**Parse rules (P97):** the eleventh pack part, `parse_rules`, has the words by which the phone reads a message no template matches (`data/pack/parse_rules.json`; data-pack.md section 17). Entries are literal words, never patterns; shapes, order and who may be read are code in `core-parsing`. `rules/ParseRules.kt` names the lists (`WordList`), the words the app has whatever the pack says (`core`: a pack adds to them, never takes away) and those no pack may touch (`FixedWords`); `Wording` is the reader compiled over one pack, and whoever reads a message takes it from `CurrentPack`.

**Kind of account (P101):** an account is captioned "PPF", "Sukanya Samriddhi", "Recurring deposit" or "Fixed deposit" when its own bank's message prints the words right at its ending, or says with no ending that money went into an account of that kind and the bank reported the amount as received on that one account within 5 minutes (`AccountKindWords`, `AccountKinds`; words in four `*_accounts` lists of `parse_rules`). `DerivedViewsRefresher` works it out from the stored messages at every refresh into `Instrument.accountKind`; display only, nothing may compute with it.

**Wallets (P95):** the tenth pack part, `wallets`, lists prepaid wallets (Amazon Pay balance, Swiggy Money, Zomato Money), whose messages print no masked ending, by header and the words that name them (`data/pack/wallets.json`; `WalletDirectory` in `core-model`; data-pack.md section 16). The phone reads their messages by it (phone-data-model.md 8.5, "Wallets").

**Merchant category codes (D106, D107, D109):** extract keeps the codes a card's terms print and maps them to spend categories with `data/pack/mcc.json` (`scraper/extract/mcc.py`, no model), and a card can say what it earns nothing on (`not_earned`); the card's screen shows both. Without the table extract fails.

**Last verified, 2026-12-25 (app: 2027-01-02; SMS fixtures: 2026-12-27):**

- App: 3,690 unit tests (0 failed, 2 skipped: one applies only to a `PRODUCTION` build, `PrivateInboxTest` only with an SMS backup of your own), lint 0 errors and 13 warnings, 972 screenshots.
- Server side: scraper 3,775 tests (2026-12-27), end-to-end 65 of 65, contract checker 840 with a database (809 without, 2026-12-27), Compose smoke 127, deploy smoke 99.
- Generic SMS fixture matrix: 1,234 cases (`python3 tools/sms-fixture-gen/gen.py --check`).

**Not verified:** anything on a physical phone; the 12 instrumented emulator tests (not re-run since the UI rewrite); TalkBack and haptics; templates and the structural extractor against any real inbox but the owner's.

**Waits on the owner:**

- The review page needs no hostname of its own (D103): with `REVIEW_PUBLIC_PATH=/review` in the VM's `deploy/.env` it is at https://cardmaxxing.thecodepapaya.dev/review/ (user `owner`, password in `deploy/secrets/review_password`). Confirm discovered banks and cards on `/discovered` and senders on `/senders` there; until then nothing new reaches "Add a card".
- Back up the release key (`app/keystore/`, `app/key.properties`); GitHub secrets cannot be read back.
- Confirm P34 to P48, P63, P66, P67, P77, P86 and P88 to P101 (built, not confirmed). P63's migration `0011` puts every discovered card confirmed so far back to waiting on `/discovered`: until they are confirmed again they are not in the snapshot.
- 18 of the 97 issuer-registry listing pages (9 banks) refuse the scraper. All 97 are active since seed `0314` (not deployed yet), but these give no card, and most go `blocked` and inactive after 6 failed nights (about 3 weeks), unless the ScrapingBee key is installed on the VM and `scraper fetch --retry-failed` run once (D110; deploy/README.md "ScrapingBee"; P46; list: [db/seeds/GAPS.md](db/seeds/GAPS.md#issuer-registry)).
- Open questions and unconfirmed proposals: decisions.md.

The UI follows [docs/specs/ui-design.md](docs/specs/ui-design.md); change the spec first. The launcher icon is Slant Meter (D79): vector layers in `app/app/src/main/res/drawable/ic_launcher_*.xml`, adaptive icons in `res/mipmap-anydpi/`; `ic_brand_mark.xml` is the bars alone as an asset (in the app, `BrandMark` draws the same bars from theme tokens; the slant motif is the UI signature, D84). Sources and the other concepts are in `design/icon-options/`.

## Commands

`make help` lists the top-level targets. `make build` and `make test` cover the API, scraper and app.

### Go API (`api/`)

- Go toolchain: every `go.mod` pins `toolchain go1.27.5`; raise them by hand with the `golang` images (.github/AUTOMATION.md "Dependency upkeep", also for the uv, Postgres and Python pins).
- Build: `make api-build` (writes `api/bin/server`). Run: `make api-run` (needs the env in docs/specs/server-interfaces.md section 2; secrets may come from `<NAME>_FILE`).
- Privacy policy (`GET /privacy-policy.html`, linked from Google Play): `api/internal/privacy/privacy-policy.html`; change it, and its date, with any change to what the app reads, sends or stores. Contact email: `contactEmail` in `privacy.go`.
- Lint: `cd api && go vet ./...` and `golangci-lint run` (v2; CI runs it on `api/` and both `tools/` modules).
- Test: `make api-test`, or `cd api && go test ./...`. One test: `cd api && go test ./internal/ratelimit -run TestBurstThenRefill`.
- The scrubbed-text rules are embedded from a copy: after editing `data/pack/scrub_rules.json` (the one source, for the phone too), run `uv run scraper pack-bundle` in `scraper/` and `cd api && go generate ./internal/scrubcheck` (a test and spec-check fail while the copy differs). The app's generated fixture is refreshed with `UPDATE_SCRUB_FIXTURES=1 ./gradlew --no-daemon :app:testDebugUnitTest --tests '*ScrubbedPayloadGuardRulesTest*'` (see docs/specs/scrub-check.md).
- Database tests use `TEST_DATABASE_URL` (a superuser URL; each test makes its own database). Without it they start a `postgres:19` container through Docker, and without Docker they skip. `REQUIRE_DB=1` (or `CI`) makes the `pack` and `templates` packages fail instead of skipping.

### Python scraper (`scraper/`)

- Build: `make scraper-build` (`uv sync`). Run one nightly pipeline: `make scraper-run` (needs `DATABASE_URL`, `OPENROUTER_API_KEY`, `SNAPSHOT_SIGNING_KEY`, `SNAPSHOT_KEY_ID`).
- Stage order: fetch → discover → extract → reconcile → publish → lounges → headers → snapshot → pack. Each is also a subcommand (`uv run scraper discover`); `discover` and `extract` need the OpenRouter key.
- Nightly budgets are settings (server-interfaces.md section 2): `FETCH_MAX_REQUESTS`, `FETCH_MAX_PER_HOST`, `FETCH_HOST_DELAY_S`, `FETCH_MAX_STORE_MB`, `DATABASE_MAX_MB`, `DISCOVER_MAX_CALLS`, `DISCOVER_MAX_SOURCES_PER_PRODUCT`, `SITEMAP_MAX_REQUESTS`, `SITEMAP_MAX_PAGES_PER_ISSUER`, `SITEMAP_MAX_PAGES`, `EXTRACT_MAX_CALLS`, `LLM_MAX_COST_USD` (one cap over discover and extract), `RUN_TIME_LIMIT_S` (`nightly.sh` sets it from `NIGHTLY_TIMEOUT`). A run that leaves work over is `partial` and exits 3.
- The `headers` stage (D111, no model) looks at the operators' SMS header list every night: `HEADER_LIST_REFRESH` (`false` in code, `true` in Compose), `HEADER_LIST_URL`, `HEADER_LIST_TOLERANCE_PCT`. It is downloaded (76 MB) when its size is new, else at most weekly. A refused or unreachable list keeps the old parts and never fails or marks the night; `scraper headers --accept` takes a refused one; the result is in `stats.headers` and on `/runs`. The list is never kept. `scraper/scraper/headers/lists.py` is shared with `tools/sender-headers/gen.py`: standard library only, no syntax newer than Python 3.9.
- `FETCH_OBEY_ROBOTS` is `false` by default (D100): `robots.txt` rules are not enforced, only its `Crawl-delay`; `true` restores them.
- Merchant codes: edit `data/pack/mcc.json` by hand (sources and rules: [data/README.md](data/README.md)), then `uv run scraper pack-bundle`.
- A bank's new wording: add the word to its list in `data/pack/parse_rules.json`, with an invented message in the parser's tests, then `uv run scraper pack-bundle` (steps, and when the app has to change instead: [data/README.md](data/README.md#parse-rules-packparse_rulesjson)). A new list goes in `WordList`, both copies of `manifest.schema.json`, `released/` and data-pack.md section 17 together.
- Wallets: edit `data/pack/wallets.json` by hand (what an entry needs: [data/README.md](data/README.md#wallets-packwalletsjson)), then `uv run scraper pack-bundle`.
- Lint: `cd scraper && uv run ruff check . && uv run ruff format --check .`
- Fetch does not enforce sites' `robots.txt` rules (owner's decision D100; `FETCH_OBEY_ROBOTS=false` is the default, `true` restores obeying). It still reads `robots.txt` for the Crawl-delay, and budgets, host delay and back-off are unchanged.
- Stepped fetch (D110, D112, P64, P77): a bank's page that refuses us is asked for through ScrapingBee, 1 credit, then 5 with JavaScript, then the premium proxy, 10 and 25 (`SCRAPINGBEE_PREMIUM=false` turns it off) (`fetch/scrapingbee.py`). Credits are spent on one night a month (D119), `SCRAPINGBEE_MONTHDAY` (1 to 28; Compose: `1`; unset: every night); on the others such a page waits (`waits_paid`), which is no failure. The first night after a missed one takes its place. `--paid` on `fetch` or `run` spends on any day. Only with `SCRAPINGBEE_API_KEY(_FILE)`; `SCRAPINGBEE_MAX_CREDITS` caps a date's credits (Compose: 300; unset: no cap). Premium credits that brought nothing: rest until the next month's paid night, `blocked` after three. `uv run scraper fetch --retry-failed [--issuer ID ...] [--dry-run]` asks once, paid steps included, for every blocked, script-only, failing or waiting page. Tests never call the real service.
- The bundled data pack: `uv run scraper pack-bundle` rewrites `data/pack/manifest.json` after any change in `data/pack/`, `--check` proves it is current, `make pack-refresh KEYS='keyId=base64'` (`pack-refresh --api URL --keys SPEC`) takes the parts the server makes (catalog, exchange rates, lounges, templates and the two sender parts) from the live pack and writes `data/production-pack.json`, without which a release build fails. No database, no key ([data/README.md](data/README.md)). The signed test pack is written by `uv run python tests/pack/make_golden.py`.
- Exchange rates (pack part `fx_rates`, D113): `scraper run` asks the ECB once (`FX_RATES_URL`) before its pack stage; `uv run scraper fx-rates [--history]` brings `data/pack/fx_rates.json` up to date, then `pack-bundle`. Tests and the local stacks never call the real site.
- `PACK_DIR` is the directory with the pack's committed parts: `data/pack/` of this repo by default, `/app/data/pack` in the image. `uv run scraper pack` assembles, signs and stores a pack when something changed (needs `DATABASE_URL`, `SNAPSHOT_SIGNING_KEY`, `SNAPSHOT_KEY_ID`); it waits for no running pipeline.
- Extract chosen documents again: `uv run scraper requeue --source ID [--source ID ...] [--dry-run]` (needs only `DATABASE_URL`; the next run pays for them; scraper/README.md).
- Test: `make scraper-test`. One test: `cd scraper && uv run pytest tests/fetch/test_stage.py -k <name>`.
- Database tests start a throwaway Postgres through Docker, or use `SCRAPER_TEST_DATABASE_URL` (`EXTRACT_TEST_DATABASE_URL` for `tests/extract`).

### Android app (`app/`)

Gradle uses the tools installed on the machine (D89); the versions are an agent's choice (decisions.md P10): Android Studio's bundled JDK 25, SDK platform 37.2, build-tools 36.1.0. The Makefile and `dev/dev.sh` find them through `dev/android-env.sh`, which honours `JAVA_HOME`/`ANDROID_HOME`, checks the versions and never installs anything. Versions: `app/gradle/libs.versions.toml` (SDK), `app/gradle/gradle-daemon-jvm.properties` (JDK, written by Android Studio). Gradle's cache is `~/.gradle`. Before calling `./gradlew` by hand, from the repo root:

```sh
. dev/android-env.sh
```

- Build: `make app-build`, or `cd app && ./gradlew :app:assembleDebug`.
- Lint: `./gradlew :app:lintDebug`.
- Test: `make app-test` (`./gradlew test`, every JVM unit test). One test: `./gradlew :core-parsing:test --tests 'dev.thecodepapaya.cardmaxxing.core.parsing.detect.SenderKeysTest'`; app module: `./gradlew :app:testDebugUnitTest --tests '<class>'`.
- Screenshots: `./gradlew :app:recordRoborazziDebug` (PNGs in `app/app/build/outputs/roborazzi/`; a blank image fails the test). Test classes extend `ScreenshotTest`, see docs/specs/ui-design.md section 10.
- GitHub release: a `v*` tag runs `.github/workflows/app-release.yml`: per-ABI APKs (`cardmaxxing-<versionName>-<abi>.apk`), a universal APK, the AAB (its own Gradle run) and `SHA256SUMS`. Raise `versionCode`, and set `versionName` to the tag without `v`, first. Secrets and variables: [.github/AUTOMATION.md](.github/AUTOMATION.md).
- Google Play (D101, D120): `.github/workflows/app-play.yml` builds nothing; it takes the AAB of the GitHub release, checks its checksum, certificate and version code, and uploads it with fastlane. After a `v*` tag push, `app-release.yml` calls it once the release is published (internal testing, when the variable `PLAY_AUTO_PUBLISH` is `true`); by hand it takes a tag (default: the newest release) and a track; `app-play-promote.yml` promotes. Play's version code is `versionCode` × 10, and `fastlane/metadata/android/en-US/changelogs/<that code>.txt` must exist (check: `bundle exec fastlane android validate_changelog`). Setup in Play Console, done once by the owner: [.github/AUTOMATION.md](.github/AUTOMATION.md#google-play).
- Play store listing (icon, feature graphic, 8 phone screenshots, title and descriptions): `fastlane/metadata/android/en-US/`, uploaded only by `app-play-listing.yml`, run by hand (`dry_run` saves nothing), never by a release; it overwrites the en-US listing in Play Console. Check: `bundle exec fastlane android validate_listing`; rebuild the images with `design/store/build.py`.
- Release: `./gradlew :app:assembleRelease -PccApiBaseUrl=https://... -PccAppToken=... -PccCatalogKeys='<keyId>=<base64 public key>'`. `ccCatalogKeys` (env fallback `CC_CATALOG_KEYS`) is required: a release without a real key, or with the test key, fails. So does one whose bundled data pack is not the one production signed (`checkReleasePack`, `data/production-pack.json`; [app/README.md](app/README.md#checkreleasepack)), one without an https, non-local `ccApiBaseUrl`, or whose `ccAppToken` is blank or the committed local dev token. It is signed with the key named in the gitignored `app/key.properties` (template: `app/key.properties.example`), or by `CC_KEYSTORE_FILE`, `CC_KEYSTORE_PASSWORD`, `CC_KEY_ALIAS`, `CC_KEY_PASSWORD` when that file is absent; with neither it fails (`checkReleaseSigning`), never using the debug key. Never print, commit or regenerate the keystore or its password. Details: [app/README.md](app/README.md#release-signing).
- Instrumented tests on the emulator (`./gradlew :app:connectedDebugAndroidTest`): follow [app/app/src/androidTest/README.md](app/app/src/androidTest/README.md). Any running API 37 emulator; the tests add SMS to it and uninstall the app.

### Local dev from VS Code (`dev/`, `.vscode/`)

- Start an emulator, then F5 on "Everything (API + scraper + app)", or `dev/dev.sh all`. It starts Postgres and the API in Docker, runs the scraper container once, builds and opens the app. Stop: task `dev: stop`, or `dev/dev.sh stop` (keeps the dev database). `dev/dev.sh down` also deletes it; then run `dev/dev.sh app-reset`. A dev database made before the Postgres 19 move needs that `down` once. `dev/dev.sh` with no argument lists the commands.
- Local or production API: `debugApiTarget` near the top of `app/app/build.gradle.kts`, `ApiTarget.LOCAL` (default) or `ApiTarget.PRODUCTION` (needs the three `cc*` properties). Release builds ignore it and refuse `localhost`, loopback and `10.0.2.2`. After switching: `dev/dev.sh app-reset`.
- `dev/compose.yaml` is its own Compose project (`cardmaxxing-dev`), separate from production; it uses the published test signing key, a fake model and synthetic documents, and reads nothing from `deploy/.env` or `deploy/secrets`. Its token, key and port must match the `LOCAL` values in `build.gradle.kts` (`LocalStackContractTest`).
- Details: [dev/README.md](dev/README.md) (stack and commands), [app/README.md](app/README.md#local-or-production) (the local/production switch).

### Seeds (`db/seeds/`)

- Regenerate the top-level SQL from the inputs, and the review page's example messages (`api/internal/review/template_examples.json`): `python3 db/seeds/build.py`. A new seed template needs a sample message. Check it is current: `python3 db/seeds/build.py --check`.
- Unit tests: `python3 -m unittest discover -s db/seeds/tests`.
- Load twice into a throwaway Postgres and prove the second load changes nothing: `db/seeds/verify.sh` (Docker).
- Load into a database: `DATABASE_URL=... db/seeds/load.sh` (add `--migrate` for an empty database).
- The issuer registry (`db/seeds/issuers/registry.json`, checked against the regulator's table by `build.py --check`) holds banks and their listing pages, never cards; `sitemaps.json` beside it holds what one bank's sitemap files differently (P47): [db/seeds/issuers/README.md](db/seeds/issuers/README.md).
- Senders from the operators' header list (`db/seeds/senders/`, seed `0313_header_list_senders.sql`, D102): `aliases.json` is hand-edited (issuer to the list's entity name, exact; `not_the_issuers` leaves out a header a bank holds for another company), `issuer_headers.json` is derived; the seed only inserts and never changes a row that exists. [db/seeds/senders/README.md](db/seeds/senders/README.md).
- Next free numbers: migration `0015`, seed `0317`.

### Cross-component checks

- A migration with `DROP` or `RENAME` needs a `-- destructive-ok: <why>` comment (`.github/check-migrations.sh`, run in CI).
- Contract checker: `cd tools/spec-check && go run .`. With `SPEC_CHECK_DATABASE_URL` (or `-db URL`) it also applies migrations and seeds to a scratch schema.
- Tool tests: `go test ./...` in `tools/spec-check` and `tools/fake-openrouter`.
- Generic SMS fixtures (`docs/specs/fixtures/generic/`, invented banks, never edited by hand): write with `python3 tools/sms-fixture-gen/gen.py`, check with `--check` (spec-check runs it too), test the generator with `python3 -m unittest discover -s tools/sms-fixture-gen`. The phone's conformance test is `GenericFixturesTest`.
- The operators' SMS header list (D102; the DLT register every access provider's header site links, 968,169 rows as on 2026-12-25). The list is 76 MB, names every registered business and is **never committed**: its place is the git-ignored `tools/sender-headers/source/header-list.pdf`. `python3 tools/sender-headers/gen.py` (`--download` fetches it, `--as-on DATE` for a new list) writes the data pack's `data/pack/sender_headers.bin` and `bank_senders.json` (D104) and `db/seeds/senders/issuer_headers.json`; run `uv run scraper pack-bundle` in `scraper/` after it; `--check` checks them (spec-check and CI run it; without the list it checks the files against each other). `--banks` rewrites `bank_senders.json` alone, without the list: needed when an issuer's short name in `registry.json` or a seeded sender changes. Tests: `python3 -m unittest discover -s tools/sender-headers`. Entity classes come from `scraper/scraper/headers/entity_rules.json`: word rules that name no company. Only a name with a word that says what the business is (school, hospital, jewellers, insurance) puts a header in the phone's file; a name that says nothing never does. Standard library only. The server reads the newest list itself every night (D111), and `pack-refresh` puts its two sender parts in the bundle, so `--check` compares a pack part byte for byte only while its list date is that of `issuer_headers.json`; that no issuer's header is in `sender_headers.bin` it checks always.
- End-to-end (scraper → Postgres → API, fake model, synthetic documents): `tests/e2e/run.sh` (needs Docker, Go, uv; `--keep` leaves it running).
- Compose smoke test of the production stack (NPM stand-in, test secrets, hardening, nightly lock, backup and restore), removed afterwards: `make smoke`.
- Workflows: `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:latest`; deploy scripts: the same image with `--entrypoint shellcheck ... -x -S warning deploy/scripts/*.sh .github/*.sh`.

### Production deploy (`compose.yaml`, `deploy/`)

- One target, production; no staging. A push to `main` that changes what the VM runs (api, scraper, db, data, deploy) runs CD; tests, tools and specs alone run only CI, which publishes `ghcr.io/thecodepapaya/cardmaxxing-{api,scraper,deploy}` (arm64). The VM needs no checkout (`-deploy` carries the Compose files and scripts) and pulls: with its timer on, `deploy.sh auto` runs every 5 minutes, dumps the database, checks health and rolls back to the last healthy version; a Postgres major needs the steps in deploy/README.md. `make deploy` runs it now; `make smoke-deploy` tests that path locally.
- Entry point: `compose.yaml` at the root includes `deploy/docker-compose.yml` with `deploy/.env`; plain `docker compose ...` from the root acts on production. Runbook, NPM/Cloudflare settings and checklist: [deploy/README.md](deploy/README.md).
- After the api it switched to is healthy, `deploy.sh` runs `scraper pack`; a failure is reported (`make status`) and never fails the deploy. The timer makes the pack too when none was tried for the running version. `make pack` makes one now, `make pack-refresh KEYS=...` brings the parts the server makes (catalog, templates, senders and the rest) into `data/pack/`.
- `make secrets` (files in `deploy/secrets/`), `make up` (build, start, roll back if unhealthy), `make status`, `make logs`, `make backup`, `make restore-verify`, `make rollback`, `make down`. `make compose-config` validates (needs `deploy/.env` and the secret files).
- No Caddy: TLS and ports 80/443 belong to the VM's existing Nginx Proxy Manager behind Cloudflare; the api joins NPM's Docker network (`NPM_NETWORK`) and publishes no host port.

## Architecture in the code

Design and reasons are in [docs/notes/architecture.md](docs/notes/architecture.md); diagrams in [docs/notes/system-design.md](docs/notes/system-design.md).

**Contracts come first.** [docs/specs/](docs/specs/) is binding: `server-interfaces.md`, `catalog-schema.md` and `catalog.schema.json`, `template-format.md` and `template.schema.json`, `scrub-check.md` (its rules are `data/pack/scrub_rules.json`, for the phone and the server), `phone-data-model.md`, `ui-design.md`, `data-pack.md` (D105), plus `api/openapi.yaml`, `db/migrations/` and shared fixtures in `docs/specs/fixtures/`. Change the spec first, then the code; `tools/spec-check` fails on drift.

**Components.**

- `api/`: one Go module. `cmd/server` wires feature packages in `internal/` (`pack`, `templating`, `privacy`, `review`), each with a `Register` function; `templates`, `scrubcheck`, `ratelimit` and `openrouter` are libraries; `internal/platform` holds config, the database pool, the migrations runner and HTTP helpers. Public API on `:8080`; the review page (conflicts, `/templates` with a marked example per template, `/lounges` (every lounge list with its lounges, which card opens which list, and what is missing, P83; found lists confirmed, rejected or said to be another, renames, two rooms that are one, and "Not right" on what a document gave, P86), `/discovered`, `/senders`, `/runs`, and the read-only `/banks`: every bank with its listing pages, cards, senders and counts, and under it `/banks/from-phones`, the templates written from messages phones sent in, P81) on its own listener (`127.0.0.1:8081` by default, `:8081` in Compose) and, when `REVIEW_PUBLIC_PATH` is set, under that path of the public one (`/review/` in production, D103). Off loopback HTTP Basic auth is mandatory; on the public path the password may not be one published in the repo, ten wrong ones lock a client out, and a POST must prove it comes from the page. Links in its templates start with `{{base}}`, and redirects in handlers are written without it. A decision on a card or bank can be undone until it is published, several cards of a bank are decided together (`inBulk` in `discovered.go` alone says which a bulk confirm may take), and more than 5 rows at once are asked about first (P48). `init-secrets.sh` generates the password, and `deploy.sh` refuses the old committed default. `cmd/server` also has `healthcheck` and `status` subcommands for the distroless image.
- `scraper/`: one uv project. `scraper run` runs the stages in order: `fetch`, `discover`, `extract`, `reconcile`, `publish`, `lounges`, `headers`, `snapshot` (in `scraper/publish`), `pack`. `scraper/core` holds config, db, the OpenRouter client, keys and the CLI.
- `app/`: one Gradle build. Plain JVM modules `core-model` (types, ports, JSON), `core-parsing`, `core-domain` (balances, billing cycles, UPI and cross-sender dedup, spend, which senders count on a card), `core-benefits`, `core-merchant`; the Android module `app` has packages `data`, `pack`, `sms`, `llm`, `net`, `ui`.
- `deploy/`: Compose (db on an internal network, api on NPM's network, scraper under profile `jobs`), secrets as files, hardened containers, Dockerfiles, scripts (init-secrets, deploy with rollback, nightly with lock, backup, restore, status, smoke, keygen), systemd timer. `.github/` builds images to GHCR (the VM pulls them) and publishes app releases.

**Data pack flow (D105).** The scraper turns cited facts into a snapshot (`catalog_snapshots`), then the `pack` stage puts the newest one, the templates and the files of `data/pack/` into one data pack, checks it, signs its manifest with Ed25519 (`SNAPSHOT_SIGNING_KEY`, scraper only) and stores it when anything changed. `scraper pack` does the same by hand. The API checks the signature against `SNAPSHOT_PUBLIC_KEY` and serves the bytes unchanged (`GET /v1/pack/manifest`, `/v1/pack/parts/{sha256}`).

**Data pack on the phone (D105, D107).** `CurrentPack` holds the active pack; everything downloaded comes from it (catalog, templates, merchant rules, merchant codes, bank senders, header classes, scrub rules, parse rules, wallets). The bundled one is `data/pack/`, packaged by `core-model` as resources (no copy under `app/`). The daily `DailySyncWorker` runs `PackSync`: `GET /v1/pack/manifest` (Ed25519 against the keys of `ccCatalogKeys`, at most 64 KiB), only the parts whose hash the phone lacks, size and SHA-256 of each, then every part's strict reader. `PackStore` installs it whole in one transaction or not at all; the floor is the previous pack, then the bundled one. `AppContainer.followUp` then does what the changed parts ask for (re-parse, sender directory, stored categories), worked out from stored hashes, so a killed process does it at the next start.

**Cards without typing them (P37, P39).** The server curates issuers, never cards. The issuer registry seed lists banks, their domains and listing pages; `discover` reads those pages and stages each card as a cited `identity` fact (name copied from the page, id minted by code, links only on the bank's own domains). The order is strict (P63): card found, its own page and the terms, fees and benefits documents linked from it fetched and read (no model), their links shown on its `/discovered` row, and only then can the owner confirm it, per bank; without one that was read, names the card and speaks of fees, benefits or terms it is on hold (`cardpages.go`; 409, no override). Pages of unconfirmed cards are fetched last and at most 5 a bank and night through ScrapingBee. A confirmed card is in the snapshot by name alone until extract reads its terms. A card on several networks is one product per network (P45): each network needs a literal line of the bank's page (`discover/networks.py`, also read nightly from stored pages without the model; on the card's own page also the network inside its name, a spec row and a few fixed sentences, never an advert, another card's tile, a menu line or image text; a candidate's network whose line no longer counts is taken back unless the owner set it, P79; then the terms and fees documents linked from that page, for fewer forms, P85), further ones get the id `<id>-<network>`, and with none stated the owner sets it on `/discovered`. A bank's sitemap is a second source of cards' own pages, with no model (P47): fetch walks it weekly and keeps the URLs its path rules accept (`fetch/sitemaps.py`, `core/cardpaths.py`), discover names the card from the page's own heading (`discover/pagename.py`), and `/discovered` marks such a card; it is confirmed on its own row, never by the bank's button, and one with an unsettled name not until the owner settles it. Snapshots stay schema 1; the `pack` stage checks them against the snapshot of what the app reads (`pack/released/`, P87, D117).

**SMS flow on the phone.** `SmsReceiver` and `InboxBackfillWorker` (the first import runs as a foreground job with a progress notification, D99) feed `DefaultParsePipeline` (`core-parsing`): sender admission (any bank: `StructuralAdmissionGate`, `PaymentSide`; a bank's registered header is known from the start, D104; any other new sender needs two messages, P41; never a header the operators' list registers to a non-financial business, D102; a message that names a listed wallet is read right here by `WalletMessageReader` and stored with its event or dropped, never queued or sent, P95), templates, event detector, store the raw SMS, structural extractor (`RuleStructuralExtractor`, rules with no bank names, P35), on-device LLM (ML Kit GenAI), both behind the literal-presence guard, then scrub, the shared scrubbed-text check (`scrub/ScrubRules` over the active pack's `scrub_rules`, also run by `net/ScrubbedPayloadGuard` and the API), user consent and `POST /v1/templates/generate`, testing the returned template against the original; anything left goes to the review queue. Parsed fields become events through the event factory, which uses `core-merchant` for spend categories; per card only its own bank's reports count (`CountedEvents` in `core-domain`, used by the stored views and the screens). The request names the scrub rules used by hash; on 409 `scrub_rules_outdated` the phone syncs the pack once and tries once more. New templates, from a pack or fetched directly, trigger a re-parse of waiting messages. Opening the app reads inbox rows the receiver missed (`SmsModule.catchUp`), and a new parser version or a change in the pack's templates, its wallets or the catalog's senders makes the import job read every stored message and the inbox again and drop what older rules made up (`Rebuild`, P93).

**Any bank's messages (P34, P41; phone-data-model.md 8.5 to 8.7).**

- The sender directory (`DirectorySenderFilter`) is the catalog's registry ∪ senders named by held templates ∪ senders learned on this phone (`learned_senders`) ∪, under them all, the data pack's bank-sender list. Headers of its wallet list are known too (`SenderStanding.WALLET`), for wallet messages only.
- The bank-sender list (D104; the pack's `bank_senders`, 1,413 headers of 56 issuers with the banks' names; `BankSenderList`): such a sender is read from its first message, under its bank's issuer id, and counts as listed in own reports. Each message passes the body test of a learned sender (banks also write about loans, KYC and deposits), and what nothing can read is deleted while the sender counts on no card. A bank the catalog has senders for is the catalog's alone. Tests with invented banks use a pack of their own (`TestPacks` in the app's tests) or `BankSenderList.EMPTY`.
- A header the operators' header list registers to a business whose name says that it is no bank, card issuer or payment-account provider is never an unknown sender (D102): not read, not held, not learned. The pack has only those headers (`sender_headers`, 288 KB, read on first use; format in phone-data-model.md 8.5). The catalog, a template or a learned sender comes before the file; any other header is treated as before. Tests with invented headers bring their own list, because the real one has some of them. No test may assert what the committed `catalog.json` or `templates.json` contain: `pack-refresh` changes them.
- The header's type letter (D116, P88): a `-P` message is refused from its header alone, whoever sent it, and a `-G` (government) one when its sender is in no directory. `-S`, `-T` and no letter are treated alike, and all of a header's messages are one sender. A key the catalog lists as `promotional` is read like one of the bank-sender list, each message tested (P89).
- An unknown business header is admitted on structure alone, in memory: a money figure with its currency mark, a completed-transaction verb and a masked ending; not an OTP, an offer, a failed or future payment, or one told from the other side. Personal numbers are never read.
- Two-message rule: the first message to pass is held (no card, no event, no upload); a second, different one confirms the sender. Without one the held message is deleted after 45 days.
- Own reports only (`OwnReports`): on each card only its bank's senders count (listed ones; else the sender it was found from and those the user counts). A payment told by a bank and by a shop is counted once (`CrossSenderDeduplicator`), and so is a card payment its bank tells as "received" and up to 4 days later as "credited" (`CreditedPayments`, P92). So are a message delivered twice within 10 seconds, and a transfer whose arrival the bank confirms after its debit, and an order confirmed beside the wallet payment for it (`RepeatedReports`, P96). A bank's shorter, older header (`NWBK`, which wrote before the listed `NWBKIN`) counts where the listed one reports.
- Money moved to the user's own card or account is no spend (`OwnTransfers`, last step of `CountedEvents`, P94): the debit becomes an `OwnTransfer`, never stored, joined by the same reference, or for a card bill by amount within a day; two accounts are never joined without the same reference. "This was a spend" on its row (P98) keeps the event id in `said_spends`, the user's data: such a debit is never joined, and `Spend.saidNotTo` offers the way back. Card detail lists the 20 newest rows; "See all" opens every one by month (`CardActivityScreen`, P100).
- Wallets (`InstrumentKind.WALLET`, P95): one per provider, no digits, no card (`isCard` is false, `isAccount` too). What a wallet pays is spend; money put in it from an account is an `OwnTransfer`, from a card a `Spend` with the never-stored `loadedTo`, which `Ledger.counted` leaves out of the totals over all cards. Credits that run out leave the balance (`DefaultBalanceTracker`). Their messages (`core-parsing`'s `wallet` package): one amount, a completed verb and the wallet's name tied to it, else dropped; no company name in code. A credit is `promotional` by its own clause, or when it runs out and nothing paid for it. A hidden wallet's messages are not read. Money moved in a wallet no list has (`UnlistedWallet`) is never kept.
- Events are ordered by `EVENT_ORDER` (P92): when it happened, then the message's arrival, then the id. Balances and limits take the newest reading by it; no event is later than its message, and a date without a time is the end of that day. Messages that arrive within 10 seconds are put in the order their printed balances chain in, for that balance only (`BalanceOrder`, D118).
- "Which card is this?" suggests the sender's bank and its cards, by rules alone (`CardBankSuggester`, `PrintedNetwork`, P76); the only card that fits is picked but needs the user's tap. A bank the user names instead wins for good on that card: `Instrument.movedFrom` keeps the bank it left (only one whose messages were about it), so they still land there and no catalog moves it back.
- One account may be printed with 3 to 6 digits (`XXXX4082`, `XX774082`): endings of one bank and kind that end in each other are one account, the longest is kept, the last 4 are shown; a short one that could be several is an account of its own (`MaskedEndings`, P42).
- A transfer alert's other party is never the user's account (`PaymentSide.isCounterparty`, P90): an ending after "to" or "from", or "A/c … of" somebody, gets no amount and no balance; when the user's own ending cannot be told, nothing is read. `Lexicon.maskedTails` is for admission; the extractor reads `Lexicon.endings`, which adds a card's 4 bare digits.
- A payment in another currency (P62, D113, P78, phone-data-model.md 8.8): `amount` is rupees only, and `foreign` holds the amount and its ISO code. Its rupees are, first match wins: the message's, the bank's posting within 10 days, or 25 when more speaks for it (`ForeignSettlement`, a step of `CountedEvents`), the user's (`rupee_amounts`), the phone's estimate (`ForeignEstimator`: the day's rate from `fx_rates` plus the card's `forex_markup_bp`, else 3.5%, `RupeeEstimate.DEFAULT_MARKUP_BP`, and 18% GST on that fee). An estimate is made once, kept by event id in `rupee_estimates` across rebuilds, and counts everywhere, gates and caps too; with no rate the payment is "not in rupees yet" and in no total. `StatedMoney.amount` alone decides rupees or not, from the mark in the message. The phone's database has no migrations (no users yet): after a schema change, reinstall.
- A card the catalog lacks is a full card (P36): added by hand or found in messages, tracked without benefits, merged when the list gains it. Its bank is picked from every bank the app knows (`KnownBanks`: catalog issuers and the shipped bank-sender list), never typed ("Show all banks", D114).
- An answer that would merge two cards for good (same bank, kind and last 4) is asked about first (`SameCard`, D114); the save refuses it (`MergeNotAgreed`) unless the answer names the card the user agreed to.
- The server writes a template for a sender it has not listed and records the header as `unverified` (P38); the owner assigns or retires it on `/senders`, and its templates stay candidates.

**Seeds.** `db/seeds/*.sql` at the top level is generated by `db/seeds/build.py` and is the only SQL anything loads; the subdirectories (`catalog/`, `issuers/`, `lounges/`, `senders/`, `templates/`, `templates-more/`) hold the hand-edited inputs. The API applies migrations and then these files once each at start-up (`seed:<name>` in `schema_migrations`); `db/seeds/load.sh` is the standalone loader and is idempotent. See [db/seeds/README.md](db/seeds/README.md). Seeded lounges reach phones only after the owner confirms them on the review page (`/lounges`, D70): the decision sits on the row, each action writes an `owner_review` ledger row, and the snapshot cites the row from `seed_documents`.

## Android build tools

- The project-local `.tools/` (JDK 21, SDK, emulator) was deleted on 2026-12-24 at the owner's request; the build now uses the machine's own tools (see "Android app" above). Do not recreate `.tools/`, and ask the owner before installing any JDK or SDK package.
- `dist/app-debug.apk` (gitignored) is the last debug build from before that change, for installing on a phone with `adb install` or by copying it over.

## Working style (set by the user)

- **Commit each finished piece of work straight to `main`,** history linear, no branches.
- **Implementation goes to subagents.** Use Sonnet or Opus subagents for the actual implementation work, and run as many in parallel as the task allows.
- **Chat replies use numbered points,** so the user can refer to each one by number when giving feedback.
- **No walls of text, ever.** Keep each point short.

## What this is

The Android app is called CardMaxxing (package `dev.thecodepapaya.cardmaxxing`), and the server side uses the same name (Go module `thecodepapaya.dev/cardmaxxing/api`, images `cardmaxxing-api`/`cardmaxxing-scraper`, Compose project `cardmaxxing`, D81), as does the repo folder. A personal spend and card-benefits tracker for India, Android only. Its repo is public. It covers credit cards, debit cards and UPI, and it:

- tracks which card products the user holds (picked manually from a catalog)
- detects cards and transactions from bank SMS
- tracks spend, balances and billing cycles from SMS
- tracks cumulative benefits across cards (for example lounge visits available this month, by card and by the spend criteria that unlocked them)
- keeps card rules current as banks change terms

## Stack (decided)

- Monorepo
- Go API, a single service
- Python scraping microservice, run by nightly cron
- Postgres
- Docker Compose on an Oracle Cloud free-tier VM
- Android app in pure Kotlin with Jetpack Compose
- OpenRouter for all server-side LLM calls

## Rules that are easy to break

- **SMS processing is local first.** SMS text leaves the phone in one case only: a message no template matched is scrubbed on the phone and sent to the Go API, which returns a template.
- **Nothing unscrubbed goes to our server,** and the server stores no personal data.
- **An LLM-extracted amount or card number counts only if it appears literally in the SMS.**
- **Totals never mix currencies.** Rupees the bank has not stated are the user's or a marked estimate (D113), and no request ever names a payment, its currency or its day: the phone looks rates up in the table it holds. An amount with no currency mark is rupees only where its place in the sentence is certain and the message names no other currency (D118); otherwise, and when its decimal mark is unclear, it is not extracted.
- **The benefits engine is deterministic and uses no LLM.**
- **Raw SMS is kept encrypted with the parser version;** everything else must be rebuildable from it. Not kept: a held first message of an unconfirmed sender (deleted after 45 days), an unreadable message from a sender that counts on no card, and a wallet message the rules cannot read (one that prints a card or account ending is its bank's); the last two are never queued or offered for sending.
- **An unknown sender is judged in memory.** A message that fails admission is never stored, a personal number's message is never read, and a learned sender stays on the phone.
- **A credit told under a condition is no money moved** (P99): "credited back if the order is cancelled" gives no event, whoever read it, a template and the model included (`NegativeRules`).
- **Money on a card comes from its own bank's senders,** never by message volume or a stated limit; money on a wallet only from the headers the wallet list names for it.
- **The server never mints a card from a model's words.** Ids come from code, names and links from the bank's own page, and nothing discovered reaches phones before the owner confirms it.
- **No app release is protected yet** (D117), so a pack format may change in place. Take the snapshot in `scraper/scraper/pack/released/` again in the same commit, with its hashes in `tests/pack/test_released.py` (data-pack.md section 4). Once the owner says that a release has users, a released format never changes again: a new shape is a new format beside the old.
- **Scrub rules never fail open** (D105): no valid rules, no sending, and a pack with invalid rules is refused whole. The newest valid pack's rules are the ones that apply, looser or stricter (D107).
- **No personal data in the repo.** Test fixtures use anonymised SMS.

## Notes

[docs/notes/](docs/notes/) is the project's memory: conclusions from idea, context and brainstorming sessions, written so the user can skim them or hand them to another agent.

- Read [docs/notes/README.md](docs/notes/README.md) first; it indexes the notes and sets the conventions.
- [docs/notes/architecture.md](docs/notes/architecture.md) holds the full design. Read it before changing any component.
- [docs/notes/system-design.md](docs/notes/system-design.md) holds the Mermaid diagrams. Update them when a component or data flow changes.
- [docs/notes/decisions.md](docs/notes/decisions.md) is the only place that tracks what is decided, proposed or open. Check it before treating a design choice as settled.
- After any session that reaches a conclusion, update the relevant note in the same turn.

## Keeping documentation current (set by the user)

Documentation and these notes must stay in step with the project. A change is not finished until they match it.

- When code, behaviour, commands or structure change, update this file and any affected documentation in the same piece of work.
- When a decision is made, reversed or refined, update [docs/notes/decisions.md](docs/notes/decisions.md) and every note that describes the affected area.
- When a note and the code disagree, fix whichever is wrong; do not leave the mismatch.
- Subagents doing implementation must be told to do the same, or the main session must do it for them before reporting the work done.
