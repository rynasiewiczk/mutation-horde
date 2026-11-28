#!/usr/bin/env bash
# Recompiles src/test/kotlin-fixtures/** with the real Kotlin compiler into
# src/test/resources/kotlin-fixtures/ (classes + sources). The compiled classes are checked in so
# the listener tests need no Kotlin toolchain; rerun this only when a fixture source changes.
# Uses the kotlin-compiler-embeddable jars already in the Gradle cache (KOTLIN_VERSION, default 2.2.20); no dependency is added.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
kv="${KOTLIN_VERSION:-2.2.20}"
jar() { find "$cache/$1" -name "$2" | head -1; }
stdlib="$(jar org.jetbrains.kotlin/kotlin-stdlib/$kv kotlin-stdlib-$kv.jar)"
cp="$(jar org.jetbrains.kotlin/kotlin-compiler-embeddable/$kv kotlin-compiler-embeddable-$kv.jar)"
cp="$cp:$stdlib"
cp="$cp:$(jar org.jetbrains.kotlin/kotlin-script-runtime/$kv kotlin-script-runtime-$kv.jar)"
cp="$cp:$(jar org.jetbrains.kotlin/kotlin-reflect/2.2.0 kotlin-reflect-2.2.0.jar)"
cp="$cp:$(jar org.jetbrains.kotlin/kotlin-daemon-embeddable/$kv kotlin-daemon-embeddable-$kv.jar)"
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
