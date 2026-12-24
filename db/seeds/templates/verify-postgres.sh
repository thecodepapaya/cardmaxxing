#!/usr/bin/env bash
# Kept for existing callers. This library is no longer loaded on its own: it is part
# of db/seeds/0300_sms_senders_templates.sql, which needs the catalog seed first.
#   1. the library check (schema, T02..T11, every sample, fixtures current);
#   2. db/seeds/verify.sh: every seed into a throwaway Postgres twice, the second
#      load must change nothing, no duplicate issuers, every template sender known;
#   3. this library's senders and templates verified row by row on a second
#      throwaway database (go run . load).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
(cd "$here/checker" && go run . check)
"$here/../verify.sh"

name="seed-templates-pg-$$-$RANDOM"
cleanup() { docker rm -f -v "$name" >/dev/null 2>&1 || true; }
trap cleanup EXIT
docker run -d --name "$name" -e POSTGRES_PASSWORD=pw -p 127.0.0.1::5432 "${PG_IMAGE:-postgres:19-alpine}" >/dev/null
port="$(docker port "$name" 5432/tcp | head -n1 | sed 's/.*://')"
for _ in $(seq 1 60); do
  docker exec "$name" pg_isready -U postgres -q 2>/dev/null && docker exec "$name" psql -U postgres -c 'SELECT 1' >/dev/null 2>&1 && break
  sleep 1
done
DATABASE_URL="postgres://postgres:pw@127.0.0.1:$port/postgres?sslmode=disable" "$here/load.sh" -pre migrations
echo "RESULT: OK"
