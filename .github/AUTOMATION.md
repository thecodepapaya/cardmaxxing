# GitHub automation

## Workflows

- `workflows/ci.yml`: on push and pull request. On `main`, a push that starts CD runs only the `android` job here; the server jobs run in CD, all of them, so a fix never ships beside code an earlier failed run left untested. Everything else runs path-filtered jobs: `go` (build, vet, test with a Postgres service), `lint` (`golangci-lint` v2 with the default linters on `api`, `tools/spec-check` and `tools/fake-openrouter`; runs when `api/` or `tools/` change), `python` (uv sync, ruff, pytest; tests start their own Postgres via docker), `android` (JDK 25, the version in `app/gradle/gradle-daemon-jvm.properties`; SDK, `test lint assembleDebug`, debug APK artifact), `contracts` (`check-migrations.sh`, then `tools/spec-check` against a clean Postgres), `tools` (matrix over `tools/spec-check` and `tools/fake-openrouter`: `go vet`, `go test -race`), `seeds` (`db/seeds/tests` unit tests, `build.py --check`, then `db/seeds/verify.sh`, which starts its own Postgres container and loads the seeds twice), and `e2e` (`tests/e2e/run.sh` with Go and uv; it starts its own Postgres container; runs after `go` and `python` and is skipped only if one of them failed). `dev/` changes run only the `android` job, whose `LocalStackContractTest` checks that the app's local API port, app token and catalog key match `dev/compose.yaml`; no CI job starts the dev stack. `tools/` and `tests/` changes run `tools` and `e2e`; `db/seeds/` changes run `seeds`; `data/` changes run `go`, `python` (with `pack-bundle --check`), `contracts`, `tools`, `e2e`, for `data/pack/` `seeds`, and `android`, because only the app's tests read `data/pack/` as a phone does; on `main` CD runs that one too, before it publishes. `deploy/`, `compose.yaml`, `Makefile` and `.dockerignore` changes run `deploy` (shellcheck, then `deploy/scripts/smoke-deploy.sh`: publish to a throwaway registry, deploy, broken and interrupted releases, failures before the switch, locks, rollback). Changes under `db/` or `docs/specs/` run every job.
- `workflows/cd.yml`: on every push to `main` that changes what the VM runs (`api`, `scraper`, `db`, `data`, `deploy` without its README and smoke tests, `compose.yaml`, `Makefile`, `.dockerignore`, `cd.yml`), and by hand. The same list is in `ci.yml` (step `f`); change both. A run by hand on another branch tests and publishes nothing. Runs every server job of `ci.yml`, then publishes three images: `ghcr.io/<owner>/<repo>-api`, `-scraper` and `-deploy` (the Compose files and scripts of that commit). See [How the VM gets a new version](#how-the-vm-gets-a-new-version).
- `check-migrations.sh`: fails on `DROP` or `RENAME` in a migration, because a rollback keeps the new schema. If the previous release still works after it, say so in the file, `-- destructive-ok: <why>`, and it only warns.
- `workflows/app-release.yml`: on a `v*` tag, or by hand with a tag name (an existing tag is built from its own commit, a new one from the chosen branch). Only commits on `main` are released, and an existing release is never changed unless a run by hand ticks `replace_files`. A tag from `v0.1.3` on is refused while a file of `scraper/scraper/pack/released/` is missing or empty ([data-pack.md](../docs/specs/data-pack.md) section 4). Versions below 1.0.0 are published as pre-releases titled "(beta)". A run by hand with `dry_run` builds and checks everything, then creates and deletes an empty draft release to test the permission, and publishes nothing. For a new tag, GitHub refuses the release (403, "Resource not accessible by integration") if the workflow files on `main` changed after the chosen commit, and `GITHUB_TOKEN` cannot be allowed to; push the tag yourself and run again, because an existing tag does not have this limit. Builds the signed release app and publishes a GitHub release with one APK per CPU type, the universal APK, the AAB and `SHA256SUMS`. Fails at the first step, naming what is missing, if a secret or variable is not set, and before publishing if the APKs or the AAB are not signed with the expected certificate. After a tag push its last job hands the release to `app-play.yml` (see below); a run by hand never uploads to Play. Android installs an update only if `versionCode` in `app/app/build.gradle.kts` went up, so raise it, and set `versionName` to the tag without its `v` (the workflow checks that), before tagging.
- `workflows/app-play.yml`: uploads a GitHub release's app bundle to Google Play with fastlane (`fastlane/Fastfile`, version pinned in `Gemfile`). It builds, tests and signs nothing (D120), and does not wait for `ci.yml`, which runs every job on the tag beside the release: see that CI is green before tagging, and before a release goes to production. It downloads `cardmaxxing-<versionName>.aab` and `SHA256SUMS` from the release and checks the checksum, the signing certificate, and that the bundle's version code is `versionCode` × 10 of the tagged source (read with `bundletool`, pinned by version and SHA-256 in the workflow; Dependabot does not raise it). Before downloading it fails if Play already has this version code or a higher one, or if the tag has no changelog file. On a `v*` tag push, `app-release.yml` calls it as its last job, after the release is published: the internal testing track, only when the variable `PLAY_AUTO_PUBLISH` is `true`, else the job is skipped. By hand: the release tag (empty: the newest), the track (`internal`, `beta`, `production`) and the release status (`completed`, `draft`). See [Google Play](#google-play).
- `workflows/app-play-promote.yml`: by hand, moves a release that is already on Play from `internal` or `beta` to `beta` or `production`. Builds nothing; asks for the Play version code as a check.
- `workflows/app-play-listing.yml`: by hand, uploads the store listing (title, descriptions, icon, feature graphic, phone screenshots) from `fastlane/metadata/android/en-US/`. With `dry_run` Google Play checks it and nothing is saved. See [Google Play](#google-play).
- `dependabot.yml`: weekly updates for Go, uv, Gradle, Docker (Dockerfiles and the `tag@digest` pins in `deploy/*.yml` and `dev/compose.yaml`) and Actions.

All workflows default to `contents: read`; jobs raise it only where needed (`packages: write` for images, `contents: write` for the job that publishes the app release, which sees no signing secret). The job that holds `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON` for a release sees no signing secret either: `app-release.yml` passes the called `app-play.yml` that one secret. In `cd.yml`, `app-release.yml` and the three `app-play` workflows, whose jobs can publish packages or see signing or Play secrets, actions are pinned to commit SHAs with the version in a comment; in `ci.yml`, which has neither, to exact release tags. Dependabot bumps both, and the comment with the SHA.

Not done yet: signed build provenance for the images (`actions/attest-build-provenance`). It needs `id-token: write` and `attestations: write`, and is only useful once the VM checks it.

golangci-lint runs in the `lint` job (`golangci/golangci-lint-action`, tool pinned to `v2.16.0`, default linters, no config file) and is clean on all three Go modules. To bump it, change `version:` in `ci.yml` and run the same version locally first.

The VM's nightly scraper runs the `cardmaxxing-scraper:latest` image that the last deploy set, so it always matches the api.

## Dependency upkeep

Dependabot (`dependabot.yml`) proposes most updates. What it does not do, or is told not to do:

- **Go toolchain:** all six `go.mod` files (`api`, `tools/spec-check`, `tools/fake-openrouter`, `db/seeds/templates/checker`, `db/seeds/templates-more/{banks,cards}/tools/check`) pin `toolchain go1.27.5`, and Dependabot does not raise `toolchain` lines. Raise all six by hand together with the `golang` image (tag and digest) in `deploy/api.Dockerfile` and `deploy/compose.smoke.yml`, also when Dependabot proposes the image.
- **uv:** one version, in `deploy/scraper.Dockerfile` and in the `version:` of every `astral-sh/setup-uv` step in `ci.yml`. Dependabot raises the image but not `version:`, so change both in the same pull request.
- **Postgres majors** are ignored (a new major needs a data migration). The CI service containers and test helpers name `postgres:19` directly and are changed by hand.
- **Python** stays on 3.15 (`requires-python` in `scraper/pyproject.toml`): only patch releases of the image are proposed.
- **Go modules** `tools/fake-openrouter` and the two under `db/seeds/templates-more` are not listed in `dependabot.yml`: they have no dependencies. Add one there when it gains its first.
- **`registry:3`** in `deploy/scripts/smoke-deploy.sh` is pinned by digest and raised by hand.
- **Before merging a change under `deploy/`,** run `make smoke` and `make smoke-deploy`. CI runs only the second.

## How the VM gets a new version

There is one deployment, production. The VM fetches new versions itself: a timer checks GHCR every 5 minutes (`AUTO_DEPLOY=pull` in `deploy/.env`) and deploys a commit it has not seen. GitHub holds no key to the VM, and SSH can stay closed to the internet. See the result with `make status` or `journalctl -u cardmaxxing-deploy`.

`deploy/scripts/deploy.sh` on the VM:

1. **Prepare,** while the old version keeps running. It checks free disk space (1 GB, `DEPLOY_MIN_FREE_MB`), pulls the three images of one commit (`sha-<7>`; `deploy:latest` is published last and names that commit, so the VM never mixes two releases), unpacks the Compose files to a staging directory, checks them and dumps the database.
2. **Switch.** It keeps the running images as `cardmaxxing-{api,scraper}:previous` with a copy of the Compose files, but only if that version was healthy. Then it moves the new files into place, retags the new images as `:latest` and runs `docker compose up --no-build --wait`. The API applies migrations and seeds as it starts.
3. **Roll back** if the api is not healthy within 180 s: it puts the last healthy images and files back and exits 1.
4. **Data pack.** After either, `scraper pack` makes the pack that version calls for (D105). A failure is logged and shown by `make status`, and never fails the deploy. The timer makes the pack too when none was tried for the running version, which happens after the deploy that brought this step.

What is tried again:

- **Never** a commit that was unhealthy or whose files are broken: push a fix.
- **At the next timer runs, 12 at most,** one that stopped in step 1 for a reason that can pass: registry, disk space, backup. An interrupted deploy is resumed too.
- **Not an older commit:** re-running an old CD run publishes its commit as `deploy:latest` again, but the VM sees the lower run number (label `cardmaxxing.run`) and ignores it. To go back on purpose, use `deploy.sh pull sha-<older>`; it stays in force until a commit newer than any published so far.
- The run number restarts at 1 if `cd.yml` is renamed. Then delete the `auto_run=` line from `deploy/state/deploy.status` on the VM.

A deploy and the nightly run never overlap: each waits for the other. `deploy/.env`, secrets, backups and state on the VM are never touched. Changes to `deploy/systemd/` take effect after running `deploy/scripts/bootstrap-vm.sh` again.

**Packages:** published from this public repository with `GITHUB_TOKEN`, so they are public. The VM pulls without a login first and falls back to the user's own `docker login`, which it never changes. If they are ever private, run `docker login ghcr.io` on the VM with a classic token that has only `read:packages` (GHCR does not accept fine-grained tokens).

**CPU type:** images are built for `linux/arm64` on a native arm64 runner. If the VM is ever x86, set the repository variable `IMAGE_ARCH=amd64`.

## Secrets and variables

All are repository-level: Settings → Secrets and variables → Actions, or `gh secret set NAME` / `gh variable set NAME`. No GitHub environments are used. CI, image publishing and the VM's own deploys need none.

App release (`app-release.yml`), all required except the last:

| Name | Kind | What it is |
|---|---|---|
| `CC_KEYSTORE_BASE64` | secret | The release keystore: `base64 < release.keystore` |
| `CC_KEYSTORE_PASSWORD`, `CC_KEY_ALIAS`, `CC_KEY_PASSWORD` | secret | As in `app/key.properties` |
| `CC_APP_TOKEN` | secret | Contents of `deploy/secrets/app_token` on the VM. It ends up inside the public APK, so it only keeps casual callers out |
| `CC_API_BASE_URL` | variable | `https://` and `API_HOST` |
| `CC_CATALOG_KEYS` | variable | `<SNAPSHOT_KEY_ID>=<SNAPSHOT_PUBLIC_KEY>` from `deploy/.env` on the VM |
| `CC_SIGNING_CERT_SHA256` | variable, optional | SHA-256 of the signing certificate (public). Default, in the workflow: `7A:63:15:B6:0D:6F:49:5F:BB:91:F2:A4:0B:E7:B7:01:E4:62:97:5F:58:A3:10:08:C3:74:67:CC:7F:13:21:87` |

Google Play (`app-play.yml`, `app-play-promote.yml`, `app-play-listing.yml`). None needs a signing secret; `app-play.yml` also reads the optional variable `CC_SIGNING_CERT_SHA256` above:

| Name | Kind | What it is |
|---|---|---|
| `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON` | secret | The whole JSON key file of the Google Cloud service account that may release this app (see [Google Play](#google-play)) |
| `PLAY_AUTO_PUBLISH` | variable, optional | `true`: the release made by pushing a `v*` tag is also uploaded to the internal testing track. Unset or anything else: only runs by hand upload |

Set `CC_API_BASE_URL` and release the app only after [TLS to the VM](../deploy/README.md#tls-to-the-vm) is set up.

The server's own secrets are files on the VM, made there by `deploy/scripts/init-secrets.sh`; they never go through GitHub.

Recommended for `main` (Settings → Rules → Rulesets; not set by anything here): block force pushes and deletion, and require pull requests with the CI checks if anyone else gets write access. What reaches `main` runs on the VM minutes later.

Check workflow changes with `docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:latest`, which also runs shellcheck on `run:` scripts.

## Google Play

Set up the way the owner's Calorify project does it (D101): fastlane `2.237.0` through Bundler, lanes in `fastlane/Fastfile`.

**Version code.** Play sees `versionCode` × 10 (the bundle's code, see [app/README.md](../app/README.md#build-and-check-a-release)): `versionCode` 3 is 30. Each release needs `fastlane/metadata/android/en-US/changelogs/<that number>.txt` ([rules](../fastlane/metadata/README.md)), written in the commit that raises `versionCode`.

**Once, in Play Console and Google Cloud, before the first run** (nothing here can do these):

1. Create the app with package name `dev.thecodepapaya.cardmaxxing` and finish the "Set up your app" tasks (privacy policy: `https://cardmaxxing.thecodepapaya.dev/privacy-policy.html`, data safety, content rating and the rest).
2. Create the first internal testing release by hand and upload an app bundle there (the `.aab` of a GitHub release will do). The API cannot create an app or its first upload. Later uploads need a higher version code.
3. Decide Play App Signing at that first release; it cannot be changed afterwards. Either let Google create the app signing key (then an app installed from Play and an APK from a GitHub release are signed differently, and a phone cannot switch between them without uninstalling), or choose to use your own key and upload `app/keystore/cardmaxxing-release.jks`, so both stay the same app. Either way the bundles this workflow uploads are signed with that keystore, which must be the upload key Play expects: SHA-256 `7A:63:15:B6:...:21:87`, in full in the table above.
4. Declare the SMS permissions: App content → Permissions Declaration Form, core functionality "SMS-based money management". The app requests `READ_SMS` and `RECEIVE_SMS` without being the default SMS app, which Play allows only under that exception and only after its review. Testing tracks are not exempt: Google's help says the form applies to an active bundle "including releases on the Open, Closed, or Internal test tracks" and that "you cannot publish any changes to your app" until it is resolved, and review "may require up to several weeks" (https://support.google.com/googleplay/android-developer/answer/9214102, policy and the exception list: https://support.google.com/googleplay/android-developer/answer/10208820).
5. Add testers to the internal testing track.
6. In Google Cloud: a project with the Google Play Android Developer API enabled, a service account, and a JSON key for it. In Play Console → Users and permissions: invite the service account's email and give it this app with the release permissions (Admin is the simple choice; the Calorify service account can be reused by giving it this app).
7. In GitHub: `gh secret set GOOGLE_PLAY_SERVICE_ACCOUNT_JSON < key.json`, then delete the file. When a run by hand has worked, `gh variable set PLAY_AUTO_PUBLISH --body true`.

**Run it.** The release comes first. Actions → "App Play" → Run workflow on `main` (or `gh workflow run app-play.yml -f tag=v0.1.6 -f track=internal -f release_status=completed`; without `tag`, the newest release). While Play Console still shows the app as a draft (nothing reviewed yet), the API accepts only `release_status=draft`, and the release is then sent from Play Console; keep `PLAY_AUTO_PUBLISH` off until `completed` works. **When the upload after a tag fails**, the GitHub release is already out and stays. The "App release" run turns red in its "Google Play" job alone, with "Build and sign" and "Publish the GitHub release" green. "Re-run failed jobs" repeats only the upload (also when a newer App Play run cancelled it while it waited). "Already active on Google Play" on a re-run means that the first upload went through. A re-run uses the tagged commit's workflow and lanes, so if the fault is there, fix it on `main` and run "App Play" by hand with the tag. To move a tested release on: "App Play promote".

**Store listing.** Only "App Play listing" uploads it; releases never do. Actions → "App Play listing" → Run workflow on `main` (or `gh workflow run app-play-listing.yml -f dry_run=true` to check first). It overwrites the `en-US` listing in Play Console with the files in `fastlane/metadata/android/en-US/`, so edit those files, not Play Console. Images Play already has are not uploaded again. It needs a release on any track, so run "App Play" (or the first upload by hand) before it.

**Locally** (Ruby and Bundler already installed; gems go to the gitignored `vendor/bundle`):

```sh
bundle config set --local path vendor/bundle && bundle install
bundle exec fastlane android validate_changelog   # needs no credentials
bundle exec fastlane android validate_listing     # needs no credentials
```

The other lanes call Google Play and need `SUPPLY_JSON_KEY_DATA` (the JSON key's text); run them in the workflow.

## Assumptions about other components

- `deploy/api.Dockerfile` and `deploy/scraper.Dockerfile` build from the repo root.
- `tools/spec-check` is a Go module (`go run .`); it reads `SPEC_CHECK_DATABASE_URL` (or `-db`) and skips the migration and seed checks without it.
- CI uses `postgres:19` for the Go service containers, matching the Go test helpers. Scraper tests start their own Postgres through docker (`postgres:19`; `fetch/` and `extract/` use `postgres:19-alpine`) and take their own override variables (`SCRAPER_TEST_DATABASE_URL`, `EXTRACT_TEST_DATABASE_URL`), not `TEST_DATABASE_URL`.
- Go database tests read `TEST_DATABASE_URL`; without it they start their own throwaway Postgres container through docker (and skip if docker is unavailable). CI sets both `TEST_DATABASE_URL` and `DATABASE_URL`.
- Android `app` module outputs `app/app/build/outputs/apk/debug/*.apk`.
