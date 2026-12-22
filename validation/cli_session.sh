#!/usr/bin/env bash
# CLI version of the dogfooding session cases, on one pinned project and one target file. Not a replacement for the
# IDE sessions (the plan counts those); it catches controller and adapter bugs before IDE time is spent.
#
#   validation/cli_session.sh --repo <dir> --workspace <name> --adapter pit|dotnet|dart|strykerjs --target <file> \
#       --ignore-line <N> [--ignore-filter <F>] [--ignore-delta <n>] [--cancel-after <s>] [--launcher <file>] [--config <file>]
#
# <dir>: pinned checkout, wizard already run (.mutation-controller.json), dependencies installed, clean in git.
# <target>: source file relative to the workspace root. <N>: a line of <target> that holds a mutant.
# <F>: the marker's filter (PIT mutator id, Stryker.NET mutator type; dart_mutant the diff, e.g. '>=→>'; StrykerJS none).
# <n>: the exact number of mutants the marker must ignore (Stryker.NET `once` covers a whole syntax construct).
# The adapter must match the workspace's ignoreMarkerDialect in the config (a mismatch exits 2), and what the
# workspace declares (fileTarget + listImports, changedLines) decides what is expected; see oracle.py plan.
# Cases: 1 full run, 2 unchanged rerun with --reuse, 3 rerun after an edit, 4 ignore marker, 5 graceful cancel,
# 6 diff run (--since HEAD). Not covered (IDE only): Rerun Failed, Audit Ignores, IDE restart. Not covered at all: a hard
# kill of the controller (no expected behaviour written down yet).
# Cancel is a SIGINT to the controller's JVM only (the CLI's shutdown hook cancels the run, kills the tool's tree and
# restores the files). Git Bash cannot deliver SIGINT to a native Windows process, so on Windows the case is skipped.
# The target must be clean in git at the start; it is restored with `git checkout -- <target>` at the end.
# Runs the project's tests and the mutation tool: run it yourself, never on work code.
# Exit 0 every case passed or was skipped, 1 a case failed, 2 setup error, 3 the workspace has uncommitted changes.
set -u

here="$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })"
mut="$(cd "$here/.." && { pwd -W 2>/dev/null || pwd; })"
launcher="${MUTATION_CONTROLLER:-$mut/cli/build/install/mutation-controller/bin/mutation-controller}"
py="${PYTHON:-python3}"
command -v "$py" >/dev/null 2>&1 || py=python
# MSYS_NO_PATHCONV: Git Bash would turn a "// comment" argument into a path
oracle() { MSYS_NO_PATHCONV=1 "$py" "$here/oracle.py" "$@"; }
repo="" workspace="" adapter="" target="" line="" filter="" delta="" config="" cancel_after=""

die() { echo "error: $*" >&2; exit 2; }
while [[ $# -gt 0 ]]; do
  case "$1" in
    --repo) repo="${2:?}"; shift 2 ;;
    --workspace) workspace="${2:?}"; shift 2 ;;
    --adapter) adapter="${2:?}"; shift 2 ;;
    --target) target="${2:?}"; shift 2 ;;
    --ignore-line) line="${2:?}"; shift 2 ;;
    --ignore-filter) filter="${2:?}"; shift 2 ;;
    --ignore-delta) delta="${2:?}"; shift 2 ;;
    --cancel-after) cancel_after="${2:?}"; shift 2 ;;
    --launcher) launcher="${2:?}"; shift 2 ;;
    --config) config="${2:?}"; shift 2 ;;
    *) die "unknown option $1" ;;
  esac
done
[[ -n "$repo" && -n "$workspace" && -n "$adapter" && -n "$target" && -n "$line" ]] \
  || die "usage: cli_session.sh --repo <dir> --workspace <name> --adapter pit|dotnet|dart|strykerjs --target <file> --ignore-line <N>"
