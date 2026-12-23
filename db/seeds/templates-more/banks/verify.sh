#!/usr/bin/env bash
# End-to-end check of db/seeds/templates-more/banks:
#   1. the checker's engine against the spec's conformance fixtures,
#   2. the library (dialect, field rules, every sample, fixtures current),
#   3. JSON Schema validation of every template,
#   4. db/seeds/verify.sh: every seed (this library is in the merged
#      ../../0300_sms_senders_templates.sql) loaded twice on a throwaway Postgres,
#      the second load changing nothing,
#   5. every sender and template of this library is in that file's database rows,
#   6. the issuer fallback when an issuer already exists under another id.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../../.." && pwd)"
SEEDS="$REPO/db/seeds"

(cd "$HERE/tools/check" && go vet ./... && go test -count=1 ./... && go run . -root ../..)
(cd "$REPO" && uv run --no-project --python 3.12 --with jsonschema python db/seeds/templates-more/banks/tools/schema_check.py)
"$SEEDS/verify.sh"

NAME="seedbanks-verify-$$"
docker run -d --rm --name "$NAME" -e POSTGRES_PASSWORD=verify postgres:18-alpine >/dev/null
trap 'docker stop "$NAME" >/dev/null 2>&1 || true' EXIT
for _ in $(seq 1 60); do
  docker exec "$NAME" pg_isready -U postgres >/dev/null 2>&1 && docker exec "$NAME" psql -U postgres -c 'SELECT 1' >/dev/null 2>&1 && break
  sleep 1
done
PSQL="docker exec -i $NAME psql -U postgres -d postgres" SEEDS_SKIP_CHECK=1 "$SEEDS/load.sh" --migrate >/dev/null

ids() { python3 - "$HERE" "$1" <<'PY'
import json, glob, sys
here, kind = sys.argv[1], sys.argv[2]
if kind == "senders":
    xs = [s["id"] for s in json.load(open(f"{here}/senders.json"))["senders"]]
else:
    xs = [t["id"] for f in sorted(glob.glob(f"{here}/templates/*.json")) for t in json.load(open(f))]
print(",".join(f"'{x}'" for x in xs), len(xs))
PY
}
read -r sids nsenders <<< "$(ids senders)"
read -r tids ntemplates <<< "$(ids templates)"
got=$(docker exec "$NAME" psql -U postgres -At -c "SELECT (SELECT count(*) FROM senders WHERE id IN ($sids)) || ' ' || (SELECT count(*) FROM sms_templates WHERE origin = 'curated' AND id IN ($tids))")
if [ "$got" != "$nsenders $ntemplates" ]; then
  echo "FAIL: database has senders/templates '$got' of this library, want '$nsenders $ntemplates'" >&2
  exit 1
fi

# An issuer seeded earlier under another id (legal name, matching short name)
# must win: no duplicate issuer, and the sender points at the earlier id.
docker exec "$NAME" psql -U postgres -q -c "CREATE DATABASE fallback" >/dev/null
psql_fb() { docker exec -i "$NAME" psql -U postgres -d fallback -v ON_ERROR_STOP=1 -q "$@"; }
for f in "$REPO"/db/migrations/*.sql "$SEEDS"/01*.sql; do psql_fb -1 < "$f"; done
psql_fb -c "INSERT INTO issuers (id, name, short_name) VALUES ('federal-bank', 'The Federal Bank Limited', 'Federal Bank'), ('canara-bank', 'Canara Bank', 'Canara')"
psql_fb -1 < "$SEEDS/0300_sms_senders_templates.sql"
fb=$(docker exec "$NAME" psql -U postgres -d fallback -At -c "SELECT (SELECT count(*) FROM issuers WHERE id IN ('federal', 'canara')) || ' ' || (SELECT issuer_id FROM senders WHERE id = 'FEDBNK') || ' ' || (SELECT issuer_id FROM senders WHERE id = 'CANBNK') || ' ' || (SELECT count(*) FROM senders WHERE issuer_id IS NULL)")
if [ "$fb" != "0 federal-bank canara-bank 0" ]; then
  echo "FAIL: issuer fallback gave '$fb', want '0 federal-bank canara-bank 0'" >&2
  exit 1
fi
echo "verify: ok ($got senders/templates of this library loaded, idempotent, issuer fallback by name and short name)"
