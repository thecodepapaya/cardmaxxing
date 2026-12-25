#!/usr/bin/env bash
# Prove the whole seed set loads, in order, and is idempotent:
#   1. the generated seed files are current and the template libraries do not clash
#      (build.py --check);
#   2. a throwaway Postgres container on a random local port: db/seeds/load.sh --migrate
#      on the empty database, then a full dump of every seeded table;
#   3. load.sh again, a second dump, which must be byte-identical to the first
#      (same rows, same versions, same created_at/updated_at: nothing changed);
#   4. row counts match the inputs, every seed file is recorded as seed:<name>, and the
#      same load through the psql path (PSQL=...) gives the same rows.
#   5. a source whose URL moved (0312): a database holding the old URL ends with the same
#      row under the new URL, from 0312 alone and from a full reload.
#   6. the registry's later index source changes (0314) reach a database seeded before them,
#      and a source switched off since stays off.
#   7. the lounge lists added since (0316) reach a database that holds Axis Bank's two sets as
#      one list, as production does: the same lists and rooms as a fresh load, decisions kept.
# The container is removed on exit. Needs Docker and uv.
#
#   db/seeds/verify.sh                       postgres:19-alpine (deploy's image)
#   PG_IMAGE=postgres:17-alpine db/seeds/verify.sh
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
image="${PG_IMAGE:-postgres:19-alpine}"
name="seeds-verify-$$-$RANDOM"
work="$(mktemp -d)"

cleanup() { docker rm -f -v "$name" >/dev/null 2>&1 || true; rm -rf "$work"; }
trap cleanup EXIT

python3 "$here/build.py" --check

docker run -d --name "$name" -e POSTGRES_PASSWORD=verify-only -p 127.0.0.1::5432 "$image" >/dev/null
port="$(docker port "$name" 5432/tcp | head -n1 | sed 's/.*://')"
psql_db() { local db="$1"; shift; docker exec -i "$name" psql -X -q -v ON_ERROR_STOP=1 -U postgres -d "$db" "$@"; }
for _ in $(seq 1 60); do
    if docker exec "$name" pg_isready -U postgres -q 2>/dev/null && psql_db postgres -c 'SELECT 1' >/dev/null 2>&1; then
        break
    fi
    sleep 1
done
psql_db postgres -c "CREATE DATABASE seeds_url" -c "CREATE DATABASE seeds_psql"
url="postgres://postgres:verify-only@127.0.0.1:${port}/seeds_url?sslmode=disable"

# Every row of every table a seed writes, every column, in a stable order.
dump() {
    psql_db "$1" -At <<'EOF'
SELECT 'spend_categories', to_jsonb(t) FROM spend_categories t ORDER BY id;
SELECT 'issuers', to_jsonb(t) FROM issuers t ORDER BY id;
SELECT 'card_products', to_jsonb(t) FROM card_products t ORDER BY id;
SELECT 'lounge_programmes', to_jsonb(t) FROM lounge_programmes t ORDER BY id;
SELECT 'sources', to_jsonb(t) FROM sources t ORDER BY url;
SELECT 'issuer_sitemaps', to_jsonb(t) FROM issuer_sitemaps t ORDER BY issuer_id;
SELECT 'lounges', to_jsonb(t) FROM lounges t ORDER BY id;
SELECT 'lounge_aliases', to_jsonb(t) FROM lounge_aliases t ORDER BY id;
SELECT 'programme_lounges', to_jsonb(t) FROM programme_lounges t ORDER BY id;
SELECT 'card_programmes', to_jsonb(t) FROM card_programmes t ORDER BY id;
SELECT 'seed_documents', to_jsonb(t) FROM seed_documents t ORDER BY source_id;
SELECT 'senders', to_jsonb(t) FROM senders t ORDER BY id;
SELECT 'sms_templates', to_jsonb(t) FROM sms_templates t ORDER BY id;
SELECT 'sms_template_version_seq', last_value FROM sms_template_version_seq;
SELECT 'sequence ' || sequencename, last_value FROM pg_sequences WHERE schemaname = 'public' ORDER BY sequencename;
SELECT 'schema_migrations', name FROM schema_migrations ORDER BY name;
EOF
}

