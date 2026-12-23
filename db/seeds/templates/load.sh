#!/usr/bin/env bash
# Kept for existing callers: checks this library, then loads ALL seeds through the
# single entry point db/seeds/load.sh (catalog, lounges, then the merged SMS seed
# 0300_sms_senders_templates.sql that contains this library), and verifies this
# library's senders and templates are in the database.
#
#   DATABASE_URL=postgres://... db/seeds/templates/load.sh [-pre FILE ...]
#
# -pre FILE (repeatable) used to apply migration files first; it now means
# "apply pending db/migrations first" (load.sh --migrate), whatever the files.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
: "${DATABASE_URL:?set DATABASE_URL}"
args=()
while (($#)); do
  case "$1" in
    -pre) args=(--migrate); shift 2 ;;
    *) echo "load.sh: unknown argument $1" >&2; exit 2 ;;
  esac
done
(cd "$here/checker" && go run . check >/dev/null) \
  || { echo "library check failed; run: (cd $here/checker && go run . check)" >&2; exit 1; }
"$here/../load.sh" ${args[@]+"${args[@]}"}
# Re-applies the (idempotent) seed files and compares every sender and template of
# this library with the database.
cd "$here/checker" && go run . load -database-url "$DATABASE_URL" | tail -n 1
