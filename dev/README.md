# Local dev stack

The backend on this machine for the app on the emulator. **Not production**: the repo-root `compose.yaml` is
production; this is `dev/compose.yaml`, Compose project `cardmaxxing-dev`, with its own images, network and database
volume. It never reads `deploy/.env` or `deploy/secrets/`, and every credential in it is a published development value.

| Command | VS Code task (Terminal > Run Task) |
|---|---|
| `dev/dev.sh all` | `dev: start everything` |
| `dev/dev.sh up` | `backend: start` |
| `dev/dev.sh scrape` (or `run-scraper`) | `scraper: run once` |
| `dev/dev.sh status` | `dev: status` |
| `dev/dev.sh logs [service]` | `dev: logs` |
| `dev/dev.sh app-build` | `app: build` |
| `dev/dev.sh app-run` | `app: build, install and launch` |
| `dev/dev.sh app-install` | `app: install and launch` |
| `dev/dev.sh app-logs` | no task; the F5 configurations "App only" and "Everything" show it |
| `dev/dev.sh app-reset` | `app: erase data and relaunch` |
| `dev/dev.sh stop` | `dev: stop` (keeps the database) |
| `dev/dev.sh down` | `dev: stop and delete the dev database` |

In VS Code, **Run and Debug > "Everything (API + scraper + app)" > F5** starts the API, one scraper run and the app
build together, installs and opens the app, then shows the API and app logs. It runs commands only: there is no
Kotlin debugger (for breakpoints, use Android Studio's "Attach Debugger to Android Process"). Stopping the session
stops the log terminals, not the containers.

- API: `http://127.0.0.1:8080` (`http://10.0.2.2:8080` from the emulator). Review page: `http://127.0.0.1:8081`,
  user `owner`, password `local-dev-review`.
- The scraper is the nightly pipeline run once, on demand. It uses `tools/fake-openrouter` and the synthetic documents
  in `tests/e2e/fixtures`; every seeded real-issuer source is switched off first. Data packs are signed with the
  published test key, which only debug builds that target `LOCAL` accept. It waits 0 seconds between requests
  (`FETCH_HOST_DELAY_S`); the other nightly budgets keep their defaults.
- Two invented banks are loaded (`e2e_seed.sql`, `e2e_discovery_seed.sql`). "E2E Test Bank" has a card and documents,
  so the first scrape publishes a catalog and a data pack. "Northwind Bank" has only a listing page, as a bank from the issuer
  registry does: the first scrape proposes its three cards and they wait on the review page, on hold until their
  own pages were read.
- To see a discovered card reach the app: `dev/dev.sh scrape` twice (the second run reads the cards' own pages, which
  takes them off hold and gives the third card its network), open `http://127.0.0.1:8081/discovered`, confirm the bank
  and its cards ("Confirm the bank and 3 cards"), `scrape` again: the pack now lists them. A card's own page is
  read for fees and benefits on the scrape after the one that lists it.
- A sender the server has never seen: `POST /v1/templates/generate` with any well-formed `sender_id` returns a
  template and the sender waits on `http://127.0.0.1:8081/senders`; assign it to a bank there and the next scrape
  puts it in the pack.
- One synthetic page sits under `/private/`, which the document server's `robots.txt` disallows. `robots.txt`
  rules are not enforced (decisions.md D100), so the scrape reads it like any other page and Runs shows
  `robots_ignored: 1`. With `FETCH_OBEY_ROBOTS: "true"` in `dev/compose.yaml` the scrape never requests it and marks
  that source `disallowed`; back on `"false"`, the next scrape turns it on again.
- Needs Docker; the app commands also need an emulator that is already running (`dev/android-env.sh` finds the JDK
  and SDK; `ANDROID_SERIAL` picks a device).
- With several emulators the first ready one is used. A physical phone is used only when `ANDROID_SERIAL` is set, and
  with a `LOCAL` build it cannot reach `10.0.2.2`.
- `down` deletes the database, so catalog versions start again: run `app-reset`. (Pack versions are times and keep rising.)
- Until the app reads packs (docs/specs/data-pack.md) it gets 404 for the catalog and templates it asks for: it runs,
  but shows no cards, banks or categories from this stack.
- Ports 8080 and 8081 are also the defaults of `make api-run`. To run both, give that one other ports
  (`PUBLIC_ADDR=:18080 INTERNAL_ADDR=127.0.0.1:18081`). `make db-up` (port 5432), `tests/e2e/run.sh` and
  `make smoke` (random ports) do not clash.
- Local or production API: `debugApiTarget` in `app/app/build.gradle.kts` (see `app/README.md`).
