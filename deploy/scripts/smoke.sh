#!/usr/bin/env bash
# Local integration smoke test of the PRODUCTION Compose stack. Never run on the VM.
#
# Builds both images, writes throwaway secrets (as files, like production) and an
# env, creates a stand-in for Nginx Proxy Manager's Docker network, and brings up
# db + api from deploy/docker-compose.yml plus, from deploy/compose.smoke.yml, an
# nginx acting as NPM behind Cloudflare, a fake OpenRouter and a static server for
# synthetic issuer documents, under the Compose project cardmaxxing-smoke. Then:
#   - migrations, seeds, restart idempotence
#   - public API through the proxy, cache headers
#   - review page through the proxy, on its own host and under REVIEW_PUBLIC_PATH of
#     the API's: Basic auth, CSRF, allowed host, lockout
#   - client address: CF-Connecting-IP from the proxy is the rate-limit key and a
#     client cannot spoof it (or X-Forwarded-For)
#   - hardening: no host ports, read-only root, cap_drop ALL, no-new-privileges,
#     non-root users, secrets as files, the signing key only in the scraper
#   - nightly.sh (scraper run with the fake model, backup), its lock, its status file
#   - the new path for any bank: robots.txt read but not enforced (FETCH_OBEY_ROBOTS
#     defaults to false, decisions.md D100), discover proposes an invented
#     bank's cards from its listing page, and none of it reaches the data pack unreviewed
#   - restore.sh verify (restore into a scratch DB, row counts match)
#   - the served data pack verifies against the public key, part by part
# and removes the stack, its volumes and the network. Nothing calls a real model
# or a real issuer: the seeded real-issuer sources are deactivated in this
# throwaway database (tests/e2e/fixtures/e2e_seed.sql, e2e_discovery_seed.sql).
#
# Usage: deploy/scripts/smoke.sh [--keep]     (--keep leaves the stack running)
set -euo pipefail
cd "$(dirname "$0")/../.."

KEEP=0
[ "${1:-}" = "--keep" ] && KEEP=1
PROJECT="${SMOKE_PROJECT:-cardmaxxing-smoke}"
WORK="$(mktemp -d)"
ENV_FILE="$WORK/smoke.env"
NPM_NET="${PROJECT}-npm"
FAILS=0

pass() { printf 'PASS  %s\n' "$*"; }
fail() { printf 'FAIL  %s\n' "$*"; FAILS=$((FAILS + 1)); }
step() { printf '\n== %s\n' "$*"; }

free_port() {
  python3 -c 'import socket
s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1]); s.close()'
}

DC=(docker compose -p "$PROJECT" -f deploy/docker-compose.yml -f deploy/compose.smoke.yml --env-file "$ENV_FILE")
export COMPOSE_CMD="${DC[*]}" COMPOSE_PROJECT_NAME="$PROJECT"
export STATE_DIR="$WORK/state" BACKUP_DIR="$WORK/backups" SECRETS_DIR="$WORK/secrets" ENV_FILE

cleanup() {
  if [ "$KEEP" = 1 ]; then
    echo "stack left running (--keep). Remove with: ${DC[*]} --profile jobs down -v --remove-orphans; docker network rm $NPM_NET"
    echo "env file: $ENV_FILE"
    return
  fi
  step "teardown"
  "${DC[@]}" --profile jobs down -v --remove-orphans >/dev/null 2>&1 || true
  docker network rm "$NPM_NET" >/dev/null 2>&1 || true
  rm -rf "$WORK"
}
trap cleanup EXIT

step "build images"
docker build -q -f deploy/api.Dockerfile -t cardmaxxing-api:latest . >/dev/null
docker build -q -f deploy/scraper.Dockerfile -t cardmaxxing-scraper:latest . >/dev/null
docker build -q -f deploy/api.Dockerfile --target seeds-export --output "type=local,dest=$WORK/seeds" . >/dev/null
pass "cardmaxxing-api:latest and cardmaxxing-scraper:latest built"

