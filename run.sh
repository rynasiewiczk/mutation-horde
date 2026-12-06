#!/usr/bin/env bash
# Mutation-test lib/ code with dart_mutant (see tool/mutation/README.md).
#
#   tool/mutation/run.sh changed                    # lib/ files changed vs HEAD (+ untracked)
#   tool/mutation/run.sh changed --staged           # staged lib/ files only
#   tool/mutation/run.sh path lib/comparison        # a folder, nested folders included
#   tool/mutation/run.sh path lib --no-recursive    # a folder's own files only
#   tool/mutation/run.sh path lib/x/y.dart          # a single file
#   tool/mutation/run.sh path lib/x -- --sample 20  # extra dart_mutant args after --
#
#   --tests 'test/a_test.dart;test/b_test.dart'     # these tests instead of import tracing
#   --history FILE                                  # default mutation-reports/HISTORY.md
#   --reports-dir DIR                               # default mutation-reports/runs
#   --timeout SECS                                  # per mutant, default 120
#
# Run from mobile/app. Each run goes through the dart_mutant adapter
# (tool/mutation/adapters/dart_mutant), which appends to the history file and keeps the
# reconciled JSON report as <reports-dir>/<utc-timestamp>_<folder>.json.
set -euo pipefail

here="tool/mutation"
history="mutation-reports/HISTORY.md"
reports_dir="mutation-reports/runs"
timeout=120
tests_override="" has_tests=0
[[ -f pubspec.yaml && -d "$here/adapters/dart_mutant" ]] || { echo "Run from mobile/app." >&2; exit 64; }

usage() { sed -n '2,17p' "$0" >&2; exit 64; }

mode="${1:-}"; shift || true
staged=0 recursive=1 target="" extra=()
while (($#)); do
  case "$1" in
    --staged) staged=1 ;;
    --no-recursive) recursive=0 ;;
    --recursive) recursive=1 ;;
    --history | --reports-dir | --timeout | --tests)
      (($# >= 2)) || { echo "$1 needs a value." >&2; usage; }
      case "$1" in
        --history) history="$2" ;;
        --reports-dir) reports_dir="${2%/}" ;;
        --timeout) [[ "$2" =~ ^[0-9]+$ ]] || { echo "--timeout: need whole seconds." >&2; usage; }; timeout="$2" ;;
        --tests) tests_override="$2" has_tests=1 ;;
      esac
      shift ;;
    --) shift; extra=("$@"); break ;;
    -*) echo "Unknown arg: $1" >&2; usage ;;
    *) [[ -z "$target" ]] || usage; target="${1%/}" ;;
  esac
  shift
done

# Lib files the adapter would mutate under $1 (non-recursive when $2 is 0).
lib_files() {
  if [[ -f "$1" ]]; then echo "$1"; return; fi
  local depth=(); (($2)) || depth=(-maxdepth 1)
  find "$1" "${depth[@]}" -name '*.dart' | grep -vE '\.(g|freezed|mocks)\.dart$' | sort
}

scope_label() { if [[ -f "$1" ]]; then echo file; elif (($2)); then echo nested; else echo own files only; fi; }

# Run the dart_mutant adapter on one folder or file; args: path, recursive (1/0), lib files to pick tests for.
run_dir() {
  local dir="$1" rec="$2" files="$3" label="${4:-}"
  local tests source=""
  if ((has_tests)); then
    tests="$tests_override" source=" (--tests)"
  else
    # shellcheck disable=SC2086
    tests=$(dart run tool/related_tests.dart --list $files | tail -n +2 | sed 's/^ *//' | paste -sd';')
  fi
  local n_tests; n_tests=$(tr ';' '
' <<<"$tests" | grep -c . || true)
  local shown_dir="$dir" scope; scope="$(scope_label "$dir" "$rec")"
  if [[ "$label" == changed ]]; then shown_dir="changed files ($(grep -c . <<<"$files"))" scope="exact files"; fi
  printf '
=== %s
' "$shown_dir ($scope) -> $n_tests test file(s)$source"

  local started; started=$(date -u '+%Y%m%dT%H%M%SZ')
  local events; events=$(mktemp)
  # One mutantStarted event per mutant; report each as it starts.
  (
    shown=0
    while sleep 1; do
      n=$(grep -c '"mutantStarted"' "$events" || true)
      while ((n > shown)); do shown=$((shown + 1)); echo "mutant $shown running"; done
    done
  ) &
  local watcher=$!
  local recursive_arg=(); ((rec)) || recursive_arg=(--no-recursive)
  local rc=0
  dart run "$here/adapters/dart_mutant/bin/adapter.dart" \
    --lib lib --test-dir test --package photomatch_fieldtest \
    --exclude '**/*.g.dart' --exclude '**/*.freezed.dart' --exclude '**/*.mocks.dart' --exclude '**/generated/**' \
    --target "$dir" "${recursive_arg[@]}" --tests "$tests" --timeout "$timeout" \
    --events "$events" --report "$reports_dir/${started}_${label:-${dir//\//_}}.json" --history "$history" \
    -- "${extra[@]}" || rc=1
  kill "$watcher" 2>/dev/null || true
  rm -f "$events"
  return $rc
}

# Braced so bash parses the whole block up front: editing this file mid-run (an 11 minute
# mutation run is long enough) must not make it resume reading at a stale offset.
{
case "$mode" in
  changed)
    [[ -z "$target" && $recursive -eq 1 ]] || usage
    if ((staged)); then
      changed=$(git diff --cached --relative --name-only --diff-filter=d)
    else
      changed=$( { git diff HEAD --relative --name-only --diff-filter=d; git ls-files --others --exclude-standard; } | sort -u)
    fi
    changed=$(grep -E '^lib/.*\.dart$' <<<"$changed" | grep -vE '\.(g|freezed|mocks)\.dart$' || true)
    [[ -n "$changed" ]] || { echo "No changed lib/ Dart files: nothing to mutate."; exit 0; }
    ;;
  path)
    ((!staged)) || usage
    [[ -n "$target" && ( -d "$target" || -f "$target" ) ]] || { echo "path: need an existing folder or file." >&2; usage; }
    [[ "$target" == lib || "$target" == lib/* ]] || { echo "path: target must be lib/ or under it." >&2; exit 64; }
    [[ ! -f "$target" || "$target" == *.dart ]] || { echo "path: a file must be a .dart file." >&2; exit 64; }
    [[ -n "$(lib_files "$target" "$recursive")" ]] || { echo "No Dart files in $target."; exit 0; }
    ;;
  *) usage ;;
esac

status=0
if [[ "$mode" == path ]]; then
  run_dir "$target" "$recursive" "$(lib_files "$target" "$recursive")" || status=1
else
  # One run over exactly the changed files (comma-separated --target), tests traced from them.
  run_dir "$(paste -sd, <<<"$changed")" 0 "$changed" changed || status=1
fi
exit $status
}