config="${config:-$repo/.mutation-controller.json}"
[[ -f "$launcher" ]] || die "launcher not found: $launcher (./gradlew :cli:installDist at the repository root)"
[[ -f "$config" ]] || die "no $config (run the setup wizard first)"
[[ -f "$repo/$target" ]] || die "no such target: $target"
plan="$(oracle plan --config "$config" --workspace "$workspace" --adapter "$adapter" 2>&1)" || die "$plan"
dialect="$(sed -n 's/^dialect=//p' <<<"$plan")"
can_reuse="$(sed -n 's/^reuse=//p' <<<"$plan")"
since_warns="$(sed -n 's/^since_warns=//p' <<<"$plan")"
if [[ -n "$(git -C "$repo" status --porcelain -uall)" ]]; then
  echo "error: $repo has uncommitted changes; commit or restore them first" >&2
  exit 3
fi

out="$(mktemp -d)"
command -v cygpath >/dev/null 2>&1 && out="$(cygpath -m "$out")"  # the oracle is a native Python: it cannot read /tmp
pass=0 fail=0 skip=0
trap 'git -C "$repo" checkout -- "$target" >/dev/null 2>&1' EXIT

ok()   { echo "PASS  $1"; pass=$((pass + 1)); }
bad()  { echo "FAIL  $1 ($2)"; fail=$((fail + 1)); }
skip() { echo "SKIP  $1 ($2)"; skip=$((skip + 1)); }
run()  { # run <name> [extra args...]: writes $out/<name>.json and .log, sets rc
  local name="$1"; shift
  (cd "$repo" && "$launcher" run --workspace "$workspace" --target "$target" --report-out "$out/$name.json" "$@") >"$out/$name.log" 2>&1
  rc=$?
}
rc_ok() { oracle exit-ok --case "$1" --rc "$2" >/dev/null; }
field() { sed -n "s/^$2=//p" <<<"$1"; }
now() { date +%s; }

echo "repo $repo @ $(git -C "$repo" rev-parse --short HEAD), $adapter ($dialect), target $target, reports in $out"

# 1 full run
t0="$(now)"
run full
full_secs=$(( $(now) - t0 ))
if rc_ok full "$rc" && [[ -f "$out/full.json" ]]; then
  if ! counts="$(oracle counts --report "$out/full.json")"; then bad "1 full run" "unreadable report: $counts"
  elif [[ -n "$(field "$counts" unknown)" ]]; then bad "1 full run" "status outside the seven: $(field "$counts" unknown)"
  elif [[ "$(field "$counts" total)" == "0" ]]; then bad "1 full run" "no mutants"
  else ok "1 full run (exit $rc, $(field "$counts" total) mutants, $(field "$counts" ignored) ignored, ${full_secs}s)"; fi
else bad "1 full run" "exit $rc, see $out/full.log"; fi
[[ -f "$out/full.json" ]] || { echo "no report from case 1: the other cases need it"; echo "$pass passed, $fail failed, $skip skipped. Logs: $out"; exit 1; }
has_timeout="$("$py" -c "
import json,sys
r=json.load(open(sys.argv[1],encoding='utf-8'))
print(int(any(m.get('status')=='Timeout' for f in r['files'].values() for m in f.get('mutants',[]))))" "$out/full.json")"

# 2 unchanged rerun with reuse: same result, every file reused (a Timeout is re-tested by design)
if [[ "$can_reuse" != "1" ]]; then skip "2 unchanged rerun" "the workspace declares no fileTarget + listImports"
else
  run reuse --reuse
  if ! rc_ok reuse "$rc" || [[ ! -f "$out/reuse.json" ]]; then bad "2 unchanged rerun" "exit $rc, see $out/reuse.log"
  else
    notall=(); [[ "$has_timeout" == "1" ]] && notall=(--not-all)
    if ! msg="$(oracle compare --standalone "$out/full.json" --plugin "$out/reuse.json")"; then bad "2 unchanged rerun" "$(tr '\n' ' ' <<<"$msg")"
    elif ! msg="$(oracle reuse-check --log "$out/reuse.log" "${notall[@]}")"; then bad "2 unchanged rerun" "$(tr '\n' ' ' <<<"$msg") see $out/reuse.log"
    else ok "2 unchanged rerun (--reuse): same statuses; $(grep -m1 'Reused [0-9]* of' "$out/reuse.log")${notall[*]:+ (a file holding a Timeout is re-tested by design, so not every file is required reused)}"; fi
  fi
fi

