# GitHub automation

## Workflows

- `workflows/ci.yml`: on push and pull request. Path-filtered jobs: `go` (build, vet, test with a Postgres service), `python` (uv sync, ruff, pytest; tests start their own Postgres via docker), `android` (JDK 21, SDK, `test lint assembleDebug`, debug APK artifact), `contracts` (`tools/spec-check` against a clean Postgres), `tools` (matrix over `tools/spec-check` and `tools/fake-openrouter`: `go vet`, `go test -race`), `seeds` (`db/seeds/tests` unit tests, `build.py --check`, then `db/seeds/verify.sh`, which starts its own Postgres container and loads the seeds twice), and `e2e` (`tests/e2e/run.sh` with Go and uv; it starts its own Postgres container; runs after `go` and `python` and is skipped only if one of them failed). `tools/` and `tests/` changes run `tools` and `e2e`; `db/seeds/` changes run `seeds`. Changes under `db/` or `docs/specs/` run every job.
- `workflows/cd.yml`: on `main` and `v*.*.*` tags. Builds `api` and `scraper` images (linux/amd64 and linux/arm64) from `deploy/api.Dockerfile` and `deploy/scraper.Dockerfile` (build context: repo root) and pushes to `ghcr.io/<owner>/<repo>/{api,scraper}`. Tags push the APK to a GitHub release. The deploy job is skipped unless all required secrets exist.
- `dependabot.yml`: weekly updates for Go, uv, Gradle, Docker and Actions.

All workflows default to `contents: read`; jobs raise it only where needed (`packages: write`, `contents: write` for releases). Actions are pinned to exact release tags (Dependabot bumps them); third-party actions (`softprops`, `android-actions`) are not SHA-pinned yet.

golangci-lint is not run: with the default configuration it reports 26 issues in `api/` (errcheck, one staticcheck, one unused) and 4 in `tools/`; add it once those are fixed.

The VM's nightly scraper (`deploy/scripts/nightly.sh`) runs `compose run` without `--build`, so it uses the `cardcatalog-scraper:latest` image that the deploy retagged from the pushed `sha-<7>` image, not a rebuild of the VM checkout.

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

The VM's Compose file must reference the GHCR images and read app secrets (`APP_TOKEN`, `OPENROUTER_API_KEY`, `SNAPSHOT_*`, `DATABASE_URL`) from a `.env` on the VM. They never go through GitHub. The deploy job has `packages: read` and logs in to GHCR with the run's `GITHUB_TOKEN` (sent over SSH stdin, never on a command line); `docker compose pull` depends on this because new GHCR packages are private. The token expires after the run; make the packages public or use a long-lived pull credential on the VM if cron or restarts must pull later.

The VM's Compose file must reference `ghcr.io/<owner>/<repo>/{api,scraper}:${IMAGE_TAG:-latest}`. The deploy exports `IMAGE_TAG=sha-<7 chars>`; without it, `docker compose pull` fetches `latest`, which tag pushes do not update. Deploys use the `deploy-production` concurrency group and run only after the `ci` job (the reusable `ci.yml`) passes.

## Assumptions about other components

- `deploy/api.Dockerfile`, `deploy/scraper.Dockerfile` exist and build from the repo root.
- `tools/spec-check` is a Go module (`go run .`); it reads `DATABASE_URL`.
- `deploy/` does not exist yet, so Dependabot's docker entry errors until it lands.
- CI uses `postgres:18`, matching the Go and scraper test helpers. `scraper/tests/fetch/conftest.py` still starts its own `postgres:17-alpine` and ignores `TEST_DATABASE_URL` (owned by the scraper agent).
- Tests may read `TEST_DATABASE_URL` or `DATABASE_URL`; CI sets both.
- Android `app` module outputs `app/app/build/outputs/apk/debug/*.apk`.
