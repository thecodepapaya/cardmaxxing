#!/usr/bin/env bash
# Database backup: pg_dump (custom format) from the running db container into
# BACKUP_DIR (default deploy/backups), checked and rotated; optionally copied to
# Oracle Object Storage. Called by nightly.sh; also `make backup`.
#
#   catalog-<UTC stamp>.dump      the dump (pg_restore format)
#   catalog-<UTC stamp>.dump.sha256
#
# Steps: dump to a .partial file -> refuse an empty file -> `pg_restore --list`
# must parse the archive's table of contents and find table data (a quick check;
# `restore.sh verify` is the full restore test) -> sha256 -> rename into place ->
# delete all but the newest BACKUP_KEEP_DAILY (default 14) -> optional upload
# when OCI_BUCKET is set (same retention by name date there).
# Restore or test a restore: deploy/scripts/restore.sh.
# Env (deploy/.env): BACKUP_DIR, BACKUP_KEEP_DAILY, OCI_BUCKET, OCI_NAMESPACE,
# OCI_BACKUP_PREFIX, OCI_CLI_PROFILE, OCI_BIN, POSTGRES_USER, POSTGRES_DB.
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

# Optional off-VM copy (Oracle Object Storage, OCI CLI configured on the host).
if [ -n "${OCI_BUCKET:-}" ]; then
  : "${OCI_NAMESPACE:?OCI_NAMESPACE is required when OCI_BUCKET is set}"
  PREFIX="${OCI_BACKUP_PREFIX:-pgdump/}"
  PROFILE="${OCI_CLI_PROFILE:-DEFAULT}"
  export PATH="$HOME/bin:/usr/local/bin:$PATH"
  OCI="${OCI_BIN:-oci}"
  command -v "$OCI" >/dev/null || { err "oci CLI not found (set OCI_BIN in deploy/.env)"; exit 1; }
  "$OCI" --profile "$PROFILE" os object put -ns "$OCI_NAMESPACE" -bn "$OCI_BUCKET" \
    --name "$PREFIX$NAME" --file "$DIR/$NAME" --force >/dev/null
  log "uploaded $PREFIX$NAME to bucket $OCI_BUCKET"
  CUTOFF="$(date -u -d "-${KEEP} days" +%Y%m%d 2>/dev/null || date -u -v-"${KEEP}"d +%Y%m%d)"
  "$OCI" --profile "$PROFILE" os object list -ns "$OCI_NAMESPACE" -bn "$OCI_BUCKET" --prefix "$PREFIX" --all \
    --query 'data[].name' --raw-output | tr -d '[]," ' | grep -E '\.dump$' | while read -r obj; do
    d="$(printf '%s' "$obj" | sed -n 's/.*catalog-\([0-9]\{8\}\)T.*/\1/p')"
    if [ -n "$d" ] && [ "$d" -lt "$CUTOFF" ]; then
      "$OCI" --profile "$PROFILE" os object delete -ns "$OCI_NAMESPACE" -bn "$OCI_BUCKET" --object-name "$obj" --force
      log "deleted remote $obj"
    fi
  done
fi
