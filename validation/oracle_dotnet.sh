#!/usr/bin/env bash
# Oracle check for Stryker.NET: standalone `dotnet stryker` against the plugin CLI on one target, one commit.
#
#   validation/oracle_dotnet.sh --repo <dir> --workspace <name> --target <file> [--test-project <dir>] [--launcher <file>]
#
# <dir> is a checkout at the pinned commit with a .mutation-controller.json naming the workspace (set it up with the
# setup wizard in the IDE first). <target> is a source file relative to the workspace root; both runs mutate only it (standalone gets `**/<file name>`, since its globs are relative to the source project, so the file name must be unique in the project).
# <test-project> defaults to the workspace root and is where `dotnet stryker` runs (it needs a stryker-config or a
# single test project there). Writes the two reports under a scratch dir, prints the commit and compares them with oracle.py.
# Exit 0 equal, 1 differs, 2 setup or driver error. Never run it on work code.
set -u

here="$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })"
mut="$(cd "$here/.." && { pwd -W 2>/dev/null || pwd; })"
launcher="${MUTATION_CONTROLLER:-$mut/cli/build/install/mutation-controller/bin/mutation-controller}"
repo="" workspace="" target="" test_project=""

die() { echo "error: $*" >&2; exit 2; }
while [[ $# -gt 0 ]]; do
  case "$1" in
    --repo) repo="${2:?}"; shift 2 ;;
    --workspace) workspace="${2:?}"; shift 2 ;;
    --target) target="${2:?}"; shift 2 ;;
    --test-project) test_project="${2:?}"; shift 2 ;;
    --launcher) launcher="${2:?}"; shift 2 ;;
    *) die "unknown argument: $1" ;;
  esac
done
[[ -n "$repo" && -n "$workspace" && -n "$target" ]] || die "usage: oracle_dotnet.sh --repo <dir> --workspace <name> --target <file> [--test-project <dir>] [--launcher <file>]"
[[ -d "$repo/.git" ]] || die "not a git checkout: $repo"
[[ -f "$repo/.mutation-controller.json" ]] || die "no .mutation-controller.json in $repo (run the setup wizard first)"
[[ -x "$launcher" || -f "$launcher" ]] || die "launcher not found: $launcher (./gradlew :cli:installDist at the repository root)"
command -v dotnet >/dev/null || die "dotnet not on PATH"
dotnet stryker --help >/dev/null 2>&1 || die "dotnet-stryker not installed (dotnet tool install -g dotnet-stryker --version 5.0.0)"
# The setup wizard's own files (config, extracted adapter, .gitignore entry) and the plugin's own mutation-reports/ are the only allowed changes.
[[ -z "$(git -C "$repo" status --porcelain -- . ':!.mutation' ':!.mutation-controller.json' ':!.mutation-controller.local.json' ':!mutation-reports' ':!.gitignore' ':!.idea')" ]]   || die "checkout is dirty: the oracle must run on the pinned commit"

out="$(mktemp -d)"
echo "commit $(git -C "$repo" rev-parse HEAD)"
echo "stryker $( (cd "$repo" && dotnet tool list; dotnet tool list -g) 2>/dev/null | awk '$1=="dotnet-stryker"{print $2; exit}')"

(cd "${test_project:-$repo}" && dotnet stryker --mutate "**/${target##*/}" --reporter json --output "$out/standalone") \
  >"$out/standalone.log" 2>&1 || die "standalone run failed, see $out/standalone.log"
standalone="$(find "$out/standalone" -name mutation-report.json | head -1)"
[[ -n "$standalone" ]] || die "standalone run wrote no mutation-report.json under $out/standalone"

(cd "$repo" && "$launcher" run --workspace "$workspace" --target "$target" --report-out "$out/plugin.json") \
  >"$out/plugin.log" 2>&1
rc=$?
((rc == 0 || rc == 1)) || die "plugin run exited $rc, see $out/plugin.log"
[[ -f "$out/plugin.json" ]] || die "plugin run wrote no report, see $out/plugin.log"

echo "reports in $out"
python "$here/oracle.py" compare --standalone "$standalone" --plugin "$out/plugin.json"
