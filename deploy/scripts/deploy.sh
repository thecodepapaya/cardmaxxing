#!/usr/bin/env bash
# Switch the running stack to new images, with automatic rollback.
# Run on the VM from the deploy directory.
#
#   deploy.sh auto        deploy the newest commit CD published for IMAGE_REPO (deploy/.env),
#                         unless it was already tried or is older than one already seen.
#                         The cardmaxxing-deploy timer runs this.
#   deploy.sh pull TAG    deploy one published commit, e.g. sha-abc1234 (also how to go back
#                         to an older one)
#   deploy.sh local       use the cardmaxxing-*:latest images already built here (`make up`)
#   deploy.sh rollback    go back to cardmaxxing-*:previous
#
# `pull` and `auto` first prepare everything while the old version keeps running: fetch
# ghcr.io/IMAGE_REPO-{api,scraper,deploy}:TAG, unpack the Compose files and scripts to a
# staging directory, check them, and dump the database (backup.sh predeploy). If any of that
# fails, nothing has changed; `auto` tries again at the next ticks, DEPLOY_MAX_TRIES (12) times
# in all, unless trying again cannot help. Then they switch: files and images are replaced and
# `up --wait` runs. If the api is not healthy within DEPLOY_WAIT (default 180 s), the last
# version that was healthy is put back and the script exits 1; that commit is not retried.
# deploy/.env, secrets, backups and state are never touched. Migrations only move forward, so
# old images must tolerate a newer schema (migrations are additive by convention).
#
# After every switch, a rollback too, `scraper pack` makes the data pack that version calls for
# (nothing when it is unchanged), so a changed file of data/pack/ reaches phones without a
# nightly run. A failure is reported and fails nothing. `auto` also makes it when no deploy
# recorded one for the running version.
#
# One deploy at a time (deploy/state/deploy.lock), and never together with the nightly run
# (nightly.lock is held too). The outcome is in deploy/state/deploy.status.
# Env: DEPLOY_WAIT, DEPLOY_MAX_TRIES, DEPLOY_MIN_FREE_MB (1024), DEPLOY_SKIP_BACKUP=1,
# DEPLOY_LOCK_WAIT (seconds to wait for another deploy, default 0).
set -euo pipefail
export LOG_TAG=deploy
. "$(dirname "$0")/lib.sh"
load_env
WAIT="${DEPLOY_WAIT:-180}"
MAX_TRIES="${DEPLOY_MAX_TRIES:-12}"
COMPONENTS="api scraper"
REGISTRY="${IMAGE_REGISTRY:-ghcr.io}"
STATE_DIR="${STATE_DIR:-$DEPLOY/state}"
STATUS="$STATE_DIR/deploy.status"
FILES_PREV="$STATE_DIR/files.previous.tgz"
SUPERSEDED="$STATE_DIR/superseded-images" # ids that lost a cardmaxxing-* tag, to delete
OLD_POSTGRES="$STATE_DIR/superseded-postgres" # Postgres images earlier versions named, to delete
STAGE="$STATE_DIR/files.new"
UNPACK_LABEL=cardmaxxing.unpack
CID=""
MODE=hand
# Keep in step with deploy/bundle.Dockerfile.dockerignore.
BUNDLE_FILES="compose.yaml Makefile deploy/docker-compose.yml deploy/.env.example deploy/README.md deploy/scripts deploy/systemd"

clear_stage() { rm -rf "${STATE_DIR:?}/files.new"; }

on_exit() {
  if [ -n "$CID" ]; then docker rm -f "$CID" >/dev/null 2>&1 || true; fi
  clear_stage
  release_lock
}

