#!/usr/bin/env bash
# Restore a backup made by backup.sh.
#
#   restore.sh verify [DUMP]          restore DUMP (default: newest in BACKUP_DIR) into a
#                                     scratch database, compare per-table row counts with
#                                     the live database, drop the scratch database.
#                                     Exit 0 only if the restore succeeded and counts match.
#   restore.sh replace DUMP --yes     replace the live database with DUMP: stop the api,
#                                     drop and recreate the database, pg_restore, start the
#                                     api and wait until it is healthy. Destroys current data.
#
# The dump is streamed into the db container over stdin; nothing else is needed on the host.
# A DUMP downloaded from Object Storage works the same way (oci os object get ... --file f.dump).
set -euo pipefail
LOG_TAG=restore
. "$(dirname "$0")/lib.sh"
load_env

PGUSER_="${POSTGRES_USER:-app}"
PGDB_="${POSTGRES_DB:-catalog}"
DIR="$(deploy_path "${BACKUP_DIR:-./backups}")"
SCRATCH="${PGDB_}_restore_check"

usage() { sed -n '2,13p' "$0" >&2; exit 2; }
psql_db() { local db="$1"; shift; compose exec -T db psql -U "$PGUSER_" -d "$db" -v ON_ERROR_STOP=1 -tAq "$@"; }

COUNTS_SQL="SELECT table_name || '=' || (xpath('/row/c/text()', query_to_xml(format('SELECT count(*) AS c FROM %I.%I', table_schema, table_name), false, true, '')))[1]::text
FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE' ORDER BY table_name"

newest() { ls -1 "$DIR" 2>/dev/null | grep -E '^catalog-[0-9]{8}T[0-9]{6}Z\.dump$' | sort | tail -n 1; }

check_sum() {
  local f="$1"
  [ -f "$f.sha256" ] || { log "no $f.sha256; skipping checksum"; return 0; }
  if command -v sha256sum >/dev/null 2>&1; then (cd "$(dirname "$f")" && sha256sum -c --quiet "$(basename "$f").sha256")
  else (cd "$(dirname "$f")" && shasum -a 256 -c --quiet "$(basename "$f").sha256"); fi
  log "checksum OK"
}

cmd="${1:-}"; shift || true
case "$cmd" in
  verify)
    DUMP="${1:-}"
    if [ -z "$DUMP" ]; then n="$(newest)"; [ -n "$n" ] || { err "no dumps in $DIR"; exit 1; }; DUMP="$DIR/$n"; fi
    [ -s "$DUMP" ] || { err "$DUMP not found or empty"; exit 1; }
    check_sum "$DUMP"
    log "restoring $(basename "$DUMP") into scratch database $SCRATCH"
    psql_db postgres -c "DROP DATABASE IF EXISTS \"$SCRATCH\"" -c "CREATE DATABASE \"$SCRATCH\""
    trap 'psql_db postgres -c "DROP DATABASE IF EXISTS \"$SCRATCH\"" >/dev/null 2>&1 || true' EXIT
    compose exec -T db pg_restore -U "$PGUSER_" -d "$SCRATCH" --no-owner --no-privileges --exit-on-error <"$DUMP"
    live="$(psql_db "$PGDB_" -c "$COUNTS_SQL")"
    restored="$(psql_db "$SCRATCH" -c "$COUNTS_SQL")"
    printf '%s\n' "$restored" | sed 's/^/  restored /'
    if [ "$live" = "$restored" ]; then
      log "restore verify OK: $(printf '%s\n' "$restored" | wc -l | tr -d ' ') tables, row counts match the live database"
    else
      err "row counts differ between the live database and the restored dump:"
      diff <(printf '%s\n' "$live") <(printf '%s\n' "$restored") >&2 || true
      err "(expected if the database changed after the dump was taken)"
      exit 1
    fi
    ;;
  replace)
    DUMP="${1:-}"; [ -n "$DUMP" ] || usage
    [ "${2:-}" = "--yes" ] || { err "replace destroys the live database; add --yes"; exit 2; }
    [ -s "$DUMP" ] || { err "$DUMP not found or empty"; exit 1; }
    check_sum "$DUMP"
    log "stopping api"
    compose stop api
    log "recreating database $PGDB_"
    psql_db postgres -c "DROP DATABASE IF EXISTS \"$PGDB_\" WITH (FORCE)" -c "CREATE DATABASE \"$PGDB_\" OWNER \"$PGUSER_\""
    compose exec -T db pg_restore -U "$PGUSER_" -d "$PGDB_" --no-owner --no-privileges --exit-on-error <"$DUMP"
    log "starting api"
    compose up -d --no-build --wait --wait-timeout 180 api
    log "restore OK: $PGDB_ replaced from $(basename "$DUMP")"
    ;;
  *) usage ;;
esac
