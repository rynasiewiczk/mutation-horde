#!/usr/bin/env bash
# Spike: one dart_mutant run with the events shim, guarded like a `mutatesInPlace`
# adapter: snapshot the target folder before the run, report and restore any
# file that differs afterwards, then reconcile and verify.
#
#   tool/mutation/spikes/dart_mutant/run.sh lib/navigation/compass_math.dart [opts] [-- dart_mutant args]
#     --timeout SECS     per-mutant timeout (default 120)
#     --cancel-after N   kill the whole process tree once N mutants have started
#     --tests "a;b"      test files to run (default: related_tests.dart --list)
#     --edit-during N    once N mutants have started, append a line to the target
#                        file, as a user saving it mid-run would
#     --no-restore       skip the guard after a cancel, as if the IDE died with
#                        the run; restore.dart then plays "the next project open"
#
# Run from mobile/app (or from the same layout inside an isolated copy).
set -euo pipefail
here="tool/mutation/spikes/dart_mutant"
file="$1"; shift
timeout=120 cancel_after=0 tests="" edit_during=0 restore=1 extra=()
while (($#)); do
  case "$1" in
    --timeout) timeout="$2"; shift ;;
    --cancel-after) cancel_after="$2"; shift ;;
    --tests) tests="$2"; shift ;;
    --edit-during) edit_during="$2"; shift ;;
    --no-restore) restore=0 ;;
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
[[ -n "$tests" ]] || tests=$(dart run tool/related_tests.dart --list "$file" | tail -n +2 | sed 's/^ *//' | paste -sd';')
events="$PWD/$out/events.ndjson"
rm -f "$events" "$events.baseline.json" "$events.pids" "$out"/*.json
started_at=$(date +%s)
PATH="$PWD/$here/bin:$PATH" DART_MUTANT_TESTS="$tests" MUTATION_EVENTS_FILE="$events" \
  dart_mutant --path "$dir" -j 1 -t "$timeout" "${excludes[@]}" -o "$out" --json "${extra[@]}" &
pid=$!
started_count() { grep -c '"mutantStarted"' "$events" 2>/dev/null || true; }
if ((edit_during)); then
  (until (($(started_count) >= edit_during)); do kill -0 "$pid" 2>/dev/null || exit 0; sleep 1; done
   sleep 2; echo "// user edit saved during the run" >> "$file"; echo "=== user edit appended to $file") &
fi
cancelled=0
if ((cancel_after)); then
  until (($(started_count) >= cancel_after)); do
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

# Guard: restore only the files that differ from the journal, keeping a user
# edit as a backup, then check again.
echo "=== dirty after run: $(changed_files | grep -c . || true)"
if ((restore)); then
  dart run "$here/restore.dart" "$out" "$events"
  echo "=== dirty after restore: $(changed_files | grep -c . || true)"
fi

if ((cancelled)); then
  echo "=== events at cancel:"; cut -c1-160 "$events"
  exit 0
fi
report="$out/mutation-report.json"
dart run "$here/reconcile.dart" "$events" "$report" "$out/reconciled.json"
dart run "$here/verify.dart" "$events" "$out/reconciled.json" || true
echo "=== raw report:"; node "$here/validate.mjs" "$report" || true
echo "=== reconciled report:"; node "$here/validate.mjs" "$out/reconciled.json"
