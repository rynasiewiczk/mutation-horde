#!/bin/sh
# usage: test/support/flutter_outcomes/run.sh <case file> ; run from adapters/dart_mutant
# Runs one case under `flutter test --reporter json` in a scratch Flutter package
# (validation/dart's pubspec), since this adapter package has no flutter_test.
set -u
here=test/support/flutter_outcomes
[ -f "$here/$1" ] || { echo "no case $here/$1 (run from adapters/dart_mutant)" >&2; exit 64; }
pkg=$(mktemp -d)
trap 'rm -rf "$pkg"' EXIT
mkdir "$pkg/test"
cp ../../validation/dart/pubspec.yaml ../../validation/dart/pubspec.lock "$pkg/"
cp "$here/$1" "$pkg/test/"
(cd "$pkg" && flutter test --reporter json "test/$1") > "${TMPDIR:-/tmp}/out_$1.jsonl" 2>"${TMPDIR:-/tmp}/err_$1.txt"
echo "exit=$?"
