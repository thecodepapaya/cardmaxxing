#!/usr/bin/env bash
# Nightly pg_dump of the catalog database, uploaded to Oracle Cloud object storage, with retention.
# Needs on the host: docker compose, and the OCI CLI (`oci`) configured (~/.oci/config).
# Env (from deploy/.env): OCI_BUCKET, OCI_NAMESPACE, OCI_BACKUP_PREFIX, BACKUP_RETENTION_DAYS, OCI_CLI_PROFILE.
set -euo pipefail
cd "$(dirname "$0")/../.."
ENV_FILE="${ENV_FILE:-deploy/.env}"
set -a; . "$ENV_FILE"; set +a
: "${OCI_BUCKET:?}" "${OCI_NAMESPACE:?}"
PREFIX="${OCI_BACKUP_PREFIX:-pgdump/}"
KEEP_DAYS="${BACKUP_RETENTION_DAYS:-14}"
PROFILE="${OCI_CLI_PROFILE:-DEFAULT}"
# cron's PATH is minimal; the OCI installer puts the binary in ~/bin.
export PATH="$HOME/bin:/usr/local/bin:$PATH"
OCI="${OCI_BIN:-oci}"
command -v "$OCI" >/dev/null || { echo "oci CLI not found (set OCI_BIN in deploy/.env to its absolute path)" >&2; exit 1; }
DC=(docker compose -f deploy/docker-compose.yml --env-file "$ENV_FILE")
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
NAME="${PREFIX}catalog-${STAMP}.dump"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT

"${DC[@]}" exec -T db pg_dump -U "${POSTGRES_USER:-app}" -d "${POSTGRES_DB:-catalog}" -Fc --no-owner > "$TMP/dump"
[ -s "$TMP/dump" ] || { echo "empty dump" >&2; exit 1; }

"$OCI" --profile "$PROFILE" os object put -ns "$OCI_NAMESPACE" -bn "$OCI_BUCKET" --name "$NAME" --file "$TMP/dump" --force >/dev/null
echo "uploaded $NAME"

# Retention: delete dumps older than KEEP_DAYS (names embed the UTC date).
CUTOFF="$(date -u -d "-${KEEP_DAYS} days" +%Y%m%d 2>/dev/null || date -u -v-"${KEEP_DAYS}"d +%Y%m%d)"
"$OCI" --profile "$PROFILE" os object list -ns "$OCI_NAMESPACE" -bn "$OCI_BUCKET" --prefix "$PREFIX" --all \
  --query 'data[].name' --raw-output | tr -d '[]," ' | grep -E '\.dump$' | while read -r obj; do
  d="$(printf '%s' "$obj" | sed -n 's/.*catalog-\([0-9]\{8\}\)T.*/\1/p')"
  if [ -n "$d" ] && [ "$d" -lt "$CUTOFF" ]; then
    "$OCI" --profile "$PROFILE" os object delete -ns "$OCI_NAMESPACE" -bn "$OCI_BUCKET" --object-name "$obj" --force
    echo "deleted $obj"
  fi
done
