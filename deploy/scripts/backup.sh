#!/usr/bin/env bash
# Database backup: pg_dump (custom format) from the running db container into
# BACKUP_DIR (default deploy/backups), checked and rotated. Called by nightly.sh;
# also `make backup`. The dumps stay on the VM: an off-VM copy is not set up
# (owner skipped it on 2026-12-23, D83).
#
#   catalog-<UTC stamp>.dump      the dump (pg_restore format)
#   catalog-<UTC stamp>.dump.sha256
#
# Steps: dump to a .partial file -> refuse an empty file -> `pg_restore --list`
# must parse the archive's table of contents and find table data (a quick check;
# `restore.sh verify` is the full restore test) -> sha256 -> rename into place ->
# delete all but the newest BACKUP_KEEP_DAILY (default 14).
# Restore or test a restore: deploy/scripts/restore.sh.
# Env (deploy/.env): BACKUP_DIR, BACKUP_KEEP_DAILY, POSTGRES_USER, POSTGRES_DB.
set -euo pipefail
export LOG_TAG=backup
. "$(dirname "$0")/lib.sh"
load_env

if ! acquire_lock backup; then
  err "another backup is running; not starting a second one"
  exit 75
fi
trap release_lock EXIT

DIR="$(deploy_path "${BACKUP_DIR:-./backups}")"
KEEP="${BACKUP_KEEP_DAILY:-14}"
PGUSER_="${POSTGRES_USER:-app}"
PGDB_="${POSTGRES_DB:-catalog}"
mkdir -p "$DIR"
chmod 700 "$DIR"
umask 077

STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
NAME="catalog-$STAMP.dump"
PART="$DIR/$NAME.partial"
trap 'rm -f "$PART"; release_lock' EXIT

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

# Rotation: keep the newest $KEEP dumps (names sort by time).
list_dumps "$DIR" | sort -r | tail -n +"$((KEEP + 1))" | while read -r old; do
  rm -f "$DIR/$old" "$DIR/$old.sha256"
  log "rotated out $old"
done