# ---- deploy.status ----
#   tag, result, at   the last version tried: pending (preparing, or to be tried again),
#                     deploying (switching), ok, failed, rolled_back_by_hand
#   why, tries        what stopped it, and how many times `auto` has started it
#   auto_tag/_run     the newest commit seen as deploy:latest and its CD run number
#   healthy           image ids of the last version that was healthy: the only one worth
#                     keeping as :previous
#   pack              ok or failed, and the image ids `scraper pack` was last run for
load_status() {
  S_tag="$(status_get "$STATUS" tag || true)"
  S_result="$(status_get "$STATUS" result || true)"
  S_at="$(status_get "$STATUS" at || true)"
  S_why="$(status_get "$STATUS" why || true)"
  S_tries="$(status_get "$STATUS" tries || true)"
  S_auto_tag="$(status_get "$STATUS" auto_tag || true)"
  S_auto_run="$(status_get "$STATUS" auto_run || true)"
  S_healthy="$(status_get "$STATUS" healthy || true)"
  S_pack="$(status_get "$STATUS" pack || true)"
  S_tries="${S_tries:-0}" S_auto_run="${S_auto_run:-0}"
}

save_status() {
  write_status "$STATUS" "tag=$S_tag" "result=$S_result" "at=$S_at" "why=$S_why" "tries=$S_tries" \
    "auto_tag=$S_auto_tag" "auto_run=$S_auto_run" "healthy=$S_healthy" \
    "pack=$S_pack"
}

record() { # record RESULT [WHY]
  S_result="$1"; S_why="${2:-}"; S_at="$(ts)"
  save_status
}

# ---- images ----
image_id() { docker image inspect -f '{{.Id}}' "$1" 2>/dev/null || true; }
image_ids() { printf '%s,%s\n' "$(image_id "cardmaxxing-api:$1")" "$(image_id "cardmaxxing-scraper:$1")"; }

up() { compose up -d --no-build --remove-orphans --wait --wait-timeout "$WAIT" db api; }

known_good() { # was the version :latest names now ever healthy?
  if [ -n "$S_healthy" ]; then [ "$S_healthy" = "$(image_ids latest)" ]; return; fi
  # No record: a status file from an older deploy.sh, or none yet (`make up`).
  case "$S_result" in ok | rolled_back_by_hand) return 0 ;; esac
  [ "$(docker inspect -f '{{.State.Health.Status}} {{.Image}}' "$(compose ps -q api 2>/dev/null | head -n 1)" 2>/dev/null)" = "healthy $(image_id cardmaxxing-api:latest)" ]
}

save_previous() { # save_previous [files]: keep the current version for a rollback, unless it never worked
  local c
  if [ "$(image_ids latest)" = "," ]; then return 0; fi
  if ! known_good; then log "the current images were never healthy: keeping the older :previous"; return 0; fi
  mkdir -p "$STATE_DIR"
  for c in $COMPONENTS; do
    if docker image inspect "cardmaxxing-$c:latest" >/dev/null 2>&1; then
      image_id "cardmaxxing-$c:previous" >>"$SUPERSEDED"
      docker tag "cardmaxxing-$c:latest" "cardmaxxing-$c:previous"
      log "saved cardmaxxing-$c:previous ($(image_id "cardmaxxing-$c:latest" | cut -c8-19))"
    fi
  done
  if [ "${1:-}" = files ]; then save_files; else rm -f "$FILES_PREV"; fi
}

set_latest() { # set_latest PREFIX SUFFIX: cardmaxxing-C:latest = <PREFIX>C:<SUFFIX>
  local c
  for c in $COMPONENTS; do
    image_id "cardmaxxing-$c:latest" >>"$SUPERSEDED"
    docker tag "$1$c:$2" "cardmaxxing-$c:latest"
  done
}

rm_if_untagged() { # never forced: an image in use stays
  if [ "$(docker image inspect -f '{{len .RepoTags}}' "$1" 2>/dev/null)" = 0 ]; then docker image rm "$1" >/dev/null 2>&1 || true; fi
}

clean_superseded() {
  local id
  [ -f "$SUPERSEDED" ] || return 0
  sort -u "$SUPERSEDED" | while read -r id; do if [ -n "$id" ]; then rm_if_untagged "$id"; fi; done
  rm -f "$SUPERSEDED"
}

# Delete this repo's superseded images, so they do not fill the disk: sha-* tags that are not
# the current version, and images that lost their last tag. Touches nothing else.
clean_images() {
  local c ref id
  for c in $COMPONENTS deploy; do
    docker image ls --filter "reference=$REGISTRY/$REPO-$c" --format '{{.Repository}}:{{.Tag}} {{.ID}}' | while read -r ref id; do
      case "$ref" in
        *:latest) continue ;;
        *'<none>') rm_if_untagged "$id"; continue ;;
      esac
      if [ "$c" != deploy ] && [ "$(image_id "$ref")" = "$(image_id "cardmaxxing-$c:latest")" ]; then continue; fi
      docker image rm "$ref" >/dev/null 2>&1 || true
    done
  done
  clean_superseded
}

