#!/usr/bin/env bash
# Load the lounge seed into a database that already has db/migrations applied.
#
#   DATABASE_URL=postgres://user:pass@host:5432/db ./load.sh
#   PSQL="docker exec -i <container> psql -U postgres -d postgres" ./load.sh
#
# Checks first that lounges_seed.sql matches its inputs (build_seed.py --check),
# then applies it in one transaction. Safe to run more than once.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"

python3 "$here/build_seed.py" --check

if [[ -n "${PSQL:-}" ]]; then
    read -r -a psql_cmd <<< "$PSQL"
elif [[ -n "${DATABASE_URL:-}" ]]; then
    psql_cmd=(psql "$DATABASE_URL")
else
    echo "load.sh: set DATABASE_URL or PSQL" >&2
    exit 2
fi

"${psql_cmd[@]}" -X -q -v ON_ERROR_STOP=1 --single-transaction -f - < "$here/lounges_seed.sql"
echo "load.sh: lounge seed applied"
