#!/usr/bin/env bash
# Nightly job: scraper run, then database backup. Run by the systemd timer
# deploy/systemd/cardmaxxing-nightly.timer (or by hand / `make nightly`).
#
# - One run at a time: a lock (deploy/state/nightly.lock) makes a second
#   concurrent start exit 75 immediately with a clear log line.
# - Never during a deploy: deploy.sh holds the same lock while it switches versions. A run
#   that starts then waits for it, up to NIGHTLY_LOCK_WAIT (default 45m).
# - The scraper run is killed after NIGHTLY_TIMEOUT (default 5h). The scraper is told the
#   limit (RUN_TIME_LIMIT_S) and stops fetching and reading in time to publish and build
#   the snapshot inside it, whatever the backlog; the kill is for a run that hangs.
# - The backup runs even if the scraper failed.
# - Exit 0 if both succeeded, or the scraper ended partial (exit 3) and the backup succeeded. Every line goes to stdout/stderr with a UTC
#   timestamp; under systemd that is the journal (journalctl -u cardmaxxing-nightly).
# - deploy/state/nightly.status records the last start/end/result and the last
#   success; `make status` reads it.
#
# Uses the cardmaxxing-scraper:latest image already on the host (no --build):
# deploy.sh pulls and retags it together with the api. Run a deploy first.
set -uo pipefail
export LOG_TAG=nightly
. "$(dirname "$0")/lib.sh"
load_env

STATE_DIR="${STATE_DIR:-$DEPLOY/state}"
STATUS="$STATE_DIR/nightly.status"
mkdir -p "$STATE_DIR"

if ! acquire_lock nightly; then
  if lock_held deploy; then
    log "a deploy is running; waiting for it to finish"
    if ! wait_lock nightly "$(to_seconds "${NIGHTLY_LOCK_WAIT:-45m}")"; then
      err "the deploy did not finish in ${NIGHTLY_LOCK_WAIT:-45m}; no nightly run"
      exit 75
    fi
  else
    err "another nightly run holds $STATE_DIR/nightly.lock; not starting a second one"
    exit 75
  fi
fi
trap release_lock EXIT

started="$(ts)"
last_success="$(status_get "$STATUS" last_success || true)"
write_status "$STATUS" "last_start=$started" "last_end=" "last_result=running" "last_success=${last_success:-}"

secrets_dir="$(deploy_path "${SECRETS_DIR:-./secrets}")"
scraper_rc=0
if [ ! -s "$secrets_dir/snapshot_signing_key" ]; then
  err "$secrets_dir/snapshot_signing_key is missing or empty; refusing to run the scraper (backup only)"
  scraper_rc=2
else
  # Optional: a key file that is gone must not cost the night (Compose cannot mount it).
  if [ -n "${SCRAPINGBEE_KEY_FILE:-}" ] && [ ! -f "$(deploy_path "$SCRAPINGBEE_KEY_FILE")" ]; then
    err "$SCRAPINGBEE_KEY_FILE is missing; running without ScrapingBee (make secrets clears the setting)"
    export SCRAPINGBEE_KEY_FILE=
  fi
  limit="$(to_seconds "${NIGHTLY_TIMEOUT:-5h}")"
  name="cardmaxxing-nightly-$(date -u +%Y%m%dT%H%M%S)"
  log "scraper run starting (container $name, timeout ${limit}s)"
  compose --profile jobs run --rm --name "$name" -e RUN_TIME_LIMIT_S="$limit" scraper run 9>&- &
  pid=$!
  ( sleep "$limit"; if kill -0 "$pid" 2>/dev/null; then
      err "scraper run exceeded ${limit}s; stopping container $name"
      docker stop -t 30 "$name" >/dev/null 2>&1
      kill "$pid" 2>/dev/null
    fi ) 9>&- &
  watchdog=$!
  wait "$pid"; scraper_rc=$?
  pkill -P "$watchdog" 2>/dev/null; kill "$watchdog" 2>/dev/null; wait "$watchdog" 2>/dev/null
  docker rm -f "$name" >/dev/null 2>&1 || true
  case "$scraper_rc" in
    0) log "scraper run succeeded" ;;
    3) err "scraper run PARTIAL: work is left for the next run (a budget, the clock, failures, or the database at DATABASE_MAX_MB; see pipeline_runs.error)" ;;
    *) err "scraper run FAILED (exit $scraper_rc)" ;;
  esac
fi

backup_rc=0
"$DEPLOY/scripts/backup.sh" || backup_rc=$?
if [ "$backup_rc" -ne 0 ]; then err "backup FAILED (exit $backup_rc)"; fi

ended="$(ts)"
if [ "$scraper_rc" -eq 0 ] && [ "$backup_rc" -eq 0 ]; then
  write_status "$STATUS" "last_start=$started" "last_end=$ended" "last_result=ok" "last_success=$ended"
  log "nightly OK"
  exit 0
fi
# Exit 3 from the scraper means a partial night: discover or extract left listing
# pages or documents unread (a budget, the clock, failures), or the database has reached
# DATABASE_MAX_MB and nothing new is stored until the owner acts. What was read is
# published and the rest is left for the next run. last_success is not moved, so repeated
# partial nights still turn the catalog stale.
if [ "$scraper_rc" -eq 3 ] && [ "$backup_rc" -eq 0 ]; then
  write_status "$STATUS" "last_start=$started" "last_end=$ended" "last_result=partial" "last_success=${last_success:-}"
  err "nightly PARTIAL"
  exit 0
fi
write_status "$STATUS" "last_start=$started" "last_end=$ended" \
  "last_result=failed scraper=$scraper_rc backup=$backup_rc" "last_success=${last_success:-}"
err "nightly FAILED (scraper exit $scraper_rc, backup exit $backup_rc)"
exit 1
