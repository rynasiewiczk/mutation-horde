#!/usr/bin/env bash
# Fails when a contract-test run left anything behind (release spec 14): a changed or new file in the checkout
# (a fixture's lib/ or test/, a HISTORY.md, anything not ignored), an extra git worktree, or a dart_mutant shard
# folder (`<drive>:/mshards/*` on Windows, `*-mutation-shards` beside a temporary workspace elsewhere).
#
#   check-leftovers.sh        (from the repository root, after the tests)
set -u
status=0

changed="$(git status --porcelain --untracked-files=all)"
if [ -n "$changed" ]; then
  echo "Leftover changes in the checkout:"
  echo "$changed"
  status=1
fi

history="$(git ls-files --others --ignored --exclude-standard | grep -E '(^|/)HISTORY\.md$' || true)"
if [ -n "$history" ]; then
  echo "Leftover HISTORY.md files (ignored, still left behind):"
  echo "$history"
  status=1
fi

worktrees="$(git worktree list --porcelain | grep -c '^worktree ')"
if [ "$worktrees" -ne 1 ]; then
  echo "Leftover git worktrees:"
  git worktree list
  status=1
fi

if [ "${RUNNER_OS:-}" = Windows ] || [ -n "${WINDIR:-}" ]; then
  roots="$(for d in /?/mshards; do [ -d "$d" ] && echo "$d"; done)"
  shards="$(for r in $roots; do find "$r" -mindepth 1 -maxdepth 1; done)"
else
  shards="$(find "${RUNNER_TEMP:-/tmp}" "${TMPDIR:-/tmp}" -maxdepth 4 -type d -name '*-mutation-shards' 2>/dev/null | sort -u)"
fi
if [ -n "$shards" ]; then
  echo "Leftover dart_mutant shard folders:"
  echo "$shards"
  status=1
fi

[ $status -eq 0 ] && echo "No leftovers."
exit $status
