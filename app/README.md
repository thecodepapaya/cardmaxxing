# CardMaxxing Android app

Kotlin and Jetpack Compose. Gradle modules:

| Module | What it is |
|---|---|
| `core-model` | Model types, ports and `CoreJson` (binding: `docs/specs/phone-data-model.md`) |
| `core-parsing` | Sender admission (with the data pack's two header parts: banks' senders and other businesses'), SMS detection, templates, the structural extractor, scrubbing, the parse pipeline |
| `core-domain` | UPI and cross-sender deduplication, balances, billing cycles, which senders count on a card |
| `core-benefits` | The benefits engine |
| `core-merchant` | Merchant keys, spend categories, user corrections |
| `app` | The Android app: `data` (encrypted Room database), `pack` (the data pack: reading, choosing, storing), `sms`, `llm`, `net`, `ui` |

The `core-*` modules are plain JVM; only `app` needs the Android SDK.

**The data pack** (`docs/specs/data-pack.md`). Card data, lounges, templates, sender lists, merchant rules and codes, exchange rates, prepaid wallets, parse rules and scrub rules are the parts of one pack. The app packages the one in [`data/pack/`](../data/README.md) at the repository root (`core-model` adds it as resources; there is no copy under `app/`), and the daily sync replaces it whole with a newer signed one. Debug builds and tests use whatever is committed there.

## Setup

The app builds with the tools installed on the machine: a JDK 25 (Android Studio's bundled one) and an Android SDK with platform 37.2 and build-tools 36.1.0. `dev/android-env.sh` finds them in the standard places, checks the versions, and never installs anything; `JAVA_HOME` and `ANDROID_HOME` override it. Before any Gradle command, from the repository root (bash or zsh):

```sh
. dev/android-env.sh
cd app
```

- The SDK versions are in `gradle/libs.versions.toml`, the JDK version in `gradle/gradle-daemon-jvm.properties`. If a named version is missing, Gradle itself would download it; the script stops first and says what is missing.
- Gradle's cache is the default `~/.gradle` unless `GRADLE_USER_HOME` is set.
- Bytecode stays at Java 17 (`jvm-target`); `minSdk` 26 and `targetSdk` 37 do not depend on the installed tools.

The launcher icon is the Slant Meter adaptive icon (D79): vector layers in `app/src/main/res/drawable/ic_launcher_*.xml`, wired in `res/mipmap-anydpi/`; `ic_brand_mark.xml` is the bars alone as an asset (in the app, `BrandMark` draws the same bars from theme tokens, D84).

## Build, test, lint

```sh
./gradlew :app:assembleDebug     # debug APK: app/build/outputs/apk/debug/
./gradlew test                   # every JVM unit test (core modules and the app)
./gradlew :app:lintDebug         # Android lint, core modules included
./gradlew :app:recordRoborazziDebug   # JVM screenshots of the Compose UI (app/build/outputs/roborazzi); fails on a blank image
./gradlew :app:connectedDebugAndroidTest  # instrumented tests, on a running emulator or device
```

Contract fixtures in `docs/specs/fixtures` are on the core modules' test classpath. `fixtures/generic/` is generated (`python3 tools/sms-fixture-gen/gen.py`, never edited by hand) and run by `GenericFixturesTest` in `core-parsing`. The app's unit tests that touch
the database run the real Room schema on an in-memory SQLite (`sqlite-bundled-jvm`); the app itself always uses
SQLCipher.

### Your own inbox

`PrivateInboxTest` runs an SMS backup (XML of "SMS Backup & Restore") through the app's own import, parser, database and screens' source, and writes what became of every message. It has no network and no phone model, and is skipped unless `CC_PRIVATE_INBOX` is set.

```sh
CC_PRIVATE_INBOX=/path/to/backup.xml CC_PRIVATE_INBOX_OUT=/a/directory/outside/any/repo \
  ./gradlew :app:testDebugUnitTest --tests '*PrivateInboxTest*' --rerun
```

- It writes `report.txt`, `messages.jsonl` and `events.jsonl` to `CC_PRIVATE_INBOX_OUT`. They are personal data: the test refuses a directory inside a git checkout, and test output has counts only.
- `CC_PRIVATE_INBOX_LIVE_FROM=YYYY-MM-DD` (optional) delivers the messages from that day on one by one, as the receiver does, instead of importing them.

A release build (`./gradlew :app:assembleRelease` or `:app:bundleRelease`) needs the build properties and the signing key below.

## Release signing

**Losing the keystore or its password means the installed app can never be updated.** Android accepts an update only when it is signed with the same key; without it the app must be uninstalled, which erases its data, and installed afresh. Keep both backed up outside the repository.

| File | In git | What it is |
|---|---|---|
| `keystore/cardmaxxing-release.jks` | no (ignored) | The release key: PKCS12, RSA 4096, alias `cardmaxxing`, valid until May 2054 |
| `key.properties` | no (ignored) | `storeFile` (relative to `app/`, or absolute), `storePassword`, `keyAlias`, `keyPassword` |
| `key.properties.example` | yes | Template with placeholders |

- **How it works.** `app/build.gradle.kts` reads `key.properties`; if that file does not exist, it reads the environment variables below. The two are never mixed.
- **No key, no release.** Without a complete configuration, packaging fails (task `checkReleaseSigning`) and says what is missing. It never falls back to the debug key. Debug builds need none of this.
- **Certificate SHA-256** (public, use it to check a keystore or an APK):
  `7A:63:15:B6:0D:6F:49:5F:BB:91:F2:A4:0B:E7:B7:01:E4:62:97:5F:58:A3:10:08:C3:74:67:CC:7F:13:21:87`

### Build and check a release

With the signing files in place, run the `assembleRelease` command under [`ccCatalogKeys`](#cccatalogkeys), and `bundleRelease` with the same properties for the app bundle. Outputs, shown for `versionName` 0.1.0:

| File in `app/build/outputs/` | For | `versionCode` |
|---|---|---|
| `apk/release/cardmaxxing-0.1.0-universal.apk` | any phone (the "fat" APK) | base × 10 |
| `apk/release/cardmaxxing-0.1.0-armeabi-v7a.apk` | 32-bit ARM phones | base × 10 + 1 |
| `apk/release/cardmaxxing-0.1.0-arm64-v8a.apk` | almost every current phone | base × 10 + 2 |
| `apk/release/cardmaxxing-0.1.0-x86.apk` | 32-bit emulators | base × 10 + 3 |
| `apk/release/cardmaxxing-0.1.0-x86_64.apk` | emulators, Chromebooks | base × 10 + 4 |
| `bundle/release/app-release.aab` | Play Store upload; cannot be installed directly | base × 10 |

- **Two runs, not one.** `assembleRelease` and `bundleRelease` must be separate Gradle commands: the Android plugin cannot build a bundle with shrunk resources next to several APKs. Asking for both at once fails with a message that says so. The check looks at the tasks that will run, so abbreviated names (`:app:aR`) are caught too; ask for the bundle by its full name, `bundleRelease`.
- **Version codes.** "Base" is `versionCode` in `app/build.gradle.kts`. A phone can move from the universal APK to its own ABI's, but not back within the same version (Android refuses a lower code). Any APK of the next version updates all of them.
- The checks below (signing, URL, token, catalog keys) run once for all APKs, and again for the bundle.
- Debug builds are not split: always the one `app/build/outputs/apk/debug/app-debug.apk`, with the plain `versionCode`.

Check who signed them:

```sh
for f in app/build/outputs/apk/release/*.apk; do "$ANDROID_HOME/build-tools/36.1.0/apksigner" verify --print-certs "$f"; done
```

A phone or emulator that has the debug build refuses the release APK, because the keys differ. Uninstalling the debug build first erases its data.

### Back up the key

Store `keystore/cardmaxxing-release.jks` (as an attachment) and the contents of `key.properties` in a password manager, or in another encrypted place that is not this machine or this repository. Do it before installing the first release build.

### On a new machine

1. Restore the backup to `app/keystore/cardmaxxing-release.jks` and `app/key.properties`, then `chmod 600` both. If you saved the password but not `key.properties`, copy `key.properties.example` to `key.properties` and fill it in.
2. Check it is the right key: `keytool -list -keystore keystore/cardmaxxing-release.jks` (asks for the password) must show the SHA-256 above.

Do not generate a new keystore for an app that is already installed: its updates would be refused.

### In CI

`.github/workflows/app-release.yml` runs on a `v*` tag (or by hand with a tag name): it builds the APKs and then the bundle, checks the signatures, and publishes a GitHub release with the five APKs, the bundle as `cardmaxxing-<version>.aab` and `SHA256SUMS`. Before tagging, raise `versionCode` and set `versionName` to the tag without its `v`. The repository secrets and variables it needs are listed in [.github/AUTOMATION.md](../.github/AUTOMATION.md#secrets-and-variables).

| Environment variable | Same as |
|---|---|
| `CC_KEYSTORE_FILE` | `storeFile`: path of the keystore on the runner |
| `CC_KEYSTORE_PASSWORD` | `storePassword` |
| `CC_KEY_ALIAS` | `keyAlias` (`cardmaxxing`) |
| `CC_KEY_PASSWORD` | `keyPassword` (the same value as the store password) |

A CI secret holds text only, so store the keystore as base64 (`base64 < keystore/cardmaxxing-release.jks`), decode it to a temporary file in the job and point `CC_KEYSTORE_FILE` at that file.

### Google Play

`.github/workflows/app-play.yml` uploads the bundle of a GitHub release to Google Play with fastlane, without building it again (D120): by hand (a tag, default the newest release, and a track), and after a `v*` tag push, once the release is published, to the internal testing track when the repository variable `PLAY_AUTO_PUBLISH` is `true`. `app-play-promote.yml` moves a tested release to another track. `app-play-listing.yml`, by hand, uploads the store listing.

- **Version code on Play:** the bundle's, base × 10 (`versionCode` 3 is 30).
- **Release notes:** `fastlane/metadata/android/en-US/changelogs/<Play version code>.txt` must exist, 1 to 4 lines starting with `- ` ([fastlane/metadata/README.md](../fastlane/metadata/README.md)). Write it in the commit that raises `versionCode`.
- **Signing:** the release's bundle is signed with the release key above, which Play must know as the upload key. With Play App Signing, Google signs what phones install; unless this same key was uploaded as the app signing key at the first release, a Play install and a GitHub release APK are signed differently and cannot update each other.
- **Before the first run** (Play Console app, first upload by hand, the SMS permissions declaration, service account, secret): [.github/AUTOMATION.md](../.github/AUTOMATION.md#google-play).

## Local or production

One line near the top of `app/build.gradle.kts` decides which API a **debug** build talks to:

```kotlin
val debugApiTarget = ApiTarget.LOCAL        // or ApiTarget.PRODUCTION
```

| Target | API | App token and catalog key |
|---|---|---|
| `LOCAL` (committed default) | `http://10.0.2.2:8080`, this machine's port 8080 as the emulator sees it | the dev stack's published development values; the `cc*` properties below (and `CC_CATALOG_KEYS`) are ignored, and the build warns if any is supplied |
| `PRODUCTION` | `ccApiBaseUrl` | `ccAppToken`, `ccCatalogKeys`; `assembleDebug` and `bundleDebug` fail if any of the three is missing, the URL is not https or is local, or the keys include the test key |

- **Release builds ignore the switch.** They always use the properties. Packaging fails without an https, non-local `ccApiBaseUrl` (task `checkReleaseApiBaseUrl`), when `ccAppToken` is blank or is the committed local dev token (`checkReleaseAppToken`), and without real `ccCatalogKeys` (`checkReleaseCatalogKeys`). It also fails without a signing key (`checkReleaseSigning`, see [Release signing](#release-signing)), and when the bundled data pack is not the one production signed (`checkReleasePack`, [below](#checkreleasepack)). "Local" means `localhost`, loopback or `10.0.2.2`; a release build refuses those at run time too.
- The production hostname is `cardmaxxing.thecodepapaya.dev`, but no build default names it: `PRODUCTION` needs the properties, for example in `~/.gradle/gradle.properties`.
- After switching, erase the app's data (`dev/dev.sh app-reset`). The two servers number their data packs separately, and the app never installs a lower number than it has.
- Plain http is allowed in debug builds only, and only to `10.0.2.2`, `localhost` and `127.0.0.1` (`src/debug/res/xml/network_security_config.xml`).
- Android 17 drops an app's connections to local addresses unless the user granted `ACCESS_LOCAL_NETWORK`. Only the debug manifest declares it, and `dev/dev.sh` grants it on every launch. If you launch from Android Studio instead, grant it once: `adb shell pm grant dev.thecodepapaya.cardmaxxing android.permission.ACCESS_LOCAL_NETWORK`.

### The dev stack

`dev/dev.sh` runs it; the VS Code tasks and Run configurations call the same script. Start an emulator first.

| Command | VS Code task | What it does |
|---|---|---|
| `dev/dev.sh all` | `dev: start everything` | Backend and one scraper run, with the app build alongside; then installs and opens the app |
| `dev/dev.sh up` | `backend: start` | Postgres and the API on `127.0.0.1:8080`, review page on `127.0.0.1:8081` (`owner` / `local-dev-review`) |
| `dev/dev.sh scrape` | `scraper: run once` | One run of the nightly scraper container |
| `dev/dev.sh app-run` | `app: build, install and launch` | The app only |
| `dev/dev.sh app-reset` | `app: erase data and relaunch` | Wipes the app's data on the emulator, so it syncs from scratch |
| `dev/dev.sh stop` | `dev: stop` | Stops and removes the backend's containers, keeps its database |
| `dev/dev.sh down` (or `reset`) | `dev: stop and delete the dev database` | Also deletes the database; follow with `app-reset` |

The commands not listed here (`status`, `logs`, `app-build`, `app-logs`) are in [dev/README.md](../dev/README.md).

- In the Run view, "Everything (API + scraper + app)" does the first row and then follows the API and app logs.
- The stack is `dev/compose.yaml`, Compose project `cardmaxxing-dev`, with its own images, volume and network. It reads nothing from `deploy/.env` or `deploy/secrets`.
- The scraper sees only the synthetic documents and fake model of the end-to-end test. The seeded real issuer sources are switched off before it can start. No OpenRouter key is needed.
- The app syncs on first launch and then daily, so a data pack from a later scraper run shows up after `app-reset`.
- Port 8080 or 8081 already in use (for example by `make api-run`): `up` stops and says so.

## Build properties

Used by release builds and by debug builds targeting `PRODUCTION`. Set each as a Gradle property (`-Pname=value` on the command line, or in `~/.gradle/gradle.properties`). Never commit
a real token or key to the repository.

| Property | Environment fallback | Release | What it is |
|---|---|---|---|
| `ccApiBaseUrl` | none | required; the build fails without it | Base URL of the API (`BuildConfig.API_BASE_URL`), https and not a local address. |
| `ccAppToken` | none | required; the build fails if it is blank or the local dev token | The app token sent to the API (`BuildConfig.APP_TOKEN`). |
| `ccCatalogKeys` | `CC_CATALOG_KEYS` | required; the build fails without it | Ed25519 public keys that data packs are verified against (`BuildConfig.CATALOG_KEYS`). |

### `ccCatalogKeys`

One or more `keyId=base64` pairs, separated by commas, semicolons or whitespace. Each key id is the `key_id` a
signed pack names (data-pack.md section 3; the server's `SNAPSHOT_KEY_ID`), and each value
is the raw 32-byte Ed25519 public key in standard base64 (the server's `SNAPSHOT_PUBLIC_KEY`):

```sh
./gradlew :app:assembleRelease \
  -PccApiBaseUrl=https://api.example.test -PccAppToken=... \
  -PccCatalogKeys='prod-2027-01=<base64 public key>'
```

To rotate the signing key, ship both keys for a while, then drop the old one in a later release once the
server signs with the new key and phones have the release:

```sh
-PccCatalogKeys='prod-2027-01=<old base64>,prod-2027-07=<new base64>'
```

If the Gradle property is not set, the environment variable `CC_CATALOG_KEYS` is read (same format), which suits CI
secrets.

- **Debug builds targeting `LOCAL`** always use the published test key, `test-2026-01=rfL/sxersEFvXr6Kdoo4YglODHBHcsRXqV9ZWrHLEbE=`
  (`docs/specs/fixtures/catalog/test-signing-key.json`). The dev stack, the scraper's tests and the e2e harness sign
  with that key pair, so such a build installs their packs.
- **Release builds, and debug builds targeting `PRODUCTION`,** must be given real keys. Packaging one with no key configured, or with the test key
  (under any key id), fails with a message naming this property (tasks `checkReleaseCatalogKeys`, `checkDebugApiTarget`). At run time a
  release build also refuses the test key.
- A malformed value (not `keyId=base64`, a key that is not 32 bytes, a key id listed twice) fails every build at
  once.
- **A local release build** (to check R8 and the release APK, not to ship) can use a throwaway key that is not the
  test key: `-PccCatalogKeys="local-$(date +%s)=$(head -c 32 /dev/urandom | base64)" -PccApiBaseUrl=https://api.example.invalid -PccAppToken=placeholder`.
  That APK rejects every real pack, which is the point. It still needs the signing key, and `checkReleasePack` (below) refuses a throwaway key: check R8 with the real public key.

### `checkReleasePack`

A release proves that the pack it ships came from production. `data/production-pack.json`, the manifest exactly as
production served it, must verify with one of `ccCatalogKeys`, and its version and every part's hash must be those of
`data/pack/manifest.json`. Without the file the release fails and says so. To make it: deploy, `make pack-refresh`, read the
diff, commit, tag. The same order holds after a part is added or edited:
until production has signed a pack with it, the check fails. Debug builds and tests do not run this check.
