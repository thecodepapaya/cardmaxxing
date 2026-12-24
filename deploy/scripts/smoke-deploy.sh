#!/usr/bin/env bash
# Local test of the CD path (deploy.sh auto/pull/rollback and cd-ssh.sh). Never run on the VM.
#
# Plays both sides: publishes api, scraper and deploy images to a throwaway registry as
# cd.yml does, and deploys them into a temporary directory that stands for the VM (Compose
# files, settings and secrets, no source code), under the project cardmaxxing-smokedeploy.
# Checks: first deploy, nothing-to-do, a broken release (rolled back, files restored, not
# retried), the SSH entry point and what it refuses, rollback by hand, image clean-up.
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

# A throwaway --config (cd-ssh.sh) has no Docker context: name the daemon explicitly.
DOCKER_HOST="${DOCKER_HOST:-$(docker context inspect -f '{{.Endpoints.docker.Host}}')}"
export DOCKER_HOST COMPOSE_PROJECT_NAME="$PROJECT" DEPLOY_WAIT="${DEPLOY_WAIT:-90}"

for c in api scraper; do for t in latest previous; do
  id="$(docker image inspect -f '{{.Id}}' "cardmaxxing-$c:$t" 2>/dev/null || true)"
  if [ -n "$id" ]; then docker tag "$id" "cardmaxxing-$c:smokedeploy-$t"; docker image rm "cardmaxxing-$c:$t" >/dev/null; fi
done; done