# 3 rerun after an edit (a comment above the first line: changes the file, not the mutants): the file is tested again
oracle insert-marker --file "$repo/$target" --line 1 --comment "// dogfooding edit" || die "cannot edit $target"
run edit --reuse
if ! rc_ok edit "$rc" || [[ ! -f "$out/edit.json" ]]; then bad "3 rerun after an edit" "exit $rc, see $out/edit.log"
elif ! ecounts="$(oracle counts --report "$out/edit.json")"; then bad "3 rerun after an edit" "unreadable report: $ecounts"
elif [[ "$(field "$ecounts" total)" != "$(field "$counts" total)" ]]; then bad "3 rerun after an edit" "mutant count changed"
elif [[ "$can_reuse" == "1" ]] && oracle reuse-check --log "$out/edit.log" >/dev/null; then bad "3 rerun after an edit" "the edited file was reused"
else ok "3 rerun after an edit: same mutant count; $(grep -m1 'Reused [0-9]* of' "$out/edit.log" || echo 'no reuse line')"; fi
git -C "$repo" checkout -- "$target"

# 4 ignore marker above <line>: exact Ignored delta, total unchanged, reason names the marker
comment="$(oracle marker --dialect "$dialect" ${filter:+--filter "$filter"} --reason dogfooding)"
oracle insert-marker --file "$repo/$target" --line "$line" --comment "$comment" || die "cannot insert the marker at line $line of $target"
run ignore
if ! rc_ok ignore "$rc" || [[ ! -f "$out/ignore.json" ]]; then bad "4 ignore marker" "exit $rc, see $out/ignore.log"
elif msg="$(oracle ignore-check --before "$out/full.json" --after "$out/ignore.json" --file "$target" --line "$line" ${delta:+--expected-delta "$delta"})"; then
  ok "4 ignore marker: $comment"
else bad "4 ignore marker" "$(tr '\n' ' ' <<<"$msg")"; fi
git -C "$repo" checkout -- "$target"

# 5 graceful cancel: SIGINT to the controller's JVM; exit 130, every process seen during the run gone, workspace clean
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) skip "5 cancel" "Git Bash cannot deliver SIGINT to a native Windows process (probed 2026-12-13); cover cancel on Linux or macOS, or in the IDE" ;;
  *)
    delay="${cancel_after:-$(( full_secs / 2 < 5 ? 5 : full_secs / 2 ))}"
    reports_dir="$("$py" -c "
