#!/usr/bin/env bash
# End-to-end check of db/seeds/templates-more/banks:
#   1. the checker's engine against the spec's conformance fixtures,
#   2. the library (dialect, field rules, every sample, generated files current),
#   3. JSON Schema validation of every template,
#   4. banks.sql applied twice on a throwaway Postgres after 0001_init.sql,
#   5. the issuer fallback when an issuer already exists under another id.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../../.." && pwd)"

(cd "$HERE/tools/check" && go vet ./... && go test -count=1 ./... && go run . -root ../..)
(cd "$REPO" && uv run --no-project --python 3.12 --with jsonschema python db/seeds/templates-more/banks/tools/schema_check.py)

NAME="seedbanks-verify-$$"
docker run -d --rm --name "$NAME" -e POSTGRES_PASSWORD=verify postgres:18-alpine >/dev/null
trap 'docker stop "$NAME" >/dev/null 2>&1 || true' EXIT
for _ in $(seq 1 60); do
  docker exec "$NAME" pg_isready -U postgres >/dev/null 2>&1 && break
  sleep 1
done
sleep 2
psql_in() { docker exec -i "$NAME" psql -U postgres -v ON_ERROR_STOP=1 -q "$@"; }
psql_in < "$REPO/db/migrations/0001_init.sql"
psql_in -1 < "$HERE/banks.sql"
psql_in -1 < "$HERE/banks.sql"

want_templates=$(python3 -c 'import json,glob; print(sum(len(json.load(open(f))) for f in glob.glob("'"$HERE"'/templates/*.json")))')
want_senders=$(python3 -c 'import json; print(len(json.load(open("'"$HERE"'/senders.json"))["senders"]))')
got=$(docker exec "$NAME" psql -U postgres -At -c "SELECT (SELECT count(*) FROM senders) || ' ' || (SELECT count(*) FROM sms_templates WHERE status = 'active' AND origin = 'curated')")
if [ "$got" != "$want_senders $want_templates" ]; then
  echo "FAIL: database has senders/templates '$got', want '$want_senders $want_templates'" >&2
  exit 1
fi

# An issuer seeded earlier under another id (legal name, matching short name)
# must win: no duplicate issuer, and the sender points at the earlier id.
docker exec "$NAME" psql -U postgres -q -c "CREATE DATABASE fallback" >/dev/null
psql_fb() { docker exec -i "$NAME" psql -U postgres -d fallback -v ON_ERROR_STOP=1 -q "$@"; }
psql_fb < "$REPO/db/migrations/0001_init.sql"
psql_fb -c "INSERT INTO issuers (id, name, short_name) VALUES ('federal-bank', 'The Federal Bank Limited', 'Federal Bank'), ('canara-bank', 'Canara Bank', 'Canara')"
psql_fb -1 < "$HERE/banks.sql"
fb=$(docker exec "$NAME" psql -U postgres -d fallback -At -c "SELECT (SELECT count(*) FROM issuers WHERE id IN ('federal', 'canara')) || ' ' || (SELECT issuer_id FROM senders WHERE id = 'FEDBNK') || ' ' || (SELECT issuer_id FROM senders WHERE id = 'CANBNK') || ' ' || (SELECT count(*) FROM senders WHERE issuer_id IS NULL)")
if [ "$fb" != "0 federal-bank canara-bank 0" ]; then
  echo "FAIL: issuer fallback gave '$fb', want '0 federal-bank canara-bank 0'" >&2
  exit 1
fi
echo "verify: ok ($got senders/templates loaded, idempotent, issuer fallback by name and short name)"
