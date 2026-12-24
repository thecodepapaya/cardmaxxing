#!/usr/bin/env bash
# The only command GitHub's SSH key may run on the VM (DEPLOY_MODE=ssh, .github/README.md).
# In the deploy user's ~/.ssh/authorized_keys, on one line:
#
#   restrict,command="/opt/cardmaxxing/deploy/scripts/cd-ssh.sh" ssh-ed25519 AAAA... github-cd
#
# It accepts `deploy sha-<commit>` and nothing else, and deploys only from IMAGE_REPO in
# deploy/.env, so a leaked key can at most switch between commits CD already published.
# stdin: two lines, a GHCR user and a token. They are used for this pull only (a throwaway
# Docker config) and leave the VM's own `docker login` alone.
set -euo pipefail
export LOG_TAG=cd-ssh
. "$(dirname "$0")/lib.sh"

cmd="${SSH_ORIGINAL_COMMAND:-}"
if ! [[ "$cmd" =~ ^deploy\ (sha-[0-9a-f]{7,40})$ ]]; then
  err "refused: only 'deploy sha-<commit>' is allowed"
  exit 2
fi
tag="${BASH_REMATCH[1]}"
IFS= read -r user && IFS= read -r token || { err "expected a GHCR user and a token on stdin"; exit 2; }

PULL_DOCKER_CONFIG="$(mktemp -d)"
export PULL_DOCKER_CONFIG
trap 'rm -rf "$PULL_DOCKER_CONFIG"' EXIT
printf '%s\n' "$token" | docker --config "$PULL_DOCKER_CONFIG" login "${IMAGE_REGISTRY:-ghcr.io}" -u "$user" --password-stdin >/dev/null 2>&1 ||
  { err "GHCR login failed"; exit 1; }
unset token
"$DEPLOY/scripts/deploy.sh" pull "$tag" </dev/null