import json,sys
c=json.load(open(sys.argv[1],encoding='utf-8'))
w=next(w for w in c['workspaces'] if w['name']==sys.argv[2])
print(w.get('storage',{}).get('reports',''))" "$config" "$workspace")"
    stored() { [[ -n "$reports_dir" ]] && find "$repo/$reports_dir" -type f 2>/dev/null | wc -l; }
    leftover_list() { find "$repo" \( -name node_modules -prune \) -o \( -name .stryker-tmp -o -name StrykerOutput \) -print 2>/dev/null | sort; }
    before_reports="$(stored)"; before_left="$(leftover_list)"
    # (pid, start time) of a process: the start time tells a reused pid from the original
    pstart() { ps -o lstart= -p "$1" 2>/dev/null | tr -s ' '; }
    # job control gives the background run its own process group and leaves SIGINT enabled: a bash script otherwise starts
    # background commands with SIGINT ignored, the JVM inherits that and never runs its shutdown hook
    set -m
    (cd "$repo" && exec "$launcher" run --workspace "$workspace" --target "$target" --report-out "$out/cancel.json") >"$out/cancel.log" 2>&1 &
    pid=$!
    set +m
    seen="$out/cancel.pids"; : >"$seen"
    snapshot() { # union of (pid, start time) for the JVM and all its descendants
      local stack="$pid" p st
      while [[ -n "$stack" ]]; do
        set -- $stack; p="$1"; shift; stack="$*"
        stack="$stack $(pgrep -P "$p" 2>/dev/null | tr '\n' ' ')"
        st="$(pstart "$p")"; [[ -n "$st" ]] && printf '%s\t%s\n' "$p" "$st" >>"$seen"
      done
    }
    alive_seen() { local p st; while IFS=$'\t' read -r p st; do [[ -n "$st" && "$(pstart "$p")" == "$st" ]] && echo "$p"; done < <(sort -u "$seen"); }
    i=0; while (( i < delay )) && kill -0 "$pid" 2>/dev/null; do snapshot; sleep 1; i=$((i + 1)); done
    if ! kill -0 "$pid" 2>/dev/null; then bad "5 cancel" "the run had already finished after ${i}s; pass a smaller --cancel-after"
    elif [[ -r "/proc/$pid/status" ]] && (( 0x$(sed -n 's/^SigIgn:[[:space:]]*//p' "/proc/$pid/status") & 2 )); then
      snapshot; kill -KILL $(alive_seen) 2>/dev/null
      bad "5 cancel" "the controller process ignores SIGINT (background start without job control); the case cannot run here"
    else
      snapshot; kill -INT "$pid"
      w=0; while kill -0 "$pid" 2>/dev/null && (( w < 25 )); do sleep 1; w=$((w + 1)); done
      if kill -0 "$pid" 2>/dev/null; then
        kill -KILL $(alive_seen) 2>/dev/null  # the whole tree seen, not the JVM alone: an orphaned tool would keep running
        bad "5 cancel" "the controller did not exit within 25s of SIGINT; its process tree was killed"
      else
        wait "$pid"; crc=$?
        alive="$(alive_seen | tr '\n' ' ')"
        dirty="$(git -C "$repo" status --porcelain -uall)"
        leftovers="$(comm -13 <(echo "$before_left") <(leftover_list) | head -3)"
        problems=""
        rc_ok cancel "$crc" || problems="$problems exit $crc (want 130);"
        [[ -z "$alive" ]] || problems="$problems processes still alive: $alive;"
        [[ -z "$dirty" ]] || problems="$problems workspace not clean: $(head -c 120 <<<"$dirty" | tr '\n' ' ');"
        [[ -z "$leftovers" ]] || problems="$problems new leftovers: $(tr '\n' ' ' <<<"$leftovers");"
        [[ ! -f "$out/cancel.json" ]] || problems="$problems a report was written;"
        stored_note="nothing stored"
        if [[ -z "$reports_dir" ]]; then stored_note="stored files not checked: the workspace sets no storage.reports"
        elif [[ "$before_reports" != "$(stored)" ]]; then problems="$problems stored files $before_reports -> $(stored);"; fi
        if [[ -z "$problems" ]]; then ok "5 cancel after ${delay}s: exit 130, no process left, workspace clean, $stored_note"
        else bad "5 cancel" "$problems"; fi
      fi
    fi ;;
esac
git -C "$repo" checkout -- "$target" 2>/dev/null

# 6 diff run against HEAD with a one-line edit on a mutant-bearing line: only that line's mutants
oracle append-comment --file "$repo/$target" --line "$line" --comment "// dogfooding diff" || die "cannot edit line $line of $target"
run diff --since HEAD
if ! rc_ok diff "$rc"; then bad "6 diff run" "exit $rc, see $out/diff.log"
elif [[ "$rc" == "3" ]]; then bad "6 diff run" "no score: the changed line holds no mutant this adapter reports, pick another --ignore-line"
elif [[ ! -f "$out/diff.json" ]]; then bad "6 diff run" "no report, see $out/diff.log"
elif ! msg="$(oracle lines-check --report "$out/diff.json" --line "$line")"; then bad "6 diff run" "$(tr '\n' ' ' <<<"$msg")"
elif [[ "$since_warns" == "1" ]] && ! grep -q "does not declare changedLines" "$out/diff.log"; then bad "6 diff run" "no changedLines warning in $out/diff.log"
elif [[ "$since_warns" == "1" ]] && ! oracle lines-check --report "$out/full.json" --line "$line" --allow-empty >/dev/null \
     && ! grep -q "outside the changed lines were dropped" "$out/diff.log"; then bad "6 diff run" "no dropped-mutants line in $out/diff.log"
else ok "6 diff run (--since HEAD): exit $rc, every mutant on line $line"; fi
git -C "$repo" checkout -- "$target"

echo "---"
echo "$pass passed, $fail failed, $skip skipped. Logs: $out"
echo "Not covered here (IDE only): Rerun Failed, Audit Ignores, IDE restart."
((fail == 0))
