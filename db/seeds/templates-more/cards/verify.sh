#!/usr/bin/env bash
# End-to-end check of db/seeds/templates-more/cards:
#   1. the checker's engine against the spec's conformance fixtures,
#   2. the library (dialect, field rules, every sample, fixtures current,
#      no clash with the sibling seed libraries),
#   3. JSON Schema validation of every template,
#   4. db/seeds/verify.sh: every seed (this library is in the merged
#      ../../0300_sms_senders_templates.sql) loaded twice on a throwaway Postgres,
#      the second load changing nothing,
#   5. every sender and template of this library is in the database, candidates
#      still candidates.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../../.." && pwd)"
SEEDS="$REPO/db/seeds"

(cd "$HERE/tools/check" && go vet ./... && go test -count=1 ./... && go run . -root ../..)
(cd "$REPO" && uv run --no-project --python 3.15 --with jsonschema python -I db/seeds/templates-more/cards/tools/schema_check.py)
"$SEEDS/verify.sh"

NAME="seedcards-verify-$$"
docker run -d --rm --name "$NAME" -e POSTGRES_PASSWORD=verify postgres:19-alpine >/dev/null
trap 'docker stop "$NAME" >/dev/null 2>&1 || true' EXIT
for _ in $(seq 1 60); do
  docker exec "$NAME" pg_isready -U postgres >/dev/null 2>&1 && docker exec "$NAME" psql -U postgres -c 'SELECT 1' >/dev/null 2>&1 && break
  sleep 1
done
PSQL="docker exec -i $NAME psql -U postgres -d postgres" SEEDS_SKIP_CHECK=1 "$SEEDS/load.sh" --migrate >/dev/null

read -r sids nsenders tids ntemplates ncand <<< "$(python3 - "$HERE" <<'PY'
import json, glob, sys
here = sys.argv[1]
ss = [s["id"] for s in json.load(open(f"{here}/senders.json"))["senders"]]
ts = [t for f in sorted(glob.glob(f"{here}/templates/*.json")) for t in json.load(open(f))]
q = lambda xs: ",".join(f"'{x}'" for x in xs)
print(q(ss), len(ss), q(t["id"] for t in ts), len(ts), sum(t["status"] == "candidate" for t in ts))
PY
)"
got=$(docker exec "$NAME" psql -U postgres -At -c "SELECT (SELECT count(*) FROM senders WHERE id IN ($sids)) || ' ' || (SELECT count(*) FROM sms_templates WHERE origin = 'curated' AND id IN ($tids)) || ' ' || (SELECT count(*) FROM sms_templates WHERE status = 'candidate' AND id IN ($tids))")
if [ "$got" != "$nsenders $ntemplates $ncand" ]; then
  echo "FAIL: database has senders/templates/candidates '$got' of this library, want '$nsenders $ntemplates $ncand'" >&2
  exit 1
fi
echo "verify: ok ($got senders/templates/candidates of this library loaded, idempotent)"