postgres_refs() { grep -E '(^|/)postgres[:@]' || true; }

note_postgres() { # note_postgres IMAGES: remember the Postgres image in use, if the new files name another
  local ref
  { compose config --images 2>/dev/null || true; } | postgres_refs | while IFS= read -r ref; do
    printf '%s\n' "$1" | grep -qxF -- "$ref" || printf '%s\n' "$ref" >>"$OLD_POSTGRES"
  done
}

# After a healthy switch: delete the Postgres image the version before used (about 310 MB).
# Never forced, and only if no container on this host, running or not, uses it.
clean_postgres() {
  local ref id used
  [ -f "$OLD_POSTGRES" ] || return 0
  sort -u "$OLD_POSTGRES" | while IFS= read -r ref; do
    id="$(image_id "$ref")"
    if [ -z "$id" ]; then continue; fi
    used="$(docker ps -aq --filter "ancestor=$id")" || continue
    if [ -n "$used" ]; then log "kept $ref: a container uses it"; continue; fi
    if docker image rm "$ref" >/dev/null 2>&1; then log "removed the superseded $ref"; fi
  done
  rm -f "$OLD_POSTGRES"
}

need_repo() {
  [ -n "${IMAGE_REPO:-}" ] || { err "IMAGE_REPO is not set in $ENV_FILE (your GitHub <owner>/<repo>)"; exit 1; }
  REPO="$(printf '%s' "$IMAGE_REPO" | tr '[:upper:]' '[:lower:]')"
}

pull_ref() { # pull_ref IMAGE: without a login first (the packages are public), then with the user's own
  local out
  mkdir -p "$STATE_DIR/anonymous-docker"
  docker --config "$STATE_DIR/anonymous-docker" pull -q "$1" >/dev/null 2>&1 && return 0
  out="$(docker pull -q "$1" 2>&1)" && return 0
  err "cannot pull $1: $(printf '%s\n' "$out" | tail -n 1)"
  return 1
}

pull_image() { # pull_image COMPONENT TAG
  pull_ref "$REGISTRY/$REPO-$1:$2" && return 0
  err "(not published yet? package private: make it public or docker login $REGISTRY? built for another CPU: IMAGE_ARCH, see .github/AUTOMATION.md)"
  return 1
}

read_newest() { # NEW_TAG, NEW_RUN: the commit deploy:latest names and the CD run that built it
  local ref="$REGISTRY/$REPO-deploy:latest" rev
  pull_image deploy latest || return 1
  rev="$(docker image inspect -f '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$ref")"
  NEW_TAG="sha-${rev:0:7}"
  NEW_RUN="$(docker image inspect -f '{{index .Config.Labels "cardmaxxing.run"}}' "$ref")"
  case "$NEW_RUN" in '' | *[!0-9]*) NEW_RUN=0 ;; esac # published before runs were labelled
}

note_newest() { # remember it as seen, so `auto` leaves it alone from now on
  if [ "$NEW_RUN" -ge "$S_auto_run" ]; then S_auto_tag="$NEW_TAG"; S_auto_run="$NEW_RUN"; fi
}

# ---- files ----
save_files() {
  local f list=()
  for f in $BUNDLE_FILES; do if [ -e "$ROOT/$f" ]; then list+=("$f"); fi; done
  tar -czf "$FILES_PREV.tmp" -C "$ROOT" "${list[@]}" && mv -f "$FILES_PREV.tmp" "$FILES_PREV"
}

swap_files() { # move the files in $STAGE into place, each by an atomic rename
  local f new
  new="$(cd "$STAGE" && find . -type f | sed 's#^\./##')"
  printf '%s\n' "$new" | while IFS= read -r f; do
    mkdir -p "$(dirname "$ROOT/$f")" && mv -f "$STAGE/$f" "$ROOT/$f" || exit 1
  done || return 1
  # Scripts and units that version does not have.
  (cd "$ROOT" && find deploy/scripts deploy/systemd -type f) | while IFS= read -r f; do
    printf '%s\n' "$new" | grep -qxF "$f" || rm -f "${ROOT:?}/${f:?}"
  done
}

