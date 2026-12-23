#!/usr/bin/env bash
# Local integration smoke test of the Compose stack. Never run on the VM.
#
# Builds both images, brings up db + api + caddy (plus a fake OpenRouter and a
# static server for synthetic issuer documents, from deploy/compose.smoke.yml)
# under a separate Compose project, checks migrations and seeds, /healthz, the
# catalog and template endpoints, that the review page answers only on
# loopback, runs the scraper's nightly command once inside its container,
# verifies the signed snapshot it publishes, then removes the stack and its
# volumes. Nothing calls a real model or a real issuer: the seeded real-issuer
# sources are deactivated in this throwaway database (tests/e2e/fixtures/e2e_seed.sql).
#
# Usage: deploy/scripts/smoke.sh [--keep]     (--keep leaves the stack running)
set -euo pipefail
cd "$(dirname "$0")/../.."

KEEP=0
[ "${1:-}" = "--keep" ] && KEEP=1
PROJECT="${SMOKE_PROJECT:-cardcatalog-smoke}"
WORK="$(mktemp -d)"
ENV_FILE="$WORK/smoke.env"
FAILS=0

pass() { printf 'PASS  %s\n' "$*"; }
fail() { printf 'FAIL  %s\n' "$*"; FAILS=$((FAILS + 1)); }
step() { printf '\n== %s\n' "$*"; }

# A random port outside the OS ephemeral range that is free on all interfaces
# (Docker binds 0.0.0.0 for caddy), not already handed out by this script.
USED_PORTS=" "
free_port() {
  local p
  while :; do
    p="$(python3 -c 'import random,socket
p=random.randint(20000,29999)
for a in ("0.0.0.0","127.0.0.1"):
    s=socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 0)
    try: s.bind((a,p))
    except OSError: p=0
    finally: s.close()
print(p)')"
    if [ "$p" != 0 ] && [[ "$USED_PORTS" != *" $p "* ]]; then USED_PORTS="$USED_PORTS$p "; echo "$p"; return; fi
  done
}

DC=(docker compose -p "$PROJECT" -f deploy/docker-compose.yml -f deploy/compose.smoke.yml --env-file "$ENV_FILE")

cleanup() {
  if [ "$KEEP" = 1 ]; then
    echo "stack left running (--keep). Remove with: ${DC[*]} --profile jobs down -v --remove-orphans"
    echo "env file: $ENV_FILE"
    return
  fi
  step "teardown"
  "${DC[@]}" --profile jobs down -v --remove-orphans >/dev/null 2>&1 || true
  rm -rf "$WORK"
}
trap cleanup EXIT

step "build images"
docker build -q -f deploy/api.Dockerfile -t cardcatalog-api:latest . >/dev/null
docker build -q -f deploy/scraper.Dockerfile -t cardcatalog-scraper:latest . >/dev/null
docker build -q -f deploy/api.Dockerfile --target seeds-export --output "type=local,dest=$WORK/seeds" . >/dev/null
pass "cardcatalog-api:latest and cardcatalog-scraper:latest built"

step "throwaway settings"
KEY_JSON="$(docker run --rm cardcatalog-scraper:latest keygen --key-id smoke-local)"
key_field() { printf '%s' "$KEY_JSON" | python3 -c "import json,sys;print(json.load(sys.stdin)['$1'])"; }
free_port >"$WORK/p"; PUBLIC_PORT="$(cat "$WORK/p")"
free_port >"$WORK/p"; REVIEW_PORT="$(cat "$WORK/p")"
free_port >"$WORK/p"; HTTP_PORT="$(cat "$WORK/p")"
free_port >"$WORK/p"; HTTPS_PORT="$(cat "$WORK/p")"
APP_TOKEN="$(openssl rand -hex 24)"
umask 077
cat >"$ENV_FILE" <<EOF
DOMAIN=localhost
POSTGRES_USER=app
POSTGRES_PASSWORD=$(openssl rand -hex 24)
POSTGRES_DB=catalog
APP_TOKEN=$APP_TOKEN
OPENROUTER_API_KEY=fake-key-for-smoke-only
SNAPSHOT_KEY_ID=smoke-local
SNAPSHOT_PUBLIC_KEY=$(key_field public_key_base64)
SNAPSHOT_SIGNING_KEY=$(key_field private_seed_base64)
PUBLIC_PORT=$PUBLIC_PORT
REVIEW_PORT=$REVIEW_PORT
HTTP_PORT=$HTTP_PORT
HTTPS_PORT=$HTTPS_PORT
LOG_LEVEL=info
EOF
unset KEY_JSON
pass "env written (ports: api $PUBLIC_PORT, review $REVIEW_PORT, caddy $HTTP_PORT/$HTTPS_PORT)"
"${DC[@]}" --profile jobs config -q && pass "compose config valid"

step "compose up"
"${DC[@]}" up -d --wait --wait-timeout 300 db api caddy fake-openrouter docs
pass "db, api, caddy, fake-openrouter, docs healthy/running"

psql_q() { "${DC[@]}" exec -T db psql -U app -d catalog -v ON_ERROR_STOP=1 -tAq "$@"; }
API="http://127.0.0.1:$PUBLIC_PORT"
REVIEW="http://127.0.0.1:$REVIEW_PORT"
http_code() { curl -s -o /dev/null -w '%{http_code}' "$@" || true; }

