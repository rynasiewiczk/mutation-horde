#!/usr/bin/env bash
# Proves the Plugin Verifier gate (release spec 10) on the deliberately non-dynamic fixture in this folder:
#
#   ui/verifier-fixture/check.sh [<ide>]     (default IU-2025.3; run from anywhere, Git Bash on Windows)
#
# Run A, no ignored problems: verifyPlugin must fail with exactly COMPATIBILITY_PROBLEMS and NOT_DYNAMIC.
# Run B, ignored-problems.txt ignores the unresolved class: it must fail with exactly NOT_DYNAMIC, so an ignored
# problem does not count toward failureLevel and NOT_DYNAMIC still fails the build on its own.
# Exit 0: both held. 1: a run passed or failed for other reasons. Each run's log is kept in ui/verifier-fixture/build.
set -u

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
ide="${1:-IU-2025.3}"
logs="$here/build/check"
mkdir -p "$logs"
status=0

# $1 run name, $2 expected failure set as Gradle prints it, rest: extra Gradle arguments.
expect_failure() {
    local name="$1" expected="$2"
    shift 2
    local log="$logs/$name.log"
    if (cd "$root" && ./gradlew -PverifierFixture=true "-PverifierIde=$ide" "$@" \
            :verifier-fixture:verifyPlugin --console=plain --stacktrace) >"$log" 2>&1; then
        echo "FAIL $name: verifyPlugin passed; expected it to fail with $expected (log: $log)"
        status=1
        return
    fi
    local actual
    actual="$(grep -o 'Verification failed with \[[A-Z_, ]*\] problems' "$log" | head -n 1)"
    if [ "$actual" = "Verification failed with $expected problems" ]; then
        echo "PASS $name: $actual"
    else
        echo "FAIL $name: expected 'Verification failed with $expected problems', got '${actual:-another failure}' (log: $log)"
        status=1
    fi
}

expect_failure run-a-no-ignores "[COMPATIBILITY_PROBLEMS, NOT_DYNAMIC]"
expect_failure run-b-ignored "[NOT_DYNAMIC]" -PverifierIgnoredProblems=ui/verifier-fixture/ignored-problems.txt
exit $status
