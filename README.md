# CardMaxxing

A personal spend and card-benefits tracker for India, Android only. It tracks the card products you hold (picked from a catalog), reads bank SMS on the phone to detect cards and transactions, and tracks spend, balances, billing cycles and cumulative benefits (for example lounge visits left this month) across cards.

Design rules:

- SMS processing is local first. Only the scrubbed text of a message no template matched may leave the phone.
- The server stores no personal data. It holds public card data only.
- An LLM-extracted amount or card number counts only if it appears literally in the SMS.
- The benefits engine is deterministic. No LLM.

Design notes are in `docs/notes/`; binding contracts between components are in `docs/specs/`.

## Layout

| Path | What |
|---|---|
| `app/` | Android app (Kotlin, Jetpack Compose, Gradle) |
| `api/` | Go API: signed catalog snapshots, SMS templates, internal review page |
| `scraper/` | Python nightly pipeline: fetch, extract, reconcile, publish, lounges, snapshot |
| `db/` | Postgres migrations and seeds (both applied by the API at startup) |
| `compose.yaml` | Production Compose entry point (includes `deploy/docker-compose.yml`) |
| `deploy/` | Production deploy: Compose stack, Dockerfiles, runbook and checklist (`deploy/README.md`), scripts (secrets, deploy with rollback, nightly, backup, restore, status, smoke), systemd timer |
| `dev/` | Local development stack (`compose.yaml`) and `dev.sh`, which the VS Code tasks call |
| `tools/` | Go tools: `spec-check` (checks specs, fixtures, migrations and seeds against each other) and `fake-openrouter` (canned model replies for tests and the smoke test) |
| `tests/` | End-to-end test (`tests/e2e/run.sh`: throwaway Postgres, fake model servers, the API and the scraper) |
| `.github/` | CI, CD and Dependabot; see `.github/README.md` |
| `docs/` | Notes and specs |
| `Makefile` | Entry points for all of the above; run `make help` |

## Run locally

Tools: Go 1.27, uv (Python 3.12), Docker, and for the app Android Studio (its bundled JDK 25) with SDK platform 37.2 and build-tools 36.1.0. The Makefile finds them in the standard places (`dev/android-env.sh`); `JAVA_HOME` and `ANDROID_HOME` override.

