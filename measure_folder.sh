#!/usr/bin/env bash
# One measurement run for the mobile_mutationshards Phase 3 task "Equivalence
# and isolation check on real code, set default jobs": one lib/ folder at one
# shard count. Run from mobile/app:
#
#   tool/mutation/measure_folder.sh <folder> <jobs> [outdir]
#   e.g. tool/mutation/measure_folder.sh lib/tours 4
#
# Tests are the folder's own test/<name>/ tests (the convention the
# lib/navigation runs used), not the transitive import selection. Writes
# <outdir>/<name>_n<jobs>.{json,events,events.timings,out} and appends one
# line (wall time, real-tree hash before/after) to <outdir>/log.txt. No
# HISTORY.md row. To stop a run, press Ctrl-C in its terminal (the adapter's
# own cancel path); a hard taskkill of the adapter leaks dart_mutant children
# on Windows.
set -u
folder=${1:?folder, e.g. lib/tours}
jobs=${2:?jobs, e.g. 4}
out=${3:-mutation-reports/measure}
name=$(basename "$folder")
tests=$(find "test/$name" -name '*_test.dart' 2>/dev/null | sort | paste -sd';')
if [ -z "$tests" ]; then
  echo "no tests under test/$name; pass a folder that has its own tests" >&2
  exit 2
fi
mkdir -p "$out"
hash_tree() { find lib test -type f -print0 | sort -z | xargs -0 sha256sum | sha256sum | cut -c1-16; }
before=$(hash_tree)
t0=$(date +%s)
dart.bat run tool/mutation/adapters/dart_mutant/bin/adapter.dart \
  --lib lib --test-dir test --package photomatch_fieldtest \
  --exclude '**/*.g.dart' --exclude '**/*.freezed.dart' --exclude '**/*.mocks.dart' --exclude '**/generated/**' \
  --target "$folder" --tests "$tests" --timeout 160 --jobs "$jobs" \
  --events "$out/${name}_n$jobs.events" --report "$out/${name}_n$jobs.json" \
  > "$out/${name}_n$jobs.out" 2>&1
rc=$?
t1=$(date +%s)
after=$(hash_tree)
line="$(date -u +%FT%TZ) $folder n=$jobs rc=$rc wall=$((t1 - t0))s hash_before=$before hash_after=$after"
echo "$line" | tee -a "$out/log.txt"
[ "$before" = "$after" ] || echo "REAL TREE CHANGED during $folder n=$jobs" | tee -a "$out/log.txt"