restore_files() {
  [ -f "$FILES_PREV" ] || return 0
  clear_stage && mkdir -p "$STAGE" && tar -xzf "$FILES_PREV" -C "$STAGE" && swap_files
}

unpack() { # unpack TAG into $STAGE
  local left
  left="$(docker ps -aq --filter "label=$UNPACK_LABEL")" # from a deploy that was killed here
  # shellcheck disable=SC2086
  if [ -n "$left" ]; then docker rm -f $left >/dev/null 2>&1 || true; fi
  clear_stage && mkdir -p "$STAGE" || return 1
  CID="$(docker create --label "$UNPACK_LABEL=1" "$REGISTRY/$REPO-deploy:$1" none)" || return 1
  docker cp "$CID:/bundle/." - | tar -xf - --no-same-owner -C "$STAGE" || return 1
  docker rm "$CID" >/dev/null && CID=""
  [ -f "$STAGE/compose.yaml" ] && [ -f "$STAGE/deploy/docker-compose.yml" ] && [ -x "$STAGE/deploy/scripts/deploy.sh" ]
}

# ---- checks before the switch ----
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

enough_space() {
  local need="${DEPLOY_MIN_FREE_MB:-1024}" p free
  for p in "$ROOT" "$(docker info -f '{{.DockerRootDir}}' 2>/dev/null)"; do
    free="$(free_mb "$p")"
    if [ -n "$free" ] && [ "$free" -lt "$need" ]; then err "only $free MB free on the disk of $p, want $need MB (DEPLOY_MIN_FREE_MB)"; return 1; fi
  done
}

new_images() { # the images the new Compose files name, other than ours; fails if the files are invalid
  local out
  cp "$ENV_FILE" "$STAGE/deploy/.env" || return 1
  out="$(cd "$STAGE" && docker compose config --images)" || return 1
  rm -f "$STAGE/deploy/.env"
  printf '%s\n' "$out" | grep -v '^cardmaxxing-' || true
}

db_query() { compose exec -T db psql -U "${POSTGRES_USER:-app}" -d "${POSTGRES_DB:-catalog}" -tAqc "$1" </dev/null; }

db_ready() { # is there a database to protect? Starts db if it is stopped. 0 yes, 1 no, 2 cannot tell
  local n
  docker volume inspect "${COMPOSE_PROJECT_NAME:-cardmaxxing}_pgdata" >/dev/null 2>&1 || return 1
  if [ -z "$(compose ps -q --status running db 2>/dev/null)" ]; then
    compose up -d --no-build --wait --wait-timeout "$WAIT" db || return 2
  fi
  n="$(db_query "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'")" || return 2
  [ "$n" -gt 0 ] || return 1 # a first deploy that failed before the migrations
}

same_postgres_major() { # same_postgres_major IMAGES: a new major needs the data moved by hand
  local new old
  new="$(printf '%s\n' "$1" | sed -n 's#^\(.*/\)\{0,1\}postgres:\([0-9]*\).*#\2#p' | head -n 1)"
  old="$(db_query 'SHOW server_version_num')" || return 0
  if [ -z "$new" ] || [ "$new" = "$((old / 10000))" ]; then return 0; fi
  err "this version needs Postgres $new and the data is Postgres $((old / 10000)): follow deploy/README.md, Postgres major upgrade"
  return 1
}

give_up() { # give_up again|final WHY: stop before the switch; the old version was not touched
  err "not deployed ($2); the running version was left as it is"
  if [ "$MODE" = auto ]; then
    if [ "$1" = again ] && [ "$S_tries" -lt "$MAX_TRIES" ]; then
      log "try $S_tries of $MAX_TRIES; the next timer run tries again"
      record pending "$2"
      exit 1
    fi
    record failed "$2"
    log "$S_tag is not tried again. Fix the cause, then: deploy/scripts/deploy.sh pull $S_tag"
  fi
  clean_images
  exit 1
}

