#!/usr/bin/env bash
# The one entry point for loading seed data: applies every db/seeds/NNNN_*.sql, in
# lexical order, to a database, each file in its own transaction with its
# schema_migrations row (seed:<name>, as the API records it). Idempotent: running it
# again changes nothing. See db/seeds/README.md.
#
#   DATABASE_URL=postgres://user:pass@host:5432/db db/seeds/load.sh [--migrate]
#   PSQL="docker exec -i <container> psql -U postgres -d <db>" db/seeds/load.sh [--migrate]
#
# --migrate applies pending db/migrations/*.sql first (as the API does), for an empty
# database. With DATABASE_URL the work is done by load.py (uv, psycopg); with PSQL by
# psql reading stdin, so nothing needs installing on the host.
# First checks that the generated seed files are current (build.py --check); set
# SEEDS_SKIP_CHECK=1 to skip that.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../.." && pwd)"

migrate=0
for a in "$@"; do
    case "$a" in
        --migrate) migrate=1 ;;
        *) echo "load.sh: unknown argument $a" >&2; exit 2 ;;
    esac
done

if [[ "${SEEDS_SKIP_CHECK:-0}" != 1 ]]; then
    python3 "$here/build.py" --check >/dev/null || {
        echo "load.sh: generated seed files are stale or the inputs clash; run: python3 db/seeds/build.py" >&2
        exit 1
    }
fi

if [[ -z "${PSQL:-}" ]]; then
    : "${DATABASE_URL:?load.sh: set DATABASE_URL or PSQL}"
    args=(--database-url "$DATABASE_URL")
    ((migrate)) && args+=(--migrate)
    exec uv run -q --no-project --python 3.12 --with "psycopg[binary]" \
        python -I "$here/load.py" "${args[@]}"
fi

read -r -a psql_cmd <<< "$PSQL"
psql_run() { "${psql_cmd[@]}" -X -q -v ON_ERROR_STOP=1 "$@"; }
lock="SELECT pg_advisory_xact_lock(hashtext('schema_migrations'));"
psql_run -c "SET client_min_messages = warning; CREATE TABLE IF NOT EXISTS schema_migrations (name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())"

if ((migrate)); then
    for f in "$repo"/db/migrations/*.sql; do
        name="$(basename "$f" .sql)"
        done_already="$(psql_run -At -c "SELECT 1 FROM schema_migrations WHERE name = '$name'")"
        [[ -n "$done_already" ]] && continue
        { echo "BEGIN; $lock"; cat "$f"; echo; echo "INSERT INTO schema_migrations (name) VALUES ('$name'); COMMIT;"; } | psql_run -f -
        echo "migration applied: $(basename "$f")"
    done
fi

for f in "$here"/[0-9]*.sql; do
    name="seed:$(basename "$f" .sql)"
    { echo "BEGIN; $lock"; cat "$f"; echo; echo "INSERT INTO schema_migrations (name) VALUES ('$name') ON CONFLICT (name) DO NOTHING; COMMIT;"; } | psql_run -f -
    echo "seed applied: $(basename "$f")"
done
