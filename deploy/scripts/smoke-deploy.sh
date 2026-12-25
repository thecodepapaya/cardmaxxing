#!/usr/bin/env bash
# Local test of the CD path (deploy.sh auto/pull/rollback, and the scripts around it). Never run on the VM.
#
# Plays both sides: publishes api, scraper and deploy images to a throwaway registry as
# cd.yml does, and deploys them into a temporary directory that stands for the VM (Compose
# files, settings and secrets, no source code), under the project cardmaxxing-smokedeploy.
# Checks: first deploy, nothing-to-do, a broken release (rolled back, files restored, not
# retried), an interrupted one, re-run and older commits, failures before the switch (nothing
# changes; retried or not), backups and their limits, locks shared with the nightly run,
# rollback by hand, the data pack made after every switch, image clean-up (the superseded Postgres image too), what init-secrets.sh refuses, and that bootstrap-vm.sh
# touches nothing but cardmaxxing-* units.
# Removes everything and puts this machine's cardmaxxing-*:latest/:previous tags back.
set -euo pipefail
cd "$(dirname "$0")/../.."

PROJECT=cardmaxxing-smokedeploy
WORK="$(cd "$(mktemp -d)" && pwd -P)"
VM="$WORK/vm"
FAILS=0
pass() { printf 'PASS  %s\n' "$*"; }
fail() { printf 'FAIL  %s\n' "$*"; FAILS=$((FAILS + 1)); }
step() { printf '\n== %s\n' "$*"; }
check() { local what="$1"; shift; if "$@"; then pass "$what"; else fail "$what"; fi; }

# The login-free --config of deploy.sh has no Docker context: name the daemon explicitly.
DOCKER_HOST="${DOCKER_HOST:-$(docker context inspect -f '{{.Endpoints.docker.Host}}')}"
export DOCKER_HOST COMPOSE_PROJECT_NAME="$PROJECT" DEPLOY_WAIT="${DEPLOY_WAIT:-90}"

for c in api scraper; do for t in latest previous; do
  id="$(docker image inspect -f '{{.Id}}' "cardmaxxing-$c:$t" 2>/dev/null || true)"
  if [ -n "$id" ]; then docker tag "$id" "cardmaxxing-$c:smokedeploy-$t"; docker image rm "cardmaxxing-$c:$t" >/dev/null; fi
done; done

HOLDERS="" # background processes holding a lock
kill_tree() { # kill -9 a process and everything it started, children after parents
  local kids k
  kids="$(pgrep -P "$1" || true)"
  kill -9 "$1" 2>/dev/null || true
  for k in $kids; do kill_tree "$k"; done
}

COMMITS="" # published here, see commit()
stranded() { # untagged images of the commits published here
  local c
  for c in $COMMITS; do docker image ls -q --filter dangling=true --filter "label=org.opencontainers.image.revision=$c"; done
}

cleanup() {
  step "teardown"
  for p in $HOLDERS; do kill_tree "$p"; done
  if [ -f "$VM/compose.yaml" ]; then (cd "$VM" && docker compose --profile jobs down -v --remove-orphans >/dev/null 2>&1) || true; fi
  docker rm -f -v "$PROJECT-registry" "$PROJECT-other" >/dev/null 2>&1 || true
  docker network rm "$PROJECT-npm" >/dev/null 2>&1 || true
  docker image ls --format '{{.Repository}}:{{.Tag}}' | { grep -E "^127\.0\.0\.1:[0-9]+/smoke/(repo-|postgres:)" || true; } | while IFS= read -r i; do docker image rm "$i" >/dev/null 2>&1 || true; done
  for i in $(stranded | sort -u); do docker image rm "$i" >/dev/null 2>&1 || true; done
  for c in api scraper; do for t in latest previous; do
    docker image rm "cardmaxxing-$c:$t" >/dev/null 2>&1 || true
    if docker image inspect "cardmaxxing-$c:smokedeploy-$t" >/dev/null 2>&1; then
      docker tag "cardmaxxing-$c:smokedeploy-$t" "cardmaxxing-$c:$t"
      docker image rm "cardmaxxing-$c:smokedeploy-$t" >/dev/null
    fi
  done; done
  rm -rf "$WORK"
}
trap cleanup EXIT