step "migrations and seeds"
APPLIED="$(psql_q -c "SELECT name FROM schema_migrations ORDER BY name")"
printf '%s\n' "$APPLIED" | sed 's/^/      /'
for f in db/migrations/*.sql; do
  n="$(basename "$f" .sql)"
  printf '%s\n' "$APPLIED" | grep -qx "$n" && pass "migration $n applied" || fail "migration $n not applied"
done
# The seed files baked into the API image (db/seeds/*.sql, the seeds stage of api.Dockerfile).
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

step "public endpoints"
[ "$(http_code "$API/healthz")" = 200 ] && pass "GET /healthz 200 ($(curl -s "$API/healthz"))" || fail "GET /healthz"
c="$(http_code -k --resolve "localhost:$HTTPS_PORT:127.0.0.1" "https://localhost:$HTTPS_PORT/healthz")"
[ "$c" = 200 ] && pass "GET https://localhost/healthz through caddy 200" || fail "caddy /healthz -> $c"
c="$(http_code "$API/v1/catalog/latest")"
[ "$c" = 404 ] && pass "GET /v1/catalog/latest 404 before any snapshot" || fail "/v1/catalog/latest before run -> $c"
[ "$(http_code "$API/v1/catalog/changelog")" = 200 ] && pass "GET /v1/catalog/changelog 200" || fail "GET /v1/catalog/changelog"
TPL="$(curl -s "$API/v1/templates")"
ntpl="$(printf '%s' "$TPL" | python3 -c 'import json,sys;print(len(json.load(sys.stdin)["templates"]))' 2>/dev/null || echo -1)"
[ "$ntpl" -gt 0 ] && pass "GET /v1/templates 200 with $ntpl templates" || fail "GET /v1/templates: $(printf '%s' "$TPL" | head -c 300)"
c="$(http_code -X POST -H 'Content-Type: application/json' -d '{}' "$API/v1/templates/generate")"
[ "$c" = 401 ] && pass "POST /v1/templates/generate without token 401" || fail "generate without token -> $c"

step "review page is loopback only"
[ "$(http_code "$REVIEW/")" = 200 ] && pass "review GET / on 127.0.0.1:$REVIEW_PORT 200" || fail "review page on loopback"
c="$(http_code "$API/")"
[ "$c" = 404 ] && pass "review page not on the public listener (GET / -> 404)" || fail "public GET / -> $c"
c="$(http_code -k --resolve "localhost:$HTTPS_PORT:127.0.0.1" "https://localhost:$HTTPS_PORT/conflicts")"
[ "$c" = 404 ] && pass "review routes not proxied by caddy (/conflicts -> 404)" || fail "caddy /conflicts -> $c"
BIND="$("${DC[@]}" port api 8081)"
case "$BIND" in 127.0.0.1:*) pass "8081 published on host loopback only ($BIND)";; *) fail "8081 published as $BIND";; esac
LAN_IP="$( (ipconfig getifaddr en0 || hostname -I | awk '{print $1}') 2>/dev/null || true)"
if [ -n "$LAN_IP" ]; then
  c="$(http_code --max-time 3 "http://$LAN_IP:$REVIEW_PORT/")"
  [ "$c" = 000 ] && pass "review page refused on LAN address $LAN_IP" || fail "review page answered on $LAN_IP ($c)"
fi

step "scraper nightly run (fake model, synthetic documents)"
sed 's#{{DOCS_BASE_URL}}#http://docs:8000#g' tests/e2e/fixtures/e2e_seed.sql | psql_q >/dev/null
nact="$(psql_q -c "SELECT count(*) FROM sources WHERE active AND url NOT LIKE 'http://docs:8000/%'")"
[ "$nact" = 0 ] && pass "only synthetic sources active" || fail "$nact real sources still active"
if "${DC[@]}" --profile jobs run --rm scraper run >"$WORK/scraper.log" 2>&1; then
  pass "scraper run exited 0"
else
  fail "scraper run failed:"; tail -30 "$WORK/scraper.log"
fi
RUN="$(psql_q -c "SELECT status FROM pipeline_runs ORDER BY id DESC LIMIT 1")"
[ "$RUN" = succeeded ] && pass "pipeline_runs latest status succeeded" || fail "pipeline run status: $RUN"
psql_q -c "SELECT 'published facts: '||count(*) FROM extracted_facts WHERE status='published'" | sed 's/^/      /'
psql_q -c "SELECT 'ledger rows: '||count(*) FROM change_ledger" | sed 's/^/      /'
[ "$(http_code "$API/v1/catalog/latest")" = 200 ] && pass "GET /v1/catalog/latest 200 after run" || fail "/v1/catalog/latest after run"
if "${DC[@]}" --profile jobs run --rm --no-deps -T --entrypoint python \
     -e SNAPSHOT_PUBLIC_KEY="$(grep '^SNAPSHOT_PUBLIC_KEY=' "$ENV_FILE" | cut -d= -f2-)" scraper - <<'PY'
import base64, hashlib, os, httpx
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey
latest = httpx.get("http://api:8080/v1/catalog/latest").json()
body = httpx.get("http://api:8080" + latest["url"]).content
env = httpx.get("http://api:8080" + latest["url"] + "/signature").json()
assert env["format"] == 1 and env["algorithm"] == "ed25519-sha256", env
assert len(body) == env["size_bytes"], "size"
digest = hashlib.sha256(body).digest()
assert digest.hex() == env["sha256"], "sha256"
Ed25519PublicKey.from_public_bytes(base64.b64decode(os.environ["SNAPSHOT_PUBLIC_KEY"])).verify(
    base64.b64decode(env["signature"]), digest)
print(f"snapshot v{env['snapshot_version']} ({env['size_bytes']} bytes) signature verified, key {env['key_id']}")
PY
then pass "served snapshot verifies against SNAPSHOT_PUBLIC_KEY"; else fail "snapshot signature check"; fi

step "result"
if [ "$FAILS" -eq 0 ]; then echo "smoke: all checks passed"; else echo "smoke: $FAILS check(s) failed"; exit 1; fi
