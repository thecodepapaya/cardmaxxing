# GitHub automation

## Workflows

- `workflows/ci.yml`: on push and pull request. Path-filtered jobs: `go` (build, vet, test with a Postgres service), `lint` (`golangci-lint` v2 with the default linters on `api`, `tools/spec-check` and `tools/fake-openrouter`; runs when `api/` or `tools/` change), `python` (uv sync, ruff, pytest; tests start their own Postgres via docker), `android` (JDK 25, the version in `app/gradle/gradle-daemon-jvm.properties`; SDK, `test lint assembleDebug`, debug APK artifact), `contracts` (`tools/spec-check` against a clean Postgres), `tools` (matrix over `tools/spec-check` and `tools/fake-openrouter`: `go vet`, `go test -race`), `seeds` (`db/seeds/tests` unit tests, `build.py --check`, then `db/seeds/verify.sh`, which starts its own Postgres container and loads the seeds twice), and `e2e` (`tests/e2e/run.sh` with Go and uv; it starts its own Postgres container; runs after `go` and `python` and is skipped only if one of them failed). `dev/` changes run only the `android` job, whose `LocalStackContractTest` checks that the app's local API port, app token and catalog key match `dev/compose.yaml`; no CI job starts the dev stack. `tools/` and `tests/` changes run `tools` and `e2e`; `db/seeds/` changes run `seeds`. Changes under `db/` or `docs/specs/` run every job.
- `workflows/cd.yml`: on `main` and `v*.*.*` tags. Builds `api` and `scraper` images (linux/amd64 and linux/arm64) from `deploy/api.Dockerfile` and `deploy/scraper.Dockerfile` (build context: repo root, filtered by the root `.dockerignore` allowlist; build args `VCS_REF`/`SOURCE_URL` become OCI labels) and pushes to `ghcr.io/<owner>/<repo>/{api,scraper}`. Tags attach a debug APK to a GitHub release (release signing is not configured). It is built with the committed `LOCAL` target, so it points at the emulator address `10.0.2.2` and cannot sync on a real phone. That changes when `debugApiTarget` is set to `PRODUCTION` in source and `cd.yml` passes the `cc*` properties (it passes none today), or when signed release builds exist. The deploy job is skipped unless all required secrets exist; when it runs it syncs the Compose files to the VM and calls `deploy/scripts/deploy.sh`, which rolls back automatically if the api is not healthy (below).
- `dependabot.yml`: weekly updates for Go, uv, Gradle, Docker (Dockerfiles and the `tag@digest` pins in `deploy/*.yml` and `dev/compose.yaml`) and Actions.

All workflows default to `contents: read`; jobs raise it only where needed (`packages: write`, `contents: write` for releases). Actions are pinned to exact release tags (Dependabot bumps them); third-party actions (`softprops`, `android-actions`) are not SHA-pinned yet.

golangci-lint runs in the `lint` job (`golangci/golangci-lint-action`, tool pinned to `v2.16.0`, default linters, no config file) and is clean on all three Go modules. To bump it, change `version:` in `ci.yml` and run the same version locally first.

The VM's nightly scraper (`deploy/scripts/nightly.sh`, started by a systemd timer) runs `compose run` without `--build`, so it uses the `cardmaxxing-scraper:latest` image that the deploy retagged from the pushed `sha-<7>` image, not a rebuild of the VM checkout. Compose builds it only if the image is missing (before the first deploy).

## Dependency upkeep

Dependabot (`dependabot.yml`) proposes most updates. What it does not do, or is told not to do:

