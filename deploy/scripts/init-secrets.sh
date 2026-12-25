#!/usr/bin/env bash
# Create the production secret files in deploy/secrets (or SECRETS_DIR) and fill
# the non-secret companions in deploy/.env. Idempotent: an existing non-empty
# file is never overwritten (delete it first to rotate; see deploy/README.md).
#
#   postgres_password      random, 48 hex chars
#   app_token              random, 48 hex chars (also built into the app: ccAppToken)
#   review_password        $REVIEW_PASSWORD if set (16+ characters), else random, 32 hex
#                          chars (HTTP Basic, user REVIEW_USER, default "owner")
#   openrouter_api_key     from $OPENROUTER_API_KEY, or typed in (not echoed)
#   scrapingbee_api_key    optional, never created here: put the key there yourself. When the
#                          file exists its path goes into deploy/.env (SCRAPINGBEE_KEY_FILE)
#   snapshot_signing_key   Ed25519 seed from gen-signing-key.sh; its public half and
#                          key id go into deploy/.env (SNAPSHOT_PUBLIC_KEY, SNAPSHOT_KEY_ID)
#
# Directory 0700, files 0640 with the group SECRETS_GID (default: your primary group),
# which the containers get as a supplementary group so their non-root users can read them.
# Values are never printed, except the public key.
#
# Refuses to invent a replacement for a missing file when that would lock you out: a
# postgres_password while the database volume exists (Postgres keeps the old one), or a
# signing key while SNAPSHOT_PUBLIC_KEY is set (installed apps trust only the old one).
# Put the old file back, or give --force if you mean it.
#
# Usage: deploy/scripts/init-secrets.sh [--force] [KEY_ID]     (KEY_ID default prod-YYYY-MM)
set -euo pipefail
export LOG_TAG=init-secrets
. "$(dirname "$0")/lib.sh"

FORCE=0
if [ "${1:-}" = --force ]; then FORCE=1; shift; fi

[ -f "$ENV_FILE" ] || { cp "$DEPLOY/.env.example" "$ENV_FILE"; chmod 600 "$ENV_FILE"; log "created $ENV_FILE from .env.example"; }
load_env
DIR="$(deploy_path "${SECRETS_DIR:-./secrets}")"
GID="${SECRETS_GID_OVERRIDE:-$(id -g)}"
umask 027
mkdir -p "$DIR"; chmod 700 "$DIR"

set_env() { # set_env KEY VALUE: replace or append KEY=VALUE in deploy/.env
  local tmp="$ENV_FILE.tmp.$$"
  if grep -q "^$1=" "$ENV_FILE"; then
    awk -v k="$1" -v v="$2" 'BEGIN{FS=OFS="="} $1==k {print k "=" v; next} {print}' "$ENV_FILE" >"$tmp"
  else
    cat "$ENV_FILE" >"$tmp"; printf '%s=%s\n' "$1" "$2" >>"$tmp"
  fi
  chmod 600 "$tmp"; mv -f "$tmp" "$ENV_FILE"
}

put() { # put NAME VALUE
  local f="$DIR/$1"
  printf '%s\n' "$2" >"$f.tmp" && chmod 640 "$f.tmp" && chgrp "$GID" "$f.tmp" && mv -f "$f.tmp" "$f"
  log "wrote $f"
}

have() { [ -s "$DIR/$1" ]; }

PGVOLUME="${COMPOSE_PROJECT_NAME:-cardmaxxing}_pgdata"
if ! have postgres_password && [ "$FORCE" = 0 ] && docker volume inspect "$PGVOLUME" >/dev/null 2>&1; then
  err "$DIR/postgres_password is missing but the database volume $PGVOLUME exists and keeps its old password."
  err "Put the old file back, or run with --force and then set the new password in Postgres (deploy/README.md, Secret rotation)"
  exit 1
fi
have postgres_password || put postgres_password "$(openssl rand -hex 24)"
have app_token || put app_token "$(openssl rand -hex 24)"
if ! have review_password; then
  if [ -n "${REVIEW_PASSWORD:-}" ]; then
    [ "${#REVIEW_PASSWORD}" -ge 16 ] || { err "REVIEW_PASSWORD must be at least 16 characters"; exit 1; }
    put review_password "$REVIEW_PASSWORD"
  else
    put review_password "$(openssl rand -hex 16)"
    log "review page login: user ${REVIEW_USER:-owner}, password in $DIR/review_password"
  fi
fi

if ! have openrouter_api_key; then
  key="${OPENROUTER_API_KEY:-}"
  if [ -z "$key" ] && [ -t 0 ]; then
    printf 'OpenRouter API key (input hidden): ' >&2; read -rs key; echo >&2
  fi
  if [ -n "$key" ]; then put openrouter_api_key "$key"; else err "openrouter_api_key not created: set OPENROUTER_API_KEY or run interactively"; fi
  unset key
fi

if ! have snapshot_signing_key; then
  if [ "$FORCE" = 0 ] && [ -n "${SNAPSHOT_PUBLIC_KEY:-}" ]; then
    err "$DIR/snapshot_signing_key is missing but SNAPSHOT_PUBLIC_KEY is already set in $ENV_FILE."
    err "Put the old key back: apps built with that public key reject any other. New key on purpose: --force (deploy/README.md, Secret rotation)"
    exit 1
  fi
  KEY_ID="${1:-${SNAPSHOT_KEY_ID:-prod-$(date +%Y-%m)}}"
  out="$("$DEPLOY/scripts/gen-signing-key.sh" "$KEY_ID" 2>/dev/null)"
  put snapshot_signing_key "$(printf '%s\n' "$out" | sed -n 's/^SNAPSHOT_SIGNING_KEY=//p')"
  pub="$(printf '%s\n' "$out" | sed -n 's/^SNAPSHOT_PUBLIC_KEY=//p')"
  unset out
  set_env SNAPSHOT_KEY_ID "$KEY_ID"
  set_env SNAPSHOT_PUBLIC_KEY "$pub"
  log "signing key $KEY_ID created; public key (build it into the app as ccCatalogKeys='$KEY_ID=<key>'):"
  echo "$pub"
fi

if have scrapingbee_api_key; then
  set_env SCRAPINGBEE_KEY_FILE "$DIR/scrapingbee_api_key"
  log "ScrapingBee key found; the scraper uses it from its next run"
elif [ -n "${SCRAPINGBEE_KEY_FILE:-}" ]; then
  set_env SCRAPINGBEE_KEY_FILE ""
  log "no ScrapingBee key; the scraper runs without it"
fi

set_env SECRETS_GID "$GID"
chmod 640 "$DIR"/* 2>/dev/null || true
chgrp "$GID" "$DIR"/* 2>/dev/null || true
log "secrets in $DIR (dir 0700, files 0640 group $GID); SECRETS_GID=$GID set in $ENV_FILE"
missing=""
for n in postgres_password app_token review_password openrouter_api_key snapshot_signing_key; do have "$n" || missing="$missing $n"; done
if [ -n "$missing" ]; then err "still missing:$missing"; exit 1; fi
