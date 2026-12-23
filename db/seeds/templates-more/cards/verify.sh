#!/usr/bin/env bash
# End-to-end check of db/seeds/templates-more/cards:
#   1. the checker's engine against the spec's conformance fixtures,
#   2. the library (dialect, field rules, every sample, generated files current,
#      no clash with the sibling seed libraries),
#   3. JSON Schema validation of every template,
#   4. cards.sql applied twice on a throwaway Postgres after 0001_init.sql.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../../.." && pwd)"

(cd "$HERE/tools/check" && go vet ./... && go test -count=1 ./... && go run . -root ../..)
(cd "$REPO" && uv run --no-project --python 3.12 --with jsonschema python -I db/seeds/templates-more/cards/tools/schema_check.py)

NAME="seedcards-verify-$$"
docker run -d --rm --name "$NAME" -e POSTGRES_PASSWORD=verify postgres:18-alpine >/dev/null
trap 'docker stop "$NAME" >/dev/null 2>&1 || true' EXIT
for _ in $(seq 1 60); do
  docker exec "$NAME" pg_isready -U postgres >/dev/null 2>&1 && break
  sleep 1
done
sleep 2
psql_in() { docker exec -i "$NAME" psql -U postgres -v ON_ERROR_STOP=1 -q "$@"; }
psql_in < "$REPO/db/migrations/0001_init.sql"
psql_in -1 < "$HERE/cards.sql"
psql_in -1 < "$HERE/cards.sql"

want_templates=$(python3 -c 'import json,glob; print(sum(len(json.load(open(f))) for f in glob.glob("'"$HERE"'/templates/*.json")))')
want_candidates=$(python3 -c 'import json,glob; print(sum(1 for f in glob.glob("'"$HERE"'/templates/*.json") for t in json.load(open(f)) if t["status"] == "candidate"))')
want_senders=$(python3 -c 'import json; print(len(json.load(open("'"$HERE"'/senders.json"))["senders"]))')
got=$(docker exec "$NAME" psql -U postgres -At -c "SELECT (SELECT count(*) FROM senders) || ' ' || (SELECT count(*) FROM sms_templates WHERE status IN ('active', 'candidate') AND origin = 'curated') || ' ' || (SELECT count(*) FROM sms_templates WHERE status = 'candidate')")
if [ "$got" != "$want_senders $want_templates $want_candidates" ]; then
  echo "FAIL: database has senders/templates '$got', want '$want_senders $want_templates $want_candidates'" >&2
  exit 1
fi
echo "verify: ok ($got senders/templates/candidates loaded, idempotent)"
