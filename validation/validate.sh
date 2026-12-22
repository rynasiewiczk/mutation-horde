#!/usr/bin/env bash
# Runs the validation scenarios against real mutation tools, each in a scratch git copy of its fixture.
#
#   validation/validate.sh [--adapter <id>] [--scenario <id>] [--keep]
#                          [--fixtures <dir>] [--catalogue <file>] [--descriptors <dir>]
#                          [--record | --record-killed-by] [--adapters-src <dir>] [--launcher <file>] [--build] [--timeout <seconds>]
#
# Prints one line per scenario: PASS <id>, FAIL <id> <reason> or SKIP <id> <reason>.
# Exit 0: every enabled scenario passed. 1: a scenario failed (or parity failed). 2: setup or driver error.
# The launcher is $MUTATION_CONTROLLER, else cli/build/install/mutation-controller/bin/mutation-controller
# (build it with `./gradlew :cli:installDist` at the repository root).
set -u

here="$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })"
mut="$(cd "$here/.." && { pwd -W 2>/dev/null || pwd; })"

adapter_filter=""
scenario_filter=""
keep=0
build=0
record=0
record_kb=""
timeout_secs=3600
fixtures="$here"
catalogue="$here/catalogue.json"
descriptors="$mut/core/src/main/resources/adapters"
adapters_src="$mut/adapters"
launcher="${MUTATION_CONTROLLER:-$mut/cli/build/install/mutation-controller/bin/mutation-controller}"

die() { echo "error: $*" >&2; exit 2; }

while [ $# -gt 0 ]; do
  case "$1" in
    --adapter) adapter_filter="${2:?--adapter needs a value}"; shift 2 ;;
    --scenario) scenario_filter="${2:?--scenario needs a value}"; shift 2 ;;
    --keep) keep=1; shift ;;
    --build) build=1; shift ;;
    --record) record=1; shift ;;
    --record-killed-by) record=1; record_kb="--killed-by"; shift ;;
    --timeout) timeout_secs="${2:?--timeout needs seconds}"; shift 2 ;;
    --fixtures) fixtures="${2:?}"; shift 2 ;;
    --catalogue) catalogue="${2:?}"; shift 2 ;;
    --descriptors) descriptors="${2:?}"; shift 2 ;;
    --adapters-src) adapters_src="${2:?}"; shift 2 ;;
    --launcher) launcher="${2:?}"; shift 2 ;;
    *) die "unknown option: $1" ;;
  esac
done

py=python
command -v "$py" >/dev/null 2>&1 || py=python3
for tool in git "$py"; do
  command -v "$tool" >/dev/null 2>&1 || die "missing tool on PATH: $tool"
done
check() { "$py" "$here/check.py" "$@"; }

if [ ! -f "$launcher" ] && [ "$build" -eq 1 ]; then
  (cd "$mut" && ./gradlew -q :cli:installDist) || die "building the launcher failed"
fi
[ -f "$launcher" ] || die "mutation-controller launcher not found: $launcher (build it with ./gradlew :cli:installDist)"

# Parity first: a catalogue/fixture mismatch stops the run before any scenario starts.
parity_out="$(check parity --catalogue "$catalogue" --fixtures "$fixtures" --descriptors "$descriptors" 2>&1)"
parity_rc=$?
if [ "$parity_rc" -ne 0 ]; then
  echo "$parity_out" >&2
  echo "parity failed; no scenario was run" >&2
  exit "$parity_rc"
fi

work="$(mktemp -d)" || die "cannot create a scratch directory"
if [ "$keep" -eq 0 ]; then trap 'rm -rf "$work"' EXIT; else echo "scratch kept: $work" >&2; fi
winpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else echo "$1"; fi; }
work="$(winpath "$work")"

timeout_cmd=""
command -v timeout >/dev/null 2>&1 && timeout_cmd="timeout $timeout_secs"
overall=0
ran=0
scenario_no=0
checked_tools=" "

