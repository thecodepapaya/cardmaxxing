#!/usr/bin/env bash
# Switch the running stack to new images, with automatic rollback.
# Run on the VM from the deploy directory.
#
#   deploy.sh auto        deploy the newest commit CD published for IMAGE_REPO (deploy/.env),
#                         unless it was already tried. The cardmaxxing-deploy timer runs this.
#   deploy.sh pull TAG    deploy one published commit, e.g. sha-abc1234 (also how to go back
#                         to an older one)
#   deploy.sh local       use the cardmaxxing-*:latest images already built here (`make up`)
#   deploy.sh rollback    go back to cardmaxxing-*:previous
#
# `pull` and `auto` fetch ghcr.io/IMAGE_REPO-{api,scraper,deploy}:TAG, unpack the Compose
# files and scripts from the `deploy` image over this directory, retag the other two as
# cardmaxxing-{api,scraper}:latest and run `up --wait`. deploy/.env, secrets, backups and
# state are never touched. If the api is not healthy within DEPLOY_WAIT (default 180 s),
# the previous images and files are put back and the script exits 1. Migrations only move
# forward, so old images must tolerate a newer schema (migrations are additive by convention).
#
# One deploy at a time (deploy/state/deploy.lock). The outcome is in deploy/state/deploy.status.
set -euo pipefail
export LOG_TAG=deploy
. "$(dirname "$0")/lib.sh"
load_env
WAIT="${DEPLOY_WAIT:-180}"
COMPONENTS="api scraper"
REGISTRY="${IMAGE_REGISTRY:-ghcr.io}"
STATE_DIR="${STATE_DIR:-$DEPLOY/state}"
STATUS="$STATE_DIR/deploy.status"
FILES_PREV="$STATE_DIR/files.previous.tgz"
# Keep in step with deploy/bundle.Dockerfile.dockerignore.
BUNDLE_FILES="compose.yaml Makefile deploy/docker-compose.yml deploy/.env.example deploy/README.md deploy/scripts deploy/systemd"

up() { compose up -d --no-build --remove-orphans --wait --wait-timeout "$WAIT" db api; }

image_id() { docker image inspect -f '{{.Id}}' "$1" 2>/dev/null || true; }

retag() { # retag FROM_SUFFIX TO_SUFFIX
  for c in $COMPONENTS; do
    if docker image inspect "cardmaxxing-$c:$1" >/dev/null 2>&1; then
      docker tag "cardmaxxing-$c:$1" "cardmaxxing-$c:$2"
    fi
  done
}

save_previous() {
  for c in $COMPONENTS; do
    if docker image inspect "cardmaxxing-$c:latest" >/dev/null 2>&1; then
      docker tag "cardmaxxing-$c:latest" "cardmaxxing-$c:previous"
      log "saved cardmaxxing-$c:previous ($(image_id "cardmaxxing-$c:latest" | cut -c8-19))"
    fi
  done
}

save_files() {
  local f list=()
  for f in $BUNDLE_FILES; do if [ -e "$ROOT/$f" ]; then list+=("$f"); fi; done
  tar -czf "$FILES_PREV" -C "$ROOT" "${list[@]}"
}

restore_files() {
  if [ -f "$FILES_PREV" ]; then tar -xzf "$FILES_PREV" -C "$ROOT"; fi
}

record() { # record TAG RESULT
  write_status "$STATUS" "tag=$1" "result=$2" "at=$(ts)" "auto_tag=${AUTO_TAG:-$(status_get "$STATUS" auto_tag || true)}"
}

switch_and_wait() {
  if up; then
    log "deploy OK: api healthy"
    compose ps
    return 0
  fi
  err "the stack did not become healthy within ${WAIT}s"
  compose logs --tail 50 api >&2 || true
  if ! docker image inspect cardmaxxing-api:previous >/dev/null 2>&1; then
    err "nothing to roll back to (first deploy): fix the cause above, then deploy again"
    return 1
  fi
  err "rolling back"
  retag previous latest
  restore_files
  if up; then err "rolled back to the previous images; stack healthy"; else err "rollback ALSO failed; check 'docker compose logs api'"; fi
  return 1
}

need_repo() {
  [ -n "${IMAGE_REPO:-}" ] || { err "IMAGE_REPO is not set in $ENV_FILE (your GitHub <owner>/<repo>)"; exit 1; }
  REPO="$(printf '%s' "$IMAGE_REPO" | tr '[:upper:]' '[:lower:]')"
}

pull_image() { # pull_image COMPONENT TAG
  # PULL_DOCKER_CONFIG: a throwaway login from cd-ssh.sh; else the user's own `docker login`.
  docker ${PULL_DOCKER_CONFIG:+--config "$PULL_DOCKER_CONFIG"} pull -q "$REGISTRY/$REPO-$1:$2" >/dev/null && return 0
  # A stale `docker login ghcr.io` on the VM is refused even for public packages: retry without it.
  mkdir -p "$STATE_DIR/anonymous-docker"
  docker --config "$STATE_DIR/anonymous-docker" pull -q "$REGISTRY/$REPO-$1:$2" >/dev/null 2>&1 && return 0
  err "cannot pull $REGISTRY/$REPO-$1:$2 (not published yet? package private: make it public or docker login ghcr.io? built for another CPU: IMAGE_ARCH, see .github/README.md)"
  return 1
}

