#!/usr/bin/env bash
# Host-cron entrypoint: scraper run, then database backup.
set -uo pipefail
cd "$(dirname "$0")/../.."
ENV_FILE="${ENV_FILE:-deploy/.env}"
docker compose -f deploy/docker-compose.yml --env-file "$ENV_FILE" --profile jobs run --rm scraper run
rc=$?
deploy/scripts/backup.sh || rc=1
exit $rc
