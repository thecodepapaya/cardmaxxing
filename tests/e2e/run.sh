#!/usr/bin/env bash
# Cross-component end-to-end test. See tests/e2e/e2e.py for what it does.
# Needs: docker (daemon running), go, uv. Starts and removes everything itself.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec uv run --no-project --python 3.15 --script "$here/e2e.py" "$@"
