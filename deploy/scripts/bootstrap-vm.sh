#!/usr/bin/env bash
# One-time (idempotent) preparation of the Oracle Cloud VM for this stack.
# Run on the VM as the deploy user (needs sudo), from the deploy directory:
#   deploy/scripts/bootstrap-vm.sh
#
# The VM already runs Docker and Nginx Proxy Manager, so this does NOT install a web
# server or open ports. It:
#   1. checks Docker Engine and Compose (>= 2.20, for `include:` in compose.yaml) and
#      that the deploy user can use Docker;
#   2. adds a 2 GB swap file if the VM has no swap and less than 4 GB of RAM;
#   3. enables unattended security updates (apt: unattended-upgrades; dnf: dnf-automatic);
#   4. checks NPM_NETWORK from deploy/.env exists (`docker network ls`);
#   5. creates deploy/secrets, deploy/backups, deploy/state with tight modes;
#   6. installs and enables the systemd timers: nightly.sh, and with AUTO_DEPLOY=pull in
#      deploy/.env the one that deploys new images (deploy.sh auto, every 5 minutes).
# Run it again after a change to deploy/systemd/ or AUTO_DEPLOY.
# Firewall / Cloudflare-only ingress is a manual step: deploy/README.md "Origin lock-down".
set -euo pipefail
export LOG_TAG=bootstrap
. "$(dirname "$0")/lib.sh"
load_env
SUDO=sudo; [ "$(id -u)" -eq 0 ] && SUDO=

# 1. Docker
command -v docker >/dev/null || { err "Docker is not installed (https://docs.docker.com/engine/install/)"; exit 1; }
docker info >/dev/null 2>&1 || { err "$(id -un) cannot talk to Docker: sudo usermod -aG docker $(id -un), then log in again"; exit 1; }
v="$(docker compose version --short 2>/dev/null || echo 0)"
major="${v%%.*}"; rest="${v#*.}"; minor="${rest%%.*}"
if [ "${major:-0}" -lt 2 ] || { [ "$major" -eq 2 ] && [ "${minor:-0}" -lt 20 ]; }; then
  err "Docker Compose $v is too old; need >= 2.20 (install the docker-compose-plugin package)"; exit 1
fi
log "docker $(docker version -f '{{.Server.Version}}'), compose $v"

# 2. Swap
mem_kb="$(awk '/^MemTotal:/{print $2}' /proc/meminfo)"
if [ -z "$(swapon --show 2>/dev/null)" ] && [ "$mem_kb" -lt 4000000 ]; then
  log "no swap: creating /swapfile (2G)"
  $SUDO fallocate -l 2G /swapfile
  $SUDO chmod 600 /swapfile
  $SUDO mkswap /swapfile >/dev/null
  $SUDO swapon /swapfile
  grep -q '^/swapfile ' /etc/fstab || echo '/swapfile none swap sw 0 0' | $SUDO tee -a /etc/fstab >/dev/null
  echo 'vm.swappiness=10' | $SUDO tee /etc/sysctl.d/99-cardmaxxing-swap.conf >/dev/null
  $SUDO sysctl -q --system
else
  log "swap not needed ($((mem_kb / 1024)) MB RAM) or already present"
fi

# 3. Unattended security updates
if systemctl is-active --quiet unattended-upgrades 2>/dev/null; then
  log "unattended-upgrades already on; left as it is"
elif command -v apt-get >/dev/null; then
  $SUDO apt-get install -y -qq unattended-upgrades >/dev/null
  printf 'APT::Periodic::Update-Package-Lists "1";\nAPT::Periodic::Unattended-Upgrade "1";\n' | $SUDO tee /etc/apt/apt.conf.d/20auto-upgrades >/dev/null
  log "unattended-upgrades enabled"
elif command -v dnf >/dev/null; then
  $SUDO dnf install -y -q dnf-automatic >/dev/null
  $SUDO sed -i 's/^upgrade_type.*/upgrade_type = security/; s/^apply_updates.*/apply_updates = yes/' /etc/dnf/automatic.conf
  $SUDO systemctl enable --now dnf-automatic.timer >/dev/null
  log "dnf-automatic (security) enabled"
fi

# 4. NPM network
if [ -n "${NPM_NETWORK:-}" ] && docker network inspect "$NPM_NETWORK" >/dev/null 2>&1; then
  log "NPM network $NPM_NETWORK found"
else
  err "NPM_NETWORK='${NPM_NETWORK:-}' not found. Set it in $ENV_FILE to the network Nginx Proxy Manager is on:"
  docker network ls --format '  {{.Name}}' >&2
fi

# 5. Directories
for d in "$(deploy_path "${SECRETS_DIR:-./secrets}")" "$(deploy_path "${BACKUP_DIR:-./backups}")" "$DEPLOY/state"; do
  mkdir -p "$d"; chmod 700 "$d"
done
[ -f "$ENV_FILE" ] && chmod 600 "$ENV_FILE"
log "directories ready (0700)"

# 6. systemd timers
for u in cardmaxxing-nightly.service cardmaxxing-nightly.timer cardmaxxing-deploy.service cardmaxxing-deploy.timer; do
  sed -e "s#@DEPLOY_USER@#$(id -un)#g" -e "s#@DEPLOY_ROOT@#$ROOT#g" "$DEPLOY/systemd/$u" | $SUDO tee "/etc/systemd/system/$u" >/dev/null
done
$SUDO systemctl daemon-reload
$SUDO systemctl enable --now cardmaxxing-nightly.timer >/dev/null
log "timer installed: $(systemctl list-timers cardmaxxing-nightly.timer --no-legend 2>/dev/null | head -n1)"
if [ "${AUTO_DEPLOY:-}" = pull ]; then
  [ -n "${IMAGE_REPO:-}" ] || err "AUTO_DEPLOY=pull needs IMAGE_REPO=<owner>/<repo> in $ENV_FILE"
  $SUDO systemctl enable --now cardmaxxing-deploy.timer >/dev/null
  log "automatic deploys on: checks ghcr.io/${IMAGE_REPO:-?}-* every 5 minutes"
else
  $SUDO systemctl disable --now cardmaxxing-deploy.timer >/dev/null 2>&1 || true
  log "automatic deploys from this VM off (AUTO_DEPLOY is not pull)"
fi
log "next: make deploy (deploy/README.md, First deploy)"