refuse_published_password() { # this repo's old default is in its public history
  local f
  f="$(deploy_path "${SECRETS_DIR:-./secrets}")/review_password"
  if [ -f "$f" ] && [ "$(cat "$f")" = "$PUBLISHED_REVIEW_PASSWORD" ]; then
    err "$f is the old default password, which is public. Delete it and run deploy/scripts/init-secrets.sh"
    exit 1
  fi
}

preflight() {
  local n dir missing=""
  [ -f "$ENV_FILE" ] || { err "$ENV_FILE is missing (deploy/README.md, First deploy)"; exit 1; }
  dir="$(deploy_path "${SECRETS_DIR:-./secrets}")"
  for n in postgres_password app_token openrouter_api_key review_password snapshot_signing_key; do
    [ -s "$dir/$n" ] || missing="$missing $n"
  done
  [ -z "$missing" ] || { err "missing in $dir:$missing (run deploy/scripts/init-secrets.sh)"; exit 1; }
  refuse_published_password
}

# Drop this repo's superseded images, so sha-* tags do not fill the disk. Touches nothing else.
clean_old() { # clean_old TAG OLD_PREVIOUS_ID...
  local tag="$1" ref id c; shift
  for c in $COMPONENTS deploy; do
    docker image ls --filter "reference=$REGISTRY/$REPO-$c" --format '{{.Repository}}:{{.Tag}}' | while IFS= read -r ref; do
      case "$ref" in *":$tag" | *:latest | *'<none>') continue ;; esac
      docker image rm "$ref" >/dev/null 2>&1 || true
    done
  done
  for id in "$@"; do
    for c in $COMPONENTS; do
      if [ "$id" = "$(image_id "cardmaxxing-$c:latest")" ] || [ "$id" = "$(image_id "cardmaxxing-$c:previous")" ]; then continue 2; fi
    done
    docker image rm -f "$id" >/dev/null 2>&1 || true
  done
}

deploy_tag() { # deploy_tag TAG
  local tag="$1" c cid changed=0 old=()
  preflight
  for c in $COMPONENTS deploy; do pull_image "$c" "$tag" || exit 1; done
  for c in $COMPONENTS; do
    [ "$(image_id "$REGISTRY/$REPO-$c:$tag")" = "$(image_id "cardmaxxing-$c:latest")" ] || changed=1
  done
  record "$tag" deploying
  # Deploying what already runs must not overwrite :previous with the same images.
  if [ "$changed" = 1 ]; then
    for c in $COMPONENTS; do old+=("$(image_id "cardmaxxing-$c:previous")"); done
    save_previous
    save_files
  fi
  cid="$(docker create "$REGISTRY/$REPO-deploy:$tag" none)"
  # tar replaces files rather than writing into them, so this running script is safe.
  docker cp "$cid:/bundle/." - | tar -xf - --no-same-owner -C "$ROOT"
  docker rm "$cid" >/dev/null
  for c in $COMPONENTS; do docker tag "$REGISTRY/$REPO-$c:$tag" "cardmaxxing-$c:latest"; done
  log "switching to $REGISTRY/$REPO-*:$tag"
  if switch_and_wait; then
    record "$tag" ok
    for c in ${old[@]+"${old[@]}"}; do [ -z "$c" ] || clean_old "$tag" "$c"; done
    clean_old "$tag"
  else
    record "$tag" failed
    exit 1
  fi
}

nightly_running() { # the scraper run must not lose its database to a Compose change
  if (acquire_lock nightly && release_lock); then return 1; else return 0; fi
}

lock() {
  mkdir -p "$STATE_DIR"
  acquire_lock deploy || { err "another deploy is running"; exit 75; }
  trap release_lock EXIT
}

case "${1:-}" in
  auto)
    need_repo
    lock
    pull_image deploy latest || exit 1
    rev="$(docker image inspect -f '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$REGISTRY/$REPO-deploy:latest")"
    tag="sha-${rev:0:7}"
    # A commit is tried once: a failed one is not retried until a newer one is published,
    # and `rollback` or `pull <older>` stays in force. An interrupted deploy is resumed.
    if [ "$(status_get "$STATUS" result || true)" != deploying ]; then
      for seen in "$(status_get "$STATUS" tag || true)" "$(status_get "$STATUS" auto_tag || true)"; do
        if [ "$seen" = "$tag" ]; then
          if [ -t 1 ]; then log "$tag was already deployed or tried; to force: deploy/scripts/deploy.sh pull $tag"; fi
          exit 0
        fi
      done
    fi
    if nightly_running; then log "$tag is waiting for the nightly run to finish"; exit 0; fi
    AUTO_TAG="$tag"
    deploy_tag "$tag"
    ;;
  pull)
    need_repo
    tag="${2:?tag, e.g. sha-abc1234}"
    lock
    deploy_tag "$tag"
    ;;
  local)
    # The images were just rebuilt as :latest, so :previous must be saved before
    # building: `make up` does save-previous, build, then this.
    refuse_published_password
    lock
    switch_and_wait
    ;;
  save-previous)
    save_previous
    # Files in a source checkout are the user's: `make up` never rolls them back.
    rm -f "$FILES_PREV"
    ;;
  rollback)
    lock
    for c in $COMPONENTS; do docker image inspect "cardmaxxing-$c:previous" >/dev/null 2>&1 || { err "no cardmaxxing-$c:previous image"; exit 1; }; done
    retag previous latest
    restore_files
    log "rolled images back to :previous"
    up
    if [ -f "$STATUS" ]; then record "$(status_get "$STATUS" tag)" rolled_back_by_hand; fi
    log "rollback OK"
    compose ps
    ;;
  *) sed -n '2,22p' "$0" >&2; exit 2 ;;
esac
