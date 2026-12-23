#!/usr/bin/env bash
# Switch the running stack to new images, with automatic rollback.
# Run on the VM from the deploy directory (CD calls it over SSH; also usable by hand).
#
#   deploy.sh pull IMAGE_REPO TAG   pull ghcr.io/IMAGE_REPO/{api,scraper}:TAG, retag them as
#                                   cardcatalog-{api,scraper}:latest, then `up --wait`
#   deploy.sh local                 use the cardcatalog-*:latest images already built here
#                                   (after `make images`), then `up --wait`
#   deploy.sh rollback              go back to cardcatalog-*:previous
#
# Before switching, the current :latest images are tagged :previous. If the api does not
# become healthy within DEPLOY_WAIT (default 180 s), the :previous images are put back,
# the stack is started again and the script exits 1. Migrations only move forward: a new
# image that applied a migration and then failed leaves the schema migrated; old images
# must tolerate that (migrations are additive by convention).
set -euo pipefail
export LOG_TAG=deploy
. "$(dirname "$0")/lib.sh"
WAIT="${DEPLOY_WAIT:-180}"
COMPONENTS="api scraper"

up() { compose up -d --no-build --remove-orphans --wait --wait-timeout "$WAIT" db api; }

retag() { # retag FROM_SUFFIX TO_SUFFIX
  for c in $COMPONENTS; do
    if docker image inspect "cardcatalog-$c:$1" >/dev/null 2>&1; then
      docker tag "cardcatalog-$c:$1" "cardcatalog-$c:$2"
    fi
  done
}

save_previous() {
  for c in $COMPONENTS; do
    if docker image inspect "cardcatalog-$c:latest" >/dev/null 2>&1; then
      docker tag "cardcatalog-$c:latest" "cardcatalog-$c:previous"
      log "saved cardcatalog-$c:previous ($(docker image inspect -f '{{.Id}}' "cardcatalog-$c:latest" | cut -c8-19))"
    fi
  done
}

switch_and_wait() {
  if up; then
    log "deploy OK: api healthy"
    compose ps
    return 0
  fi
  err "api did not become healthy within ${WAIT}s; rolling back"
  compose logs --tail 50 api >&2 || true
  retag previous latest
  if up; then err "rolled back to the previous images; stack healthy"; else err "rollback ALSO failed; check 'docker compose logs api'"; fi
  return 1
}

case "${1:-}" in
  pull)
    repo="${2:?image repo, e.g. owner/repo}"; tag="${3:?tag, e.g. sha-abc1234}"
    for c in $COMPONENTS; do docker pull -q "ghcr.io/$repo/$c:$tag" >/dev/null; done
    save_previous
    for c in $COMPONENTS; do docker tag "ghcr.io/$repo/$c:$tag" "cardcatalog-$c:latest"; done
    log "switching to ghcr.io/$repo/*:$tag"
    switch_and_wait
    ;;
  local)
    # The images were just rebuilt as :latest, so :previous must be saved before
    # building: `make deploy-local` does save, build, then this.
    switch_and_wait
    ;;
  save-previous)
    save_previous
    ;;
  rollback)
    for c in $COMPONENTS; do docker image inspect "cardcatalog-$c:previous" >/dev/null 2>&1 || { err "no cardcatalog-$c:previous image"; exit 1; }; done
    retag previous latest
    log "rolled images back to :previous"
    up && log "rollback OK" && compose ps
    ;;
  *) sed -n '2,15p' "$0" >&2; exit 2 ;;
esac
