# Instrumented tests (Android emulator)

These tests run inside the installed debug app on an Android emulator and cover what needs a real Android runtime:
start-up, SQLCipher with an Android Keystore-wrapped key, SMS from the emulated modem, the SMS content provider,
WorkManager, ML Kit on a device without Gemini Nano, the HTTP client, and Room transactions on the SQLCipher driver.
All SMS text is synthetic (the fictional bank "NWB" from `docs/specs/fixtures/catalog`). No test talks to a real API:
the network tests start a MockWebServer on `127.0.0.1` inside the test process.

| Class | What it proves |
|---|---|
| `T1LaunchTest` | The app process and `MainActivity` start and the first screen renders text; still resumed after 3 s. |
| `T2EncryptedStorageTest` | SQLCipher opens; passphrase wrapped by a non-exportable 256-bit Keystore key; no `SQLite format 3` header; a marker row is not in plaintext in the db/WAL files; the file does not open as plain SQLite; `FLAG_ALLOW_BACKUP` is off in the installed package; in a second process (orchestrator) the same passphrase unwraps and the marker row is read back. |
| `T3SmsReceiverTest` | `sms send` on the emulator console makes the modem deliver SMS with an alphanumeric sender (`AD-NWBCRD`); Android's telephony stack broadcasts `SMS_RECEIVED`; the registered sender's spend is stored, parsed by a template into a `Spend` (amount, card, merchant); unregistered, promotional and OTP messages are not stored. |
| `T4InboxBackfillTest` | Rows inserted into `content://sms/inbox` (shell user, `content insert`) are read by `InboxBackfillWorker`; matched -> parsed, unmatched -> queued for consent, unregistered/promotional/OTP -> not stored. |
| `T5WorkManagerSyncTest` | `DailySyncWorker` against a mock API stores newer templates, rejects a snapshot with a bad signature ("bad signature", nothing installed); the template change enqueues the re-parse, which `SmsBatchWorker` runs through the WorkManager test driver and parses the waiting message. |
| `T6OnDeviceLlmTest` | ML Kit / Gemini Nano reports `UNAVAILABLE` without throwing; `extract` returns null; `ModelDownloadWorker` succeeds; an unmatched message falls through to the consent stage. |
| `T7BackendTemplatingTest` | Nothing is sent before consent; after consent only `sender_id`, `scrubbed_text` (passes `ScrubbedPayloadGuard`, no card digits or amount) and the hint go out; the returned template is tested against the original SMS, stored and used; a template that does not parse the original is refused and not stored. |
| `T8RoomTransactionTest` | Nested write transactions on the real SQLCipher driver: `CategoryOverrideRepository.save` commits the override row and the re-categorised spends together; a throw after inner DAO writes rolls all of them back. |

The orchestrator (`execution = "ANDROIDX_TEST_ORCHESTRATOR"`) runs every test method in its own process; T2 relies
on that for its process-restart check. Package data is not cleared between tests, so the tests use unique synthetic
text per run. The Gradle task uninstalls the app after the run.

## Everything lives under `.tools`

Every path below is inside `/Users/ashutosh/cc_compare/.tools` (delete that folder to remove it all). The emulator and
adb write keys, a console token and crash data under `$HOME` and the temp dir, so they get a `HOME` and `TMPDIR` inside
`.tools` too. `.tools/bin/adb` is a wrapper doing that for adb.

```sh
T=/Users/ashutosh/cc_compare/.tools
export JAVA_HOME=$T/jdk/Contents/Home ANDROID_HOME=$T/android-sdk ANDROID_SDK_ROOT=$T/android-sdk \
  ANDROID_AVD_HOME=$T/avd ANDROID_USER_HOME=$T/android-user ANDROID_EMULATOR_HOME=$T/android-user \
  GRADLE_USER_HOME=$T/gradle-home PATH=$T/bin:$T/jdk/Contents/Home/bin:$PATH
mkdir -p $T/home $T/tmp $T/bin $ANDROID_AVD_HOME $ANDROID_USER_HOME
cat > $T/bin/adb <<'EOF'
#!/bin/sh
T=/Users/ashutosh/cc_compare/.tools
HOME=$T/home TMPDIR=$T/tmp ANDROID_USER_HOME=$T/android-user exec $T/android-sdk/platform-tools/adb "$@"
EOF
chmod +x $T/bin/adb
```

## Create the emulator (once)

```sh
$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --install emulator "system-images;android-37.0;google_apis;arm64-v8a"
echo no | $ANDROID_HOME/cmdline-tools/latest/bin/avdmanager create avd -n cardmaxxing_api37 \
  -k "system-images;android-37.0;google_apis;arm64-v8a" -d pixel_8 --force
cd $ANDROID_AVD_HOME
# cmdline-tools 19 do not understand the API 37.0 image metadata and write target=android-0. The emulator then
# treats the AVD as API 0 and falls back to software CPU emulation ("hvf is not enabled on this aarch64 host",
# "mprotect failed: Permission denied", hung threads). Fix the target and state the API level:
sed -i '' 's/^target=android-0/target=android-37/' cardmaxxing_api37.ini
printf 'image.androidVersion.api=37\nimage.androidVersion.minor=0\n' >> cardmaxxing_api37.avd/config.ini
# Keep userdata inside the AVD folder (not a temp path), with room for the tests.
sed -i '' -e '/^disk.dataPartition.path=/d' -e 's/^disk.dataPartition.size=.*/disk.dataPartition.size=6G/' \
  -e 's/^hw.ramSize=.*/hw.ramSize=4096/' cardmaxxing_api37.avd/config.ini
# An empty console token file turns off console auth (the console listens on the host's loopback only).
# T3 talks to the console from inside the guest (10.0.2.2:5554) to deliver SMS through the emulated modem.
: > $T/home/.emulator_console_auth_token
```

## Start it headless and wait for boot

Hypervisor.framework is needed (Apple Silicon). From a sandboxed shell the emulator must run outside the sandbox.

```sh
HOME=$T/home TMPDIR=$T/tmp/ ANDROID_TMP=$T/tmp $ANDROID_HOME/emulator/emulator -avd cardmaxxing_api37 \
  -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot -no-metrics -port 5554 \
  > $T/tmp/emulator.log 2>&1 &
until [ "$(adb -s emulator-5554 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done
```

Boot takes about 15 s with hardware acceleration (check the log for `-enable-hvf` in the QEMU command line).

## Run the tests

```sh
cd /Users/ashutosh/cc_compare/app
./gradlew :app:connectedDebugAndroidTest
# one class:
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.thecodepapaya.cardmaxxing.it.T3SmsReceiverTest
```

Reports: `app/app/build/reports/androidTests/connected/debug/index.html`; logcat tag `CcIt` has extra detail.
If console auth is left on, pass the token instead:
`-Pandroid.testInstrumentationRunnerArguments.emulatorConsoleToken=$(cat $T/home/.emulator_console_auth_token)`.

## Cold start time and screenshots

```sh
cd /Users/ashutosh/cc_compare/app && ./gradlew :app:assembleDebug
adb uninstall dev.thecodepapaya.cardmaxxing; adb install app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n dev.thecodepapaya.cardmaxxing/.MainActivity     # LaunchState: COLD, TotalTime in ms
adb exec-out screencap -p > app/build/outputs/emulator-screens/01-first-screen.png
```

## Shut down

```sh
adb -s emulator-5554 emu kill
adb kill-server
```
