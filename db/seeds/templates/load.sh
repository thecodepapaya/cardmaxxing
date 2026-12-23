#!/usr/bin/env bash
# Load the sender registry and curated SMS templates into a database that
# already has db/migrations applied, then verify every row.
#
#   DATABASE_URL=postgres://... db/seeds/templates/load.sh
#
# Safe to run more than once (every insert is idempotent). Pass -pre FILE
# (repeatable, relative to the current directory) to apply migrations first on
# an empty database, e.g. -pre db/migrations/0001_init.sql.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
: "${DATABASE_URL:?set DATABASE_URL}"
args=()
while (($#)); do
  if [[ "$1" == "-pre" && $# -ge 2 ]]; then
    args+=(-pre "$(cd "$(dirname "$2")" && pwd)/$(basename "$2")"); shift 2
  else
    args+=("$1"); shift
  fi
done
cd "$here/checker"
go run . check >/dev/null || { echo "library check failed; run: (cd $here/checker && go run . check)" >&2; exit 1; }
go run . load -database-url "$DATABASE_URL" ${args[@]+"${args[@]}"}