echo "== first load (DATABASE_URL path, with --migrate)"
SEEDS_SKIP_CHECK=1 DATABASE_URL="$url" "$here/load.sh" --migrate
dump seeds_url > "$work/first"
echo "== second load"
SEEDS_SKIP_CHECK=1 DATABASE_URL="$url" "$here/load.sh" --migrate
dump seeds_url > "$work/second"
if ! diff -u "$work/first" "$work/second" > "$work/diff"; then
    head -40 "$work/diff" >&2
    echo "verify.sh: FAIL the second load changed the database" >&2
    exit 1
fi
echo "verify.sh: second load changed nothing ($(wc -l < "$work/first" | tr -d ' ') dumped rows identical)"

# Counts against the inputs.
expected="$(cd "$here" && python3 - <<'EOF'
import json, sys
sys.path.insert(0, ".")
import build
m = build.merge()
cat = json.load(open("catalog/catalog_seed.json"))
reg = json.load(open("issuers/registry.json"))
issuers = {i["id"] for i in cat["issuers"]} | {i["id"] for i in m["issuers"]} | {i["id"] for i in reg["issuers"]}
# The senders of the template libraries, and those the header list adds (0313).
trai = json.load(open("senders/issuer_headers.json"))["issuers"]
senders = {s["id"] for s in m["senders"]} | {h for e in trai.values() for h in e["headers"]}
print(len(issuers), len(senders), len(m["templates"]),
      len(cat["products"]), len(cat["spend_categories"]))
EOF
)"
actual="$(psql_db seeds_url -At -F ' ' -c "SELECT (SELECT count(*) FROM issuers), (SELECT count(*) FROM senders),
    (SELECT count(*) FROM sms_templates WHERE origin = 'curated'), (SELECT count(*) FROM card_products),
    (SELECT count(*) FROM spend_categories)")"
echo "verify.sh: issuers senders templates products categories expected=$expected actual=$actual"
[[ "$expected" == "$actual" ]] || { echo "verify.sh: FAIL row counts differ" >&2; exit 1; }

# The header list's senders (0313): every header an earlier seed file did not have is
# there, active and transactional, under the issuer the alias table names.
expected="$(cd "$here" && python3 - <<'EOF'
import json, sys
sys.path.insert(0, ".")
import build
earlier = {s["id"] for s in build.merge()["senders"]}
trai = json.load(open("senders/issuer_headers.json"))["issuers"]
new = [(h, i) for i, e in trai.items() for h in e["headers"] if h not in earlier]
print(len(new), len(new))
EOF
)"
mark="display_name LIKE '%(DLT header list)'"
actual="$(psql_db seeds_url -At -F ' ' -c "SELECT (SELECT count(*) FROM senders WHERE $mark),
    (SELECT count(*) FROM senders WHERE $mark AND status = 'active' AND kind = 'transactional' AND issuer_id IS NOT NULL)")"
echo "verify.sh: header list's senders, new and active, expected=$expected actual=$actual"
[[ "$expected" == "$actual" ]] || { echo "verify.sh: FAIL the header list's sender counts differ" >&2; exit 1; }
# 0313 never touches a row that exists: one the owner retired, one the owner gave to another
# issuer as promotional, and one recorded without an issuer stay as they are. Rolled back.
decided="$({
    cat <<EOF
BEGIN;
CREATE TEMP TABLE picked ON COMMIT DROP AS SELECT id, row_number() OVER (ORDER BY id) AS n FROM senders WHERE $mark ORDER BY id LIMIT 3;
UPDATE senders SET status = 'retired' WHERE id = (SELECT id FROM picked WHERE n = 1);
UPDATE senders SET issuer_id = (SELECT min(id) FROM issuers), kind = 'promotional', display_name = 'owner' WHERE id = (SELECT id FROM picked WHERE n = 2);
UPDATE senders SET status = 'unverified', issuer_id = NULL, display_name = id WHERE id = (SELECT id FROM picked WHERE n = 3);
CREATE TEMP TABLE before ON COMMIT DROP AS SELECT s.id, s.issuer_id, s.display_name, s.kind, s.status, s.updated_at FROM senders s;
EOF
    cat "$here/0313_header_list_senders.sql"
    cat <<EOF
