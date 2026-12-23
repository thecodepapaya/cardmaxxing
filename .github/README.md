# GitHub automation

## Workflows

- `workflows/ci.yml`: on push and pull request. Path-filtered jobs: `go` (build, vet, test with a Postgres service), `lint` (`golangci-lint` v2 with the default linters on `api`, `tools/spec-check` and `tools/fake-openrouter`; runs when `api/` or `tools/` change), `python` (uv sync, ruff, pytest; tests start their own Postgres via docker), `android` (JDK 21, SDK, `test lint assembleDebug`, debug APK artifact), `contracts` (`tools/spec-check` against a clean Postgres), `tools` (matrix over `tools/spec-check` and `tools/fake-openrouter`: `go vet`, `go test -race`), `seeds` (`db/seeds/tests` unit tests, `build.py --check`, then `db/seeds/verify.sh`, which starts its own Postgres container and loads the seeds twice), and `e2e` (`tests/e2e/run.sh` with Go and uv; it starts its own Postgres container; runs after `go` and `python` and is skipped only if one of them failed). `tools/` and `tests/` changes run `tools` and `e2e`; `db/seeds/` changes run `seeds`. Changes under `db/` or `docs/specs/` run every job.
- `workflows/cd.yml`: on `main` and `v*.*.*` tags. Builds `api` and `scraper` images (linux/amd64 and linux/arm64) from `deploy/api.Dockerfile` and `deploy/scraper.Dockerfile` (build context: repo root) and pushes to `ghcr.io/<owner>/<repo>/{api,scraper}`. Tags push the APK to a GitHub release. The deploy job is skipped unless all required secrets exist.
- `dependabot.yml`: weekly updates for Go, uv, Gradle, Docker and Actions.

All workflows default to `contents: read`; jobs raise it only where needed (`packages: write`, `contents: write` for releases). Actions are pinned to exact release tags (Dependabot bumps them); third-party actions (`softprops`, `android-actions`) are not SHA-pinned yet.

golangci-lint runs in the `lint` job (`golangci/golangci-lint-action`, tool pinned to `v2.16.0`, default linters, no config file) and is clean on all three Go modules. To bump it, change `version:` in `ci.yml` and run the same version locally first.

The VM's nightly scraper (`deploy/scripts/nightly.sh`) runs `compose run` without `--build`, so it uses the `cardcatalog-scraper:latest` image that the deploy retagged from the pushed `sha-<7>` image, not a rebuild of the VM checkout. Compose builds it only if the image is missing (before the first deploy).

## Secrets and variables

None are needed for CI or for image publishing (`GITHUB_TOKEN` is used). CI uses a throwaway Postgres password that guards nothing.

Deploy (repository or `production` environment secrets; create the `production` environment and add required reviewers if wanted):

| Name | Kind | Required | Meaning |
|---|---|---|---|
| `DEPLOY_HOST` | secret | yes | VM hostname or IP |
| `DEPLOY_USER` | secret | yes | SSH user |
| `DEPLOY_SSH_KEY` | secret | yes | Private key (PEM/OpenSSH) for that user |
| `DEPLOY_PORT` | secret | no | SSH port, default 22 |
| `DEPLOY_KNOWN_HOSTS` | secret | yes | `known_hosts` line(s) for the VM (`ssh-keyscan -p PORT HOST`, verified out of band); there is no scan fallback |
| `DEPLOY_PATH` | variable | no | Directory on the VM holding the Compose file and `.env`, default `/opt/cc-compare` |

The VM runs the repo's own `deploy/docker-compose.yml` from a checkout at `DEPLOY_PATH`, with app secrets (`APP_TOKEN`, `OPENROUTER_API_KEY`, `SNAPSHOT_*`, `POSTGRES_PASSWORD`) in `deploy/.env` there (`deploy/.env.example` lists them; `APP_TOKEN` and `SNAPSHOT_PUBLIC_KEY` must be set). They never go through GitHub. The deploy job has `packages: read` and logs in to GHCR with the run's `GITHUB_TOKEN` (sent over SSH stdin, never on a command line) so that `docker pull` works, because new GHCR packages are private. The token expires after the run; make the packages public or use a long-lived pull credential on the VM if something later needs to pull on its own.

The Compose file does not reference GHCR. It names its images `cardcatalog-api:latest` and `cardcatalog-scraper:latest`. The deploy therefore runs `docker pull ghcr.io/<owner>/<repo>/<component>:sha-<7 chars>` (repository name lower-cased, as `docker/metadata-action` pushes it), retags each to `cardcatalog-<component>:latest`, then runs `docker compose up -d --no-build --remove-orphans db api caddy`. Images are pushed with tags `latest` (default branch), `sha-<7>`, and `<version>` and `<major>.<minor>` for `v*.*.*` tags. Deploys use the `deploy-production` concurrency group and run only after the `ci` job (the reusable `ci.yml`) passes.

## Assumptions about other components

- `deploy/api.Dockerfile` and `deploy/scraper.Dockerfile` build from the repo root.
- `tools/spec-check` is a Go module (`go run .`); it reads `SPEC_CHECK_DATABASE_URL` (or `-db`) and skips the migration and seed checks without it.
- CI uses `postgres:18` for the Go service containers, matching the Go test helpers. Scraper tests start their own Postgres through docker (`postgres:18`; `fetch/` uses `postgres:18-alpine`; `extract/` still uses `postgres:17-alpine`) and take their own override variables (`SCRAPER_TEST_DATABASE_URL`, `EXTRACT_TEST_DATABASE_URL`), not `TEST_DATABASE_URL`.
- Go database tests read `TEST_DATABASE_URL`; without it they start their own throwaway Postgres container through docker (and skip if docker is unavailable). CI sets both `TEST_DATABASE_URL` and `DATABASE_URL`.
- Android `app` module outputs `app/app/build/outputs/apk/debug/*.apk`.