step "registry, and a VM directory without source code"
docker run -d --name "$PROJECT-registry" -p 127.0.0.1:0:5000 registry:3@sha256:b16f50434f3fc0f545c4b340b166b0d80f229c027859729bff1407396d006586 >/dev/null
IMAGE_REGISTRY="$(docker port "$PROJECT-registry" 5000/tcp | head -n1)"
export IMAGE_REGISTRY
R="$IMAGE_REGISTRY/smoke/repo" # images are $R-api, $R-scraper, $R-deploy
docker network create "$PROJECT-npm" >/dev/null
mkdir -p "$VM/deploy"
cp compose.yaml Makefile "$VM/"
cp -R deploy/docker-compose.yml deploy/.env.example deploy/scripts deploy/systemd "$VM/deploy/"
sed -e 's#^IMAGE_REPO=.*#IMAGE_REPO=Smoke/Repo#' -e "s#^NPM_NETWORK=.*#NPM_NETWORK=$PROJECT-npm#" deploy/.env.example >"$VM/deploy/.env"

# publish COMMIT RUN [API_DOCKERFILE CONTEXT]: what cd.yml does, bundle last.
# SKIP=scraper leaves that image unpublished; DB_IMAGE=x puts it in the Compose file;
# EMPTY_BUNDLE=1 publishes a deploy image without the files; NO_PACK=1 a scraper that has lost
# its data pack files; MERCHANTS=1 one whose merchant_rules.json is another.
publish() {
  local sha="sha-${1:0:7}" i
  docker build -q -f "${3:-deploy/api.Dockerfile}" --build-arg "VCS_REF=$1" -t "$R-api:$sha" "${4:-.}" >/dev/null
  {
    cat deploy/scraper.Dockerfile
    if [ -n "${NO_PACK:-}" ]; then echo 'ENV PACK_DIR=/nonexistent'; fi
    if [ -n "${MERCHANTS:-}" ]; then printf 'USER 0\nRUN echo >>/app/data/pack/merchant_rules.json\nUSER 10001:10001\n'; fi
  } >"$WORK/scraper.Dockerfile"
  docker build -q -f "$WORK/scraper.Dockerfile" --build-arg "VCS_REF=$1" -t "$R-scraper:$sha" . >/dev/null
  rm -rf "${WORK:?}/src"
  mkdir -p "$WORK/src/deploy/secrets"
  cp compose.yaml Makefile "$WORK/src/"
  cp -R deploy/docker-compose.yml deploy/.env.example deploy/README.md deploy/scripts deploy/systemd deploy/bundle.Dockerfile deploy/bundle.Dockerfile.dockerignore "$WORK/src/deploy/"
  echo leak >"$WORK/src/deploy/secrets/x" && echo leak >"$WORK/src/deploy/.env"
  echo "# release $1" >>"$WORK/src/compose.yaml"
  if [ -n "${DB_IMAGE:-}" ]; then sed "s#image: postgres:.*#image: $DB_IMAGE#" deploy/docker-compose.yml >"$WORK/src/deploy/docker-compose.yml"; fi
  if [ -n "${EMPTY_BUNDLE:-}" ]; then printf 'FROM scratch\nCOPY compose.yaml /elsewhere/\nARG VCS_REF\nLABEL org.opencontainers.image.revision=$VCS_REF\n' >"$WORK/src/deploy/bundle.Dockerfile"; fi
  docker build -q -f "$WORK/src/deploy/bundle.Dockerfile" --build-arg "VCS_REF=$1" --label "cardmaxxing.run=$2" -t "$R-deploy:$sha" -t "$R-deploy:latest" "$WORK/src" >/dev/null
  for i in "api:$sha" "scraper:$sha" "deploy:$sha" deploy:latest; do
    if [ "${i%%:*}" != "${SKIP:-}" ]; then docker push -q "$R-$i" >/dev/null; fi
    docker image rm "$R-$i" >/dev/null
  done
}
on_vm() { (cd "$VM" && "$@"); }
auto() { on_vm deploy/scripts/deploy.sh auto; }
pull() { on_vm deploy/scripts/deploy.sh pull "$1"; }
status() { sed -n "s/^$1=//p" "$VM/deploy/state/deploy.status"; }
api_id() { on_vm docker compose ps -q api; }
running() { docker inspect -f '{{.State.Health.Status}} {{index .Config.Labels "org.opencontainers.image.revision"}}' "$(api_id)"; }
sql() { on_vm docker compose exec -T db psql -U app -d catalog -v ON_ERROR_STOP=1 -tAq "$@"; }
packs() { sql -c 'SELECT count(*) FROM packs' </dev/null; }
part() { sql -c "SELECT sha256 FROM pack_contents WHERE name = '$1' ORDER BY version DESC LIMIT 1" </dev/null; }
pack_result() { status pack | cut -d' ' -f1; }
silent() { # silent WHAT: auto exits 0 and prints nothing
  if auto >"$WORK/silent.log" 2>&1 && [ ! -s "$WORK/silent.log" ]; then pass "$1"; else fail "$1:"; cat "$WORK/silent.log"; fi
}
refused() { # refused WHAT PATTERN COMMAND...: it fails, says PATTERN, and the api container stays
  local what="$1" pat="$2" before log="$WORK/refused.log"; shift 2
  before="$(api_id)"
  if "$@" >"$log" 2>&1; then fail "$what: succeeded"; return; fi
  if grep -q "$pat" "$log" && [ "$(api_id)" = "$before" ]; then pass "$what"; else fail "$what:"; tail -20 "$log"; fi
}
succeeds() { # succeeds WHAT COMMAND...
  local what="$1"; shift
  if "$@" >"$WORK/ok.log" 2>&1; then pass "$what"; else fail "$what:"; tail -40 "$WORK/ok.log"; fi
}
commit() { local v; v="$(printf "%.0s$2" 1 2 3 4 5 6 7)000000000000000000000000000000000"; COMMITS="$COMMITS $v"; eval "$1=$v"; }
commit A a; commit B b; commit C c; commit D d; commit E e; commit F f
commit G 1; commit H 2; commit I 3; commit J 4; commit K 5; commit L 6; commit M 7; commit N 8
for i in $(stranded | sort -u); do docker image rm "$i" >/dev/null; done # from a run that was killed
# As a user with a stale login for the registry: any pull that uses it fails and says so.
mkdir -p "$WORK/docker-user"
if [ -d "${DOCKER_CONFIG:-$HOME/.docker}/cli-plugins" ]; then ln -s "${DOCKER_CONFIG:-$HOME/.docker}/cli-plugins" "$WORK/docker-user/cli-plugins"; fi
printf '{"credHelpers":{"%s":"smoke-stale-login"}}\n' "$IMAGE_REGISTRY" >"$WORK/docker-user/config.json"
cp "$WORK/docker-user/config.json" "$WORK/docker-user.before"

