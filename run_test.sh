#!/usr/bin/env bash
# Shell checks for run.sh's flags. Run from mobile/app: tool/mutation/run_test.sh
# Makes one real --sample 1 mutation run (about half a minute).
set -uo pipefail

run="tool/mutation/run.sh"
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
fails=0
check() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; fails=$((fails + 1)); fi; }

# Unknown flag.
"$run" path lib/navigation --bogus >/dev/null 2>&1; rc=$?
check "unknown flag exits 64" '((rc == 64))'
"$run" path lib/navigation --timeout >/dev/null 2>&1; rc=$?
check "flag without a value exits 64" '((rc == 64))'

# Defaults: import tracing picks the tests, no history row on --dry-run.
out=$("$run" path lib/navigation -- --dry-run 2>&1)
check "defaults trace imports" 'grep -q "lib/navigation (nested) -> [1-9][0-9]* test file(s)$" <<<"$out"'

# --tests bypasses related_tests and logs its count.
out=$("$run" path lib/navigation --tests 'test/a_test.dart;test/b_test.dart' -- --dry-run 2>&1)
check "--tests count logged" 'grep -q "lib/navigation (nested) -> 2 test file(s) (--tests)$" <<<"$out"'

# A single file: mutated alone, logged as a file run.
out=$("$run" path lib/navigation/compass_math.dart --tests 'test/navigation/compass_math_test.dart' -- --dry-run 2>&1)
check "a file target runs as a file" 'grep -q "^=== lib/navigation/compass_math.dart (file) -> 1 test file(s) (--tests)$" <<<"$out"'
check "dart_mutant gets the file as --path" 'grep -q "^+ dart_mutant --path lib/navigation/compass_math.dart " <<<"$out"'
"$run" path lib/navigation/nope.dart >/dev/null 2>&1; rc=$?
check "a missing file exits 64" '((rc == 64))'

# A real one-mutant run into temp history and reports dirs.
"$run" path lib/navigation --no-recursive --history "$tmp/H.md" --reports-dir "$tmp/runs" \
  --timeout 60 --tests 'test/navigation/compass_math_test.dart' -- --sample 1 >"$tmp/log" 2>&1
check "--history writes to the given file" 'grep -q "| \`lib/navigation\` | no |" "$tmp/H.md"'
check "default history untouched" '! grep -q "$tmp" tool/mutation/HISTORY.md 2>/dev/null'
check "report lands at <reports-dir>/<ts>_<folder>.json" \
  'ls "$tmp/runs" | grep -qE "^[0-9]{8}T[0-9]{6}Z_lib_navigation\.json$"'
check "--timeout passed to dart_mutant" 'grep -q "^+ dart_mutant .* -t 60 " "$tmp/log"'

((fails == 0)) && echo "all passed" || { echo "$fails failed"; exit 1; }
