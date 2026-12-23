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
| `docs/` | Notes and specs |

## Run locally

Tools: Go 1.27, uv (Python 3.12), Docker, and for the app the project-local JDK/SDK in `.tools/` (the Makefile sets it up for Gradle).

Start a throwaway database and export settings (see `deploy/.env.example`; `deploy/scripts/gen-signing-key.sh` makes the key pair):

```sh
make db-up
export DATABASE_URL='postgres://app:dev@localhost:5432/catalog?sslmode=disable'
```

API (applies migrations and seeds on start; needs `APP_TOKEN` of 32+ characters, `SNAPSHOT_KEY_ID`, `SNAPSHOT_PUBLIC_KEY`):

```sh
make api-run      # public :8080, review page 127.0.0.1:8081
make api-test
```

The API's runner applies `SEEDS_DIR/*.sql` only, but `db/seeds/` keeps its SQL in subdirectories (`catalog/`, `lounges/`, `templates/`, `templates-more/banks/`, `templates-more/cards/`). The `seeds` stage of `deploy/api.Dockerfile` flattens them, in that order, into the image's `/app/db/seeds` as `<10..50>_<dir>_<file>.sql`; `make seeds` writes the same set to `deploy/build/seeds`, and `make api-run` points `SEEDS_DIR` there. A new seed file in one of those directories is picked up on the next image build; a new seed directory must be added to the list in `deploy/api.Dockerfile`.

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

### Compose smoke test

`make smoke` (`deploy/scripts/smoke.sh`, needs Docker and `python3`, `openssl`, `curl` on the host) checks the whole deployment locally and removes it afterwards (`--keep` leaves it running). It builds both images, writes a throwaway env with a fresh signing key and random host ports, and brings up `db`, `api` and `caddy` (with `DOMAIN=localhost`) under the Compose project `cardcatalog-smoke`, plus two test-only services from `deploy/compose.smoke.yml`: `tools/fake-openrouter` with the canned replies in `tests/e2e/fixtures/model/scraper`, and a static server for the synthetic documents in `tests/e2e/fixtures/docs`. It then checks:

1. every `db/migrations` file and every flattened seed is recorded in `schema_migrations`, the seeded tables are non-empty, and an API restart applies nothing again;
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
4. Clone the repo, then `cp deploy/.env.example deploy/.env` and fill it in (`chmod 600 deploy/.env`): `DOMAIN` (a DNS name pointing at the VM), a strong URL-safe `POSTGRES_PASSWORD` (`openssl rand -hex 24`; no `@ : / # ? % $` or spaces), `APP_TOKEN` (`openssl rand -hex 24`), `OPENROUTER_API_KEY`, `OCI_NAMESPACE`, `OCI_BUCKET`.
5. Generate the snapshot signing key: `make keygen KEY_ID=prod-2027-01`. Put `SNAPSHOT_KEY_ID`, `SNAPSHOT_PUBLIC_KEY` and `SNAPSHOT_SIGNING_KEY` into `deploy/.env`, and build the public key into the app under the same label. The private seed is only given to the scraper container. Never commit `deploy/.env`.
6. Start the stack: `make up`. The API applies migrations and the seeds baked into its image. Check `curl localhost:8080/healthz` on the VM, then `curl https://$DOMAIN/healthz`. `make down` stops it and keeps the database; `make down-volumes` also deletes the database volume.
7. Schedule the nightly job with host cron (this project uses host cron plus a Compose profile; there is no scheduler container). The `scraper` service is in profile `jobs`, so `up` never starts it. Add to `crontab -e` as the normal VM user (it must be in the `docker` group), using the VM's real path (times are UTC; 21:30 UTC is 03:00 IST):

   ```cron
   PATH=/home/ubuntu/bin:/usr/local/bin:/usr/bin:/bin
   30 21 * * * cd /home/ubuntu/cc_compare && deploy/scripts/nightly.sh >> /home/ubuntu/cardcatalog-nightly.log 2>&1
   ```

   `nightly.sh` runs `scraper run` and then `deploy/scripts/backup.sh`, which `pg_dump`s the database (custom format), uploads it to Object Storage as `pgdump/catalog-<UTC timestamp>.dump`, and deletes dumps older than `BACKUP_RETENTION_DAYS` (default 14). The backup runs even if the scraper failed. `nightly.sh` refuses to run the scraper if `SNAPSHOT_SIGNING_KEY` is empty. Note: the API's rate limiter keys on the connection address (server-interfaces.md 3.4), so behind Caddy all clients share one key until `ratelimit.ClientKey` is changed to read `X-Forwarded-For`.
8. Review page: it is published on the VM's loopback only. From your machine: `ssh -L 8081:127.0.0.1:8081 vm` then open http://localhost:8081.

Restore: download a dump with `oci os object get`, then `docker compose -f deploy/docker-compose.yml --env-file deploy/.env exec -T db pg_restore -U app -d catalog --clean --if-exists < file.dump`.

Update: `git pull && make up` (rebuilds the API and the scraper image; seed files not yet recorded in `schema_migrations` are applied on start). Manual scraper run without the backup: `make scraper-once`, i.e. `docker compose -f deploy/docker-compose.yml --env-file deploy/.env --profile jobs run --build --rm scraper run`.

Known gap: `scraper/pyproject.toml` lists `jsonschema` only as a dev dependency although `extract` and `publish` import it at runtime. `deploy/scraper.Dockerfile` installs it at the `uv.lock` versions until it moves to `[project].dependencies`.
