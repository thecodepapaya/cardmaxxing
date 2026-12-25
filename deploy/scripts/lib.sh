# shellcheck shell=bash
# Shared helpers for the host scripts in deploy/scripts. Source it; do not run it.
# Works with bash 3.2 (macOS) and later.

# Repo root (holds compose.yaml) and deploy dir.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DEPLOY="$ROOT/deploy"
ENV_FILE="${ENV_FILE:-$DEPLOY/.env}"

# The review page's former default password (D82). The repo is public, so everyone knows it:
# init-secrets.sh now generates a random one and deploy.sh refuses to start with this value.
# shellcheck disable=SC2034  # used by the scripts that source this file
PUBLISHED_REVIEW_PASSWORD=cardmaxxing-review-default

# Load deploy/.env for the scripts' own settings (BACKUP_DIR, BACKUP_KEEP_DAILY, ...).
# Compose reads it itself through compose.yaml.
# Parsed, not sourced (no shell evaluation, like Compose); a variable already set
# in the environment wins, so `BACKUP_KEEP_DAILY=3 backup.sh` works.
load_env() {
  [ -f "$ENV_FILE" ] || return 0
  local line key val
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in '' | '#'*) continue ;; esac
    key="${line%%=*}"
    val="${line#*=}"
    case "$key" in '' | *[!A-Za-z0-9_]*) continue ;; esac
    case "$val" in \"*\") val="${val#\"}"; val="${val%\"}" ;; \'*\') val="${val#\'}"; val="${val%\'}" ;; esac
    if [ -z "${!key+x}" ]; then export "$key=$val"; fi
  done <"$ENV_FILE"
}

# The compose command. Tests (smoke.sh) override it with their own project/files:
#   COMPOSE_CMD="docker compose -p x -f a.yml -f b.yml --env-file e" deploy/scripts/backup.sh
compose() {
  if [ -n "${COMPOSE_CMD:-}" ]; then
    # shellcheck disable=SC2086
    $COMPOSE_CMD "$@"
  else
    (cd "$ROOT" && docker compose "$@")
  fi
}

# Resolve a path from deploy/.env relative to deploy/ (as Compose does).
deploy_path() {
  case "$1" in
    /*) printf '%s\n' "$1" ;;
    *) printf '%s\n' "$DEPLOY/${1#./}" ;;
  esac
}

ts() { date -u +%Y-%m-%dT%H:%M:%SZ; }
log() { printf '%s %s %s\n' "$(ts)" "${LOG_TAG:-cardmaxxing}" "$*"; }
err() { printf '%s %s ERROR %s\n' "$(ts)" "${LOG_TAG:-cardmaxxing}" "$*" >&2; }

# acquire_lock NAME: take an exclusive, non-blocking lock for the rest of this
# process, or return 1 if another process holds it. Uses flock(1) when present
# (Linux; released by the kernel even if the script is killed), else an atomic
# mkdir with a PID file and stale-lock recovery (macOS). One process may hold several
# (each has its own file descriptor): deploy.sh holds `deploy` and `nightly`.
LOCK_DIRS=()
acquire_lock() {
  local dir="${STATE_DIR:-$DEPLOY/state}" fd=7
  mkdir -p "$dir"
  local f="$dir/$1.lock"
  case "$1" in nightly) fd=9 ;; deploy) fd=8 ;; esac
  if command -v flock >/dev/null 2>&1 && [ -z "${FORCE_MKDIR_LOCK:-}" ]; then
    eval "exec $fd>\"\$f\""
    flock -n "$fd" || return 1
    return 0
  fi
  if ! mkdir "$f.d" 2>/dev/null; then
    local pid
    pid="$(cat "$f.d/pid" 2>/dev/null || true)"
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
      return 1
    fi
    rm -rf "${f:?}.d"
    mkdir "$f.d" 2>/dev/null || return 1
  fi
  echo $$ >"$f.d/pid"
  LOCK_DIRS+=("$f.d")
  return 0
}

# wait_lock NAME SECONDS: acquire_lock, trying again for up to SECONDS.
wait_lock() {
  local end=$((SECONDS + $2))
  until acquire_lock "$1"; do
    [ "$SECONDS" -lt "$end" ] || return 1
    sleep 2
  done
}

# lock_held NAME: true if another process holds it. Takes nothing (it tries in a subshell).
lock_held() {
  if (LOCK_DIRS=(); acquire_lock "$1" && release_lock); then return 1; else return 0; fi
}

release_lock() {
  local d
  for d in ${LOCK_DIRS[@]+"${LOCK_DIRS[@]}"}; do rm -rf "${d:?}"; done
}

# Optional: a ScrapingBee key file that is gone must not stop the scraper (Compose cannot mount it).
drop_lost_scrapingbee_key() {
  if [ -n "${SCRAPINGBEE_KEY_FILE:-}" ] && [ ! -f "$(deploy_path "$SCRAPINGBEE_KEY_FILE")" ]; then
    err "$SCRAPINGBEE_KEY_FILE is missing; running without ScrapingBee (make secrets clears the setting)"
    export SCRAPINGBEE_KEY_FILE=
  fi
}

# free_mb PATH: free space in MB on the file system holding PATH; empty if PATH is not visible here.
free_mb() { df -Pk "$1" 2>/dev/null | awk 'NR==2 {print int($4 / 1024)}' || true; }

# Duration like 90m, 3h, 45s, or plain seconds -> seconds.
to_seconds() {
  case "$1" in
    *h) echo $(( ${1%h} * 3600 )) ;;
    *m) echo $(( ${1%m} * 60 )) ;;
    *s) echo "${1%s}" ;;
    *) echo "$1" ;;
  esac
}

# write_status FILE key=value...: replace FILE atomically with the given lines.
write_status() {
  local f="$1"; shift
  local tmp="$f.tmp.$$"
  printf '%s\n' "$@" >"$tmp" && mv -f "$tmp" "$f"
}

# status_get FILE KEY: print KEY's value from a key=value file.
status_get() {
  [ -f "$1" ] && sed -n "s/^$2=//p" "$1" | tail -n 1
}

# list_dumps DIR [KIND]: backup file names (<KIND>-<UTC stamp>.dump), oldest first. KIND is
# catalog (nightly and by hand, the default) or predeploy (taken by deploy.sh).
list_dumps() {
  local f
  for f in "$1/${2:-catalog}"-[0-9]*T[0-9]*Z.dump; do
    [ -e "$f" ] && basename "$f"
  done
  return 0
}
