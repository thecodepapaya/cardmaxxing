#!/usr/bin/env bash
# One-screen health report of the production stack (`make status`). Exit 0 when
# everything is fine, 1 otherwise, so it can also be used from a timer or by hand.
#
#   containers   docker compose ps (db and api must be healthy)
#   catalog      the API's own GET /status (snapshot age, last pipeline run), via
#                `/app/server status` inside the api container
#   deploy       deploy/state/deploy.status written by deploy.sh
#   nightly      deploy/state/nightly.status written by nightly.sh
#   backups      newest dump in BACKUP_DIR and its age
set -uo pipefail
export LOG_TAG=status
. "$(dirname "$0")/lib.sh"
load_env
rc=0
now="$(date -u +%s)"

age_of() { # ISO UTC timestamp -> age in hours
  local t
  t="$(date -u -d "$1" +%s 2>/dev/null || date -u -j -f '%Y-%m-%dT%H:%M:%SZ' "$1" +%s 2>/dev/null || echo "")"
  [ -n "$t" ] && echo $(( (now - t) / 3600 )) || echo "?"
}

echo "== containers"
compose ps --format 'table {{.Service}}\t{{.Status}}\t{{.Image}}' || rc=1
for s in db api; do
  h="$(docker inspect -f '{{.State.Health.Status}}' "$(compose ps -q "$s" 2>/dev/null | head -n1)" 2>/dev/null || echo missing)"
  if [ "$h" != healthy ]; then echo "  $s: $h"; rc=1; fi
done

echo "== catalog (/status)"
if out="$(compose exec -T api /app/server status 2>&1)"; then
  echo "  $out"
else
  echo "  NOT OK: $out"; rc=1
fi

echo "== deploy"
DSTATUS="${STATE_DIR:-$DEPLOY/state}/deploy.status"
if [ -f "$DSTATUS" ]; then
  echo "  $(status_get "$DSTATUS" tag): $(status_get "$DSTATUS" result) at $(status_get "$DSTATUS" at)"
  why="$(status_get "$DSTATUS" why)"
  case "$(status_get "$DSTATUS" result)" in
    failed) echo "  that version is not in use (${why:-not healthy}): journalctl -u cardmaxxing-deploy"; rc=1 ;;
    pending) if [ -n "$why" ]; then echo "  not switched yet ($why); the timer tries again"; rc=1; fi ;;
  esac
  case "$(status_get "$DSTATUS" pack)" in failed*) echo "  its data pack could not be made after the switch; a nightly run since then has made one, or: make pack" ;; esac
else
  echo "  no published images deployed yet"
fi

echo "== nightly"
STATUS="${STATE_DIR:-$DEPLOY/state}/nightly.status"
if [ -f "$STATUS" ]; then
  sed 's/^/  /' "$STATUS"
  ls_="$(status_get "$STATUS" last_success)"
  if [ -z "$ls_" ]; then echo "  no successful run yet"; rc=1
  else a="$(age_of "$ls_")"; echo "  last success ${a}h ago"; [ "$a" != "?" ] && [ "$a" -gt 36 ] && { echo "  STALE (> 36h)"; rc=1; }; fi
else
  echo "  no nightly run recorded yet ($STATUS)"; rc=1
fi

echo "== backups"
DIR="$(deploy_path "${BACKUP_DIR:-./backups}")"
newest="$(list_dumps "$DIR" | tail -n 1)"
if [ -n "$newest" ]; then
  s="$(printf '%s' "$newest" | sed -E 's/catalog-([0-9]{4})([0-9]{2})([0-9]{2})T([0-9]{2})([0-9]{2})([0-9]{2})Z.dump/\1-\2-\3T\4:\5:\6Z/')"
  a="$(age_of "$s")"
  echo "  newest $newest (${a}h old), $(list_dumps "$DIR" | wc -l | tr -d ' ') kept in $DIR"
  [ "$a" != "?" ] && [ "$a" -gt 36 ] && { echo "  STALE (> 36h)"; rc=1; }
else
  echo "  no dumps in $DIR"; rc=1
fi

[ "$rc" -eq 0 ] && echo "== status: OK" || echo "== status: NOT OK"
exit "$rc"