- **Go toolchain:** all six `go.mod` files (`api`, `tools/spec-check`, `tools/fake-openrouter`, `db/seeds/templates/checker`, `db/seeds/templates-more/{banks,cards}/tools/check`) pin `toolchain go1.27.5`, and Dependabot does not raise `toolchain` lines. Raise all six by hand together with the `golang` image (tag and digest) in `deploy/api.Dockerfile` and `deploy/compose.smoke.yml`, also when Dependabot proposes the image.
- **uv:** one version, in `deploy/scraper.Dockerfile` and in the `version:` of every `astral-sh/setup-uv` step in `ci.yml`. Dependabot raises the image but not `version:`, so change both in the same pull request.
- **Postgres majors** are ignored (a new major needs a data migration). The CI service containers and test helpers name `postgres:18` directly and are changed by hand.
- **Python** stays on 3.12 (`requires-python` in `scraper/pyproject.toml`): only patch releases of the image are proposed.
- **Go modules** `tools/fake-openrouter` and the two under `db/seeds/templates-more` are not listed in `dependabot.yml`: they have no dependencies. Add one there when it gains its first.
- **Deploy-only changes run no CI job:** `deploy/**` is not in `ci.yml`, and no job builds the deploy images. Before merging a change under `deploy/`, run `make smoke`. The `cd.yml` run on `main` builds both images.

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
| `DEPLOY_PATH` | variable | no | Directory on the VM holding `compose.yaml`, `deploy/` and `deploy/.env` + `deploy/secrets/`, default `/opt/cardmaxxing` |

The VM runs the repo's own `compose.yaml` (which includes `deploy/docker-compose.yml`) at `DEPLOY_PATH`. App settings are in `deploy/.env` there and app secrets are files in `deploy/secrets/` (`postgres_password`, `app_token`, `openrouter_api_key`, `review_password`, `snapshot_signing_key`; created on the VM by `deploy/scripts/init-secrets.sh`). They never go through GitHub. The deploy job has `packages: read` and logs in to GHCR with the run's `GITHUB_TOKEN` (sent over SSH stdin, never on a command line) so that `docker pull` works, because new GHCR packages are private. The token expires after the run; make the packages public or use a long-lived pull credential on the VM if something later needs to pull on its own.

Deploy steps:

1. **Sync:** `compose.yaml` and `deploy/` are copied to `DEPLOY_PATH` with `tar` over SSH, excluding `deploy/.env`, `deploy/secrets`, `deploy/backups`, `deploy/state` and `deploy/build`. The VM therefore runs the Compose file and scripts of the same commit as the images. If `DEPLOY_PATH` is a git checkout, `git status` there shows those files as changed until the next `git pull`.
2. **Switch:** `deploy/scripts/deploy.sh pull <owner/repo lower-cased> sha-<7 chars>` pulls `ghcr.io/<repo>/{api,scraper}:sha-<7>`, tags the running images `cardmaxxing-{api,scraper}:previous`, retags the new ones `cardmaxxing-{api,scraper}:latest` (the names the Compose file uses) and runs `docker compose up -d --no-build --remove-orphans --wait --wait-timeout 180 db api`.
3. **Roll back:** if the api is not healthy in time, the script retags `:previous` as `:latest`, starts the stack again and exits 1, which fails the job. `make rollback` on the VM does the same by hand.

Images are pushed with tags `latest` (default branch), `sha-<7>`, and `<version>` and `<major>.<minor>` for `v*.*.*` tags. Deploys use the `deploy-production` concurrency group and run only after the `ci` job (the reusable `ci.yml`) passes.

Workflows are checked with `actionlint` (`docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:latest`), which also runs shellcheck on `run:` scripts.

## Assumptions about other components

- `deploy/api.Dockerfile` and `deploy/scraper.Dockerfile` build from the repo root.
- `tools/spec-check` is a Go module (`go run .`); it reads `SPEC_CHECK_DATABASE_URL` (or `-db`) and skips the migration and seed checks without it.
- CI uses `postgres:18` for the Go service containers, matching the Go test helpers. Scraper tests start their own Postgres through docker (`postgres:18`; `fetch/` and `extract/` use `postgres:18-alpine`) and take their own override variables (`SCRAPER_TEST_DATABASE_URL`, `EXTRACT_TEST_DATABASE_URL`), not `TEST_DATABASE_URL`.
- Go database tests read `TEST_DATABASE_URL`; without it they start their own throwaway Postgres container through docker (and skip if docker is unavailable). CI sets both `TEST_DATABASE_URL` and `DATABASE_URL`.
- Android `app` module outputs `app/app/build/outputs/apk/debug/*.apk`.