cleanup() {
  step "teardown"
  if [ -f "$VM/compose.yaml" ]; then (cd "$VM" && docker compose --profile jobs down -v --remove-orphans >/dev/null 2>&1) || true; fi
  docker rm -f -v "$PROJECT-registry" >/dev/null 2>&1 || true
  docker network rm "$PROJECT-npm" >/dev/null 2>&1 || true
  docker image ls --format '{{.Repository}}:{{.Tag}}' | { grep -E "^127\.0\.0\.1:[0-9]+/smoke/repo-" || true; } | while IFS= read -r i; do docker image rm "$i" >/dev/null 2>&1 || true; done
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

publish() { # publish COMMIT DOCKERFILE_FOR_API CONTEXT: what cd.yml does, bundle last
  docker build -q -f "$2" --build-arg "VCS_REF=$1" -t "$R-api:sha-${1:0:7}" "$3" >/dev/null
  docker build -q -f deploy/scraper.Dockerfile --build-arg "VCS_REF=$1" -t "$R-scraper:sha-${1:0:7}" . >/dev/null
  mkdir -p "$WORK/src/deploy"
  cp compose.yaml Makefile "$WORK/src/"
  cp -R deploy/docker-compose.yml deploy/.env.example deploy/README.md deploy/scripts deploy/systemd deploy/bundle.Dockerfile deploy/bundle.Dockerfile.dockerignore "$WORK/src/deploy/"
  mkdir -p "$WORK/src/deploy/secrets" && echo leak >"$WORK/src/deploy/secrets/x" && echo leak >"$WORK/src/deploy/.env"
  echo "# release $1" >>"$WORK/src/compose.yaml"
  docker build -q -f "$WORK/src/deploy/bundle.Dockerfile" --build-arg "VCS_REF=$1" -t "$R-deploy:sha-${1:0:7}" -t "$R-deploy:latest" "$WORK/src" >/dev/null
  for i in api:sha-${1:0:7} scraper:sha-${1:0:7} deploy:sha-${1:0:7} deploy:latest; do docker push -q "$R-$i" >/dev/null; docker image rm "$R-$i" >/dev/null; done
}
on_vm() { (cd "$VM" && "$@"); }
auto() { on_vm deploy/scripts/deploy.sh auto; }
result() { sed -n 's/^result=//p' "$VM/deploy/state/deploy.status"; }
running() { docker inspect -f '{{.State.Health.Status}} {{index .Config.Labels "org.opencontainers.image.revision"}}' "$(on_vm docker compose ps -q api)"; }
A=aaaaaaa000000000000000000000000000000000
B=bbbbbbb000000000000000000000000000000000
C=ccccccc000000000000000000000000000000000

step "first deploy"
publish "$A" deploy/api.Dockerfile .
if auto >"$WORK/0.log" 2>&1; then fail "deployed without secrets"; else check "without secrets: refused, says which" grep -q 'missing in .*postgres_password' "$WORK/0.log"; fi
OPENROUTER_API_KEY=fake-key-for-smoke-only on_vm deploy/scripts/init-secrets.sh >/dev/null 2>&1 </dev/null
cp "$VM/deploy/secrets/review_password" "$WORK/pw"
echo cardmaxxing-review-default >"$VM/deploy/secrets/review_password"
if auto >"$WORK/0.log" 2>&1; then fail "deployed with the public review password"; else check "the old default review password is refused" grep -q 'which is public' "$WORK/0.log"; fi
cp "$WORK/pw" "$VM/deploy/secrets/review_password"
if auto >"$WORK/1.log" 2>&1; then pass "deploy.sh auto exited 0"; else fail "first deploy:"; tail -40 "$WORK/1.log"; fi
check "api healthy on commit A ($(running))" [ "$(running)" = "healthy $A" ]
check "status file: ok" [ "$(result)" = ok ]
check "Compose files came from the deploy image" grep -q "release $A" "$VM/compose.yaml"
check "the deploy image carried no .env or secrets" [ ! -e "$VM/deploy/secrets/x" ]
check "deploy/.env untouched" grep -q '^IMAGE_REPO=Smoke/Repo' "$VM/deploy/.env"

step "nothing new"
before="$(on_vm docker compose ps -q api)"
auto >"$WORK/2.log" 2>&1 && [ ! -s "$WORK/2.log" ] && pass "second auto: exit 0, silent" || { fail "second auto"; cat "$WORK/2.log"; }
check "api container not replaced" [ "$(on_vm docker compose ps -q api)" = "$before" ]

step "a release whose api never starts"
printf 'FROM cardmaxxing-api:latest\nARG VCS_REF\nLABEL org.opencontainers.image.revision=$VCS_REF\nENV MIGRATIONS_DIR=/nonexistent\nENTRYPOINT ["/app/server","no-such-command"]\n' >"$WORK/broken.Dockerfile"
publish "$B" "$WORK/broken.Dockerfile" "$WORK"
if auto >"$WORK/3.log" 2>&1; then fail "broken release reported success"; else pass "deploy.sh auto exited non-zero"; fi
check "rolled back: api healthy on commit A ($(running))" [ "$(running)" = "healthy $A" ]
check "Compose files rolled back too" [ "$(grep -c "release $B" "$VM/compose.yaml")" = 0 ]
check "status file: failed" [ "$(result)" = failed ]
auto >"$WORK/4.log" 2>&1 && [ ! -s "$WORK/4.log" ] && pass "the broken commit is not retried" || { fail "retried"; cat "$WORK/4.log"; }

step "SSH entry point"
rm -rf "$WORK/src"
publish "$C" deploy/api.Dockerfile .
ssh_in() { printf 'user\ntoken\n' | (cd / && SSH_ORIGINAL_COMMAND="$1" "$VM/deploy/scripts/cd-ssh.sh"); }
for bad in "bash" "deploy sha-ccccccc; id" "deploy latest" ""; do
  if ssh_in "$bad" >/dev/null 2>&1; then fail "accepted: '$bad'"; else pass "refused: '$bad'"; fi
done
if ssh_in "deploy sha-ccccccc" >"$WORK/5.log" 2>&1; then pass "deploy sha-ccccccc exited 0"; else fail "ssh deploy:"; tail -40 "$WORK/5.log"; fi
check "api healthy on commit C ($(running))" [ "$(running)" = "healthy $C" ]
auto >"$WORK/6.log" 2>&1 && [ ! -s "$WORK/6.log" ] && pass "auto after an SSH deploy of the same commit: nothing to do" || { fail "auto after ssh"; cat "$WORK/6.log"; }
left="$(docker image ls --filter "reference=$R-*" --format '{{.Tag}}' | sort -u | tr '\n' ' ')"
check "superseded sha tags removed (left: $left)" [ "$left" = "latest sha-ccccccc " ]

step "rollback by hand"
if on_vm deploy/scripts/deploy.sh rollback >"$WORK/7.log" 2>&1; then pass "rollback exited 0"; else fail "rollback:"; tail -40 "$WORK/7.log"; fi
check "api healthy on commit A ($(running))" [ "$(running)" = "healthy $A" ]
auto >"$WORK/8.log" 2>&1 && check "auto leaves the rollback in place" [ "$(running)" = "healthy $A" ]

step "result"
if [ "$FAILS" -eq 0 ]; then echo "smoke-deploy: all checks passed"; else echo "smoke-deploy: $FAILS check(s) failed"; exit 1; fi
