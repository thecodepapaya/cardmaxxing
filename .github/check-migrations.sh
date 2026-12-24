#!/usr/bin/env bash
# Migrations must be additive: a failed deploy puts the old images back, but not the schema.
# Fails on DROP or RENAME in a migration unless that file says, in a comment,
#   -- destructive-ok: <why the previous release still works after this>
# and then only warns. Files up to 0003 predate the rule.
# Usage: .github/check-migrations.sh [DIR]     (default db/migrations)
set -euo pipefail
dir="${1:-db/migrations}"
rc=0
for f in "$dir"/*.sql; do
  case "$(basename "$f")" in 0001_* | 0002_* | 0003_*) continue ;; esac
  hits="$(sed 's/--.*//' "$f" | grep -niwE 'DROP|RENAME' || true)"
  [ -n "$hits" ] || continue
  if grep -qE -- '--[[:space:]]*destructive-ok:[[:space:]]*[^[:space:]]' "$f"; then
    echo "::warning file=$f::DROP or RENAME, marked destructive-ok"
  else
    echo "::error file=$f::DROP or RENAME: the previous release must still work after it (a rollback keeps the new schema). If it does, add a comment '-- destructive-ok: <why>'"
    rc=1
  fi
  printf '%s\n' "$hits"
done
exit "$rc"