SELECT (SELECT count(*) FROM picked) || ' ' || (SELECT count(*) FROM senders s JOIN before b USING (id)
         WHERE (s.issuer_id, s.display_name, s.kind, s.status, s.updated_at) IS DISTINCT FROM (b.issuer_id, b.display_name, b.kind, b.status, b.updated_at))
       || ' ' || ((SELECT count(*) FROM senders) - (SELECT count(*) FROM before));
ROLLBACK;
EOF
} | psql_db seeds_url -At -f -)"
[[ "$decided" == "3 0 0" ]] || { echo "verify.sh: FAIL 0313 changed a sender that existed: $decided" >&2; exit 1; }
echo "verify.sh: 0313 leaves a retired, a reassigned and an unverified sender as they are"

# The issuer registry (0310) and the blocked hand-typed sources (0311): index sources, how many
# of them are seeded inactive, issuers with a type, sources blocked; and no card from either.
expected="$(cd "$here" && python3 - <<'EOF'
import json
reg = json.load(open("issuers/registry.json"))
cat = json.load(open("catalog/catalog_seed.json"))
src = [s for i in reg["issuers"] for s in i["index_sources"]]
print(len(src), sum(not s["verified"] for s in src), sum(i["issuer_type"] is not None for i in reg["issuers"]),
      sum(s.get("url_status") == "blocked" for s in cat["sources"]), len(cat["products"]))
EOF
)"
actual="$(psql_db seeds_url -At -F ' ' -c "SELECT (SELECT count(*) FROM sources WHERE role = 'index' AND origin = 'seed'),
    (SELECT count(*) FROM sources WHERE role = 'index' AND NOT active),
    (SELECT count(*) FROM issuers WHERE issuer_type IS NOT NULL),
    (SELECT count(*) FROM sources WHERE role = 'document' AND NOT active AND fetch_state = 'blocked'),
    (SELECT count(*) FROM card_products)")"
echo "verify.sh: index-sources inactive-index typed-issuers blocked-sources products expected=$expected actual=$actual"
[[ "$expected" == "$actual" ]] || { echo "verify.sh: FAIL issuer registry counts differ" >&2; exit 1; }

want_records="$(cd "$here" && ls [0-9]*.sql | sed 's/\.sql$//; s/^/seed:/' | sort)"
got_records="$(psql_db seeds_url -At -c "SELECT name FROM schema_migrations WHERE name LIKE 'seed:%' ORDER BY name")"
[[ "$want_records" == "$got_records" ]] || { echo "verify.sh: FAIL schema_migrations seed rows: $got_records" >&2; exit 1; }

problems="$(psql_db seeds_url -At <<'EOF'
SELECT 'duplicate issuer name: ' || lower(name) FROM issuers GROUP BY lower(name) HAVING count(*) > 1
UNION ALL
SELECT 'index source off its issuer''s domains: ' || s.url FROM sources s JOIN issuers i ON i.id = s.issuer_id
 WHERE s.role = 'index' AND NOT (substring(s.url from '^https?://([^/:]+)') = ANY (i.domains))
UNION ALL
SELECT 'index source names a card: ' || url FROM sources WHERE role = 'index' AND card_product_id IS NOT NULL
UNION ALL
SELECT 'template sender not registered: ' || t.id FROM sms_templates t
 WHERE EXISTS (SELECT 1 FROM unnest(t.senders) s WHERE s NOT IN (SELECT id FROM senders))
UNION ALL
SELECT 'lounge without programme: ' || l.id FROM lounges l
 WHERE NOT EXISTS (SELECT 1 FROM programme_lounges p WHERE p.lounge_id = l.id)
UNION ALL
SELECT 'zone rule broken: ' || id FROM lounges WHERE (kind = 'airport') <> (zone IS NOT NULL)
UNION ALL
SELECT 'seeded lounge row has no citable seed document: ' || p.programme_id || ' ' || p.lounge_id
  FROM programme_lounges p
 WHERE NOT EXISTS (SELECT 1 FROM lounge_aliases a JOIN seed_documents d ON d.source_id = a.source_id
                    WHERE a.lounge_id = p.lounge_id AND a.programme_id = p.programme_id);
EOF
)"
[[ -z "$problems" ]] || { echo "verify.sh: FAIL" >&2; echo "$problems" >&2; exit 1; }

