#!/usr/bin/env bash
# Re-check gate for Stryker.NET baseline mode: does the installed global dotnet-stryker's `--with-baseline` give every
# mutant the status a fresh full run gives, with results actually carried? Needs git, the .NET SDK, a global
# `dotnet-stryker` and Python. Verdict rules: summarize.py verdict; the 5.0.0 run is frozen in evidence/5.0.0/.
USAGE="usage: PYTHON=python [EVIDENCE_DIR=dir] ./spike/run_spike.sh [SCRATCH_DIR]
  Evidence goes to spike/evidence/<dotnet-stryker version>/ (or EVIDENCE_DIR); an existing dir is never overwritten.
  It is written as <dir>.partial and renamed when the run completes.
  Exit 0 go, 1 no-go, 2 error (also on any setup failure); the verdict path is printed last."
#
# Every case starts from a fresh copy of fixture commit C0 (so the baseline key, the branch name `main`, is the same),
# seeded with the C0 baseline, then edits the tree, then runs Stryker twice on that same tree: once as a fresh full run
# (no baseline flags) and once with the baseline flags. summarize.py diffs the two per mutant.
set -u
case "${1:-}" in -h|--help) echo "$USAGE"; exit 0 ;; esac
HERE="$(cd "$(dirname "$0")" && pwd)"
SCRATCH="${1:-$(mktemp -d)}"
PY="${PYTHON:-python}"
SUM="$PY -I $HERE/summarize.py"
STRYKER_FLAGS=(-s Fixture.sln -r json --skip-version-check)
mkdir -p "$SCRATCH"
SCRATCH_WIN="$(cygpath -m "$SCRATCH" 2>/dev/null || echo "$SCRATCH")"
SCRATCH_BS="$(cygpath -w "$SCRATCH" 2>/dev/null || echo "$SCRATCH")"

# The version under test is the global tool's (Stryker.NET's own --version is the project version, and its report
# carries no tool version); a local tool manifest above the scratch dir could run another one, so that is an error.
dotnet tool list -g > "$SCRATCH/tools.txt" 2>&1
VERSION="$($SUM tool-version "$SCRATCH/tools.txt" "$SCRATCH")" || { echo "$USAGE" >&2; exit 2; }
FINAL="${EVIDENCE_DIR:-$HERE/evidence/$VERSION}"
if [ -e "$FINAL" ]; then
  echo "evidence dir $FINAL exists; it is never overwritten (set EVIDENCE_DIR to write elsewhere)" >&2
  exit 2
fi
EVID="$FINAL.partial"             # an aborted run leaves only this, which the next run replaces
rm -rf "${EVID:?}"
mkdir -p "$EVID" || exit 2
printf '%s\n' "$VERSION" > "$EVID/tool-version.txt"
: > "$SCRATCH/exit-codes.tsv"
record_code() { printf '%s\t%s\n' "$CASE/$1" "$2" >> "$SCRATCH/exit-codes.tsv"; }
keep_report() {                   # SRC DEST: copy a Stryker report into the evidence with the scratch root scrubbed
  cp "$1" "$2"
  $SUM scrub "$2" "$SCRATCH" "$SCRATCH_WIN" "$SCRATCH_BS"
}

# Paths in logs are replaced by <work>; backslashes become slashes.
scrub() {
  sed -e "s#${SCRATCH_BS//\\/\\\\}#<work>#g" -e 's#\\#/#g' -e "s#$SCRATCH_WIN#<work>#g" -e "s#$SCRATCH#<work>#g"
}
log_keep() {
  grep -E "INF|WRN|ERR|FTL|failed|Unfortunately|No branch|cannot be empty|Could not" \
    | grep -v -E "Building|Number of tests|Time Elapsed|Capture mutant|Initial test|Starting initial|Analyzing" | scrub
}

# --- C0: one repo, committed once ----------------------------------------------------------------------------
BASE="$SCRATCH/c0"
setup_failed() { echo "setup failed: $1" >&2; exit 2; }   # never 1: that would read as the expected no-go
rm -rf "${BASE:?}"
cp -r "$HERE/fixture" "$BASE" || setup_failed "copy fixture"
(
  cd "$BASE" && git init -q -b main && git config user.email spike@example.invalid && git config user.name spike \
    && git config core.autocrlf false \
    && printf 'bin/\nobj/\n' > .gitignore && git add -A && git commit -qm C0
) || setup_failed "commit C0"
C0=$(git -C "$BASE" rev-parse HEAD) || setup_failed "read C0"
EMPTYTREE=$(git -C "$BASE" hash-object -t tree -w --stdin </dev/null) || setup_failed "empty tree"
EMPTY=$(git -C "$BASE" commit-tree "$EMPTYTREE" -m "empty tree (synthetic)") || setup_failed "empty-tree commit"
echo "C0=$C0 EMPTY=$EMPTY" > "$EVID/commits.txt"

