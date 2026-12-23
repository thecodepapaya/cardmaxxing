#!/usr/bin/env bash
# Host-cron entrypoint: scraper run, then database backup.
set -uo pipefail
cd "$(dirname "$0")/../.."
ENV_FILE="${ENV_FILE:-deploy/.env}"
set -a; . "$ENV_FILE"; set +a
if [ -z "${SNAPSHOT_SIGNING_KEY:-}" ]; then
  echo "SNAPSHOT_SIGNING_KEY is empty in $ENV_FILE; refusing to run the scraper (backup only)" >&2
  deploy/scripts/backup.sh; exit 1
fi
# No --build: run the cardcatalog-scraper:latest image the CD deploy pulled and retagged, not a rebuild of this checkout
# (compose builds only if that image is missing, i.e. before the first deploy).
docker compose -f deploy/docker-compose.yml --env-file "$ENV_FILE" --profile jobs run --rm scraper run
rc=$?
deploy/scripts/backup.sh || rc=1
exit $rc
