#!/usr/bin/env bash
# Generate an Ed25519 snapshot signing key pair and print env lines.
# SNAPSHOT_SIGNING_KEY = base64 of the 32-byte seed; SNAPSHOT_PUBLIC_KEY = base64 of the raw 32-byte public key.
# Usage: gen-signing-key.sh [key-id]   (default prod-YYYY-MM)
# Output goes to stdout only; redirect to a file with mode 600 yourself. Nothing is written to disk here.
set -euo pipefail
KEY_ID="${1:-prod-$(date +%Y-%m)}"
[[ "$KEY_ID" =~ ^[A-Za-z0-9._-]{1,64}$ ]] || { echo "invalid key id" >&2; exit 2; }
if command -v openssl >/dev/null && PEM="$(openssl genpkey -algorithm ED25519 2>/dev/null)"; then
  # PKCS#8 DER for Ed25519: 16-byte prefix then the 32-byte seed.
  SEED_B64="$(printf '%s\n' "$PEM" | openssl pkey -outform DER | tail -c 32 | base64 | tr -d '\n')"
  # SubjectPublicKeyInfo DER: 12-byte prefix then the 32-byte public key.
  PUB_B64="$(printf '%s\n' "$PEM" | openssl pkey -pubout -outform DER | tail -c 32 | base64 | tr -d '\n')"
  unset PEM
else
  # openssl without Ed25519 (e.g. macOS LibreSSL): use the scraper's own keygen via Docker.
  cd "$(dirname "$0")/../.."
  docker build -q -f deploy/scraper.Dockerfile -t cardmaxxing-scraper:latest . >/dev/null
  JSON="$(docker run --rm cardmaxxing-scraper:latest keygen --key-id "$KEY_ID")"
  SEED_B64="$(printf '%s' "$JSON" | python3 -c 'import json,sys;print(json.load(sys.stdin)["private_seed_base64"])')"
  PUB_B64="$(printf '%s' "$JSON" | python3 -c 'import json,sys;print(json.load(sys.stdin)["public_key_base64"])')"
fi
echo "SNAPSHOT_KEY_ID=$KEY_ID"
echo "SNAPSHOT_PUBLIC_KEY=$PUB_B64"
echo "SNAPSHOT_SIGNING_KEY=$SEED_B64"
echo "# Put SNAPSHOT_PUBLIC_KEY in the app build under label $KEY_ID. Keep SNAPSHOT_SIGNING_KEY secret and only on the scraper." >&2
