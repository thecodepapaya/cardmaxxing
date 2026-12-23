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
| `db/` | Postgres migrations (applied by the API at startup) |
| `deploy/` | Dockerfiles, Compose file, backup and key scripts, `.env.example` |
| `docs/` | Notes and specs |

## Run locally

Tools: Go 1.27, uv (Python 3.12), Docker, and for the app the project-local JDK/SDK in `.tools/` (the Makefile sets it up for Gradle).

Start a throwaway database and export settings (see `deploy/.env.example`; `deploy/scripts/gen-signing-key.sh` makes the key pair):

```sh
make db-up
export DATABASE_URL='postgres://app:dev@localhost:5432/catalog?sslmode=disable'
```

API (applies migrations on start; needs `APP_TOKEN` of 32+ characters, `SNAPSHOT_KEY_ID`, `SNAPSHOT_PUBLIC_KEY`):

```sh
make api-run      # public :8080, review page 127.0.0.1:8081
make api-test
```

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

## Deploy to an Oracle free-tier ARM VM

Everything runs from `deploy/docker-compose.yml`: Postgres (named volume `pgdata`, no published port), the API, and the scraper. Both images build for linux/arm64 and linux/amd64.

1. Create an Ampere A1 VM (Ubuntu 24.04 or Oracle Linux). Install Docker Engine with the Compose plugin, git and the [OCI CLI](https://docs.oracle.com/en-us/iaas/Content/API/SDKDocs/cliinstall.htm); run `oci setup config`.
2. In the VCN security list and the VM firewall, open only the public API port (TCP 80 and 443: Caddy, which obtains the TLS certificate and proxies to the API; the release app requires https). Do not open 8080 or 8081; both are published on the VM loopback only.
3. Create an Object Storage bucket for backups and note the namespace (`oci os ns get`).
4. Clone the repo, then `cp deploy/.env.example deploy/.env` and fill it in (`chmod 600 deploy/.env`): `DOMAIN` (a DNS name pointing at the VM), a strong URL-safe `POSTGRES_PASSWORD` (`openssl rand -hex 24`; no `@ : / # ? % $` or spaces), `APP_TOKEN` (`openssl rand -hex 24`), `OPENROUTER_API_KEY`, `OCI_NAMESPACE`, `OCI_BUCKET`.
5. Generate the snapshot signing key: `make keygen KEY_ID=prod-2027-01`. Put `SNAPSHOT_KEY_ID`, `SNAPSHOT_PUBLIC_KEY` and `SNAPSHOT_SIGNING_KEY` into `deploy/.env`, and build the public key into the app under the same label. The private seed is only given to the scraper container. Never commit `deploy/.env`.
6. Start the stack: `make up`. The API applies migrations. Check `curl localhost:8080/healthz` on the VM, then `curl https://$DOMAIN/healthz`.
7. Schedule the nightly job with host cron (this project uses host cron plus a Compose profile; there is no scheduler container). The `scraper` service is in profile `jobs`, so `up` never starts it. Add to `crontab -e` as the normal VM user (it must be in the `docker` group), using the VM's real path (times are UTC; 21:30 UTC is 03:00 IST):

   ```cron
   PATH=/home/ubuntu/bin:/usr/local/bin:/usr/bin:/bin
   30 21 * * * cd /home/ubuntu/cc_compare && deploy/scripts/nightly.sh >> /home/ubuntu/cardcatalog-nightly.log 2>&1
   ```

   `nightly.sh` runs `scraper run` and then `deploy/scripts/backup.sh`, which `pg_dump`s the database (custom format), uploads it to Object Storage as `pgdump/catalog-<UTC timestamp>.dump`, and deletes dumps older than `BACKUP_RETENTION_DAYS` (default 14). The backup runs even if the scraper failed. `nightly.sh` refuses to run the scraper if `SNAPSHOT_SIGNING_KEY` is empty. Note: the API's rate limiter keys on the connection address (server-interfaces.md 3.4), so behind Caddy all clients share one key until `ratelimit.ClientKey` is changed to read `X-Forwarded-For`.
8. Review page: it is published on the VM's loopback only. From your machine: `ssh -L 8081:127.0.0.1:8081 vm` then open http://localhost:8081.

Restore: download a dump with `oci os object get`, then `docker compose -f deploy/docker-compose.yml --env-file deploy/.env exec -T db pg_restore -U app -d catalog --clean --if-exists < file.dump`.

Update: `git pull && make up` (rebuilds the API and the scraper image). Manual run: `docker compose -f deploy/docker-compose.yml --env-file deploy/.env --profile jobs run --rm scraper run`.
