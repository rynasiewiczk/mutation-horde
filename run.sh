#!/usr/bin/env bash
# Mutation-test lib/ code with dart_mutant (see tool/mutation/README.md).
#
#   tool/mutation/run.sh changed                    # dirs of files changed vs HEAD (+ untracked)
#   tool/mutation/run.sh changed --staged           # dirs of staged files only
#   tool/mutation/run.sh path lib/comparison        # a folder, nested folders included
#   tool/mutation/run.sh path lib --no-recursive    # a folder's own files only
#   tool/mutation/run.sh path lib/x/y.dart          # a single file
#   tool/mutation/run.sh path lib/x -- --sample 20  # extra dart_mutant args after --
#
#   --tests 'test/a_test.dart;test/b_test.dart'     # these tests instead of import tracing
#   --history FILE                                  # default tool/mutation/HISTORY.md
#   --reports-dir DIR                               # default mutation-reports/runs
#   --timeout SECS                                  # per mutant, default 120
#
# Run from mobile/app. Each run is appended to the history file, and its JSON report is
# kept as <reports-dir>/<utc-timestamp>_<folder>.json.
set -euo pipefail

here="tool/mutation"
history="$here/HISTORY.md"
reports_dir="mutation-reports/runs"
timeout=120
tests_override="" has_tests=0
[[ -f pubspec.yaml && -f "$here/dart_shim.dart" ]] || { echo "Run from mobile/app." >&2; exit 64; }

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

# The dart_mutant defaults; passing any --exclude replaces them.
default_excludes=('**/*.g.dart' '**/*.freezed.dart' '**/*.mocks.dart' '**/generated/**' '**/test/**' '**/*_test.dart')

# Lib files dart_mutant would mutate under $1 (non-recursive when $2 is 0).
lib_files() {
  if [[ -f "$1" ]]; then echo "$1"; return; fi
  local depth=(); (($2)) || depth=(-maxdepth 1)
  find "$1" "${depth[@]}" -name '*.dart' | grep -vE '\.(g|freezed|mocks)\.dart$' | sort
}

scope_label() { if [[ -f "$1" ]]; then echo file; elif (($2)); then echo nested; else echo own files only; fi; }

# Run dart_mutant on one folder or file; args: path, recursive (1/0), lib files to pick tests for.
run_dir() {
  local dir="$1" rec="$2" files="$3"
  local excludes=("${default_excludes[@]}")
  ((rec)) || [[ -f "$dir" ]] || excludes+=("$dir/*/**")
  # dart_mutant starts `dart test` in --path, which fails for a file: run on its folder, excluding the rest.
  local mutant_path="$dir"
  if [[ -f "$dir" ]]; then
    mutant_path=$(dirname "$dir")
    excludes+=("$mutant_path/*/**")
    local sibling
    for sibling in "$mutant_path"/*.dart; do [[ "$sibling" == "$dir" ]] || excludes+=("$sibling"); done
  fi
  local exclude_args=()
  for e in "${excludes[@]}"; do exclude_args+=(--exclude "$e"); done

  local tests source=""
  if ((has_tests)); then
    tests="$tests_override" source=" (--tests)"
  else
    # shellcheck disable=SC2086
    tests=$(dart run tool/related_tests.dart --list $files | tail -n +2 | sed 's/^ *//' | paste -sd';')
  fi
  local n_tests; n_tests=$(tr ';' '\n' <<<"$tests" | grep -c . || true)
  printf '\n=== %s\n' "$dir ($(scope_label "$dir" "$rec")) -> $n_tests test file(s)$source"

  local out="mutation-reports/${dir//\//_}"
  local cmd=(dart_mutant --path "$mutant_path" -j 1 -t "$timeout" "${exclude_args[@]}" -o "$out" --html --json "${extra[@]}")
  echo "+ ${cmd[*]}"
  local log; log=$(mktemp)
  local rc=0 started; started=$(date -u '+%Y%m%dT%H%M%SZ')
  # A stale report from an earlier run must not be stored as this one's.
  rm -f "$out"/*.json
  # The shim logs one line per `flutter test` (baseline first); report each mutant as it starts.
  local progress; progress=$(mktemp)
  (
    shown=0
    while sleep 1; do
      n=$(grep -c . "$progress" || true)
      total=$(grep -a 'mutations selected for testing' "$log" | sed 's/\x1b\[[0-9;]*m//g; s/.*count=\([0-9]*\).*/\1/' | tail -1)
      while ((n - 1 > shown)); do
        shown=$((shown + 1))
        echo "mutant $shown/${total:-?} running"
      done
    done
  ) &
  local watcher=$!
  PATH="$PWD/$here/bin:$PATH" DART_MUTANT_TESTS="$tests" DART_MUTANT_PROGRESS="$progress" "${cmd[@]}" 2>&1 | tee "$log" || rc=1
  kill "$watcher" 2>/dev/null || true
  rm -f "$progress"
  if [[ " ${extra[*]:-} " != *" --dry-run "* ]]; then
    record "$dir" "$rec" "$n_tests" "$log" "$rc"
    local report; report=$(find "$out" -maxdepth 1 -name '*.json' 2>/dev/null | head -1)
    if [[ -n "$report" ]]; then
      mkdir -p "$reports_dir"
      cp "$report" "$reports_dir/${started}_${dir//\//_}.json"
    fi
  fi
  rm -f "$log"
  return $rc
}

