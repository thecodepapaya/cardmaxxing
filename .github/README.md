# GitHub automation

## Workflows

- `workflows/ci.yml`: on push and pull request. Path-filtered jobs: `go` (build, vet, test with a Postgres service), `python` (uv sync, ruff, pytest with Postgres), `android` (JDK 21, SDK, `test lint assembleDebug`, debug APK artifact), `contracts` (`tools/spec-check` against a clean Postgres). Changes under `db/` or `docs/specs/` run every job.
- `workflows/cd.yml`: on `main` and `v*.*.*` tags. Builds `api` and `scraper` images (linux/amd64 and linux/arm64) from `deploy/api.Dockerfile` and `deploy/scraper.Dockerfile` (build context: repo root) and pushes to `ghcr.io/<owner>/<repo>/{api,scraper}`. Tags push the APK to a GitHub release. The deploy job is skipped unless all required secrets exist.
- `dependabot.yml`: weekly updates for Go, uv, Gradle, Docker and Actions.

All workflows default to `contents: read`; jobs raise it only where needed (`packages: write`, `contents: write` for releases). Actions are pinned to major versions.

## Secrets and variables

None are needed for CI or for image publishing (`GITHUB_TOKEN` is used). CI uses a throwaway Postgres password that guards nothing.

Deploy (repository or `production` environment secrets; create the `production` environment and add required reviewers if wanted):

| Name | Kind | Required | Meaning |
|---|---|---|---|
| `DEPLOY_HOST` | secret | yes | VM hostname or IP |
| `DEPLOY_USER` | secret | yes | SSH user |
| `DEPLOY_SSH_KEY` | secret | yes | Private key (PEM/OpenSSH) for that user |
| `DEPLOY_PORT` | secret | no | SSH port, default 22 |
| `DEPLOY_KNOWN_HOSTS` | secret | no | `known_hosts` line(s); if unset, the host key is scanned on first use (weaker) |
| `DEPLOY_PATH` | variable | no | Directory on the VM holding the Compose file and `.env`, default `/opt/cc-compare` |

The VM's Compose file must reference the GHCR images and read app secrets (`APP_TOKEN`, `OPENROUTER_API_KEY`, `SNAPSHOT_*`, `DATABASE_URL`) from a `.env` on the VM. They never go through GitHub. The deploy job logs in to GHCR with the run's `GITHUB_TOKEN`, which expires after the run; make the packages public or use a long-lived pull credential on the VM if cron or restarts must pull later.

## Assumptions about other components

- `deploy/api.Dockerfile`, `deploy/scraper.Dockerfile` exist and build from the repo root.
- `tools/spec-check` is a Go module (`go run .`), a uv project (`python -m spec_check`) or has `run.sh`; it reads `DATABASE_URL`.
- Tests may read `TEST_DATABASE_URL` or `DATABASE_URL`; CI sets both.
- Android `app` module outputs `app/app/build/outputs/apk/debug/*.apk`.
