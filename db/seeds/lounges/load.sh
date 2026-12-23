#!/usr/bin/env bash
# Kept for existing callers: checks the lounge outputs are current, then loads ALL
# seeds through the single entry point db/seeds/load.sh (the catalog seed the lounges
# need first, the lounge seed 0200_lounges.sql, then the SMS seed). Safe to run more
# than once.
#
#   DATABASE_URL=postgres://user:pass@host:5432/db ./load.sh
#   PSQL="docker exec -i <container> psql -U postgres -d postgres" ./load.sh
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
python3 "$here/build_seed.py" --check
"$here/../load.sh" "$@"
echo "load.sh: lounge seed applied"
