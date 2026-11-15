#!/bin/sh
# usage: run.sh <case file> ; run from mobile/app
f=tool/mutation/adapters/dart_mutant/test/support/flutter_outcomes/$1
flutter test --reporter json "$f" > "${TMPDIR:-/tmp}/out_$1.jsonl" 2>"${TMPDIR:-/tmp}/err_$1.txt"
echo "exit=$?"
