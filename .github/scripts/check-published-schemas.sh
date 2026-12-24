#!/usr/bin/env bash
# A published schema major never changes (release spec 19): fails when a file under schema/<name>/v<N>/ that exists
# at <base> is modified, renamed or deleted at HEAD. Adding a new file or a new major is allowed. Fails too when no
# tracked file matches the published layout, so a moved folder cannot turn the check into a no-op.
#
#   check-published-schemas.sh <base commit>
set -euo pipefail
base="$1"
published="$(git ls-files -- 'schema/*/v[0-9]*/**' 'schema/*/v[0-9]*.json')"
if [ -z "$published" ]; then
  echo "No published schema matches schema/<name>/v<N>.json or schema/<name>/v<N>/: the check would guard nothing."
  exit 1
fi
changed="$(git diff --name-only --diff-filter=MDR "$base" HEAD -- 'schema/*/v[0-9]*/**' 'schema/*/v[0-9]*.json' || true)"
if [ -n "$changed" ]; then
  echo "Published schema files changed; publish a new major instead (release spec 19):"
  echo "$changed"
  exit 1
fi
echo "No published schema changed."
