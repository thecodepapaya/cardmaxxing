# cc_compare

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
| `deploy/` | Dockerfiles, Compose file, local smoke test, backup and key scripts, `.env.example` |
| `tools/` | Go tools: `spec-check` (checks specs, fixtures, migrations and seeds against each other) and `fake-openrouter` (canned model replies for tests and the smoke test) |
| `tests/` | End-to-end test (`tests/e2e/run.sh`: throwaway Postgres, fake model servers, the API and the scraper) |
| `.github/` | CI, CD and Dependabot; see `.github/README.md` |
| `docs/` | Notes and specs |
| `Makefile` | Entry points for all of the above; run `make help` |

## Run locally

Tools: Go 1.27, uv (Python 3.12), Docker, and for the app JDK 21 plus the Android SDK, by default looked for in `.tools/` (not kept in the repo; set `JAVA_HOME` and `ANDROID_HOME` to use others) (the Makefile sets it up for Gradle).

Start a throwaway database and export settings (see `deploy/.env.example`; `deploy/scripts/gen-signing-key.sh` makes the key pair). `APP_TOKEN` and `SNAPSHOT_PUBLIC_KEY` have no default and are empty in the example file: set them yourself (`openssl rand -hex 24` for the token, `make keygen KEY_ID=dev-1` for the keys) or the API and `docker compose config` refuse to start.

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

`make smoke` (`deploy/scripts/smoke.sh`, needs Docker and `python3`, `openssl`, `curl` on the host) checks the whole deployment locally and removes it afterwards (`--keep` leaves it running). It builds both images, writes a throwaway env with a fresh signing key and random host ports, and brings up `db`, `api` and `caddy` (with `DOMAIN=localhost`) under the Compose project `cardcatalog-smoke`, plus two test-only services from `deploy/compose.smoke.yml`: `tools/fake-openrouter` with the canned replies in `tests/e2e/fixtures/model/scraper`, and a static server for the synthetic documents in `tests/e2e/fixtures/docs`. It then checks:

1. every `db/migrations` file and every top-level `db/seeds` file is recorded in `schema_migrations`, the seeded tables are non-empty, and an API restart applies nothing again;
2. `GET /healthz` (direct and through Caddy over TLS), `GET /v1/catalog/latest` (404 before any snapshot), `GET /v1/catalog/changelog`, `GET /v1/templates`, and that `POST /v1/templates/generate` without a token is 401;
3. the review page answers on `127.0.0.1:<REVIEW_PORT>`, is not served on the public listener or through Caddy, is published on loopback only, and refuses connections on the machine's LAN address;
4. after loading `tests/e2e/fixtures/e2e_seed.sql` (which deactivates every real issuer source in this throwaway database), `scraper run` inside the scraper container succeeds, publishes facts, and the snapshot served by the API verifies against the public key;
5. finally `docker compose ... down -v` removes containers, network and volumes.

No real model or issuer site is contacted.

## Deploy to an Oracle free-tier ARM VM

Everything runs from `deploy/docker-compose.yml`: Postgres (named volume `pgdata`, no published port), the API, Caddy (TLS in front of the API), and the scraper (profile `jobs`). Both images build for linux/arm64 and linux/amd64.

1. Create an Ampere A1 VM (Ubuntu 24.04 or Oracle Linux). Install Docker Engine with the Compose plugin, git and the [OCI CLI](https://docs.oracle.com/en-us/iaas/Content/API/SDKDocs/cliinstall.htm); run `oci setup config`.
2. In the VCN security list and the VM firewall, open only the public API port (TCP 80 and 443: Caddy, which obtains the TLS certificate and proxies to the API; the release app requires https). Do not open 8080 or 8081; both are published on the VM loopback only.
3. Create an Object Storage bucket for backups and note the namespace (`oci os ns get`).
4. Clone the repo, then `cp deploy/.env.example deploy/.env` and fill it in (`chmod 600 deploy/.env`): `DOMAIN` (a DNS name pointing at the VM), a strong URL-safe `POSTGRES_PASSWORD` (`openssl rand -hex 24`; no `@ : / # ? % $` or spaces), `APP_TOKEN` (`openssl rand -hex 24`), `OPENROUTER_API_KEY`, `OCI_NAMESPACE`, `OCI_BUCKET`. `APP_TOKEN` and `SNAPSHOT_PUBLIC_KEY` (step 5) are empty in the example on purpose and Compose refuses to start until both are set; the file ships no secrets.
5. Generate the snapshot signing key: `make keygen KEY_ID=prod-2027-01`. Put `SNAPSHOT_KEY_ID`, `SNAPSHOT_PUBLIC_KEY` and `SNAPSHOT_SIGNING_KEY` into `deploy/.env`, and build the public key into the app under the same label. The private seed is only given to the scraper container. Never commit `deploy/.env`.
6. Start the stack: `make up`. The API applies migrations and the seeds baked into its image. Check `curl localhost:8080/healthz` on the VM, then `curl https://$DOMAIN/healthz`. `make down` stops it and keeps the database; `make down-volumes` also deletes the database volume.
7. Schedule the nightly job with host cron (this project uses host cron plus a Compose profile; there is no scheduler container). The `scraper` service is in profile `jobs`, so `up` never starts it. Add to `crontab -e` as the normal VM user (it must be in the `docker` group), using the VM's real path (times are UTC; 21:30 UTC is 03:00 IST):

   ```cron
   PATH=/home/ubuntu/bin:/usr/local/bin:/usr/bin:/bin
   30 21 * * * cd /home/ubuntu/cc_compare && deploy/scripts/nightly.sh >> /home/ubuntu/cardcatalog-nightly.log 2>&1
   ```

   `nightly.sh` runs `scraper run` and then `deploy/scripts/backup.sh`, which `pg_dump`s the database (custom format), uploads it to Object Storage as `pgdump/catalog-<UTC timestamp>.dump`, and deletes dumps older than `BACKUP_RETENTION_DAYS` (default 14). The backup runs even if the scraper failed. `nightly.sh` refuses to run the scraper if `SNAPSHOT_SIGNING_KEY` is empty. The nightly run uses the `cardcatalog-scraper:latest` image already on the VM (no rebuild); see Update below.
8. Review page: it is published on the VM's loopback only. From your machine: `ssh -L 8081:127.0.0.1:8081 vm` then open http://localhost:8081.
9. Confirm seeded lounges: seeded lounges stay off phones until you confirm them. On the review page open **Seeded** (http://localhost:8081/seeded), expand a programme, check each lounge against the quoted seed list, then use **Confirm** per row or **Confirm all N** per programme (**Reject** keeps a row out, **Undo** withdraws a decision). Below that, set which programme each card's lounge rule uses. The next nightly run publishes a new snapshot version with the confirmed items; the Ledger page shows each decision as `owner_review`.

Restore: download a dump with `oci os object get`, then `docker compose -f deploy/docker-compose.yml --env-file deploy/.env exec -T db pg_restore -U app -d catalog --clean --if-exists < file.dump`.

Update, by hand: `git pull && make up` (rebuilds the API and the scraper image from the checkout; seed files not yet recorded in `schema_migrations` are applied on start). With the deploy secrets set, CD (`.github/workflows/cd.yml`) updates the VM on every push to `main` differently: it pulls the images it built and pushed to GHCR, retags them to `cardcatalog-{api,scraper}:latest` on the VM and restarts the stack without building. A later `make up` replaces those with a local build. Manual scraper run without the backup: `make scraper-once`, i.e. `docker compose -f deploy/docker-compose.yml --env-file deploy/.env --profile jobs run --build --rm scraper run`.