step "first deploy"
publish "$A" 5
if auto >"$WORK/0.log" 2>&1; then fail "deployed without secrets"; else check "without secrets: refused, says which" grep -q 'missing in .*postgres_password' "$WORK/0.log"; fi
OPENROUTER_API_KEY=fake-key-for-smoke-only on_vm deploy/scripts/init-secrets.sh >/dev/null 2>&1 </dev/null
cp "$VM/deploy/secrets/review_password" "$WORK/pw"
echo cardmaxxing-review-default >"$VM/deploy/secrets/review_password"
if auto >"$WORK/0.log" 2>&1; then fail "deployed with the public review password"; else check "the old default review password is refused" grep -q 'which is public' "$WORK/0.log"; fi
cp "$WORK/pw" "$VM/deploy/secrets/review_password"
if DOCKER_CONFIG="$WORK/docker-user" auto >"$WORK/1.log" 2>&1; then pass "deploy.sh auto exited 0"; else fail "first deploy:"; tail -40 "$WORK/1.log"; fi
check "a stale docker login is neither used nor reported" [ "$(grep -ciE 'credential|denied|cannot pull|smoke-stale' "$WORK/1.log")" = 0 ]
check "the user's docker config is untouched" cmp -s "$WORK/docker-user/config.json" "$WORK/docker-user.before"
check "api healthy on commit A ($(running))" [ "$(running)" = "healthy $A" ]
check "status file: ok, CD run 5" [ "$(status result) $(status auto_run)" = "ok 5" ]
check "Compose files came from the deploy image" grep -q "release $A" "$VM/compose.yaml"
check "the deploy image carried no .env or secrets" [ ! -e "$VM/deploy/secrets/x" ]
check "deploy/.env untouched" grep -q '^IMAGE_REPO=Smoke/Repo' "$VM/deploy/.env"
check "scraper pack ran, with no snapshot to pack yet" [ "$(pack_result) $(packs)" = "ok 0" ]

