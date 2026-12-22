#!/usr/bin/env bash
# Oracle check for StrykerJS: standalone `npx stryker run` against the plugin CLI on one target, one commit.
#
#   validation/oracle_strykerjs.sh --repo <dir> --workspace <name> --target <file> [--launcher <file>]
#
# <dir> is a checkout at the pinned commit with `npm install` done (project-installed @stryker-mutator/core 10.1.1 and a
# runner plugin) and a .mutation-controller.json naming the workspace (set it up with the setup wizard in the IDE first).
# <target> is a source file relative to the workspace root; both runs mutate only it. Writes the two reports under a
# scratch dir, prints the commit and compares them with oracle.py.
# Exit 0 equal, 1 differs, 2 setup or driver error. Never run it on work code.
set -u

here="$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })"
mut="$(cd "$here/.." && { pwd -W 2>/dev/null || pwd; })"
launcher="${MUTATION_CONTROLLER:-$mut/cli/build/install/mutation-controller/bin/mutation-controller}"
repo="" workspace="" target=""

die() { echo "error: $*" >&2; exit 2; }
while [[ $# -gt 0 ]]; do
  case "$1" in
    --repo) repo="${2:?}"; shift 2 ;;
    --workspace) workspace="${2:?}"; shift 2 ;;
    --target) target="${2:?}"; shift 2 ;;
    --launcher) launcher="${2:?}"; shift 2 ;;
    *) die "unknown argument: $1" ;;
  esac
done
[[ -n "$repo" && -n "$workspace" && -n "$target" ]] || die "usage: oracle_strykerjs.sh --repo <dir> --workspace <name> --target <file> [--launcher <file>]"
[[ -d "$repo/.git" ]] || die "not a git checkout: $repo"
[[ -f "$repo/.mutation-controller.json" ]] || die "no .mutation-controller.json in $repo (run the setup wizard first)"
[[ -x "$launcher" || -f "$launcher" ]] || die "launcher not found: $launcher (./gradlew :cli:installDist at the repository root)"
command -v node >/dev/null || die "node not on PATH"
[[ -d "$repo/node_modules/@stryker-mutator/core" ]] || die "@stryker-mutator/core not installed in $repo (npm install, then add it as a dev dependency)"
# The setup wizard's files, the plugin's own folders and the install are the only allowed changes.
[[ -z "$(git -C "$repo" status --porcelain -- . ':!.mutation' ':!.mutation-controller.json' ':!.mutation-controller.local.json' ':!mutation-reports' ':!.gitignore' ':!.idea' ':!stryker.config.json' ':!node_modules' ':!package-lock.json' ':!pnpm-lock.yaml' ':!package.json' ':!.stryker-tmp' ':!reports')" ]] \
  || die "checkout is dirty: the oracle must run on the pinned commit"

out="$(mktemp -d)"
echo "commit $(git -C "$repo" rev-parse HEAD)"
echo "stryker $(node -p "require('$repo/node_modules/@stryker-mutator/core/package.json').version")"

# The CLI has no nested reporter options, so the json reporter writes its default file, which is copied out.
rm -f "$repo/reports/mutation/mutation.json"
(cd "$repo" && npx --no-install stryker run --mutate "$target" --reporters json) \
  >"$out/standalone.log" 2>&1 || die "standalone run failed, see $out/standalone.log"
[[ -f "$repo/reports/mutation/mutation.json" ]] || die "standalone run wrote no reports/mutation/mutation.json, see $out/standalone.log"
cp "$repo/reports/mutation/mutation.json" "$out/standalone.json"

(cd "$repo" && "$launcher" run --workspace "$workspace" --target "$target" --report-out "$out/plugin.json") \
  >"$out/plugin.log" 2>&1
rc=$?
((rc == 0 || rc == 1)) || die "plugin run exited $rc, see $out/plugin.log"
[[ -f "$out/plugin.json" ]] || die "plugin run wrote no report, see $out/plugin.log"

echo "reports in $out"
python "$here/oracle.py" compare --standalone "$out/standalone.json" --plugin "$out/plugin.json"