echo "== psql path (PSQL=docker exec ... psql), loaded twice"
PSQL="docker exec -i $name psql -U postgres -d seeds_psql" SEEDS_SKIP_CHECK=1 "$here/load.sh" --migrate >/dev/null
PSQL="docker exec -i $name psql -U postgres -d seeds_psql" SEEDS_SKIP_CHECK=1 "$here/load.sh" --migrate >/dev/null
# Timestamps differ between the two databases; compare everything else.
norm() { python3 -c '
import json, sys
for line in sys.stdin:
    table, _, row = line.rstrip("\n").partition("|")
    try:
        v = json.loads(row)
    except ValueError:
        print(table, row); continue
    if isinstance(v, dict):
        for k in ("created_at", "updated_at", "activated_at"):
            v.pop(k, None)
    print(table, json.dumps(v, sort_keys=True))
'; }
dump seeds_url | norm > "$work/url"
dump seeds_psql | norm > "$work/psql"
if ! diff -u "$work/url" "$work/psql" > "$work/diff2"; then
    head -40 "$work/diff2" >&2
    echo "verify.sh: FAIL the psql path loaded different rows" >&2
    exit 1
fi
echo "verify.sh: psql path loads the same rows"

# Moved source URLs (lounges/sources.json former_urls, 0312): a database that still holds the
# old URL, as production did, gets the new one on the same row, from 0312 alone (the API
# applies only new files) and from a full reload (0200 moves it before its inserts).
moves="$(cd "$here" && python3 - <<'EOF'
import json
for m in json.load(open("lounges/sources.json"))["lists"]:
    for old in m.get("former_urls", []):
        print(old, m["url"])
EOF
)"
if [[ -n "$moves" ]]; then
    # The move itself touches the row's updated_at (as it should); everything else must match.
    dump seeds_psql | norm > "$work/moved-before"
    put_back() {
        while read -r old new; do
            [[ "$(psql_db seeds_psql -At -c "UPDATE sources SET url = '$old' WHERE url = '$new' RETURNING 1")" == 1 ]] \
                || { echo "verify.sh: FAIL no sources row for $new" >&2; exit 1; }
        done <<< "$moves"
    }
    same_as_before() {
        dump seeds_psql | norm > "$work/moved-after"
        if ! diff -u "$work/moved-before" "$work/moved-after" > "$work/diff3"; then
            head -40 "$work/diff3" >&2
            echo "verify.sh: FAIL $1" >&2
            exit 1
        fi
    }
    put_back
    psql_db seeds_psql -f - < "$here/0312_moved_source_urls.sql"
    same_as_before "0312 did not move the old URL onto the same row"
    psql_db seeds_psql -f - < "$here/0312_moved_source_urls.sql"
    same_as_before "0312 applied twice changed the database"
    put_back
    PSQL="docker exec -i $name psql -U postgres -d seeds_psql" SEEDS_SKIP_CHECK=1 "$here/load.sh" --migrate >/dev/null
    same_as_before "a full reload over the old URL made a second row or left the old URL"
    echo "verify.sh: moved source URLs keep their row ($(wc -l <<< "$moves" | tr -d ' ') moved; 0312 alone, twice, and a full reload)"
fi
# The registry's later changes (0314): a database seeded before them, as production was, has the
# moved pages under their old URL and the since confirmed ones inactive with 0310's mark. 0314
# alone, twice, and a full reload must each end in the same rows as a fresh load.
index_before="$(cd "$here" && python3 - <<'EOF'
import json, sys
sys.path.insert(0, "issuers")
import registry as reg
for i in reg.load_registry()["issuers"]:
    for s in i["index_sources"]:
        if s.get("confirmed_by"):
            old = reg.source_description(i, {**s, "verified": False})
            print(f"UPDATE sources SET active = false, description = {reg.q(old)} WHERE url = {reg.q(s['url'])};")
        for former in s.get("former_urls", []):
            print(f"UPDATE sources SET url = {reg.q(former)} WHERE url = {reg.q(s['url'])};")
