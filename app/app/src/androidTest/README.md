# Instrumented tests (Android emulator)

These tests run inside the installed debug app on an Android emulator and cover what needs a real Android runtime:
start-up, SQLCipher with an Android Keystore-wrapped key, SMS from the emulated modem, the SMS content provider,
WorkManager, ML Kit on a device without Gemini Nano, the HTTP client, and Room transactions on the SQLCipher driver.
All SMS text is synthetic (the fictional bank "NWB" of the golden data pack, `docs/specs/fixtures/pack`). No test talks to a real API:
the network tests start a MockWebServer on `127.0.0.1` inside the test process.

| Class | What it proves |
|---|---|
| `T1LaunchTest` | The app process and `MainActivity` start and the first screen renders text; still resumed after 3 s. |
| `T2EncryptedStorageTest` | SQLCipher opens; passphrase wrapped by a non-exportable 256-bit Keystore key; no `SQLite format 3` header; a marker row is not in plaintext in the db/WAL files; the file does not open as plain SQLite; `FLAG_ALLOW_BACKUP` is off in the installed package; in a second process (orchestrator) the same passphrase unwraps and the marker row is read back. |
| `T3SmsReceiverTest` | `sms send` on the emulator console makes the modem deliver SMS with an alphanumeric sender (`AD-NWBCRD`); Android's telephony stack broadcasts `SMS_RECEIVED`; the registered sender's spend is stored, parsed by a template into a `Spend` (amount, card, merchant); unregistered, promotional and OTP messages are not stored. |
| `T4InboxBackfillTest` | Rows inserted into `content://sms/inbox` (shell user, `content insert`) are read by `InboxBackfillWorker`; matched -> parsed, unmatched -> queued for consent, unregistered/promotional/OTP -> not stored. |
| `T5WorkManagerSyncTest` | `DailySyncWorker` against a mock API installs the golden data pack and refuses one whose signature is not over its manifest (nothing changes); the pack's new template enqueues the re-parse, which `SmsBatchWorker` runs through the WorkManager test driver and parses the waiting message. An 8 MiB part is stored and read back. |
| `T6OnDeviceLlmTest` | ML Kit / Gemini Nano reports `UNAVAILABLE` without throwing; `extract` returns null; `ModelDownloadWorker` succeeds; an unmatched message falls through to the consent stage. |
| `T7BackendTemplatingTest` | Nothing is sent before consent; after consent only `sender_id`, `scrubbed_text` (passes `ScrubbedPayloadGuard`, no card digits or amount), the hint and the hash of the scrub rules go out; the returned template is tested against the original SMS, stored and used; a template that does not parse the original is refused and not stored. |
| `T8RoomTransactionTest` | Nested write transactions on the real SQLCipher driver: `CategoryOverrideRepository.save` commits the override row and the re-categorised spends together; a throw after inner DAO writes rolls all of them back. |

The orchestrator (`execution = "ANDROIDX_TEST_ORCHESTRATOR"`) runs every test method in its own process; T2 relies
on that for its process-restart check. Package data is not cleared between tests, so the tests use unique synthetic
text per run. The Gradle task uninstalls the app after the run.

## Emulator and tools

The tests use the machine's own Android Studio, SDK and emulator; nothing is installed into the repo. From the repo root:

```sh
. dev/android-env.sh      # JAVA_HOME, ANDROID_HOME, and adb on PATH
REPO=$PWD
adb devices               # one emulator, API 37, booted
```

Start the emulator from Android Studio's Device Manager. Run it as a throwaway: the tests add synthetic SMS to its inbox,
and the Gradle task uninstalls the app (and its data) at the end.

T3 talks to the emulator console from inside the guest (`10.0.2.2:5554`) to deliver SMS through the emulated modem. The
console asks for a token by default; pass it as shown below.

The last full run (12 of 12, 2026-12-24) was on the earlier project-local toolchain: a `pixel_7` AVD with the
`android-37.0;google_apis` image, headless, JDK 21. They have not been run since the data pack, with the installed toolchain or on a Play
Store image (`google_apis_playstore`).

## Run the tests

```sh
cd "$REPO/app"
./gradlew :app:connectedDebugAndroidTest
# one class:
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.thecodepapaya.cardmaxxing.it.T3SmsReceiverTest
```

Reports: `app/app/build/reports/androidTests/connected/debug/index.html`; logcat tag `CcIt` has extra detail.
The console token (not needed if console auth is off, i.e. that file is empty):
`-Pandroid.testInstrumentationRunnerArguments.emulatorConsoleToken=$(cat ~/.emulator_console_auth_token)`.

## Cold start time and screenshots

```sh
cd "$REPO/app" && ./gradlew :app:assembleDebug
adb uninstall dev.thecodepapaya.cardmaxxing; adb install app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n dev.thecodepapaya.cardmaxxing/.MainActivity     # LaunchState: COLD, TotalTime in ms
adb exec-out screencap -p > app/build/outputs/emulator-screens/01-first-screen.png
```