# ---- the switch ----
switch_and_wait() {
  if up; then
    S_healthy="$(image_ids latest)"
    log "deploy OK: api healthy"
    compose ps
    return 0
  fi
  err "the stack did not become healthy within ${WAIT}s"
  compose logs --tail 50 api >&2 || true
  if ! docker image inspect cardmaxxing-api:previous cardmaxxing-scraper:previous >/dev/null 2>&1; then
    err "nothing to roll back to (first deploy): fix the cause above, then deploy again"
    return 1
  fi
  err "rolling back"
  set_latest cardmaxxing- previous
  restore_files || err "could not put the previous Compose files back ($FILES_PREV)"
  if up; then
    S_healthy="$(image_ids latest)"
    S_pack="" # the version that failed may have loaded its seeds: make_pack looks again
    err "rolled back to the previous images; stack healthy"
  else
    err "rollback ALSO failed; check 'docker compose logs api'"
  fi
  return 1
}

pack_due() { # once per version that is healthy, whether it worked or not
  local ids
  ids="$(image_ids latest)"
  [ "$S_healthy" = "$ids" ] && [ "${S_pack#* }" != "$ids" ]
}

make_pack() { # needs the nightly lock
  local result=ok
  pack_due || return 0
  drop_lost_scrapingbee_key
  log "making the data pack"
  if ! compose --profile jobs run --rm -T scraper pack </dev/null 8>&- 9>&-; then
    result=failed
    err "scraper pack FAILED: phones keep the pack they have. The next nightly run makes one; at once: make pack"
  fi
  S_pack="$result $S_healthy"
  save_status
}

deploy_tag() { # deploy_tag TAG
  local tag="$1" c images img db=0
  preflight
  if [ "$MODE" = auto ]; then
    S_tag="$tag"
    if [ "$S_tries" -ge "$MAX_TRIES" ]; then give_up final "interrupted $S_tries times"; fi
    S_tries=$((S_tries + 1))
    record pending "$S_why"
  fi
  enough_space || give_up again "disk space"
  for c in $COMPONENTS deploy; do pull_image "$c" "$tag" || give_up again "pull"; done
  unpack "$tag" || give_up final "unpack"
  images="$(new_images)" || give_up final "invalid Compose files or deploy/.env"
  db_ready || db=$?
  if [ "$db" = 0 ]; then same_postgres_major "$images" || give_up final "Postgres major upgrade"; fi
  for img in $images; do
    docker image inspect "$img" >/dev/null 2>&1 || pull_ref "$img" || give_up again "pull"
  done
  if [ "${DEPLOY_SKIP_BACKUP:-}" = 1 ]; then
    log "DEPLOY_SKIP_BACKUP=1: no backup before this deploy"
  elif [ "$db" = 2 ]; then
    err "the database does not answer, so it cannot be backed up (by hand, DEPLOY_SKIP_BACKUP=1 goes on without)"
    give_up again "backup"
  elif [ "$db" = 0 ]; then
    "$DEPLOY/scripts/backup.sh" predeploy || give_up again "backup"
  fi

  # Deploying what already runs must not overwrite :previous with the same images.
  if [ "$(image_id "$REGISTRY/$REPO-api:$tag"),$(image_id "$REGISTRY/$REPO-scraper:$tag")" != "$(image_ids latest)" ]; then save_previous files; fi
  S_tag="$tag"
  record deploying
  log "switching to $REGISTRY/$REPO-*:$tag"
  note_postgres "$images"
  swap_files || err "could not replace every file"
  set_latest "$REGISTRY/$REPO-" "$tag"
  if switch_and_wait; then
    S_tries=0
    record ok
    make_pack
    clean_images
    clean_postgres
  else
    record failed "not healthy"
    make_pack
    clean_images
    exit 1
  fi
}

lock() {
  mkdir -p "$STATE_DIR"
  if ! wait_lock deploy "${DEPLOY_LOCK_WAIT:-0}"; then
    if [ "$MODE" = auto ] && [ -z "${DEPLOY_LOCK_WAIT:-}" ]; then log "another deploy is running"; exit 0; fi
    err "another deploy is running"; exit 75
  fi
  trap on_exit EXIT
  load_status
}

