#!/usr/bin/env bash
# Verify the catalog seed end to end against a throwaway Postgres:
#   1. validate catalog_seed.json and check the generated files are current
#   2. start postgres in Docker on a random port, apply db/migrations/*.sql
#   3. load the seeds twice (the second run must be a no-op) and run the tests
# The container is removed on exit.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../.." && pwd)"
PG_IMAGE="${PG_IMAGE:-postgres:19}"
UVRUN=(uv run -q --no-project --python 3.15 --with jsonschema --with "psycopg[binary]" --with pytest)
NAME="catalog-seed-verify-$$"

cleanup() { docker rm -f -v "$NAME" >/dev/null 2>&1 || true; }
trap cleanup EXIT

"${UVRUN[@]}" python "$HERE/seedtool.py" check

docker run -d --name "$NAME" -e POSTGRES_PASSWORD=seedtest -e POSTGRES_DB=catalog -p 127.0.0.1::5432 "$PG_IMAGE" >/dev/null
PORT="$(docker port "$NAME" 5432/tcp | head -n1 | sed 's/.*://')"
for _ in $(seq 1 60); do
  docker exec "$NAME" pg_isready -U postgres -d catalog >/dev/null 2>&1 && break
  sleep 1
done
sleep 1
URL="postgresql://postgres:seedtest@127.0.0.1:${PORT}/catalog"

for f in "$REPO"/db/migrations/*.sql; do
  echo "migration: $(basename "$f")"
  docker exec -i "$NAME" psql -q -v ON_ERROR_STOP=1 --single-transaction -U postgres -d catalog < "$f"
done

"${UVRUN[@]}" python "$HERE/seedtool.py" load --database-url "$URL"
"${UVRUN[@]}" python "$HERE/seedtool.py" load --database-url "$URL"
SEED_TEST_DATABASE_URL="$URL" "${UVRUN[@]}" python -m pytest -q -p no:cacheprovider "$HERE/tests"

docker exec "$NAME" psql -U postgres -d catalog -c \
  "SELECT (SELECT count(*) FROM issuers) issuers, (SELECT count(*) FROM card_products) products,
          (SELECT count(*) FROM lounge_programmes) programmes, (SELECT count(*) FROM spend_categories) categories,
          (SELECT count(*) FROM sources) sources"
echo "catalog seed verified"
