#!/usr/bin/env bash
# End-to-end check of seed.sql against a throwaway Postgres container:
#  1. empty database: apply every db/migrations/*.sql in order, then seed.sql twice
#     (idempotence), verifying every sender and template each time;
#  2. migrations, then the real catalog seed (db/seeds/catalog/*.sql), then
#     seed.sql through psql (no warnings allowed): no duplicate issuers, and
#     every catalog bank's sender points at the catalog issuer id;
#  3. the same with seed.sql applied before the catalog seed.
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

# Catalog issuer ids that the sender registry must attach to.
catalog_check() {
  local db="$1"
  local dupes bad
  dupes="$(psql_in -d "$db" -c "SELECT count(*) FROM issuers WHERE id IN ('hdfc-bank','icici-bank','axis-bank','au-small-finance-bank','yes-bank','hsbc-india')
                                  OR lower(short_name) IN (SELECT lower(short_name) FROM issuers GROUP BY 1 HAVING count(*) > 1)")"
  bad="$(psql_in -d "$db" -c "SELECT string_agg(id || '->' || issuer_id, ' ') FROM senders
                               WHERE id IN ('HDFCBK','HDFCBN','ICICIT','ICICIB','ICICIS','AXISBK','AUBANK','YESBNK','HSBCIN','HSBCIM')
                                 AND issuer_id NOT IN ('hdfc','icici','axis','au','yes','hsbc')")"
  if [[ "$dupes" != "0" || -n "$bad" ]]; then
    echo "FAIL ($db): duplicate issuers: $dupes; senders not on catalog issuers: $bad" >&2
    exit 1
  fi
  psql_in -d "$db" -c "SELECT count(*) FROM issuers" | sed "s/^/issuers in $db: /"
}
catalog=("$here"/../catalog/*.sql)

echo "== 2. migrations, the real catalog seed (db/seeds/catalog/*.sql), then seed.sql with psql"
psql_in -c "CREATE DATABASE catalog_first" >/dev/null
for m in "${migrations[@]}" "${catalog[@]}"; do docker exec -i "$name" psql -v ON_ERROR_STOP=1 -U postgres -d catalog_first -q < "$m"; done
warn="$(docker exec -i "$name" psql -v ON_ERROR_STOP=1 -U postgres -d catalog_first -q < "$here/seed.sql" 2>&1)"
if [[ -n "$warn" ]]; then echo "FAIL: psql printed: $warn" >&2; exit 1; fi
go run . load -database-url "$(url catalog_first)"
catalog_check catalog_first

echo "== 3. seed.sql first, then the catalog seed"
for m in "${migrations[@]}"; do docker exec -i "$name" psql -v ON_ERROR_STOP=1 -U postgres -d existing -q < "$m"; done
go run . load -database-url "$(url existing)"
for m in "${catalog[@]}"; do docker exec -i "$name" psql -v ON_ERROR_STOP=1 -U postgres -d existing -q < "$m"; done
go run . load -database-url "$(url existing)"
catalog_check existing
echo "RESULT: OK"
