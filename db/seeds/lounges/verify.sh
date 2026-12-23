#!/usr/bin/env bash
# Prove the lounge seed loads: start a throwaway Postgres container on a random
# local port, apply db/migrations/*.sql, check the seed refuses to load before
# db/seeds/catalog, apply db/seeds/catalog/*.sql, load the seed twice (it must be
# idempotent), check row counts and constraints, then remove the container.
#
#   ./verify.sh                 uses postgres:18-alpine (deploy's image)
#   PG_IMAGE=postgres:17-alpine ./verify.sh
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../../.." && pwd)"
image="${PG_IMAGE:-postgres:18-alpine}"
name="lounge-seed-verify-$$-$RANDOM"

cleanup() { docker rm -f "$name" >/dev/null 2>&1 || true; }
trap cleanup EXIT

docker run -d --rm --name "$name" -e POSTGRES_PASSWORD=verify-only -p 127.0.0.1::5432 "$image" >/dev/null
psql=(docker exec -i "$name" psql -X -q -U postgres -d postgres -v ON_ERROR_STOP=1)

for _ in $(seq 1 60); do
    if docker exec "$name" pg_isready -U postgres -q 2>/dev/null \
        && "${psql[@]}" -c 'SELECT 1' >/dev/null 2>&1; then
        break
    fi
    sleep 1
done

for m in "$repo"/db/migrations/*.sql; do
    echo "verify.sh: applying $(basename "$m")"
    "${psql[@]}" --single-transaction -f - < "$m"
done

if PSQL="${psql[*]}" "$here/load.sh" 2>"$here/.verify-err"; then
    rm -f "$here/.verify-err"
    echo "verify.sh: FAIL seed loaded without db/seeds/catalog" >&2; exit 1
fi
grep -q "apply db/seeds/catalog first" "$here/.verify-err" \
    || { cat "$here/.verify-err" >&2; rm -f "$here/.verify-err"; echo "verify.sh: FAIL wrong error" >&2; exit 1; }
rm -f "$here/.verify-err"
echo "verify.sh: refused to load before the catalog seed, as it should"

for s in "$repo"/db/seeds/catalog/*.sql; do
    echo "verify.sh: applying catalog seed $(basename "$s")"
    "${psql[@]}" --single-transaction -f - < "$s"
done

PSQL="${psql[*]}" "$here/load.sh"
PSQL="${psql[*]}" "$here/load.sh"   # second run must change nothing

expected="$(python3 - "$here" <<'EOF'
import sys
sys.path.insert(0, sys.argv[1])
import build_seed as bs
ds = bs.build()
aliases = sum(len(x.listings) for x in ds.lounges)
links = len({(l.programme_id, x.id) for x in ds.lounges for l in x.listings})
urls = len({m["url"] for m in ds.owned_lists})
print(f"{len(ds.programmes)} {urls} {len(ds.lounges)} {aliases} {links}")
EOF
)"
own_ids="$(python3 - "$here" <<'EOF'
import sys
sys.path.insert(0, sys.argv[1])
import build_seed as bs
print(",".join(f"'{p['id']}'" for p in bs.build().programmes))  # ids match ^[a-z0-9._-]+$
EOF
)"

actual="$("${psql[@]}" -At -F ' ' <<EOF
SELECT (SELECT count(*) FROM lounge_programmes WHERE id IN ($own_ids)),
       (SELECT count(*) FROM sources WHERE description LIKE '%Seeded by db/seeds/lounges.%'),
       (SELECT count(*) FROM lounges),
       (SELECT count(*) FROM lounge_aliases),
       (SELECT count(*) FROM programme_lounges);
EOF
)"
echo "verify.sh: expected programmes sources lounges aliases links = $expected"
echo "verify.sh: actual   programmes sources lounges aliases links = $actual"
[[ "$expected" == "$actual" ]] || { echo "verify.sh: FAIL row counts differ" >&2; exit 1; }

problems="$("${psql[@]}" -At <<'EOF'
SELECT 'lounge without programme: ' || l.id FROM lounges l
 WHERE NOT EXISTS (SELECT 1 FROM programme_lounges p WHERE p.lounge_id = l.id)
UNION ALL
SELECT 'alias without source: ' || a.id FROM lounge_aliases a WHERE a.source_id IS NULL
UNION ALL
SELECT 'zone rule broken: ' || id FROM lounges WHERE (kind = 'airport') <> (zone IS NOT NULL)
UNION ALL
SELECT 'source tier mismatch: ' || url FROM sources
 WHERE description LIKE '%Seeded by db/seeds/lounges.%'
   AND NOT ((source_type = 'issuer_document' AND tier = 1)
         OR (source_type IN ('network_page', 'lounge_programme_page') AND tier = 3))
UNION ALL
SELECT 'seeded link with a fact: ' || id FROM programme_lounges WHERE fact_id IS NOT NULL
UNION ALL
SELECT 'alias raw_terminal carries a lounge code: ' || a.id FROM lounge_aliases a
 WHERE a.raw_terminal ~ ' \| [A-Z0-9]{3,6}$';
EOF
)"
if [[ -n "$problems" ]]; then
    echo "verify.sh: FAIL" >&2
    echo "$problems" >&2
    exit 1
fi

"${psql[@]}" -At -F ' | ' <<'EOF'
SELECT 'by programme: ' || programme_id, count(*) FROM programme_lounges GROUP BY 1 ORDER BY 1;
EOF
echo "verify.sh: OK"