step "nothing new"
before="$(api_id)"
silent "second auto: exit 0, silent"
check "api container not replaced" [ "$(api_id)" = "$before" ]
# As on a VM whose deploy.sh is from before the data pack: a catalog, and no pack recorded.
python3 -c 'import sys
c = open("data/pack/catalog.json", "rb").read()
print("INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256) SELECT 1, 1, c, length(c), encode(sha256(c), $$hex$$) FROM (SELECT decode($$" + c.hex() + "$$, $$hex$$) AS c) x;")' | sql
sed -i.bak '/^pack=/d' "$VM/deploy/state/deploy.status"
succeeds "auto with nothing to deploy, and no pack recorded for this version" auto
check "it made the first data pack" [ "$(pack_result) $(packs)" = "ok 1" ]
check "without replacing the api container" [ "$(api_id)" = "$before" ]
silent "and it is silent again"

step "a release whose api never starts"
printf 'FROM cardmaxxing-api:latest\nARG VCS_REF\nLABEL org.opencontainers.image.revision=$VCS_REF\nENV MIGRATIONS_DIR=/nonexistent\nENTRYPOINT ["/app/server","no-such-command"]\n' >"$WORK/broken.Dockerfile"
publish "$B" 6 "$WORK/broken.Dockerfile" "$WORK"
if auto >"$WORK/3.log" 2>&1; then fail "broken release reported success"; else pass "deploy.sh auto exited non-zero"; fi
check "rolled back: api healthy on commit A ($(running))" [ "$(running)" = "healthy $A" ]
check "Compose files rolled back too" [ "$(grep -c "release $B" "$VM/compose.yaml")" = 0 ]
check "status file: failed" [ "$(status result)" = failed ]
check "scraper pack ran after the rollback, and changed nothing" [ "$(pack_result) $(packs) $(grep -c 'making the data pack' "$WORK/3.log")" = "ok 1 1" ]
silent "the broken commit is not retried"
check "the broken images are gone" [ "$(docker image ls --format '{{.Repository}}:{{.Tag}}' --filter "label=org.opencontainers.image.revision=$B")" = "$R-deploy:latest" ]

step "a deploy killed halfway, then a broken release: rollback skips the version that never worked"
publish "$E" 7 "$WORK/broken.Dockerfile" "$WORK"
auto >"$WORK/killed.log" 2>&1 & killed=$!
for _ in $(seq 120); do case "$(status result) $(running 2>/dev/null || true)" in "deploying "*"$E") break ;; esac; sleep 0.5; done
kill_tree "$killed"; wait "$killed" 2>/dev/null || true
check "left at result=deploying, on commit E" [ "$(status result) $(running | cut -d' ' -f2)" = "deploying $E" ]
publish "$F" 8 "$WORK/broken.Dockerfile" "$WORK"
if auto >"$WORK/3.log" 2>&1; then fail "broken release reported success"; else pass "deploy.sh auto exited non-zero"; fi
check "rolled back to commit A, not E ($(running))" [ "$(running)" = "healthy $A" ]
check "with commit A's Compose files" grep -q "release $A" "$VM/compose.yaml"

