# CardMaxxing Android app

Kotlin and Jetpack Compose. Gradle modules:

| Module | What it is |
|---|---|
| `core-model` | Model types, ports and `CoreJson` (binding: `docs/specs/phone-data-model.md`) |
| `core-parsing` | SMS detection, templates, scrubbing, the parse pipeline |
| `core-domain` | UPI deduplication, balances, billing cycles |
| `core-benefits` | The benefits engine |
| `core-merchant` | Merchant keys, spend categories, user corrections |
| `app` | The Android app: `data` (encrypted Room database), `sms`, `llm`, `net`, `ui` |

The `core-*` modules are plain JVM; only `app` needs the Android SDK.

## Setup

The app builds with JDK 21 and the Android SDK (platform and build-tools 37). On the original machine they lived under `.tools/` (gitignored); that folder was deleted on 2026-12-24, so install them again (or point the variables elsewhere) first. Before any Gradle command, from the
repository root:

```sh
export JAVA_HOME=$PWD/.tools/jdk/Contents/Home ANDROID_HOME=$PWD/.tools/android-sdk \
       GRADLE_USER_HOME=$PWD/.tools/gradle-home PATH=$PWD/.tools/jdk/Contents/Home/bin:$PATH
cd app
```

The launcher icon is the Slant Meter adaptive icon (D79): vector layers in `app/src/main/res/drawable/ic_launcher_*.xml`, wired in `res/mipmap-anydpi/`; `ic_brand_mark.xml` is the bars alone as an asset (in the app, `BrandMark` draws the same bars from theme tokens, D84).

## Build, test, lint

```sh
./gradlew :app:assembleDebug     # debug APK: app/build/outputs/apk/debug/
./gradlew test                   # every JVM unit test (core modules and the app)
./gradlew :app:lintDebug         # Android lint, core modules included
./gradlew :app:recordRoborazziDebug   # JVM screenshots of the Compose UI (app/build/outputs/roborazzi); fails on a blank image
./gradlew :app:connectedDebugAndroidTest  # instrumented tests, on a running emulator or device
```

Contract fixtures in `docs/specs/fixtures` are on the core modules' test classpath. The app's unit tests that touch
the database run the real Room schema on an in-memory SQLite (`sqlite-bundled-jvm`); the app itself always uses
SQLCipher.

A release build (`./gradlew :app:assembleRelease` or `:app:bundleRelease`) needs the properties below.

## Build properties

Set each as a Gradle property (`-Pname=value` on the command line, or in `~/.gradle/gradle.properties`). Never commit
a real token or key to the repository.

| Property | Environment fallback | Debug default | Release | What it is |
|---|---|---|---|---|
| `ccApiBaseUrl` | none | `http://10.0.2.2:8080` (the emulator's host) | required | Base URL of the API (`BuildConfig.API_BASE_URL`). Release builds refuse plain `http`. |
| `ccAppToken` | none | empty | required | The app token sent to the API (`BuildConfig.APP_TOKEN`). |
| `ccCatalogKeys` | `CC_CATALOG_KEYS` | the published test key | required; the build fails without it | Ed25519 public keys that catalog snapshots are verified against (`BuildConfig.CATALOG_KEYS`). |

### `ccCatalogKeys`

One or more `keyId=base64` pairs, separated by commas, semicolons or whitespace. Each key id is the `key_id` a
snapshot's signature envelope names (catalog-schema.md section 6; the server's `SNAPSHOT_KEY_ID`), and each value
is the raw 32-byte Ed25519 public key in standard base64 (the server's `SNAPSHOT_PUBLIC_KEY`):

```sh
./gradlew :app:assembleRelease \
  -PccApiBaseUrl=https://api.example.test -PccAppToken=... \
  -PccCatalogKeys='prod-2027-01=<base64 public key>'
```

To rotate the signing key, ship both keys for a while, then drop the old one in a later release once every
published snapshot is signed with the new key:

```sh
-PccCatalogKeys='prod-2027-01=<old base64>,prod-2027-07=<new base64>'
```

If the Gradle property is not set, the environment variable `CC_CATALOG_KEYS` is read (same format), which suits CI
secrets.

- **Debug builds** default to the published test key, `test-2026-01=rfL/sxersEFvXr6Kdoo4YglODHBHcsRXqV9ZWrHLEbE=`
  (`docs/specs/fixtures/catalog/test-signing-key.json`). The scraper's tests and the e2e harness sign with that key
  pair, so a debug build installs their snapshots. Setting `ccCatalogKeys` replaces the default.
- **Release builds** must be given real keys. Packaging a release with no key configured, or with the test key
  (under any key id), fails with a message naming this property (task `checkReleaseCatalogKeys`). At run time a
  release build also refuses the test key.
- A malformed value (not `keyId=base64`, a key that is not 32 bytes, a key id listed twice) fails every build at
  once.
- **A local release build** (to check R8 and the release APK, not to ship) can use a throwaway key that is not the
  test key: `-PccCatalogKeys="local-$(date +%s)=$(head -c 32 /dev/urandom | base64)" -PccApiBaseUrl=https://api.example.invalid`.
  That APK rejects every real snapshot, which is the point.
