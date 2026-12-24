#!/usr/bin/env bash
# Prepare the VM for this stack. Safe to run again: after a change to deploy/systemd/,
# AUTO_DEPLOY or the OpenRouter key. Run on the VM as the deploy user (needs sudo), from the
# deploy directory:
#
#   deploy/scripts/bootstrap-vm.sh [--no-enable]
#
# The VM also hosts other services, so this changes nothing outside CardMaxxing: no packages,
# swap, sysctl, firewall, Docker or proxy settings. It:
#   1. checks Docker Engine and Compose (>= 2.20, for `include:` in compose.yaml), that the
#      user can use Docker, and that NPM_NETWORK from deploy/.env exists;
#   2. creates deploy/secrets, deploy/backups, deploy/state with tight modes;
#   3. installs the four cardmaxxing-* systemd units, writing only those that changed;
#   4. enables cardmaxxing-nightly.timer, once deploy/secrets/openrouter_api_key holds a real
#      key (sk-or-...), and with AUTO_DEPLOY=pull cardmaxxing-deploy.timer (new images every
#      5 minutes). --no-enable skips this step: timers stay as they are, on or off.
set -euo pipefail
export LOG_TAG=bootstrap
. "$(dirname "$0")/lib.sh"
load_env
SUDO=sudo; [ "$(id -u)" -eq 0 ] && SUDO=
ENABLE=1
case "${1:-}" in
  '') ;;
  --no-enable) ENABLE=0 ;;
  *) sed -n '2,19p' "$0" >&2; exit 2 ;;
esac

# 1. Docker and NPM's network
command -v docker >/dev/null || { err "Docker is not installed (https://docs.docker.com/engine/install/)"; exit 1; }
docker info >/dev/null 2>&1 || { err "$(id -un) cannot talk to Docker: sudo usermod -aG docker $(id -un), then log in again"; exit 1; }
v="$(docker compose version --short 2>/dev/null || echo 0)"
v="${v#v}"
major="${v%%.*}"; rest="${v#*.}"; minor="${rest%%.*}"
if [ "${major:-0}" -lt 2 ] || { [ "$major" -eq 2 ] && [ "${minor:-0}" -lt 20 ]; }; then
  err "Docker Compose $v is too old; need >= 2.20 (install the docker-compose-plugin package)"; exit 1
fi
log "docker $(docker version -f '{{.Server.Version}}'), compose $v"
if [ -n "${NPM_NETWORK:-}" ] && docker network inspect "$NPM_NETWORK" >/dev/null 2>&1; then
  log "NPM network $NPM_NETWORK found"
else
  err "NPM_NETWORK='${NPM_NETWORK:-}' not found. Set it in $ENV_FILE to the network Nginx Proxy Manager is on:"
  docker network ls --format '  {{.Name}}' >&2
fi

# 2. Directories
SECRETS="$(deploy_path "${SECRETS_DIR:-./secrets}")"
for d in "$SECRETS" "$(deploy_path "${BACKUP_DIR:-./backups}")" "$DEPLOY/state"; do
  mkdir -p "$d"; chmod 700 "$d"
done
if [ -f "$ENV_FILE" ]; then chmod 600 "$ENV_FILE"; fi
log "directories ready (0700)"

# 3. systemd units
changed=""
for u in cardmaxxing-nightly.service cardmaxxing-nightly.timer cardmaxxing-deploy.service cardmaxxing-deploy.timer; do
  text="$(sed -e "s#@DEPLOY_USER@#$(id -un)#g" -e "s#@DEPLOY_ROOT@#$ROOT#g" "$DEPLOY/systemd/$u")"
  if [ "$text" = "$(cat "/etc/systemd/system/$u" 2>/dev/null || true)" ]; then continue; fi
  printf '%s\n' "$text" | $SUDO tee "/etc/systemd/system/$u" >/dev/null
  changed="$changed $u"
done
if [ -n "$changed" ]; then
  $SUDO systemctl daemon-reload
  for t in cardmaxxing-nightly.timer cardmaxxing-deploy.timer; do # a running timer keeps its old schedule
    case "$changed" in *"$t"*) if systemctl is-active --quiet "$t"; then $SUDO systemctl restart "$t"; fi ;; esac
  done
fi
log "units installed; changed:${changed:- none}"

# 4. Timers
if [ "$ENABLE" = 0 ]; then
  log "--no-enable: timers left as they are"
else
  if grep -q '^sk-or-' "$SECRETS/openrouter_api_key" 2>/dev/null; then
    $SUDO systemctl enable --now cardmaxxing-nightly.timer >/dev/null
    log "nightly timer on"
  else
    log "nightly timer NOT enabled: $SECRETS/openrouter_api_key is missing or a placeholder. Put a real key there, then run this again"
  fi
  if [ "${AUTO_DEPLOY:-}" = pull ]; then
    [ -n "${IMAGE_REPO:-}" ] || err "AUTO_DEPLOY=pull needs IMAGE_REPO=<owner>/<repo> in $ENV_FILE"
    $SUDO systemctl enable --now cardmaxxing-deploy.timer >/dev/null
    log "automatic deploys on: checks ghcr.io/${IMAGE_REPO:-?}-* every 5 minutes, first in 5 minutes"
  else
    $SUDO systemctl disable --now cardmaxxing-deploy.timer >/dev/null 2>&1 || true
    log "automatic deploys off (AUTO_DEPLOY is not pull)"
  fi
fi
log "swap and OS security updates are yours to set up; this script leaves them alone"