EOF
)"
if [[ -n "$index_before" ]]; then
    dump seeds_psql | norm > "$work/index-before"
    index_same() {
        dump seeds_psql | norm > "$work/index-after"
        if ! diff -u "$work/index-before" "$work/index-after" > "$work/diff4"; then
            head -40 "$work/diff4" >&2
            echo "verify.sh: FAIL $1" >&2
            exit 1
        fi
    }
    psql_db seeds_psql -f - <<< "$index_before"
    dump seeds_psql | norm > "$work/index-old"
    ! diff -q "$work/index-before" "$work/index-old" >/dev/null || { echo "verify.sh: FAIL the old state is not old" >&2; exit 1; }
    psql_db seeds_psql -f - < "$here/0314_index_sources_update.sql"
    index_same "0314 did not bring an older database to the registry"
    psql_db seeds_psql -f - < "$here/0314_index_sources_update.sql"
    index_same "0314 applied twice changed the database"
    psql_db seeds_psql -f - <<< "$index_before"
    PSQL="docker exec -i $name psql -U postgres -d seeds_psql" SEEDS_SKIP_CHECK=1 "$here/load.sh" --migrate >/dev/null
    index_same "a full reload over an older registry differs from a fresh load"
    # An added page is inserted; one switched off after 0314 stays off. Rolled back.
    got="$({
        echo "BEGIN; CREATE TEMP TABLE t ON COMMIT DROP AS SELECT url FROM sources WHERE role = 'index' AND active ORDER BY url LIMIT 3;"
        echo "DELETE FROM sources WHERE url = (SELECT min(url) FROM t);"
        echo "UPDATE sources SET active = false, fetch_state = 'blocked' WHERE url = (SELECT max(url) FROM t);"
        # Turned on by hand (the mark stays), then blocked by fetch.
        echo "UPDATE sources SET active = false, fetch_state = 'blocked', consecutive_errors = 6, description = '[not fetched on 2026-12-25: no answer] x' WHERE url = (SELECT url FROM t ORDER BY url OFFSET 1 LIMIT 1);"
        cat "$here/0314_index_sources_update.sql"
        echo "SELECT string_agg(s.active::text, ' ' ORDER BY s.url) FROM sources s JOIN t USING (url); ROLLBACK;"
    } | psql_db seeds_psql -At -f -)"
    [[ "$got" == "true false false" ]] || { echo "verify.sh: FAIL 0314 added or switched on the wrong source: $got" >&2; exit 1; }
    echo "verify.sh: 0314 moves, adds and turns on index sources, and leaves one switched off since as it is"
fi

# Lounge lists added since the first seed (0316). Put a database back to what production holds
# (one Axis list with the rooms of both sets, none of the new lists, a room the scraper made at
# the wrong airport), with two decisions on it. 0316 alone, twice, must end like a fresh load.
lists_dump() {
    psql_db seeds_psql -At <<'EOF'
SELECT 'list', id, name, operator, website, issuer_id, label, lifecycle FROM lounge_programmes ORDER BY id;
SELECT 'room', id, location_name, city, terminal, zone, name, status FROM lounges ORDER BY id;
SELECT 'entry', programme_id, lounge_id, effective_from, owner_decision, owner_decided_by FROM programme_lounges ORDER BY 2, 3;
SELECT 'alias', a.programme_id, a.lounge_id, s.url, a.raw_name, a.raw_terminal, a.match_method
  FROM lounge_aliases a LEFT JOIN sources s ON s.id = a.source_id ORDER BY 2, 3, 6, 5;
SELECT 'document', s.url, s.tier, s.source_type, s.programme_id, d.document_sha256, d.retrieved_at
  FROM seed_documents d JOIN sources s ON s.id = d.source_id ORDER BY 2;
EOF
}
back="$(cd "$here" && python3 - <<'EOF'
import sys
sys.path.insert(0, "lounges")
import build_seed as bs
ds = bs.build()
first, added = ds.part(added=False), ds.part(added=True)
ids = lambda xs: ", ".join(bs.q(x) for x in xs)
[(old, new, moved)] = bs.split_rooms(ds)
programmes = ids(p["id"] for p in added.programmes)
filled = ids({m["programme_id"] for m in added.lists} - {p["id"] for p in added.programmes})
urls = ids({m["url"] for m in added.lists} - {m["url"] for m in first.lists})
rooms = ids(sorted({x.id for x in added.lounges} - {x.id for x in first.lounges} - set(moved)))
print("BEGIN;")
for t in ("programme_lounges", "lounge_aliases"):
    print(f"UPDATE {t} SET programme_id = {bs.q(old)} WHERE programme_id = {bs.q(new)} AND lounge_id IN ({ids(moved)});")
    print(f"DELETE FROM {t} WHERE programme_id IN ({programmes}) OR programme_id IN ({filled});")
