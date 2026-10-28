#!/usr/bin/env bash
# Spike: the isolated-workspace alternative to the in-place guard. Copies
# mobile/app and its path dependency ../../packages/photomatch_dart into
# <dest>/mobile/{app,packages/photomatch_dart}, keeping the relative layout the
# path dependency needs, then runs run.sh inside the copy. The real tree is never
# mutated, so it needs no snapshot.
#
#   tool/mutation/spikes/dart_mutant/isolated.sh <dest> <lib file> [run.sh opts]
#
# Run from mobile/app. Build outputs and caches are left out of the copy.
set -euo pipefail
dest="$1"; shift
here="tool/mutation/spikes/dart_mutant"
rm -rf "$dest"; mkdir -p "$dest/mobile/packages"
t0=$(date +%s)
tar -cf - --exclude=./build --exclude=./.dart_tool --exclude="./$here/out" --exclude="./$here/bin" \
    --exclude=./tool/mutation/ui --exclude=./tool/mutation/spikes/pit --exclude=./tool/mutation/spikes/smtrunner \
    --exclude=./tool/mutation/spikes/strykerjs --exclude=./android --exclude=./ios --exclude=./mutation-reports . \
  | (mkdir -p "$dest/mobile/app" && tar -xf - -C "$dest/mobile/app")
tar -cf - -C ../packages --exclude=photomatch_dart/build --exclude=photomatch_dart/.dart_tool photomatch_dart \
  | tar -xf - -C "$dest/mobile/packages"
t1=$(date +%s)
echo "=== copy: $((t1 - t0)) s, $(du -sh "$dest" | cut -f1)"
(cd "$dest/mobile/app" && flutter pub get >/dev/null)
t2=$(date +%s)
echo "=== pub get in the copy: $((t2 - t1)) s"
(cd "$dest/mobile/app" && bash "$here/run.sh" "$@")
echo "=== real tree dirty: $(git status --short lib | grep -c . || true)"
