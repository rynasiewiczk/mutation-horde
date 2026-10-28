#!/usr/bin/env bash
# Spike: one dart_mutant run with the events shim, guarded like a `mutatesInPlace`
# adapter: snapshot the target folder before the run, report and restore any
# file that differs afterwards, then reconcile and verify.
#
#   tool/mutation/spikes/dart_mutant/run.sh lib/navigation/compass_math.dart [opts] [-- dart_mutant args]
#     --timeout SECS     per-mutant timeout (default 120)
#     --cancel-after N   kill the whole process tree once N mutants have started
#
# Run from mobile/app (or from the same layout inside an isolated copy).
set -euo pipefail
here="tool/mutation/spikes/dart_mutant"
file="$1"; shift
timeout=120 cancel_after=0 extra=()
while (($#)); do
  case "$1" in
    --timeout) timeout="$2"; shift ;;
    --cancel-after) cancel_after="$2"; shift ;;
    --) shift; extra=("$@"); break ;;
  esac
  shift
done
dir=$(dirname "$file")
out="$here/out"
mkdir -p "$here/bin" "$out"
dart compile exe "$here/events_shim.dart" -o "$here/bin/dart.exe" >/dev/null

# Snapshot: content copy plus hashes of every source file under the target folder.
snap="$out/snapshot"
rm -rf "$snap"; mkdir -p "$snap"
find "$dir" -name '*.dart' | while read -r f; do mkdir -p "$snap/$(dirname "$f")"; cp "$f" "$snap/$f"; done
find "$dir" -name '*.dart' -exec sha256sum {} + > "$out/snapshot.sha256"
changed_files() { sha256sum --quiet -c "$out/snapshot.sha256" 2>/dev/null | sed 's/: FAILED$//' || true; }

excludes=(--exclude '**/*.g.dart' --exclude '**/test/**' --exclude '**/*_test.dart' --exclude "$dir/*/**")
for sibling in "$dir"/*.dart; do [[ "$sibling" == "$file" ]] || excludes+=(--exclude "$sibling"); done
tests=$(dart run tool/related_tests.dart --list "$file" | tail -n +2 | sed 's/^ *//' | paste -sd';')
events="$PWD/$out/events.ndjson"
rm -f "$events" "$events.baseline.json" "$out"/*.json
started_at=$(date +%s)
PATH="$PWD/$here/bin:$PATH" DART_MUTANT_TESTS="$tests" MUTATION_EVENTS_FILE="$events" \
  dart_mutant --path "$dir" -j 1 -t "$timeout" "${excludes[@]}" -o "$out" --json "${extra[@]}" &
pid=$!
cancelled=0
if ((cancel_after)); then
  until [[ -f "$events" ]] && (($(grep -c '"mutantStarted"' "$events" || true) >= cancel_after)); do
    kill -0 "$pid" 2>/dev/null || break
    sleep 1
  done
  sleep 2  # let the mutant's test process get going
  winpid=$(cat "/proc/$pid/winpid" 2>/dev/null || echo "")
  echo "=== cancel: dirty before kill: $(changed_files | grep -c . || true)"
  echo "=== cancel: killing process tree of dart_mutant (winpid ${winpid:-?})"
  if [[ -n "$winpid" ]]; then taskkill //T //F //PID "$winpid" >/dev/null 2>&1 || true; else kill "$pid" 2>/dev/null || true; fi
  cancelled=1
fi
wait "$pid" || true
echo "=== run took $(($(date +%s) - started_at)) s"

# Guard: restore only the files that differ from the snapshot, then check again.
dirty=$(changed_files)
echo "=== dirty after run: $(grep -c . <<<"$dirty" || true) ${dirty//$'\n'/ }"
for f in $dirty; do cp "$snap/$f" "$f"; done
echo "=== dirty after restore: $(changed_files | grep -c . || true)"

if ((cancelled)); then
  echo "=== events at cancel:"; cut -c1-160 "$events"
  exit 0
fi
report=$(ls "$out"/*.json | grep -v reconciled | head -1)
dart run "$here/reconcile.dart" "$events" "$report" "$out/reconciled.json"
dart run "$here/verify.dart" "$events" "$out/reconciled.json"