step "throwaway settings, secrets through init-secrets.sh"
NPM_PORT="$(free_port)"
cat >"$ENV_FILE" <<EOF
API_HOST=api.localhost
REVIEW_HOST=review.localhost
REVIEW_PUBLIC_PATH=/review
NPM_NETWORK=$NPM_NET
NPM_STANDIN_PORT=$NPM_PORT
SECRETS_DIR=$SECRETS_DIR
POSTGRES_USER=app
POSTGRES_DB=catalog
SNAPSHOT_KEY_ID=smoke-local
CLIENT_IP_HEADER=CF-Connecting-IP
TEMPLATE_RATE_BURST=3
LOG_LEVEL=info
FETCH_HOST_DELAY_S=0
HEADER_LIST_REFRESH=false
EOF
# As on the VM: init-secrets.sh writes every secret file, a random review password
# (no REVIEW_PASSWORD given), the key pair and SECRETS_GID.
if OPENROUTER_API_KEY=fake-key-for-smoke-only REVIEW_PASSWORD='' deploy/scripts/init-secrets.sh >"$WORK/init-secrets.log" 2>&1 </dev/null; then
  pass "init-secrets.sh created the secret files"
else
  fail "init-secrets.sh failed:"; cat "$WORK/init-secrets.log"; exit 1
fi
APP_TOKEN="$(cat "$SECRETS_DIR/app_token")"
REVIEW_PW="$(cat "$SECRETS_DIR/review_password")"
PG_PW="$(cat "$SECRETS_DIR/postgres_password")"
PUBKEY="$(sed -n 's/^SNAPSHOT_PUBLIC_KEY=//p' "$ENV_FILE")"
[ "${#REVIEW_PW}" -ge 32 ] && ! grep -rqF "$REVIEW_PW" deploy/scripts && pass "review_password is random, not a committed value" || fail "review_password is not a random value"
grep -qF "$REVIEW_PW" "$WORK/init-secrets.log" && fail "init-secrets.sh printed the review password" || pass "init-secrets.sh did not print the review password"
[ -n "$PUBKEY" ] && grep -q "^SECRETS_GID=$(id -g)$" "$ENV_FILE" && pass "SNAPSHOT_PUBLIC_KEY and SECRETS_GID written to the env file" || fail "env file not filled in"
# Override: REVIEW_PASSWORD wins over a random one (only review_password is missing here).
mkdir -p "$WORK/secrets-override" && chmod 700 "$WORK/secrets-override"
for n in postgres_password app_token openrouter_api_key snapshot_signing_key; do cp "$SECRETS_DIR/$n" "$WORK/secrets-override/"; done
cp "$ENV_FILE" "$WORK/override.env"
if SECRETS_DIR="$WORK/secrets-override" ENV_FILE="$WORK/override.env" REVIEW_PASSWORD=override-password-0123456789 \
  deploy/scripts/init-secrets.sh >"$WORK/init-override.log" 2>&1 </dev/null &&
  [ "$(cat "$WORK/secrets-override/review_password")" = override-password-0123456789 ]; then
  pass "REVIEW_PASSWORD given to init-secrets.sh is used"
else
  fail "REVIEW_PASSWORD override:"; cat "$WORK/init-override.log"
fi
set +e
SECRETS_DIR="$WORK/secrets-short" ENV_FILE="$WORK/override.env" REVIEW_PASSWORD=short OPENROUTER_API_KEY=x \
  deploy/scripts/init-secrets.sh >/dev/null 2>&1 </dev/null
rc=$?
set -e
[ "$rc" != 0 ] && pass "init-secrets.sh refuses a REVIEW_PASSWORD under 16 characters" || fail "short REVIEW_PASSWORD accepted"
docker network create "$NPM_NET" >/dev/null
pass "secrets in $SECRETS_DIR, proxy stand-in on 127.0.0.1:$NPM_PORT, network $NPM_NET"
"${DC[@]}" --profile jobs config -q && pass "compose config valid"

step "compose up"
"${DC[@]}" up -d --wait --wait-timeout 300 db api npm-standin fake-openrouter docs
pass "db, api, npm-standin, fake-openrouter, docs healthy"
for s in db api; do
  h="$(docker inspect -f '{{.State.Health.Status}}' "$("${DC[@]}" ps -q "$s")")"
  [ "$h" = healthy ] && pass "$s health check: $h" || fail "$s health: $h"
done

psql_q() { "${DC[@]}" exec -T db psql -U app -d catalog -v ON_ERROR_STOP=1 -tAq "$@"; }
PROXY="http://127.0.0.1:$NPM_PORT"
api() { curl -s -H 'Host: api.localhost' "$@"; }
review() { curl -s -H 'Host: review.localhost' "$@"; }
code() { local f="$1"; shift; "$f" -o /dev/null -w '%{http_code}' "$@" || true; }