# --- helpers ---------------------------------------------------------------------------------------------------
# newcase NAME EXPECTATION: fresh copy of C0 in $SCRATCH/NAME/repo, evidence dir, expectation file (written before any run).
newcase() {
  CASE="$1"; W="$SCRATCH/$CASE"; R="$W/repo"; E="$EVID/$CASE"
  rm -rf "${W:?}"
  mkdir -p "$W" "$E"
  cp -r "$BASE" "$R" || setup_failed "copy C0 for $CASE"
  BL="$W/bl"                      # the stable output root: Stryker keeps its disk baseline under it
  mkdir -p "$BL"
  printf '%s\n' "$2" > "$E/expect.txt"
}
seed_c0_baseline() {
  [ -d "$SCRATCH/seed-store/baseline" ] || setup_failed "no seed baseline for $CASE"
  cp -r "$SCRATCH/seed-store/baseline" "$BL/baseline" || setup_failed "seed baseline for $CASE"
}
edited_tests() { printf '%s\n' "$@" > "$E/edited-tests.txt"; }   # test files the case edits (verdict test-edit rule)
fresh_full() {                    # fresh full run on the current tree, no baseline flags
  ( cd "$R" && dotnet stryker "${STRYKER_FLAGS[@]}" -O "$W/fresh" > "$W/fresh.log" 2>&1 ); record_code fresh-full $?
  if [ -f "$W/fresh/reports/mutation-report.json" ]; then
    keep_report "$W/fresh/reports/mutation-report.json" "$E/fresh-full.report.json"
    $SUM tsv "$E/fresh-full.report.json" > "$E/fresh-full.tsv"
  fi
}
baseline_run() {                  # NAME EXTRA-FLAGS...
  local name="$1"; shift
  ( cd "$R" && dotnet stryker "${STRYKER_FLAGS[@]}" -O "$BL" "$@" > "$W/$name.log" 2>&1 ); local code=$?
  record_code "$name" "$code"
  log_keep < "$W/$name.log" > "$E/$name.log"
  echo "exit code: $code" >> "$E/$name.log"
  if [ -f "$BL/reports/mutation-report.json" ]; then
    keep_report "$BL/reports/mutation-report.json" "$E/$name.report.json"
    $SUM tsv "$E/$name.report.json" > "$E/$name.tsv"
    if [ -f "$E/fresh-full.tsv" ]; then
      $SUM diff "$E/fresh-full.tsv" "$E/$name.tsv" > "$E/$name.diff-vs-fresh.txt"
    fi
    rm -rf "${BL:?}/reports"
  fi
  ( cd "$BL" && find . -type f ! -name .gitignore | sort ) > "$E/$name.baseline-tree.txt"
  local b
  for b in "$BL"/baseline/*/stryker-report.json; do
    [ -f "$b" ] && $SUM tsv "$b" > "$E/$name.baseline-after.$(basename "$(dirname "$b")").tsv"
  done
  return 0
}

# --- seed: the baseline a first run writes -------------------------------------------------------------------------
newcase seed-c0 "EXPECT: a first run needs a target that makes every mutant Pending, else the since filter marks them all Ignored. The synthetic empty-tree commit as target gives a full run and writes <output>/baseline/main/stryker-report.json (key = current branch, not --version)."
fresh_full
baseline_run first-run --with-baseline:"$EMPTY" --version v1
rm -rf "${SCRATCH:?}/seed-store"
mkdir -p "$SCRATCH/seed-store"
cp -r "$BL/baseline" "$SCRATCH/seed-store/baseline"

# --- naive first run: what the adapter would do today ----------------------------------------------------------------
newcase naive-first-run "EXPECT: with no baseline yet and a clean tree, target HEAD is not a branch/tag/40-char sha Stryker resolves (a local branch name containing HEAD would match), so the run fails. Target = the C0 sha completes but marks every mutant Ignored ('not changed compared to target commit') and saves those Ignored results as the baseline; the rerun then carries them."
fresh_full
baseline_run head-target --with-baseline:HEAD --version v1
baseline_run sha-target-no-baseline --with-baseline:"$C0" --version v1
baseline_run rerun-after-ignored --with-baseline:"$C0" --version v1

# --- flags with no master branch ---------------------------------------------------------------------------------------
newcase no-master-default-target "EXPECT: --with-baseline without a target uses 'master'; the repo has only 'main', so the run fails with 'No branch or tag or commit found with given target master'. Without --version it fails earlier: 'Project version cannot be empty when baseline is enabled' (5.0.0 requires --version)."
seed_c0_baseline
baseline_run no-version --with-baseline
baseline_run with-version --with-baseline --version v1

# --- no-change rerun ---------------------------------------------------------------------------------------------------
newcase rerun-no-change "EXPECT: baseline from C0, nothing changed, target = C0 sha: every mutant keeps its C0 status through the baseline (statusReason 'Result based on previous run'); same statuses as the fresh full run."
seed_c0_baseline
fresh_full
baseline_run baseline-run --with-baseline:"$C0" --version v1

# --- edit to a dependency of an unchanged file -------------------------------------------------------------------------
newcase dependency-edit "EXPECT: Limits.cs (a dependency of A.cs) changes Threshold 10 -> 5 and is committed; A.cs is unchanged. In a fresh run the A.cs boundary mutant 'x > Limits.Threshold' SURVIVES (IsBig(10) is true either way); the baseline run carries its C0 status Killed. A status difference here means no-go."
seed_c0_baseline
( cd "$R" && sed -i 's/=> 10;/=> 5;/' src/Lib/Limits.cs && git commit -qam "dependency edit" )
fresh_full
baseline_run baseline-run --with-baseline:"$C0" --version v1

# --- test-file edit ---------------------------------------------------------------------------------------------------
newcase test-edit "EXPECT: BTests gains an assertion that kills the B.cs mutant '(true?max :x)'. Stryker's since filter re-tests mutants covered by a changed test file, so the baseline run should agree with the fresh run."
seed_c0_baseline
( cd "$R" && sed -i 's#\[Fact\] public void Clamp_caps#[Fact] public void Clamp_below() => Assert.Equal(2, B.Clamp(2, 3));\n    [Fact] public void Clamp_caps#' tests/Lib.Tests/BTests.cs && git commit -qam "test edit" )
edited_tests tests/Lib.Tests/BTests.cs
fresh_full
baseline_run baseline-run --with-baseline:"$C0" --version v1

# --- test removed: the direction where a stale carry over-reports the score ----------------------------------------------
newcase test-weaken "EXPECT: ATests loses Doubles, the only test of A.Double. In a fresh run the 'x / 2' mutant becomes NoCoverage (it was Killed). A baseline run must re-test it; carrying its old Killed would over-report the score."
seed_c0_baseline
( cd "$R" && sed -i '/public void Doubles()/d' tests/Lib.Tests/ATests.cs && git commit -qam "test weaken" )
edited_tests tests/Lib.Tests/ATests.cs
fresh_full
baseline_run baseline-run --with-baseline:"$C0" --version v1

# --- uncommitted edits -------------------------------------------------------------------------------------------------
newcase uncommitted-source-edit "EXPECT: a new, untested method in B.cs is edited but not committed. Stryker diffs the target tree against the working directory, so B.cs counts as changed and is re-tested; A.cs mutants come from the baseline. Same statuses as fresh."
seed_c0_baseline
( cd "$R" && sed -i 's#public static int Add#public static int Sub(int a, int b) => a - b;\n    public static int Add#' src/Lib/B.cs )
fresh_full
baseline_run baseline-run --with-baseline:"$C0" --version v1

newcase source-edit-with-test-project "EXPECT: in solution mode without --test-project, GitDiffProvider falls back to the project path as the test path, so a source edit reads as 'Changed test file' and is not re-tested. With --test-project naming the test project, a committed B.cs edit is a source change: B.cs mutants are re-tested and agree with the fresh run; A.cs comes from the baseline. A failure to start, or B.cs mutants Ignored, means the flag is no workaround."
seed_c0_baseline
( cd "$R" && sed -i 's#a + b;#b + a;#' src/Lib/B.cs && git commit -qam "B edit" )
fresh_full
baseline_run baseline-run --with-baseline:"$C0" --version v1 --test-project tests/Lib.Tests/Lib.Tests.csproj

newcase uncommitted-dependency-edit "EXPECT: the dependency edit of the earlier case, left uncommitted. A.cs is unchanged, so its Killed boundary mutant is carried and differs from the fresh run."
seed_c0_baseline
( cd "$R" && sed -i 's/=> 10;/=> 5;/' src/Lib/Limits.cs )
fresh_full
baseline_run baseline-run --with-baseline:"$C0" --version v1

newcase baseline-written-from-dirty-tree "EXPECT: a baseline written from a dirty tree (Limits.cs edited, uncommitted) is saved as if it described the target commit. The edit is then reverted; the tree equals C0, so Stryker sees no change and carries the dirty-tree results into a clean tree. A difference means the baseline may only be written from a clean tree at the commit used as target."
seed_c0_baseline
( cd "$R" && sed -i 's/=> 10;/=> 5;/' src/Lib/Limits.cs )
baseline_run dirty-write --with-baseline:"$C0" --version v1
( cd "$R" && git checkout -q -- src/Lib/Limits.cs )
fresh_full
baseline_run clean-rerun --with-baseline:"$C0" --version v1

# --- target = the branch being worked on --------------------------------------------------------------------------------
newcase target-is-current-branch "EXPECT: --with-baseline:main while on main, after committing an edit to B.cs, diffs main's own tip against the working tree: the committed edit is invisible and B.cs mutants are carried from the baseline although B.cs changed."
seed_c0_baseline
( cd "$R" && sed -i 's#a + b;#b + a;#' src/Lib/B.cs && git commit -qam "B edit" )
fresh_full
baseline_run baseline-run --with-baseline:main --version v1

# --- carried non-reusable statuses -------------------------------------------------------------------------------------
newcase carried-timeout "EXPECT: the C0 baseline is hand-edited so one A.cs mutant is Timeout (as an earlier run on a busy machine could leave it). Stryker copies any status string, so the Timeout is carried and not re-tested; the fresh run says Killed."
seed_c0_baseline
$PY -I -c "
import json,sys
p=sys.argv[1]; r=json.load(open(p,encoding='utf-8'))
m=next(m for f,d in r['files'].items() if f.endswith('A.cs') for m in d['mutants'] if m['mutatorName']=='Arithmetic mutation')
m['status']='Timeout'; json.dump(r,open(p,'w',encoding='utf-8'))" "$BL/baseline/main/stryker-report.json"
fresh_full
baseline_run baseline-run --with-baseline:"$C0" --version v1

# --- target A, then B, then A (the adapter runs one --target at a time) --------------------------------------------------
newcase target-a-b-a-branch "EXPECT: with -m filters the report, and so the baseline, holds only the mutated file. Run A overwrites the full C0 baseline with A only; run B overwrites it with B only; the second run on A then has no A entries in the baseline and the since filter marks A's mutants Ignored ('not changed'), not tested."
seed_c0_baseline
fresh_full
baseline_run run-a1 --with-baseline:"$C0" --version v1 -m '**/A.cs'
baseline_run run-b --with-baseline:"$C0" --version v1 -m '**/B.cs'
baseline_run run-a2 --with-baseline:"$C0" --version v1 -m '**/A.cs'

newcase target-a-b-a-detached "EXPECT: on a detached HEAD Stryker cannot name the branch and uses --version as the key, so keys keyA and keyB keep separate baselines and the second A run finds keyA intact. (The adapter would have to detach HEAD, or copy per-target baselines into <output>/baseline/<branch> itself.)"
seed_c0_baseline
fresh_full
( cd "$R" && git checkout -q --detach )
for k in keyA keyB; do
  mkdir -p "$BL/baseline/$k"
  cp "$SCRATCH/seed-store/baseline/main/stryker-report.json" "$BL/baseline/$k/"
done
rm -rf "${BL:?}/baseline/main"
baseline_run run-a1 --with-baseline:"$C0" --version keyA -m '**/A.cs'
baseline_run run-b --with-baseline:"$C0" --version keyB -m '**/B.cs'
baseline_run run-a2 --with-baseline:"$C0" --version keyA -m '**/A.cs'

$PY -I -c "
import json,sys
codes = {}
for line in open(sys.argv[1], encoding='utf-8'):
    key, code = line.rstrip('\n').split('\t')
    codes[key] = int(code)
json.dump(codes, open(sys.argv[2], 'w', encoding='utf-8'), indent=2, sort_keys=True)" "$SCRATCH/exit-codes.tsv" "$EVID/exit-codes.json" \
  || setup_failed "write exit-codes.json"

leak_check() {                    # DIR: 0 clean, 1 leak found (files listed), 2 the check itself failed
  # Fixed strings (-F): a Windows path holds backslash sequences a regex would misread. -i: spellings differ in case.
  # 'Users\' also matches the JSON-escaped 'Users\\'. Logs are gitignored, so they are not checked.
  grep -rIilF --exclude='*.log' -e "$SCRATCH" -e "$SCRATCH_WIN" -e "$SCRATCH_BS" -e 'Users/' -e 'Users\' "$1"
  case $? in 0) return 1 ;; 1) return 0 ;; *) return 2 ;; esac
}
leak_check "$EVID"; case $? in
  0) ;;
  1) echo "local paths left in the evidence files above; not publishing $FINAL" >&2; exit 2 ;;
  *) setup_failed "leak check could not run" ;;
esac
$SUM verdict "$EVID"; CODE=$?
mv "$EVID" "$FINAL" || setup_failed "rename $EVID"
echo "spike done; evidence in $FINAL"
echo "verdict: $FINAL/verdict.json"
exit "$CODE"