The quickest way to run everything: start an emulator, then `dev/dev.sh all`, or F5 in VS Code ("Everything (API + scraper + app)"). It starts the API and Postgres in Docker, runs the scraper once against a fake model, and builds, installs and opens the app; `dev/dev.sh stop` stops it; `dev/dev.sh down` also deletes the dev database. Details: [dev/README.md](dev/README.md) (stack and commands), [app/README.md](app/README.md#local-or-production) (local or production API). The steps below run each part by hand instead.

Start a throwaway database and export settings (the variables are in `docs/specs/server-interfaces.md` section 2; `deploy/scripts/gen-signing-key.sh` makes the key pair). `APP_TOKEN` and `SNAPSHOT_PUBLIC_KEY` have no default and are empty in the example file: set them yourself (`openssl rand -hex 24` for the token, `make keygen KEY_ID=dev-1` for the keys) or the API refuses to start. Every secret can also come from a file through `<NAME>_FILE`.

```sh
make db-up
export DATABASE_URL='postgres://app:dev@localhost:5432/catalog?sslmode=disable'
```

API (applies migrations and seeds on start; needs `APP_TOKEN` of 32+ characters, `SNAPSHOT_KEY_ID`, `SNAPSHOT_PUBLIC_KEY`):

```sh
make api-run      # public :8080, review page 127.0.0.1:8081
make api-test
```

The API's runner applies `SEEDS_DIR/*.sql` only. The seed SQL is generated at the top level of `db/seeds/` (`0100`–`0140_catalog_*.sql`, `0200_lounges.sql`, `0210_lounge_seed_documents.sql`, `0300_sms_senders_templates.sql`; see `db/seeds/README.md`), and its subdirectories hold only inputs. The `seeds` stage of `deploy/api.Dockerfile` copies those top-level files unchanged into the image's `/app/db/seeds`; `make seeds` exports the same files to `deploy/build/seeds`, and `make api-run` points `SEEDS_DIR` at `db/seeds` directly.

Scraper (needs `OPENROUTER_API_KEY`, `SNAPSHOT_SIGNING_KEY`, `SNAPSHOT_KEY_ID`; run the API once first so migrations exist):

```sh
make scraper-run
make scraper-test
```

Android app:

```sh
make app-build    # debug APK
make app-test
```

Tests use fakes and never call OpenRouter. `make build` and `make test` cover everything. `make db-down` removes the dev database.

Contract and end-to-end checks (CI runs these too): `cd tools/spec-check && go run .` (set `SPEC_CHECK_DATABASE_URL` to include the migration and seed checks) and `tests/e2e/run.sh`. CI also runs `golangci-lint` (default linters) on `api/`, `tools/spec-check` and `tools/fake-openrouter`.

### Compose smoke test

`make smoke` (`deploy/scripts/smoke.sh`) checks the production Compose stack locally, then removes it (`--keep` leaves it running). It needs Docker plus `python3`, `openssl` and `curl` on the host.

What it sets up:

- both images, built here;
- throwaway secret files written by `init-secrets.sh`, as in production (the committed default review password, plus checks that `REVIEW_PASSWORD` overrides it);
- a stand-in for Nginx Proxy Manager's Docker network;
- `db` and `api` from `deploy/docker-compose.yml`, under the project `cardmaxxing-smoke`;
- from `deploy/compose.smoke.yml`, three test-only services:
  - an nginx (`deploy/smoke/npm-standin.conf`) that forwards like NPM behind Cloudflare: `X-Forwarded-For` and `CF-Connecting-IP`;
  - `tools/fake-openrouter` with the canned replies;
  - a static server for the synthetic documents.

It then checks, about 80 checks in all:

1. health checks go healthy, migrations and seeds are applied, and a restart applies nothing again;
2. the public API through the proxy, including that a token-less generate is 401 with `no-store` and a 20 KB body is 413;
3. a client cannot spoof its rate-limit key with `CF-Connecting-IP` or `X-Forwarded-For`, while different clients get separate buckets;
4. the review page through the proxy: 401 without or with wrong credentials, 200 with them, `/status`, cross-origin POST 403, not served on the API host;
5. hardening:
   - no host ports;
   - read-only root, `cap_drop ALL`, `no-new-privileges`, memory limits, log rotation;
   - non-root uids, writes to the root filesystem refused;
   - the signing key only in the scraper;
   - no secret in `docker inspect` env or image history;
6. `nightly.sh`: a second concurrent start is refused (exit 75), the run (fake model, synthetic documents) succeeds, the status file is written, and the snapshot verifies against the public key;
7. the nightly backup exists and `restore.sh verify` restores it into a scratch database with matching row counts.

No real model or issuer site is contacted.

## Deploy (production)

**Start at [deploy/README.md](deploy/README.md):** runbook, Nginx Proxy Manager and Cloudflare settings, origin lock-down, backups, secret rotation and the production checklist.

- **Entry point:** `compose.yaml` at the repo root. It includes `deploy/docker-compose.yml` with `deploy/.env`. Secrets are files in `deploy/secrets/`, made by `make secrets`.
- **Stack:** Postgres and the Go API, plus the scraper (profile `jobs`), on one Oracle free-tier ARM VM. TLS and ports 80/443 belong to the existing Nginx Proxy Manager, behind Cloudflare. The api joins NPM's Docker network and publishes no host port.
- **Daily use:** `make up`, `make status`, `make logs`, `make backup`, `make restore-verify`, `make rollback`.
- **Nightly:** a systemd timer runs `deploy/scripts/nightly.sh` (the scraper, then a backup).
- **CD:** on push to `main`, `.github/workflows/cd.yml` builds arm64/amd64 images, syncs the Compose files to the VM, switches images and rolls back automatically if the api is not healthy.
- **Review page:** served by NPM on its own hostname behind HTTP Basic auth (owner decision, 2026-12-23). The committed default login is `owner` / `cardmaxxing-review-default`; change it before the repo is public (deploy/README.md).