step "migrations and seeds"
APPLIED="$(psql_q -c "SELECT name FROM schema_migrations ORDER BY name")"
for f in db/migrations/*.sql; do
  n="$(basename "$f" .sql)"
  printf '%s\n' "$APPLIED" | grep -qx "$n" && pass "migration $n applied" || fail "migration $n not applied"
done
SEEDS="$(ls -1 "$WORK/seeds")"
[ -n "$SEEDS" ] || fail "no seed files in the image"
for f in $SEEDS; do
  printf '%s\n' "$APPLIED" | grep -qx "seed:${f%.sql}" && pass "seed $f applied" || fail "seed $f not applied"
done
for t in issuers card_products spend_categories lounge_programmes sources lounges senders sms_templates; do
  n="$(psql_q -c "SELECT count(*) FROM $t")"
  [ "$n" -gt 0 ] && pass "$t has $n rows" || fail "$t is empty"
done
before="$(printf '%s\n' "$APPLIED" | wc -l)"
"${DC[@]}" restart api >/dev/null && "${DC[@]}" up -d --wait --wait-timeout 120 api >/dev/null
after="$(psql_q -c "SELECT count(*) FROM schema_migrations")"
[ "$before" -eq "$after" ] && pass "restart re-applies nothing ($after rows)" || fail "schema_migrations $before -> $after after restart"

step "public API through the proxy (api.localhost)"
[ "$(code api "$PROXY/healthz")" = 200 ] && pass "GET /healthz 200 ($(api "$PROXY/healthz"))" || fail "GET /healthz"
H="$(api -D - -o /dev/null "$PROXY/v1/pack/manifest")"
head -1 <<<"$H" | grep -q ' 404' && grep -qi '^cache-control: no-store' <<<"$H" && pass "GET /v1/pack/manifest 404, not cacheable, before any pack" || fail "/v1/pack/manifest before run: $H"
H="$(api -D - -o /dev/null -X POST -H 'Content-Type: application/json' -d '{}' "$PROXY/v1/templates/generate")"
printf '%s' "$H" | head -1 | grep -q ' 401' && pass "POST /v1/templates/generate without token 401" || fail "generate without token: $(printf '%s' "$H" | head -1)"
printf '%s' "$H" | grep -qi '^cache-control: no-store' && pass "401 is Cache-Control: no-store" || fail "401 cache header missing"
c="$(code api "$PROXY/")"
body="$(api "$PROXY/")"
[ "$c" = 200 ] && [ "$body" = '{"status":"ok"}' ] && pass "public GET / is the status body, not the review page" || fail "public GET / -> $c $body"
[ "$(code api "$PROXY/privacy-policy.html")" = 200 ] && pass "GET /privacy-policy.html 200 without a token" || fail "GET /privacy-policy.html"
c="$(code api -X POST -H "X-App-Token: $APP_TOKEN" -H 'Content-Type: application/json' --data-binary @<(head -c 20000 /dev/zero | tr '\0' 'a') "$PROXY/v1/templates/generate")"
[ "$c" = 413 ] && pass "20 KB body refused with 413" || fail "large body -> $c"

step "client address: CF-Connecting-IP via the proxy, spoofing does not help"
gen() { api -o /dev/null -w '%{http_code}' -X POST -H "X-App-Token: $APP_TOKEN" -H 'Content-Type: application/json' "$@" -d '{}' "$PROXY/v1/templates/generate"; }
codes=""
for i in 1 2 3 4; do
  codes="$codes $(gen -H 'X-Smoke-Client: 203.0.113.7' -H "CF-Connecting-IP: 198.51.100.$i" -H "X-Forwarded-For: 192.0.2.$i")"
done
case "$codes" in *429) pass "same client, spoofed CF-Connecting-IP/X-Forwarded-For: 4th request 429 (codes:$codes)";; *) fail "spoofing escaped the limit (codes:$codes)";; esac
c="$(gen -H 'X-Smoke-Client: 203.0.113.8')"
[ "$c" != 429 ] && pass "a different client (as Cloudflare reports it) has its own bucket ($c)" || fail "other client limited too ($c)"

step "review page through the proxy (review.localhost)"
c="$(code review "$PROXY/")"; [ "$c" = 401 ] && pass "no credentials -> 401" || fail "no credentials -> $c"
c="$(code review -u "owner:wrong-password-123456" "$PROXY/")"; [ "$c" = 401 ] && pass "wrong password -> 401" || fail "wrong password -> $c"
c="$(code review -u "owner:$REVIEW_PW" "$PROXY/")"; [ "$c" = 200 ] && pass "correct password -> 200" || fail "correct password -> $c"
c="$(code review -u "owner:$REVIEW_PW" "$PROXY/status")"; [ "$c" = 200 ] && pass "GET /status 200 ($(review -u "owner:$REVIEW_PW" "$PROXY/status" | head -c 120))" || fail "/status -> $c"
c="$(code review -u "owner:$REVIEW_PW" -X POST -H 'Origin: https://evil.example' -d 'note=x' "$PROXY/templates/1/withdraw")"
[ "$c" = 403 ] && pass "cross-origin POST -> 403 (CSRF)" || fail "cross-origin POST -> $c"
c="$(curl -s -o /dev/null -w '%{http_code}' -u "owner:$REVIEW_PW" -H 'Host: other.localhost' "$PROXY/" || true)"
[ "$c" != 200 ] && pass "unknown host name refused by the proxy/api ($c)" || fail "review answered on another host"

step "review page under the API's hostname (api.localhost/review/)"
c="$(code api "$PROXY/review/")"; [ "$c" = 401 ] && pass "no credentials -> 401" || fail "/review/ without credentials -> $c"
H="$(api -D - -o "$WORK/review.html" -u "owner:$REVIEW_PW" "$PROXY/review/")"
head -1 <<<"$H" | grep -q ' 200' && grep -q 'href="/review/discovered"' "$WORK/review.html" && pass "correct password -> 200, links stay under /review/" || fail "/review/ -> $(head -1 <<<"$H")"
missing=""
for h in 'cache-control: no-store' 'x-robots-tag: noindex' 'x-frame-options: DENY' "content-security-policy: default-src 'none'"; do grep -qi "^$h" <<<"$H" || missing="$missing [$h]"; done
[ -z "$missing" ] && pass "no-store, noindex, frame denial and CSP survive the proxy" || fail "missing headers:$missing"
c="$(code api -u "owner:$REVIEW_PW" -X POST -H 'Origin: https://evil.example' -d 'note=x' "$PROXY/review/templates/1/withdraw")"
[ "$c" = 403 ] && pass "cross-origin POST -> 403 (CSRF)" || fail "cross-origin POST under /review/ -> $c"
c="$(code api -u "owner:$REVIEW_PW" -X POST -H 'Origin: null' -H 'Sec-Fetch-Site: same-origin' -d 'note=x' "$PROXY/review/templates/none/withdraw")"
[ "$c" = 404 ] && pass "the page's own form behind Referrer-Policy: no-referrer passes the CSRF check (404, no such template)" || fail "own form under /review/ -> $c"
codes=""
for i in 1 2 3 4 5 6 7 8 9 10 11; do
  codes="$codes $(code api -u "owner:wrong-password-123456" -H 'X-Smoke-Client: 203.0.113.99' -H "CF-Connecting-IP: 198.51.100.$i" -H "X-Forwarded-For: 192.0.2.$i" "$PROXY/review/")"
done
case "$codes" in *"401 429") pass "11th wrong password from one client -> 429, spoofed addresses do not help";; *) fail "login lockout (codes:$codes)";; esac
c="$(code api -u "owner:$REVIEW_PW" "$PROXY/review/")"; [ "$c" = 200 ] && pass "another client still gets in" || fail "other client during a lockout -> $c"
c="$(code api -u "owner:$REVIEW_PW" -X POST -H 'Content-Type: application/json' -d '{}' "$PROXY/v1/templates/generate")"
[ "$c" = 401 ] && pass "the review login is no app token (generate -> 401)" || fail "generate with the review login -> $c"
api_log="$("${DC[@]}" logs api 2>/dev/null || true)"
grep -qF -e "$REVIEW_PW" -e "$(printf 'owner:%s' "$REVIEW_PW" | base64 | tr -d '\n')" <<<"$api_log" && fail "the review login is in the api log" || pass "the review login is not in the api log"

step "hardening"
for s in db api; do
  cid="$("${DC[@]}" ps -q "$s")"
  ports="$(docker inspect -f '{{json .HostConfig.PortBindings}}' "$cid")"
  [ "$ports" = "{}" ] || [ "$ports" = "null" ] && pass "$s publishes no host port" || fail "$s publishes $ports"
  ro="$(docker inspect -f '{{.HostConfig.ReadonlyRootfs}}' "$cid")"; [ "$ro" = true ] && pass "$s read-only root filesystem" || fail "$s ReadonlyRootfs=$ro"
  cap="$(docker inspect -f '{{json .HostConfig.CapDrop}}' "$cid")"; [ "$cap" = '["ALL"]' ] && pass "$s cap_drop ALL" || fail "$s CapDrop=$cap"
  so="$(docker inspect -f '{{json .HostConfig.SecurityOpt}}' "$cid")"
  case "$so" in *no-new-privileges:true*) pass "$s no-new-privileges";; *) fail "$s SecurityOpt=$so";; esac
  mem="$(docker inspect -f '{{.HostConfig.Memory}}' "$cid")"; [ "$mem" -gt 0 ] && pass "$s memory limit $((mem / 1048576)) MiB" || fail "$s has no memory limit"
  lc="$(docker inspect -f '{{.HostConfig.LogConfig.Type}} {{index .HostConfig.LogConfig.Config "max-size"}}' "$cid")"
  [ "$lc" = "json-file 10m" ] && pass "$s log rotation ($lc)" || fail "$s log config $lc"
done
u="$(docker top "$("${DC[@]}" ps -q api)" -o pid,uid | awk 'NR>1{print $2}' | sort -u | tr '\n' ' ')"
[ "$u" = "65532 " ] && pass "api runs as uid 65532 (nonroot)" || fail "api uids: $u"
u="$("${DC[@]}" exec -T db id -u)"; [ "$u" = 70 ] && pass "db runs as uid 70 (postgres)" || fail "db uid $u"
"${DC[@]}" exec -T db sh -c 'touch /probe' 2>/dev/null && fail "db root filesystem writable" || pass "db: write to / refused (read-only)"
out="$("${DC[@]}" --profile jobs run --rm --no-deps -T --entrypoint sh scraper -c 'id -u; touch /app/probe 2>&1 || echo RO; ls /run/secrets' 2>/dev/null || true)"
printf '%s\n' "$out" | head -1 | grep -qx 10001 && pass "scraper runs as uid 10001" || fail "scraper uid: $out"
printf '%s\n' "$out" | grep -q RO && pass "scraper: write to /app refused (read-only)" || fail "scraper root writable"
printf '%s\n' "$out" | grep -qx snapshot_signing_key && pass "scraper has /run/secrets/snapshot_signing_key" || fail "scraper secrets: $out"
bee_key() { "${DC[@]}" --profile jobs run --rm --no-deps -T --entrypoint python scraper -c 'from scraper.core.config import load_settings; print("key=" + load_settings(require_llm=False).scrapingbee_api_key)' 2>/dev/null | grep '^key=' || true; }
out="$(bee_key)"
[ "$out" = "key=" ] && pass "without a ScrapingBee key the scraper starts, and has none" || fail "no scrapingbee key: $out"
# A key installed as the runbook says (a file, then init-secrets.sh) is readable in the container.
mkdir -p "$WORK/secrets-bee" && cp "$SECRETS_DIR"/* "$WORK/secrets-bee/" && cp "$ENV_FILE" "$WORK/bee.env"
printf 'bee-smoke-key\n' >"$WORK/secrets-bee/scrapingbee_api_key" && chmod 600 "$WORK/secrets-bee/scrapingbee_api_key"
SECRETS_DIR="$WORK/secrets-bee" ENV_FILE="$WORK/bee.env" deploy/scripts/init-secrets.sh >"$WORK/bee.log" 2>&1 </dev/null || cat "$WORK/bee.log"
SCRAPINGBEE_KEY_FILE="$(sed -n 's/^SCRAPINGBEE_KEY_FILE=//p' "$WORK/bee.env")"; export SCRAPINGBEE_KEY_FILE
out="$(bee_key)"; unset SCRAPINGBEE_KEY_FILE
[ "$out" = "key=bee-smoke-key" ] && ! grep -q bee-smoke-key "$WORK/bee.log" && pass "an installed ScrapingBee key reaches the scraper and is not printed" || fail "installed scrapingbee key: $out"
n="$("${DC[@]}" --profile jobs run --rm --no-deps -T --entrypoint python scraper -c 'from scraper.core.config import load_settings; from scraper.extract.mcc import load_table; print(len(load_table(load_settings(require_llm=False).pack_dir).codes))' 2>/dev/null || true)"
[ "${n:-0}" -gt 100 ] && pass "the scraper image has the merchant code table ($n codes)" || fail "merchant code table in the scraper image: '$n'"
m="$(docker inspect -f '{{range .Mounts}}{{.Destination}} {{end}}' "$("${DC[@]}" ps -q api)")"
case "$m" in *snapshot_signing_key*) fail "signing key mounted into the api ($m)";; *) pass "signing key not mounted into the api (mounts: $m)";; esac
envs="$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$("${DC[@]}" ps -q api)" "$("${DC[@]}" ps -q db)")"
leak=0; for v in "$APP_TOKEN" "$REVIEW_PW" "$PG_PW"; do printf '%s' "$envs" | grep -qF "$v" && leak=1; done
[ "$leak" = 0 ] && pass "no secret value in the containers' environment (docker inspect)" || fail "secret visible in docker inspect env"
for img in cardmaxxing-api:latest cardmaxxing-scraper:latest; do
  hist="$(docker history --no-trunc "$img" 2>/dev/null)"
  leak=0; for v in "$APP_TOKEN" "$REVIEW_PW" "$PG_PW" fake-key-for-smoke-only; do printf '%s' "$hist" | grep -qF "$v" && leak=1; done
  [ "$leak" = 0 ] && pass "no secret in $img layers/history" || fail "secret in $img history"
done

step "nightly.sh (scraper run with the fake model, then backup) and its lock"
sed 's#{{DOCS_BASE_URL}}#http://docs:8000#g' tests/e2e/fixtures/e2e_seed.sql tests/e2e/fixtures/e2e_discovery_seed.sql | psql_q >/dev/null
nact="$(psql_q -c "SELECT count(*) FROM sources WHERE active AND url NOT LIKE 'http://docs:8000/%'")"
[ "$nact" = 0 ] && pass "only synthetic sources active" || fail "$nact real sources still active"
deploy/scripts/nightly.sh >"$WORK/nightly1.log" 2>&1 &
n1=$!
# The first run logs this once it holds the lock. A fixed sleep can outlast the whole run.
for _ in $(seq 1 100); do grep -q "scraper run starting" "$WORK/nightly1.log" && break; sleep 0.1; done
set +e; deploy/scripts/nightly.sh >"$WORK/nightly2.log" 2>&1; rc2=$?; set -e
[ "$rc2" = 75 ] && grep -q "another nightly run holds" "$WORK/nightly2.log" && pass "second concurrent nightly.sh refused (exit 75: $(tail -1 "$WORK/nightly2.log"))" || { fail "concurrent nightly rc=$rc2"; cat "$WORK/nightly2.log"; }
set +e; wait "$n1"; rc1=$?; set -e
if [ "$rc1" = 0 ]; then pass "nightly.sh exited 0"; else fail "nightly.sh failed ($rc1):"; tail -40 "$WORK/nightly1.log"; fi
grep -Eq '"time_limit_s": [1-9][0-9]*' "$WORK/nightly1.log" && ! grep -q '"time_limit_s": 10800' "$WORK/nightly1.log" && pass "nightly.sh tells the scraper its time limit" || fail "no time limit from nightly.sh in the scraper's run.start line"
grep -q '^last_result=ok' "$STATE_DIR/nightly.status" && pass "status file: $(tr '\n' ' ' <"$STATE_DIR/nightly.status")" || fail "nightly status file: $(cat "$STATE_DIR/nightly.status" 2>/dev/null)"
RUN="$(psql_q -c "SELECT status FROM pipeline_runs ORDER BY id DESC LIMIT 1")"
[ "$RUN" = succeeded ] && pass "pipeline_runs latest status succeeded" || fail "pipeline run status: $RUN"
psql_q -c "SELECT 'published facts: '||count(*) FROM extracted_facts WHERE status='published'" | sed 's/^/      /'
# The budgets reach the scraper container (deploy/docker-compose.yml); the smoke env sets only the delay.
budgets="$("${DC[@]}" --profile jobs run --rm --no-deps -T --entrypoint sh scraper -c \
  'echo "$FETCH_MAX_REQUESTS $FETCH_MAX_PER_HOST $FETCH_HOST_DELAY_S $FETCH_MAX_STORE_MB $DATABASE_MAX_MB $DISCOVER_MAX_CALLS $DISCOVER_MAX_SOURCES_PER_PRODUCT $SITEMAP_MAX_REQUESTS $SITEMAP_MAX_PAGES_PER_ISSUER $SITEMAP_MAX_PAGES $EXTRACT_MAX_CALLS $LLM_MAX_COST_USD"' 2>/dev/null || true)"
[ "$budgets" = "800 60 0 100 800 30 6 80 8 80 150 2.00" ] && pass "scraper budgets set from the env ($budgets)" || fail "scraper budgets: '$budgets'"
# Any bank, any card (P37): an invented bank with only a listing page.
n="$(psql_q -c "SELECT count(*) FROM card_products WHERE issuer_id = 'northwind-bank' AND lifecycle = 'candidate'")"
[ "$n" = 3 ] && pass "discover proposed 3 candidate cards from the listing page" || fail "candidate cards of northwind-bank: $n"
n="$(psql_q -c "SELECT count(*) FROM extracted_facts WHERE field = 'identity' AND status = 'conflict' AND review_decision IS NULL")"
[ "$n" = 4 ] && pass "the bank and its cards wait for owner review ($n identity facts)" || fail "identity facts waiting: $n"
d="$(psql_q -c "SELECT fetch_state || ' ' || active || ' ' || (last_sha256 IS NULL) FROM sources WHERE url = 'http://docs:8000/private/northwind-offers.html'")"
[ "$d" = "ok true false" ] && pass "robots.txt not enforced by default: the source it disallows is on and was fetched" || fail "source robots.txt disallows: $d"
ob="$("${DC[@]}" --profile jobs run --rm --no-deps -T --entrypoint sh scraper -c 'echo "$FETCH_OBEY_ROBOTS"' 2>/dev/null || true)"
[ "$ob" = false ] && pass "FETCH_OBEY_ROBOTS reaches the scraper as false" || fail "FETCH_OBEY_ROBOTS in the scraper: '$ob'"
ri="$(psql_q -c "SELECT stats->'fetch'->>'robots_ignored' FROM pipeline_runs ORDER BY id DESC LIMIT 1")"
[ "$ri" = 1 ] && pass "the run's stats count it (fetch.robots_ignored 1)" || fail "stats.fetch.robots_ignored: $ri"
fx_day="$(psql_q -c "SELECT convert_from(content, 'UTF8') LIKE '%\"2026-12-20\"%' FROM pack_contents JOIN pack_parts USING (sha256) WHERE pack_contents.name = 'fx_rates' ORDER BY version DESC LIMIT 1")"
[ "$fx_day" = t ] && pass "the exchange rates fetched tonight are in the data pack" || fail "tonight's exchange rates are not in the pack: '$fx_day'"
# Read into variables first: with pipefail, grep -q leaving a pipe early makes a match look like none.
docs_log="$("${DC[@]}" logs docs 2>/dev/null || true)"
grep -q 'GET /robots.txt' <<<"$docs_log" && pass "robots.txt was requested" || fail "robots.txt was not requested"
grep -q 'GET /private/' <<<"$docs_log" && pass "the page under /private/ was requested" || fail "no request under /private/"
c="$(code review -u "owner:$REVIEW_PW" "$PROXY/discovered")"; [ "$c" = 200 ] && pass "review page /discovered 200" || fail "/discovered -> $c"
c="$(code review -u "owner:$REVIEW_PW" "$PROXY/senders")"; [ "$c" = 200 ] && pass "review page /senders 200" || fail "/senders -> $c"
part_sha() { api "$PROXY/v1/pack/manifest" | python3 -c 'import json,sys
print(next(p["sha256"] for p in json.loads(json.load(sys.stdin)["manifest"])["parts"] if p["name"] == sys.argv[1]))' "$1" 2>/dev/null || true; }
catalog="$(api "$PROXY/v1/pack/parts/$(part_sha catalog)")"
if ! grep -q '"products"' <<<"$catalog"; then fail "no catalog part to look for discovered cards in"
elif grep -q northwind <<<"$catalog"; then fail "an unreviewed bank or card is in the data pack"
else pass "nothing discovered is in the data pack before review"; fi
H="$(api -D - -o /dev/null "$PROXY/v1/pack/manifest")"
head -1 <<<"$H" | grep -q ' 200' && grep -qi '^cache-control: no-cache' <<<"$H" && pass "GET /v1/pack/manifest 200, revalidated each time" || fail "/v1/pack/manifest after run: $H"
H="$(api -D - -o /dev/null "$PROXY/v1/pack/parts/$(part_sha sender_headers)")"
head -1 <<<"$H" | grep -q ' 200' && grep -qi '^cache-control: public, max-age=31536000, immutable' <<<"$H" && pass "GET /v1/pack/parts/{sha256} 200, cacheable for good" || fail "a part after run: $H"
st="$(review -u "owner:$REVIEW_PW" "$PROXY/status" | python3 -c 'import json,sys;print(json.load(sys.stdin)["status"])' 2>/dev/null || echo '?')"
[ "$st" = ok ] && pass "/status reports ok after the run" || fail "/status after run: $st"
if "${DC[@]}" --profile jobs run --rm --no-deps -T --entrypoint python -e SNAPSHOT_PUBLIC_KEY="$PUBKEY" scraper - <<'PY'
import base64, hashlib, json, os, httpx
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey
signed = httpx.get("http://api:8080/v1/pack/manifest").json()
assert signed["format"] == 1 and signed["algorithm"] == "ed25519-sha256", signed
Ed25519PublicKey.from_public_bytes(base64.b64decode(os.environ["SNAPSHOT_PUBLIC_KEY"])).verify(
    base64.b64decode(signed["signature"]), hashlib.sha256(signed["manifest"].encode()).digest())
manifest = json.loads(signed["manifest"])
for part in manifest["parts"]:
    body = httpx.get("http://api:8080/v1/pack/parts/" + part["sha256"]).content
    assert (len(body), hashlib.sha256(body).hexdigest()) == (part["size"], part["sha256"]), part
assert len(manifest["parts"]) == 10, manifest
print(f"pack {manifest['version']} signature verified, key {signed['key_id']}, {len(manifest['parts'])} parts match")
PY
then pass "the served data pack verifies against SNAPSHOT_PUBLIC_KEY"; else fail "data pack check"; fi
# As deploy.sh and `make pack` run it: no run record, and nothing stored when nothing changed.
out="$("${DC[@]}" --profile jobs run --rm -T scraper pack 2>/dev/null || true)"
[ "$out" = '{"new_version": null}' ] && pass "scraper pack again: nothing changed, nothing stored" || fail "scraper pack again: $out"

step "backup and restore"
ndump="$(find "$BACKUP_DIR" -name 'catalog-*.dump' | wc -l | tr -d ' ')"
[ "$ndump" -ge 1 ] && pass "nightly wrote $ndump dump(s): $(ls -1 "$BACKUP_DIR" | tr '\n' ' ')" || fail "no dump in $BACKUP_DIR"
if deploy/scripts/restore.sh verify >"$WORK/restore.log" 2>&1; then
  pass "restore.sh verify: $(grep 'restore verify OK' "$WORK/restore.log" | sed 's/^.*restore //')"
else
  fail "restore.sh verify failed:"; tail -20 "$WORK/restore.log"
fi

step "a change reaches the next data pack"  # after the restore check, which compares the live tables with the dump
psql_q -c "UPDATE sms_templates SET status = 'withdrawn' WHERE id = (SELECT min(id) FROM sms_templates WHERE status = 'active')" >/dev/null
before="$(part_sha templates)"
"${DC[@]}" --profile jobs run --rm -T scraper pack >"$WORK/pack.log" 2>&1 || cat "$WORK/pack.log"
[ -n "$before" ] && [ "$(part_sha templates)" != "$before" ] && pass "a withdrawn template is in a new pack after scraper pack" || fail "templates part unchanged after a withdrawal"

step "result"
if [ "$FAILS" -eq 0 ]; then echo "smoke: all checks passed"; else echo "smoke: $FAILS check(s) failed"; exit 1; fi
