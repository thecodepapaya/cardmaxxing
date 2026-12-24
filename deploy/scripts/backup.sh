#!/usr/bin/env bash
# Database backup: pg_dump (custom format) from the running db container into
# BACKUP_DIR (default deploy/backups), checked and rotated. Called by nightly.sh;
# also `make backup`. The dumps stay on the VM: an off-VM copy is not set up
# (owner skipped it on 2026-12-23, D83).
#
#   backup.sh              catalog-<UTC stamp>.dump (pg_restore format) and .dump.sha256
#   backup.sh predeploy    the same as predeploy-<UTC stamp>.dump; deploy.sh takes one before
#                          every switch. Kept apart, so many deploys do not push out nightly dumps.
#
# Steps: check free space -> dump to a .partial file -> refuse an empty file -> `pg_restore --list`
# must parse the archive's table of contents and find table data (a quick check;
# `restore.sh verify` is the full restore test) -> sha256 -> rename into place ->
# delete all but the newest BACKUP_KEEP_DAILY (default 7) or, for predeploy, BACKUP_KEEP_DEPLOY
# (default 3) -> delete the oldest of both kinds while all dumps together exceed BACKUP_MAX_MB
# (default 1024), never the one just made.
# Restore or test a restore: deploy/scripts/restore.sh.
# Env (deploy/.env): BACKUP_DIR, BACKUP_KEEP_DAILY, BACKUP_KEEP_DEPLOY, BACKUP_MAX_MB, POSTGRES_USER, POSTGRES_DB.
set -euo pipefail
export LOG_TAG=backup
. "$(dirname "$0")/lib.sh"
load_env

KIND="${1:-catalog}"
case "$KIND" in
  catalog) KEEP="${BACKUP_KEEP_DAILY:-7}" ;;
  predeploy) KEEP="${BACKUP_KEEP_DEPLOY:-3}" ;;
  *) err "usage: backup.sh [predeploy]"; exit 2 ;;
esac

if ! acquire_lock backup; then
  err "another backup is running; not starting a second one"
  exit 75
fi
trap release_lock EXIT

DIR="$(deploy_path "${BACKUP_DIR:-./backups}")"
PGUSER_="${POSTGRES_USER:-app}"
PGDB_="${POSTGRES_DB:-catalog}"
mkdir -p "$DIR"
chmod 700 "$DIR"
umask 077

all_dumps() { # both kinds, oldest first
  { list_dumps "$DIR" catalog; list_dumps "$DIR" predeploy; } | awk -F- '{print $2, $0}' | sort | cut -d' ' -f2
}

STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
NAME="$KIND-$STAMP.dump"
PART="$DIR/$NAME.partial"
trap 'rm -f "$PART"; release_lock' EXIT

# A dump that fills the disk would take Postgres down with it: want room for one the size of
# the last, and 256 MB besides.
last="$(all_dumps | tail -n 1)"
last_bytes=0
if [ -n "$last" ]; then last_bytes="$(wc -c <"$DIR/$last" | tr -d ' ')"; fi
need=$((256 + last_bytes / 1048576))
free="$(free_mb "$DIR")"
if [ -n "$free" ] && [ "$free" -lt "$need" ]; then err "only $free MB free for $DIR, need $need MB; no backup made"; exit 1; fi

log "dumping $PGDB_ to $DIR/$NAME"
compose exec -T db pg_dump -U "$PGUSER_" -d "$PGDB_" -Fc -Z 6 --no-owner --no-privileges >"$PART"
[ -s "$PART" ] || { err "pg_dump produced an empty file"; exit 1; }

# Integrity: the whole archive must parse and list its table data entries.
entries="$(compose exec -T db pg_restore --list <"$PART" | grep -c ' TABLE DATA ' || true)"
[ "${entries:-0}" -gt 0 ] || { err "pg_restore --list found no table data in the dump"; exit 1; }

mv "$PART" "$DIR/$NAME"
if command -v sha256sum >/dev/null 2>&1; then
  (cd "$DIR" && sha256sum "$NAME" >"$NAME.sha256")
else
  (cd "$DIR" && shasum -a 256 "$NAME" >"$NAME.sha256")
fi
size="$(wc -c <"$DIR/$NAME" | tr -d ' ')"
log "backup OK: $NAME ($size bytes, $entries tables with data)"

# Rotation: keep the newest $KEEP dumps of this kind (names sort by time), then the size limit.
drop() { rm -f "${DIR:?}/${1:?}" "${DIR:?}/${1:?}.sha256"; log "rotated out $1"; }
list_dumps "$DIR" "$KIND" | sort -r | tail -n +"$((KEEP + 1))" | while read -r old; do drop "$old"; done
max=$((${BACKUP_MAX_MB:-1024} * 1048576))
total="$(all_dumps | while read -r f; do wc -c <"$DIR/$f"; done | awk '{s += $1} END {printf "%d", s}')"
all_dumps | while read -r old; do
  if [ "$total" -gt "$max" ] && [ "$old" != "$NAME" ]; then
    total=$((total - $(wc -c <"$DIR/$old")))
    drop "$old"
  fi
done
