#!/usr/bin/env bash
# Mutation-test lib/ code with dart_mutant (see tool/mutation/README.md).
#
#   tool/mutation/run.sh changed                    # dirs of files changed vs HEAD (+ untracked)
#   tool/mutation/run.sh changed --staged           # dirs of staged files only
#   tool/mutation/run.sh path lib/comparison        # a folder, nested folders included
#   tool/mutation/run.sh path lib --no-recursive    # a folder's own files only
#   tool/mutation/run.sh path lib/x -- --sample 20  # extra dart_mutant args after --
#
# Run from mobile/app. Each run is appended to tool/mutation/HISTORY.md.
set -euo pipefail

here="tool/mutation"
history="$here/HISTORY.md"
[[ -f pubspec.yaml && -f "$here/dart_shim.dart" ]] || { echo "Run from mobile/app." >&2; exit 64; }

usage() { sed -n '2,10p' "$0" >&2; exit 64; }

mode="${1:-}"; shift || true
staged=0 recursive=1 target="" extra=()
while (($#)); do
  case "$1" in
    --staged) staged=1 ;;
    --no-recursive) recursive=0 ;;
    --recursive) recursive=1 ;;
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
  local depth=(); (($2)) || depth=(-maxdepth 1)
  find "$1" "${depth[@]}" -name '*.dart' | grep -vE '\.(g|freezed|mocks)\.dart$' | sort
}

# Run dart_mutant on one folder; args: dir, recursive (1/0), lib files to pick tests for.
run_dir() {
  local dir="$1" rec="$2" files="$3"
  local excludes=("${default_excludes[@]}")
  ((rec)) || excludes+=("$dir/*/**")
  local exclude_args=()
  for e in "${excludes[@]}"; do exclude_args+=(--exclude "$e"); done

  # shellcheck disable=SC2086
  local tests
  tests=$(dart run tool/related_tests.dart --list $files | tail -n +2 | sed 's/^ *//' | paste -sd';')
  local n_tests; n_tests=$(tr ';' '\n' <<<"$tests" | grep -c . || true)
  printf '\n=== %s\n' "$dir ($( ((rec)) && echo nested || echo own files only)) -> $n_tests test file(s)"

  local log; log=$(mktemp)
  local rc=0
  PATH="$PWD/$here/bin:$PATH" DART_MUTANT_TESTS="$tests" \
    dart_mutant --path "$dir" -j 1 -t 120 "${exclude_args[@]}" \
      -o "mutation-reports/${dir//\//_}" --html "${extra[@]}" 2>&1 | tee "$log" || rc=1
  [[ " ${extra[*]:-} " == *" --dry-run "* ]] || record "$dir" "$rec" "$n_tests" "$log" "$rc"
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
  ((rc)) && outcome="failed: $(grep -aE '^Error:' "$log" | head -1 | cut -c8- || true)"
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
    [[ -n "$target" && -d "$target" ]] || { echo "path: need an existing folder." >&2; usage; }
    [[ "$target" == lib || "$target" == lib/* ]] || { echo "path: folder must be lib/ or under it." >&2; exit 64; }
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
