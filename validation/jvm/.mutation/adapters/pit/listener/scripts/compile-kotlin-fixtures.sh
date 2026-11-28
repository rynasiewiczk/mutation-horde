#!/usr/bin/env bash
# Recompiles src/test/kotlin-fixtures/** with the real Kotlin compiler into
# src/test/resources/kotlin-fixtures/ (classes + sources). The compiled classes are checked in so
# the listener tests need no Kotlin toolchain; rerun this only when a fixture source changes.
# Uses the kotlin-compiler-embeddable 2.2.20 jars already in the Gradle cache; no dependency is added.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
jar() { find "$cache/$1" -name "$2" | head -1; }
stdlib="$(jar org.jetbrains.kotlin/kotlin-stdlib/2.2.20 kotlin-stdlib-2.2.20.jar)"
cp="$(jar org.jetbrains.kotlin/kotlin-compiler-embeddable/2.2.20 kotlin-compiler-embeddable-2.2.20.jar)"
cp="$cp:$stdlib"
cp="$cp:$(jar org.jetbrains.kotlin/kotlin-script-runtime/2.2.20 kotlin-script-runtime-2.2.20.jar)"
cp="$cp:$(jar org.jetbrains.kotlin/kotlin-reflect/2.2.0 kotlin-reflect-2.2.0.jar)"
cp="$cp:$(jar org.jetbrains.kotlin/kotlin-daemon-embeddable/2.2.20 kotlin-daemon-embeddable-2.2.20.jar)"
cp="$cp:$(jar org.jetbrains.intellij.deps/trove4j trove4j-1.0.20200330.jar)"
cp="$cp:$(jar org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.8.0 kotlinx-coroutines-core-jvm-1.8.0.jar)"
cp="$cp:$(jar org.jetbrains/annotations/13.0 annotations-13.0.jar)"
out="$here/src/test/resources/kotlin-fixtures"
rm -rf "$out"
mkdir -p "$out"
java -cp "$cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -cp "$stdlib" -jvm-target 11 \
  -d "$out/classes" "$here"/src/test/kotlin-fixtures/fx/*.kt
mkdir -p "$out/src/fx"
cp "$here"/src/test/kotlin-fixtures/fx/*.kt "$out/src/fx/"
