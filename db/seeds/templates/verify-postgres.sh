#!/usr/bin/env bash
# End-to-end check of seed.sql against a throwaway Postgres container:
#  1. empty database: apply every db/migrations/*.sql in order, then seed.sql twice
#     (idempotence), verifying every sender and template each time;
#  2. a database where a catalog seed already created "HDFC Bank" under a
#     different issuer id: the senders must attach to that existing issuer.
# The container is removed on exit. Needs Docker and Go.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
migrations=("$here"/../../migrations/*.sql)
image="${PG_IMAGE:-postgres:18}"
name="seed-templates-pg-$$"
port=$((20000 + RANDOM % 20000))

cleanup() { docker rm -f "$name" >/dev/null 2>&1 || true; }
trap cleanup EXIT

docker run -d --name "$name" -e POSTGRES_PASSWORD=pw -p "127.0.0.1:$port:5432" "$image" >/dev/null
for _ in $(seq 1 60); do
  if docker exec "$name" pg_isready -U postgres -q 2>/dev/null; then break; fi
  sleep 1
done
sleep 1
psql_in() { docker exec -i "$name" psql -v ON_ERROR_STOP=1 -U postgres -qtA "$@"; }
psql_in -c "CREATE DATABASE fresh" >/dev/null
psql_in -c "CREATE DATABASE existing" >/dev/null

cd "$here/checker"
url() { echo "postgres://postgres:pw@127.0.0.1:$port/$1?sslmode=disable"; }

echo "== 1. empty database, migrations then seed twice"
pre=(); for m in "${migrations[@]}"; do pre+=(-pre "$m"); done
go run . load -database-url "$(url fresh)" "${pre[@]}"
go run . load -database-url "$(url fresh)"

echo "== 2. issuer already present under another id"
for m in "${migrations[@]}"; do docker exec -i "$name" psql -v ON_ERROR_STOP=1 -U postgres -d existing -q < "$m"; done
psql_in -d existing -c "INSERT INTO issuers (id, name, short_name) VALUES ('hdfc', 'HDFC Bank', 'HDFC')" >/dev/null
go run . load -database-url "$(url existing)"
got="$(psql_in -d existing -c "SELECT issuer_id FROM senders WHERE id = 'HDFCBK'")"
dupes="$(psql_in -d existing -c "SELECT count(*) FROM issuers WHERE lower(name) = 'hdfc bank'")"
if [[ "$got" != "hdfc" || "$dupes" != "1" ]]; then
  echo "FAIL: HDFCBK issuer is '$got', HDFC Bank issuer rows: $dupes" >&2
  exit 1
fi
echo "HDFCBK attached to the existing issuer 'hdfc'; no duplicate issuer"
echo "RESULT: OK"
