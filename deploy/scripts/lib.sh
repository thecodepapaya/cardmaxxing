# shellcheck shell=bash
# Shared helpers for the host scripts in deploy/scripts. Source it; do not run it.
# Works with bash 3.2 (macOS) and later.

# Repo root (holds compose.yaml) and deploy dir.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DEPLOY="$ROOT/deploy"
ENV_FILE="${ENV_FILE:-$DEPLOY/.env}"

# Committed default HTTP Basic credentials of the review page (owner decision,
# 2026-12-23, D82). init-secrets.sh writes the password to deploy/secrets/review_password
# unless REVIEW_PASSWORD is given; REVIEW_USER in deploy/.env overrides the user.
# Both are public once the repo is: change them before opening it (deploy/README.md).
# shellcheck disable=SC2034  # used by the scripts that source this file
DEFAULT_REVIEW_USER=owner
# shellcheck disable=SC2034
DEFAULT_REVIEW_PASSWORD=cardmaxxing-review-default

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
# mkdir with a PID file and stale-lock recovery (macOS).
acquire_lock() {
  local dir="${STATE_DIR:-$DEPLOY/state}"
  mkdir -p "$dir"
  local f="$dir/$1.lock"
  if command -v flock >/dev/null 2>&1 && [ -z "${FORCE_MKDIR_LOCK:-}" ]; then
    exec 9>"$f"
    flock -n 9 || return 1
    return 0
  fi
  if ! mkdir "$f.d" 2>/dev/null; then
    local pid
    pid="$(cat "$f.d/pid" 2>/dev/null || true)"
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
      return 1
    fi
    rm -rf "$f.d"
    mkdir "$f.d" 2>/dev/null || return 1
  fi
  echo $$ >"$f.d/pid"
  LOCK_DIR_TO_REMOVE="$f.d"
  return 0
}

release_lock() {
  if [ -n "${LOCK_DIR_TO_REMOVE:-}" ]; then rm -rf "$LOCK_DIR_TO_REMOVE"; fi
}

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

# list_dumps DIR: backup file names (catalog-<UTC stamp>.dump), oldest first.
list_dumps() {
  local f
  for f in "$1"/catalog-[0-9]*T[0-9]*Z.dump; do
    [ -e "$f" ] && basename "$f"
  done
  return 0
}