run_scenario() {
  local fixture="$1" id="$2" adapter="$3"
  # dart_mutant names its shard dir after the first 16 characters of the repo dir, so the name starts with a per-run tag:
  # a stale shard of an earlier, deleted scratch repo must never collide with this one.
  scenario_no=$((scenario_no + 1))
  local tag; tag="$(printf '%02d' "$scenario_no")$(basename "$work" | tr -cd 'A-Za-z0-9' | tail -c 4)"
  local scratch="$work/$tag-$(basename "$fixture")-$id" step_no=0 expected_dir="$fixture/expected/$adapter"
  mkdir -p "$scratch" || die "cannot create $scratch"

  eval "$(check vars "$fixture" "$id")" || die "cannot read scenario $id"

  check prepare "$fixture" "$id" "$scratch" --descriptors "$descriptors" --adapters-src "$adapters_src" || exit 2

  git -C "$scratch" init -q || die "git init failed in $scratch"
  git -C "$scratch" config user.email validation@example.invalid
  git -C "$scratch" config user.name validation
  mkdir -p "$scratch/.git/info"
  printf '.mutation/\n' >> "$scratch/.git/info/exclude"
  git -C "$scratch" add -A && git -C "$scratch" commit -q -m "fixture $id" || die "initial commit failed in $scratch"

  check setup "$adapter" "$scratch" --descriptors "$descriptors" || exit 2

  : > "$work/patched"
  local verdict="PASS" reason=""
  while IFS=$'\t' read -r kind a b c; do
    case "$kind" in
      patch)
        [ -f "$fixture/$a" ] || die "$id: patch $a not found"
        git -C "$scratch" apply --numstat "$fixture/$a" | cut -f3 >> "$work/patched"
        git -C "$scratch" apply "$fixture/$a" || die "$id: patch $a does not apply" ;;
      commit)
        git -C "$scratch" add -A && git -C "$scratch" commit -q -m "step" || die "$id: commit step failed"
        : > "$work/patched" ;;
      run)
        step_no=$((step_no + 1))
        local extra=()
        [ "$b" != "-" ] && eval "extra=($b)"
        local flags=("${FLAGS[@]}" "${extra[@]}")
        case " ${flags[*]} " in
          *" --since "*)
            local line
            while IFS= read -r -d '' line; do
              [ -z "$line" ] && continue
              grep -Fxq -- "${line:3}" "$work/patched" || die "$id: stray change before a Diff step: $line"
            done < <(git -C "$scratch" status --porcelain -uall -z) ;;
        esac
        local out="$work/$id.$step_no"
        rm -f "$out.report"
        (cd "$scratch" && $timeout_cmd "$BASH" "$launcher" run --workspace "$WORKSPACE" --target "$TARGET" \
            --report-out "$out.report" "${flags[@]}" </dev/null >"$out.stdout" 2>"$out.stderr")
        local rc=$?
        if [ "$a" = "-" ]; then
          if [ "$rc" -ne "${c:-0}" ] && [ "$verdict" = PASS ] && [ "$record" -eq 0 ]; then
            verdict="FAIL"; reason="run step $step_no exited $rc, expected ${c:-0}"
          fi
        else
          local oracle="$expected_dir/$a.json" report="-"
          if [ "$record" -eq 1 ]; then
            [ -f "$out.report" ] && report="$out.report"
            check record "$report" --exit "$rc" --stderr "$out.stderr" --stdout "$out.stdout" $record_kb --out "$oracle" || die "$id: recording failed"
            echo "RECORDED $id -> $oracle (exit $rc)" >&2
            continue
          fi
          [ -f "$oracle" ] || die "$id: no oracle $oracle"
          [ -f "$out.report" ] && report="$out.report"
          local result
          result="$(check compare "$report" "$oracle" --exit "$rc" --stderr "$out.stderr" --stdout "$out.stdout")"
          local crc=$?
          if [ "$crc" -eq 2 ]; then echo "$result" >&2; die "$id: $result"; fi
          if [ "$crc" -ne 0 ] && [ "$verdict" = PASS ]; then
            verdict="FAIL"; reason="$(echo "$result" | head -n 1)"
          fi
        fi ;;
    esac
  done < <(check steps "$fixture" "$id")

  if [ "$record" -eq 1 ]; then echo "RECORDED $id"; elif [ "$verdict" = PASS ]; then echo "PASS $id"; else echo "FAIL $id $reason"; overall=1; fi
}

for fixture in "$fixtures"/*/; do
  fixture="${fixture%/}"
  [ -f "$fixture/scenarios.json" ] || continue
  plan_out="$(check plan "$fixture" --catalogue "$catalogue" --descriptors "$descriptors" \
      ${scenario_filter:+--scenario "$scenario_filter"} 2>&1)"
  plan_rc=$?
  if [ "$plan_rc" -ne 0 ]; then
    if [ -n "$scenario_filter" ] && echo "$plan_out" | grep -q "unknown scenario"; then continue; fi
    echo "$plan_out" >&2; exit 2
  fi
  adapter="$(echo "$plan_out" | awk -F'\t' '$1=="ADAPTER"{print $2}')"
  if [ -n "$adapter_filter" ] && [ "$adapter" != "$adapter_filter" ]; then continue; fi
  case "$checked_tools" in
    *" $adapter "*) ;;
    *) check tools "$descriptors" "$adapter" || exit 2; checked_tools="$checked_tools$adapter " ;;
  esac
  while IFS=$'\t' read -r kind id reason; do
    case "$kind" in
      SKIP) echo "SKIP $id $reason"; ran=$((ran + 1)) ;;
      RUN) run_scenario "$fixture" "$id" "$adapter" </dev/null; ran=$((ran + 1)) ;;
    esac
  done <<< "$plan_out"
done

if [ -n "$scenario_filter" ] && [ "$ran" -eq 0 ]; then die "unknown scenario: $scenario_filter"; fi
exit "$overall"