step "a good release"
touch "$VM/deploy/scripts/removed-since.sh"
merchants="$(part merchant_rules)"
MERCHANTS=1 publish "$C" 9
succeeds "auto exited 0" auto
check "its changed file is in a new data pack" [ "$(packs) $([ "$(part merchant_rules)" = "$merchants" ] && echo same)" = "2 " ]
check "api healthy on commit C ($(running))" [ "$(running)" = "healthy $C" ]
check "a script the release does not have is gone" [ ! -e "$VM/deploy/scripts/removed-since.sh" ]
check "the database was dumped before the switch" [ -n "$(ls "$VM"/deploy/backups/predeploy-*.dump 2>/dev/null)" ]
left="$(docker image ls --filter "reference=$R-*" --format '{{.Tag}}' | sort -u | tr '\n' ' ')"
check "superseded sha tags removed (left: $left)" [ "$left" = "latest sha-ccccccc " ]
check "no untagged image left behind" [ -z "$(stranded)" ]

step "older commits"
publish "$A" 5
silent "a re-run of an older CD run is ignored"
check "still on commit C ($(running))" [ "$(running)" = "healthy $C" ]
publish "$D" 10
succeeds "pull of an older commit, with a newer one published and not yet seen" pull sha-aaaaaaa
check "api healthy on commit A ($(running))" [ "$(running)" = "healthy $A" ]
check "the older commit's file is in a newer pack" [ "$(packs) $(part merchant_rules)" = "3 $merchants" ]
silent "auto leaves it in force"
check "still on commit A ($(running))" [ "$(running)" = "healthy $A" ]

step "failures before the switch change nothing"
SKIP=scraper publish "$G" 11
refused "an image missing from the registry" 'the next timer run tries again' auto
check "status file: pending, pull" [ "$(status result) $(status why)" = "pending pull" ]
check "Compose files untouched" grep -q "release $A" "$VM/compose.yaml"
publish "$G" 11
succeeds "the next auto, with the image there" auto
check "api healthy on commit G ($(running))" [ "$(running)" = "healthy $G" ]
DB_IMAGE="$IMAGE_REGISTRY/smoke/none:1" publish "$H" 12
export DEPLOY_MAX_TRIES=2
refused "a Compose image that cannot be pulled, try 1" 'the next timer run tries again' auto
refused "try 2 of 2" 'is not tried again' auto
unset DEPLOY_MAX_TRIES
check "status file: failed, pull" [ "$(status result) $(status why)" = "failed pull" ]
silent "no third try"
EMPTY_BUNDLE=1 publish "$I" 13
refused "a deploy image without the files" 'not deployed (unpack)' auto
check "status file: failed, unpack" [ "$(status result) $(status why)" = "failed unpack" ]
silent "not retried"
check "no leftover container" [ -z "$(docker ps -aq --filter label=cardmaxxing.unpack)$(docker ps -a --format '{{.Image}}' | grep -- "$R-deploy" || true)" ]
DB_IMAGE=postgres:99 publish "$J" 14
refused "another Postgres major" 'Postgres major upgrade' auto
NO_PACK=1 publish "$K" 15
DEPLOY_MIN_FREE_MB=999999999 refused "too little disk space" 'MB free on the disk' pull sha-5555555
echo x >"$WORK/not-a-directory"
BACKUP_DIR="$WORK/not-a-directory/x" refused "a failing backup" 'not deployed (backup)' pull sha-5555555
check "api still healthy on commit G ($(running))" [ "$(running)" = "healthy $G" ]
check "with its Compose files" grep -q "release $G" "$VM/compose.yaml"