print(f"DELETE FROM seed_documents WHERE source_id IN (SELECT id FROM sources WHERE url IN ({urls}));")
print(f"DELETE FROM sources WHERE url IN ({urls});")
print(f"DELETE FROM lounge_programmes WHERE id IN ({programmes});")
print(f"DELETE FROM lounges WHERE id IN ({rooms});")
print("UPDATE lounge_programmes SET issuer_id = NULL, label = NULL;")
print(f"UPDATE programme_lounges SET owner_decision = 'confirmed', owner_decided_by = 'owner-review', owner_decided_at = now() WHERE programme_id = {bs.q(old)} AND lounge_id IN ('bdq-x-premium-lounge', 'del-t2-encalm-lounge');")
print("INSERT INTO lounges (id, kind, location_code, location_name, city, country, terminal, zone, name, normalised_name)"
      " VALUES ('ixa-t1-zesto-lounge', 'airport', 'IXA', 'Allahabad', 'Allahabad', 'IN', 'T1', 'domestic', 'Zesto Lounge', 'zesto lounge');")
# The room 0200 used to load twice: Axis's and HDFC's debit list named it by its old name, and the
# owner confirmed it on Axis's.
[(twin, kept)] = bs.SAME_ROOMS.items()
print("INSERT INTO lounges (id, kind, location_code, location_name, city, country, terminal, zone, name, normalised_name)"
      f" VALUES ({bs.q(twin)}, 'airport', 'BLR', 'Bengaluru', 'Bengaluru', 'IN', 'T1', 'domestic', 'BLR Domestic Lounge', 'blr domestic lounge');")
print(f"UPDATE programme_lounges SET lounge_id = {bs.q(twin)} WHERE lounge_id = {bs.q(kept)} AND programme_id IN ({bs.q(old)}, 'hdfc-debit-airport');")
print(f"UPDATE lounge_aliases SET lounge_id = {bs.q(twin)}, match_method = 'exact' WHERE lounge_id = {bs.q(kept)} AND programme_id IN ({bs.q(old)}, 'hdfc-debit-airport');")
print(f"UPDATE programme_lounges SET owner_decision = 'confirmed', owner_decided_by = 'owner-review', owner_decided_at = now() WHERE programme_id = {bs.q(old)} AND lounge_id = {bs.q(twin)};")
print("COMMIT;")
EOF
)"
# What a fresh load looks like with those decisions on the rows of their lists, and the room closed.
lists_dump | sed -E '/^entry\|(axis-domestic-airport-set-b\|bdq-x-premium-lounge|axis-domestic-airport\|(del-t2-encalm-lounge|blr-t1-080-domestic-lounge-east))\|/s/\|\|$/|confirmed|owner-review/' \
    > "$work/lists-fresh"
echo 'room|ixa-t1-zesto-lounge|Allahabad|Allahabad|T1|domestic|Zesto Lounge|closed' >> "$work/lists-fresh"
echo 'room|blr-t1-blr-domestic-lounge|Bengaluru|Bengaluru|T1|domestic|BLR Domestic Lounge|closed' >> "$work/lists-fresh"
psql_db seeds_psql -f - <<< "$back"
lists_dump > "$work/lists-old"
[[ "$(grep -c '^entry|axis-domestic-airport|' "$work/lists-old")" == 21 ]] || { echo "verify.sh: FAIL the old state is not old" >&2; exit 1; }
for turn in "did not bring an older database to the lists" "applied twice changed the lists"; do
    psql_db seeds_psql -f - < "$here/0316_lounge_lists.sql"
    lists_dump > "$work/lists-new"
    if ! diff -u <(sort "$work/lists-fresh") <(sort "$work/lists-new") > "$work/diff5"; then
        head -40 "$work/diff5" >&2
        echo "verify.sh: FAIL 0316 $turn" >&2
        exit 1
    fi
done
echo "verify.sh: 0316 splits Axis Bank's list, makes one room of the one loaded twice, keeps the decisions, and adds the new lists"
echo "verify.sh: OK"