lock_nightly() { # the scraper run must not lose its database to a Compose change, nor start during one
  acquire_lock nightly && return 0
  err "the nightly run is active. Wait for it, or stop it: sudo systemctl stop cardmaxxing-nightly"
  exit 75
}

case "${1:-}" in
  auto)
    MODE=auto
    need_repo
    lock
    read_newest || exit 1
    # The timer runs this every 5 minutes: silent there when there is nothing to do. Every change of
    # state has already logged its own line, and `make status` shows the current one.
    say() { if [ -t 1 ]; then log "$*"; fi; }
    target=""
    if [ "$NEW_RUN" -lt "$S_auto_run" ]; then
      # Someone re-ran an old CD run, which published its commit as deploy:latest again.
      say "$NEW_TAG (CD run $NEW_RUN) is older than $S_auto_tag (run $S_auto_run): not deployed; to go back to it: deploy/scripts/deploy.sh pull $NEW_TAG"
    elif [ "$NEW_TAG" = "$S_auto_tag" ] || [ "$NEW_TAG" = "$S_tag" ]; then
      # A commit is tried once: `rollback`, `pull <older>` and a failure stay in force until a
      # newer one is published.
      say "$NEW_TAG was already deployed or tried; to force: deploy/scripts/deploy.sh pull $NEW_TAG"
      if [ "$NEW_RUN" != "$S_auto_run" ] || [ "$NEW_TAG" != "$S_auto_tag" ]; then
        note_newest
        if [ -f "$STATUS" ]; then save_status; fi
      fi
    else
      target="$NEW_TAG"
    fi
    if [ -n "$target" ]; then
      S_tries=0 S_why=""
    else # finish what was interrupted or is to be tried again
      case "$S_result:$S_tag" in pending:sha-* | deploying:sha-*) target="$S_tag" ;; esac
    fi
    if [ -z "$target" ]; then
      # Asked before the lock: a tick with nothing to do must not hold it as the nightly run starts.
      if pack_due && acquire_lock nightly; then make_pack; fi
      exit 0
    fi
    if ! acquire_lock nightly; then log "$target is waiting for the nightly run to finish"; exit 0; fi
    if [ "$target" = "$NEW_TAG" ]; then note_newest; fi
    deploy_tag "$target"
    ;;
  pull)
    need_repo
    tag="${2:-}"
    [[ "$tag" =~ ^sha-[0-9a-f]{7,40}$ ]] || { err "give a tag like sha-abc1234"; exit 2; }
    lock
    lock_nightly
    S_tries=0
    if read_newest; then note_newest; else err "cannot see the newest commit; the timer may replace $tag with it"; fi
    deploy_tag "$tag"
    ;;
  local)
    # The images were just rebuilt as :latest, so :previous must be saved before
    # building: `make up` does save-previous, build, then this.
    refuse_published_password
    lock
    lock_nightly
    S_tag=local
    record deploying
    if switch_and_wait; then record ok; make_pack; else record failed "not healthy"; make_pack; exit 1; fi
    clean_superseded
    ;;
  save-previous)
    load_status
    # Files in a source checkout are the user's: `make up` never rolls them back.
    save_previous
    ;;
  rollback)
    lock
    lock_nightly
    for c in $COMPONENTS; do docker image inspect "cardmaxxing-$c:previous" >/dev/null 2>&1 || { err "no cardmaxxing-$c:previous image"; exit 1; }; done
    if [ -f "$FILES_PREV" ]; then
      same_postgres_major "$(tar -xOzf "$FILES_PREV" deploy/docker-compose.yml | sed -n 's/^ *image: //p')" || exit 1
    fi
    set_latest cardmaxxing- previous
    restore_files
    log "rolled images back to :previous"
    if ! up; then record failed "rollback by hand not healthy"; err "not healthy; check 'docker compose logs api'"; exit 1; fi
    S_healthy="$(image_ids latest)"
    record rolled_back_by_hand
    make_pack
    log "rollback OK"
    compose ps
    ;;
  *) sed -n '2,32p' "$0" >&2; exit 2 ;;
esac