step "locks"
hold() { # hold SECONDS LOCK...: another process holds the locks
  rm -f "$WORK/held"
  (cd "$VM" && exec bash -c '. deploy/scripts/lib.sh; trap release_lock EXIT; s=$1; f=$2; shift 2; for l in "$@"; do acquire_lock "$l" || exit 1; done; touch "$f"; sleep "$s"' "$VM/deploy/scripts/x" "$1" "$WORK/held" "${@:2}") &
  HOLDER=$!; HOLDERS="$HOLDERS $HOLDER"
  for _ in $(seq 50); do [ -e "$WORK/held" ] && return; sleep 0.1; done
  fail "could not take the locks"
}
hold 300 nightly
refused "pull during the nightly run" 'nightly run is active' pull sha-5555555
auto >"$WORK/5.log" 2>&1 && check "auto waits for the nightly run" grep -q 'waiting for the nightly run' "$WORK/5.log"
check "api still on commit G ($(running))" [ "$(running)" = "healthy $G" ]
kill_tree "$HOLDER"; wait "$HOLDER" 2>/dev/null || true
hold 8 deploy
auto >"$WORK/5.log" 2>&1 && check "the timer steps aside for a running deploy" grep -q 'another deploy is running' "$WORK/5.log"
succeeds "make deploy waits for it, then deploys" on_vm make deploy
check "api healthy on commit K ($(running))" [ "$(running)" = "healthy $K" ]
check "a data pack that cannot be made is reported and fails nothing" grep -q 'scraper pack FAILED' "$WORK/ok.log"
check "status file: ok, pack failed" [ "$(status result) $(pack_result)" = "ok failed" ]
silent "it is not tried again every 5 minutes"
hold 6 deploy nightly
mv "$VM/deploy/secrets/snapshot_signing_key" "$WORK/key" # nightly.sh then only makes the backup
if on_vm deploy/scripts/nightly.sh >"$WORK/6.log" 2>&1; then fail "nightly without a signing key succeeded"; fi
if grep -q 'waiting for it to finish' "$WORK/6.log" && grep -q 'backup OK' "$WORK/6.log"; then pass "nightly waits for a deploy, then runs"; else fail "nightly during a deploy:"; cat "$WORK/6.log"; fi
mv "$WORK/key" "$VM/deploy/secrets/snapshot_signing_key"

step "rollback by hand"
cp "$VM/deploy/state/files.previous.tgz" "$WORK/files.tgz"
mkdir -p "$WORK/pg/deploy" && echo '    image: postgres:99-alpine' >"$WORK/pg/deploy/docker-compose.yml"
tar -czf "$VM/deploy/state/files.previous.tgz" -C "$WORK/pg" deploy/docker-compose.yml
refused "across a Postgres major" 'Postgres major upgrade' on_vm deploy/scripts/deploy.sh rollback
cp "$WORK/files.tgz" "$VM/deploy/state/files.previous.tgz"
succeeds "rollback exited 0" on_vm deploy/scripts/deploy.sh rollback
check "api healthy on commit G ($(running))" [ "$(running)" = "healthy $G" ]
check "with its data pack" [ "$(pack_result)" = ok ]
silent "auto leaves the rollback in place"
check "no untagged image left behind" [ -z "$(stranded)" ]

step "backup limits"
dumps() { find "$VM/deploy/backups" -name "$1-*.dump" | wc -l | tr -d ' '; }
check "three pre-deploy dumps kept ($(dumps predeploy))" [ "$(dumps predeploy)" = 3 ]
check "they did not replace the nightly dump ($(dumps catalog))" [ "$(dumps catalog)" = 1 ]
BACKUP_MAX_MB=0 on_vm deploy/scripts/backup.sh >"$WORK/7.log" 2>&1 || cat "$WORK/7.log"
check "over BACKUP_MAX_MB only the newest stays ($(dumps catalog)+$(dumps predeploy))" [ "$(dumps catalog)$(dumps predeploy)" = 10 ]

step "init-secrets.sh does not lock you out"
init() { on_vm deploy/scripts/init-secrets.sh "$@" </dev/null; }
mv "$VM/deploy/secrets/snapshot_signing_key" "$WORK/key"
refused "a lost signing key while its public half is in use" 'snapshot_signing_key is missing but' init
[ ! -e "$VM/deploy/secrets/snapshot_signing_key" ] || fail "a new signing key was made"
mv "$WORK/key" "$VM/deploy/secrets/snapshot_signing_key"
mv "$VM/deploy/secrets/postgres_password" "$WORK/pg-password"
refused "a lost database password while the volume exists" 'postgres_password is missing but' init
succeeds "--force makes a new one" init --force
check "and it is new" [ "$(cat "$VM/deploy/secrets/postgres_password")" != "$(cat "$WORK/pg-password")" ]
cp "$WORK/pg-password" "$VM/deploy/secrets/postgres_password"

