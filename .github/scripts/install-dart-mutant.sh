#!/usr/bin/env bash
# Installs Flutter (git tag $FLUTTER_VERSION) and dart_mutant $DART_MUTANT_VERSION from its GitHub release asset into
# <dir>, checks the asset against the SHA-256 the calling workflow hard-codes for this runner (release spec 13), and
# puts both on PATH for later steps. dart_mutant has no Intel-mac binary.
#
#   install-dart-mutant.sh <dir>
#
# Environment: DART_MUTANT_VERSION, FLUTTER_VERSION, DART_MUTANT_SHA256_LINUX, DART_MUTANT_SHA256_WINDOWS,
# DART_MUTANT_SHA256_MACOS_ARM64 (set by the workflow), RUNNER_OS and RUNNER_ARCH (set by GitHub Actions).
set -euo pipefail

dir="$1"
: "${DART_MUTANT_VERSION:?}" "${FLUTTER_VERSION:?}"
mkdir -p "$dir"

case "$RUNNER_OS/$RUNNER_ARCH" in
  Linux/X64) asset="dart_mutant-v$DART_MUTANT_VERSION-x86_64-unknown-linux-gnu.tar.gz"; sha="${DART_MUTANT_SHA256_LINUX:?}" ;;
  Windows/X64) asset="dart_mutant-v$DART_MUTANT_VERSION-x86_64-pc-windows-msvc.zip"; sha="${DART_MUTANT_SHA256_WINDOWS:?}" ;;
  macOS/ARM64) asset="dart_mutant-v$DART_MUTANT_VERSION-aarch64-apple-darwin.tar.gz"; sha="${DART_MUTANT_SHA256_MACOS_ARM64:?}" ;;
  *) echo "dart_mutant $DART_MUTANT_VERSION has no binary for $RUNNER_OS/$RUNNER_ARCH" >&2; exit 1 ;;
esac

curl -fsSL -o "$dir/$asset" "https://github.com/Nimblesite/dart_mutant/releases/download/v$DART_MUTANT_VERSION/$asset"
actual="$( (sha256sum 2>/dev/null || shasum -a 256) < "$dir/$asset" | cut -d' ' -f1)"
if [ "$actual" != "$sha" ]; then
  echo "SHA-256 mismatch for $asset: expected $sha, got $actual" >&2
  exit 1
fi
mkdir -p "$dir/dart_mutant"
case "$asset" in
  *.zip) pwsh -NoProfile -Command "Expand-Archive -Force -LiteralPath '$(cygpath -w "$dir/$asset")' -DestinationPath '$(cygpath -w "$dir/dart_mutant")'" ;;
  *) tar -xzf "$dir/$asset" -C "$dir/dart_mutant" ;;
esac
bin="$(dirname "$(find "$dir/dart_mutant" -type f \( -name dart_mutant -o -name dart_mutant.exe \) | head -n 1)")"
chmod +x "$bin"/dart_mutant* || true

git clone --quiet --depth 1 --branch "$FLUTTER_VERSION" https://github.com/flutter/flutter.git "$dir/flutter"
flutter_bin="$dir/flutter/bin"

if [ "$RUNNER_OS" = Windows ]; then
  { cygpath -w "$bin"; cygpath -w "$flutter_bin"; } >> "$GITHUB_PATH"
else
  { echo "$bin"; echo "$flutter_bin"; } >> "$GITHUB_PATH"
fi
export PATH="$bin:$flutter_bin:$PATH"
flutter --version
dart_mutant --version