# Append one row to HISTORY.md from a dart_mutant log.
record() {
  local dir="$1" rec="$2" n_tests="$3" log="$4" rc="$5"
  count() { grep -aoE "$1:[[:space:]]+[0-9]+" "$log" | tail -1 | grep -oE '[0-9]+$' || echo 0; }
  local killed survived timeout errors total
  killed=$(count Killed); survived=$(count Survived); timeout=$(count Timeout)
  errors=$(count Errors); total=$(count 'Total Mutants')
  local score="-"
  local scored=$((killed + survived + timeout))
  ((scored)) && score="$(( (killed + timeout) * 100 / scored ))%"
  local outcome="ok"
  # dart_mutant also exits non-zero for survivors/threshold; that is a result, not a failed run.
  ((rc && ! scored)) && outcome="failed:$(grep -aE '^Error:' "$log" | head -1 | cut -c8- || true)"
  local commit; commit=$(git rev-parse --short HEAD)
  git diff --quiet HEAD -- "$dir" || commit+="+dirty"
  local extras="${extra[*]:-}"

  [[ -f "$history" ]] || cat > "$history" <<'HDR'
# Mutation testing history

Appended by `tool/mutation/run.sh`, one row per folder run. Score = (killed + timeout) /
(killed + survived + timeout). Commit gets `+dirty` when the folder had uncommitted changes.

| Date (UTC) | Folder | Nested | Commit | Tests | Mutants | Killed | Survived | Timeout | Errors | Score | Extra args | Outcome |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
HDR
  printf '| %s | `%s` | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |\n' \
    "$(date -u '+%Y-%m-%d %H:%M')" "$dir" "$( ((rec)) && echo yes || echo no)" "$commit" \
    "$n_tests" "$total" "$killed" "$survived" "$timeout" "$errors" "$score" \
    "${extras:--}" "$outcome" >> "$history"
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
    [[ -n "$changed" ]] || { echo "No changed lib/ Dart files."; exit 0; }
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

shim="$here/bin/dart.exe"
if [[ ! -f "$shim" || "$here/dart_shim.dart" -nt "$shim" ]]; then
  mkdir -p "$here/bin"
  dart compile exe "$here/dart_shim.dart" -o "$shim"
fi

status=0
if [[ "$mode" == path ]]; then
  run_dir "$target" "$recursive" "$(lib_files "$target" "$recursive")" || status=1
else
  # dart_mutant ignores --glob, so scope to each changed file's own folder.
  for dir in $(xargs -n1 dirname <<<"$changed" | sort -u); do
    run_dir "$dir" 0 "$(grep -E "^$dir/[^/]+$" <<<"$changed")" || status=1
  done
fi
exit $status
}