step "the Postgres image of the version before"
pg="$(sed -n 's/^ *image: \(postgres:.*\)/\1/p' deploy/docker-compose.yml)"
pg_major="${pg#postgres:}"; pg_major="${pg_major%%[.-]*}"
for t in one two; do
  printf 'FROM %s\nLABEL cardmaxxing.smoke=%s\n' "$pg" "$t" | docker build -q -t "$IMAGE_REGISTRY/smoke/postgres:$pg_major-$t" - >/dev/null
  docker push -q "$IMAGE_REGISTRY/smoke/postgres:$pg_major-$t" >/dev/null
done
docker create --name "$PROJECT-other" "$pg" true >/dev/null # someone else's container, not even running
have() { docker image inspect "$1" >/dev/null 2>&1; }
DB_IMAGE="$IMAGE_REGISTRY/smoke/postgres:$pg_major-one" publish "$L" 16
succeeds "a release with another Postgres image" auto
check "the old image is kept while any container uses it" have "$pg"
DB_IMAGE="$IMAGE_REGISTRY/smoke/postgres:$pg_major-two" publish "$M" 17 "$WORK/broken.Dockerfile" "$WORK"
if auto >"$WORK/8.log" 2>&1; then fail "broken release reported success"; else check "a broken one is rolled back" grep -q 'stack healthy' "$WORK/8.log"; fi
check "and removes no Postgres image" have "$IMAGE_REGISTRY/smoke/postgres:$pg_major-one"
DB_IMAGE="$IMAGE_REGISTRY/smoke/postgres:$pg_major-two" publish "$N" 18
succeeds "the next good release" auto
if have "$IMAGE_REGISTRY/smoke/postgres:$pg_major-one"; then fail "the superseded Postgres image is still there"; else pass "the superseded Postgres image is gone"; fi
check "the new one and the other container's stay" have "$pg"
check "api healthy on commit N ($(running))" [ "$(running)" = "healthy $N" ]

step "bootstrap-vm.sh (sudo and systemctl faked)"
mkdir -p "$WORK/bin"
printf '#!/bin/sh\necho "$*" >>"%s"\nif [ "$1" = tee ]; then cat >/dev/null; fi\n' "$WORK/sudo.log" >"$WORK/bin/sudo"
printf '#!/bin/sh\nexit 1\n' >"$WORK/bin/systemctl"
chmod +x "$WORK/bin/sudo" "$WORK/bin/systemctl"
bootstrap() { : >"$WORK/sudo.log"; PATH="$WORK/bin:$PATH" on_vm deploy/scripts/bootstrap-vm.sh "$@"; }
if [ "$(id -u)" = 0 ]; then
  echo "skipped: as root it would not go through the fake sudo"
else
  succeeds "with a placeholder key" bootstrap
  check "root only writes and enables cardmaxxing-* units" [ "$(grep -cvE '^(tee /etc/systemd/system/cardmaxxing-(nightly|deploy)\.(service|timer)|systemctl daemon-reload|systemctl (enable|disable|restart)( --now)? cardmaxxing-(nightly|deploy)\.timer)$' "$WORK/sudo.log")" = 0 ]
  check "the nightly timer stays off" [ "$(grep -c 'enable --now cardmaxxing-nightly' "$WORK/sudo.log")" = 0 ]
  check "the deploy timer goes on" grep -q 'enable --now cardmaxxing-deploy.timer' "$WORK/sudo.log"
  echo sk-or-smoke >"$VM/deploy/secrets/openrouter_api_key"
  succeeds "with a real key" bootstrap
  check "the nightly timer goes on" grep -q 'enable --now cardmaxxing-nightly.timer' "$WORK/sudo.log"
  succeeds "--no-enable" bootstrap --no-enable
  check "enables and disables nothing" [ "$(grep -cE 'enable|disable' "$WORK/sudo.log")" = 0 ]
fi

step "result"
if [ "$FAILS" -eq 0 ]; then echo "smoke-deploy: all checks passed"; else echo "smoke-deploy: $FAILS check(s) failed"; exit 1; fi
