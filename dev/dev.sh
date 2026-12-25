#!/usr/bin/env bash
# Local development: the backend in Docker (dev/compose.yaml) and the app on the running emulator.
# The VS Code tasks (.vscode/tasks.json) call these commands; they work the same from a shell.
#
#   dev/dev.sh all         backend + one scraper run, app build at the same time; then install and launch the app
#   dev/dev.sh up          Postgres + API on 127.0.0.1:8080 (review page 127.0.0.1:8081), wait until healthy
#   dev/dev.sh scrape      one run of the nightly scraper container (fake model, synthetic documents); or run-scraper
#   dev/dev.sh status      containers, API health, newest data pack, freshness
#   dev/dev.sh logs [svc]  follow the backend's logs (all services, or the named ones: api, db, ...)
#   dev/dev.sh app-build   build the debug APK
#   dev/dev.sh app-run     build, install and launch on the emulator
#   dev/dev.sh app-logs    follow the app's logcat
#   dev/dev.sh app-reset   erase the app's data on the emulator and launch it (full first sync)
#   dev/dev.sh stop        stop and remove the backend's containers, KEEP its database
#   dev/dev.sh down        remove its containers, network AND database (then use app-reset)
#
# Local or production is one switch in code: debugApiTarget in app/app/build.gradle.kts.
# Never touches production: own Compose project, no deploy/.env, no deploy/secrets.
# ANDROID_SERIAL picks a device when several emulators run.
set -euo pipefail
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

APP_ID=dev.thecodepapaya.cardmaxxing
API=http://127.0.0.1:8080
DC=(docker compose -p cardmaxxing-dev -f dev/compose.yaml)

say() { printf '==> %s\n' "$*"; }
die() { printf 'dev.sh: %s\n' "$*" >&2; exit 1; }

pack_version() { curl -fsS -m 5 "$API/v1/pack/manifest" 2>/dev/null | sed -n 's/.*\\"version\\":\([0-9]*\).*/\1/p'; }

port_open() { (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null; }

up() {
  docker info >/dev/null 2>&1 || die "Docker is not running"
  if [ -z "$("${DC[@]}" ps -q --status running api)" ]; then
    for p in 8080 8081; do
      ! port_open "$p" || die "port $p is taken (make api-run, or another container?); free it first"
    done
  fi
  "${DC[@]}" up -d --build --wait --wait-timeout 300 api
  say "API healthy: $API (emulator: http://10.0.2.2:8080); review page http://127.0.0.1:8081 (owner / local-dev-review)"
}

scrape() {
  up
  "${DC[@]}" --profile jobs build -q scraper
  "${DC[@]}" --profile jobs run --rm -T scraper run
  say "newest data pack: version $(pack_version)"
}

android_env() {
  # shellcheck source=dev/android-env.sh
  . dev/android-env.sh || exit 1
}

api_target() { sed -n 's/^val debugApiTarget = ApiTarget\.\([A-Z]*\).*/\1/p' app/app/build.gradle.kts; }

app_build() {
  android_env
  say "building the debug app (API target: $(api_target))"
  (cd app && ./gradlew :app:assembleDebug)
}

pick_device() {
  android_env
  if [ -z "${ANDROID_SERIAL:-}" ]; then
    ANDROID_SERIAL="$(adb devices | awk '$1 ~ /^emulator-/ && $2 == "device" { print $1; exit }')"
    [ -n "$ANDROID_SERIAL" ] || die "no running emulator; start one from Android Studio's Device Manager"
  fi
  export ANDROID_SERIAL
  [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] || die "$ANDROID_SERIAL has not finished booting"
}

app_launch() {
  if [ "$(api_target)" = LOCAL ] && ! curl -fsS -o /dev/null "$API/healthz" 2>/dev/null; then
    say "warning: the app targets the local API but $API does not answer; run dev/dev.sh up"
  fi
  # Android 17 blocks 10.0.2.2 without this (debug manifest only); older images do not have the permission.
  if ! adb shell pm grant "$APP_ID" android.permission.ACCESS_LOCAL_NETWORK >/dev/null 2>&1; then
    local sdk
    sdk="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
    if [ "${sdk:-0}" -ge 37 ]; then
      say "warning: could not grant ACCESS_LOCAL_NETWORK (SDK $sdk); the app will not be able to reach the local API"
    fi
  fi
  adb shell am start -S -W -n "$APP_ID/.MainActivity"
}

app_install() {
  pick_device
  say "installing on $ANDROID_SERIAL"
  (cd app && ./gradlew :app:installDebug) # Gradle installs on ANDROID_SERIAL only
  app_launch
}

status() {
  "${DC[@]}" --profile jobs ps -a
  if ! curl -fsS -m 5 -o /dev/null "$API/healthz" 2>/dev/null; then
    say "API: not answering on $API"
    return 1
  fi
  say "API: healthy on $API"
  local version
  version="$(pack_version)"
  say "newest data pack: ${version:-none yet; run dev/dev.sh scrape}"
  say "review /status: $(curl -fsS -m 5 -u owner:local-dev-review http://127.0.0.1:8081/status 2>/dev/null || echo unavailable)"
}

case "${1:-}" in
  up) up ;;
  scrape | run-scraper) scrape ;;
  status) status ;;
  logs) shift; "${DC[@]}" logs -f --tail 50 "$@" ;;
  api-logs) "${DC[@]}" logs -f --tail 50 api ;;
  app-build) app_build ;;
  app-install) app_install ;;
  app-run) app_install ;; # installDebug builds first
  app-logs)
    pick_device
    uid="$(adb shell pm list packages -U "$APP_ID" | tr -d '\r' | sed -n "s/^package:$APP_ID uid:\([0-9]*\).*/\1/p")"
    [ -n "$uid" ] || die "$APP_ID is not installed; run dev/dev.sh app-run"
    adb logcat --uid "$uid" ;; # no -T: it counts lines of the whole device log, before the uid filter
  app-reset) pick_device; adb shell pm clear "$APP_ID"; app_launch ;;
  all)
    pick_device # fail fast (JDK, SDK, emulator) before anything runs in the background
    scrape & scrape_pid=$!
    trap 'kill "$scrape_pid" 2>/dev/null; exit 130' INT TERM
    rc=0
    (app_build) || rc=1 # subshell: an exit inside still reaches the wait below
    wait "$scrape_pid" || rc=1
    trap - INT TERM
    [ "$rc" = 0 ] || die "backend or app build failed; see above"
    app_install ;;
  stop) "${DC[@]}" --profile jobs down --remove-orphans ;;
  down | reset)
    "${DC[@]}" --profile jobs down -v --remove-orphans
    say "dev database deleted; run dev/dev.sh app-reset before the app syncs again" ;;
  *) sed -n '2,/^set /{/^set /d;s/^# \{0,1\}//;p;}' "$0"; [ -z "${1:-}" ] || exit 2 ;;
esac
