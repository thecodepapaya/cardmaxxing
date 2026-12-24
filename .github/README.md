# GitHub automation

## Workflows

- `workflows/ci.yml`: on push and pull request. On `main` it runs only the `android` job; the server jobs run in CD, all of them, so a fix never ships beside code an earlier failed run left untested. Elsewhere, path-filtered jobs: `go` (build, vet, test with a Postgres service), `lint` (`golangci-lint` v2 with the default linters on `api`, `tools/spec-check` and `tools/fake-openrouter`; runs when `api/` or `tools/` change), `python` (uv sync, ruff, pytest; tests start their own Postgres via docker), `android` (JDK 25, the version in `app/gradle/gradle-daemon-jvm.properties`; SDK, `test lint assembleDebug`, debug APK artifact), `contracts` (`tools/spec-check` against a clean Postgres), `tools` (matrix over `tools/spec-check` and `tools/fake-openrouter`: `go vet`, `go test -race`), `seeds` (`db/seeds/tests` unit tests, `build.py --check`, then `db/seeds/verify.sh`, which starts its own Postgres container and loads the seeds twice), and `e2e` (`tests/e2e/run.sh` with Go and uv; it starts its own Postgres container; runs after `go` and `python` and is skipped only if one of them failed). `dev/` changes run only the `android` job, whose `LocalStackContractTest` checks that the app's local API port, app token and catalog key match `dev/compose.yaml`; no CI job starts the dev stack. `tools/` and `tests/` changes run `tools` and `e2e`; `db/seeds/` changes run `seeds`. `deploy/`, `compose.yaml`, `Makefile` and `.dockerignore` changes run `deploy` (shellcheck, then `deploy/scripts/smoke-deploy.sh`: publish to a throwaway registry, deploy, a broken release that must roll back, the SSH entry point). Changes under `db/` or `docs/specs/` run every job.
- `workflows/cd.yml`: on every push to `main` that touches server files (`api`, `scraper`, `db`, `docs/specs`, `tools`, `tests`, `deploy`, the Compose files or the workflows), and by hand. Runs every server job of `ci.yml`, then publishes three images: `ghcr.io/<owner>/<repo>-api`, `-scraper` and `-deploy` (the Compose files and scripts of that commit). See [How the VM gets a new version](#how-the-vm-gets-a-new-version).
- `workflows/app-release.yml`: on a `v*` tag, or by hand with a tag name. Builds the signed release app and publishes a GitHub release with one APK per CPU type, the universal APK, the AAB and `SHA256SUMS`. Fails at the first step, naming what is missing, if a secret or variable is not set. Android installs an update only if `versionCode` in `app/app/build.gradle.kts` went up, so raise it, and set `versionName` to the tag without its `v` (the workflow checks that), before tagging.
- `dependabot.yml`: weekly updates for Go, uv, Gradle, Docker (Dockerfiles and the `tag@digest` pins in `deploy/*.yml` and `dev/compose.yaml`) and Actions.

All workflows default to `contents: read`; jobs raise it only where needed (`packages: write` for images, `contents: write` for the job that publishes the app release, which sees no signing secret). Actions are pinned to exact release tags (Dependabot bumps them), not to SHAs.

golangci-lint runs in the `lint` job (`golangci/golangci-lint-action`, tool pinned to `v2.16.0`, default linters, no config file) and is clean on all three Go modules. To bump it, change `version:` in `ci.yml` and run the same version locally first.

The VM's nightly scraper runs the `cardmaxxing-scraper:latest` image that the last deploy set, so it always matches the api.

## Dependency upkeep

Dependabot (`dependabot.yml`) proposes most updates. What it does not do, or is told not to do:

- **Go toolchain:** all six `go.mod` files (`api`, `tools/spec-check`, `tools/fake-openrouter`, `db/seeds/templates/checker`, `db/seeds/templates-more/{banks,cards}/tools/check`) pin `toolchain go1.27.5`, and Dependabot does not raise `toolchain` lines. Raise all six by hand together with the `golang` image (tag and digest) in `deploy/api.Dockerfile` and `deploy/compose.smoke.yml`, also when Dependabot proposes the image.
- **uv:** one version, in `deploy/scraper.Dockerfile` and in the `version:` of every `astral-sh/setup-uv` step in `ci.yml`. Dependabot raises the image but not `version:`, so change both in the same pull request.
- **Postgres majors** are ignored (a new major needs a data migration). The CI service containers and test helpers name `postgres:19` directly and are changed by hand.
- **Python** stays on 3.12 (`requires-python` in `scraper/pyproject.toml`): only patch releases of the image are proposed.
- **Go modules** `tools/fake-openrouter` and the two under `db/seeds/templates-more` are not listed in `dependabot.yml`: they have no dependencies. Add one there when it gains its first.
- **`registry:3`** in `deploy/scripts/smoke-deploy.sh` is pinned by digest and raised by hand.
- **Before merging a change under `deploy/`,** run `make smoke` and `make smoke-deploy`. CI runs only the second.

## How the VM gets a new version

There is one deployment, production. The VM fetches new versions itself: a timer checks GHCR every 5 minutes (`AUTO_DEPLOY=pull` in `deploy/.env`) and deploys a commit it has not seen. GitHub holds no key to the VM, and SSH can stay closed to the internet. See the result with `make status` or `journalctl -u cardmaxxing-deploy`.

`deploy/scripts/deploy.sh` on the VM:

1. It pulls the three images of one commit (`sha-<7>`). `deploy:latest` is published last and names that commit, so the VM never mixes two releases.
2. It keeps the running images as `cardmaxxing-{api,scraper}:previous` and a copy of the Compose files, unpacks the new files, retags the new images as `:latest` and runs `docker compose up --no-build --wait`. The API applies migrations and seeds as it starts.
3. If the api is not healthy within 180 s, it puts the previous images and files back and exits 1. That commit is not tried again; push a fix.

`deploy/.env`, secrets, backups and state on the VM are never touched. Changes to `deploy/systemd/` take effect after running `deploy/scripts/bootstrap-vm.sh` again.

**Packages:** published from this public repository with `GITHUB_TOKEN`, so they are public and the VM needs no login. If they are ever private, run `docker login ghcr.io` on the VM with a classic token that has only `read:packages` (GHCR does not accept fine-grained tokens).

**CPU type:** images are built for `linux/arm64` on a native arm64 runner. If the VM is ever x86, set the repository variable `IMAGE_ARCH=amd64`.

### Optional: let GitHub push the deploy over SSH

Deploys then start at once and their result shows in the GitHub run, but GitHub holds a key and port 22 must be open to its runners. Without the variable below, the `deploy` job is skipped, not failed.

1. Make a key only for this: `ssh-keygen -t ed25519 -N '' -C github-cd -f github-cd`.
2. Add its public half to the VM user's `~/.ssh/authorized_keys`, on one line. The key can then only run `deploy sha-<commit>`, for images published from `IMAGE_REPO`:

   ```
   restrict,command="/opt/cardmaxxing/deploy/scripts/cd-ssh.sh" ssh-ed25519 AAAA... github-cd
   ```
3. Set the `DEPLOY_*` secrets below and the variable `DEPLOY_MODE=ssh`.
4. On the VM set `AUTO_DEPLOY=off` in `deploy/.env` and run `deploy/scripts/bootstrap-vm.sh`.

## Secrets and variables

All are repository-level: Settings → Secrets and variables → Actions, or `gh secret set NAME` / `gh variable set NAME`. No GitHub environments are used. CI, image publishing and the VM's own deploys need none.

App release (`app-release.yml`), all required:

| Name | Kind | What it is |
|---|---|---|
| `CC_KEYSTORE_BASE64` | secret | The release keystore: `base64 < release.keystore` |
| `CC_KEYSTORE_PASSWORD`, `CC_KEY_ALIAS`, `CC_KEY_PASSWORD` | secret | As in `app/key.properties` |
| `CC_APP_TOKEN` | secret | Contents of `deploy/secrets/app_token` on the VM. It ends up inside the public APK, so it only keeps casual callers out |
| `CC_API_BASE_URL` | variable | `https://` and `API_HOST` |
| `CC_CATALOG_KEYS` | variable | `<SNAPSHOT_KEY_ID>=<SNAPSHOT_PUBLIC_KEY>` from `deploy/.env` on the VM |

Deploy over SSH, only with `DEPLOY_MODE=ssh`:

| Name | Required | What it is |
|---|---|---|
| `DEPLOY_HOST`, `DEPLOY_USER` | yes | VM address and SSH user |
| `DEPLOY_SSH_KEY` | yes | Private half of the `github-cd` key |
| `DEPLOY_KNOWN_HOSTS` | yes | Output of `ssh-keyscan -t ed25519 HOST`, compared with `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub` on the VM |
| `DEPLOY_PORT` | no | SSH port, default 22 |

The server's own secrets are files on the VM, made there by `deploy/scripts/init-secrets.sh`; they never go through GitHub.

Check workflow changes with `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:latest`, which also runs shellcheck on `run:` scripts.

## Assumptions about other components

- `deploy/api.Dockerfile` and `deploy/scraper.Dockerfile` build from the repo root.
- `tools/spec-check` is a Go module (`go run .`); it reads `SPEC_CHECK_DATABASE_URL` (or `-db`) and skips the migration and seed checks without it.
- CI uses `postgres:19` for the Go service containers, matching the Go test helpers. Scraper tests start their own Postgres through docker (`postgres:19`; `fetch/` and `extract/` use `postgres:19-alpine`) and take their own override variables (`SCRAPER_TEST_DATABASE_URL`, `EXTRACT_TEST_DATABASE_URL`), not `TEST_DATABASE_URL`.
- Go database tests read `TEST_DATABASE_URL`; without it they start their own throwaway Postgres container through docker (and skip if docker is unavailable). CI sets both `TEST_DATABASE_URL` and `DATABASE_URL`.
- Android `app` module outputs `app/app/build/outputs/apk/debug/*.apk`.
