import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AdapterBundleTest {
    @TempDir
    lateinit var dir: Path

    private fun write(relative: String, text: String = relative) {
        val file = dir.resolve(relative)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    private fun tree() {
        write("bin/adapter.dart")
        write("lib/src/a.dart")
        write("pubspec.yaml")
        write("build/out.txt")
        write(".dart_tool/package_config.json")
        write("test/a_test.dart")
        write("listener/src/main/java/A.java")
        write("listener/src/test/java/ATest.java")
        write("listener/build/libs/a.jar")
        write("listener/.gradle/cache")
        write("presets/maven/target/classes/A.class")
    }

    @Test
    fun `build output, tool caches and test folders are left out`() {
        tree()
        assertEquals(
            listOf("bin/adapter.dart", "lib/src/a.dart", "listener/src/main/java/A.java", "pubspec.yaml"),
            AdapterBundle.files(dir.toFile()),
        )
    }

    @Test
    fun `every other file is bundled`() {
        tree()
        write("README.md")
        write("presets/gradle/gradlew")
        assertEquals(
            listOf(
                "README.md", "bin/adapter.dart", "lib/src/a.dart", "listener/src/main/java/A.java",
                "presets/gradle/gradlew", "pubspec.yaml",
            ),
            AdapterBundle.files(dir.toFile()),
        )
    }

    @Test
    fun `files starting with a shebang are listed as executable`() {
        write("listener/gradlew", "#!/bin/sh\nexec java\n")
        write("listener/gradlew.bat", "@echo off\n")
        write("bin/run.sh", "#!/usr/bin/env bash\n")
        write("README.md", "# not a shebang\n")
        write("empty.txt", "")
        val files = AdapterBundle.files(dir.toFile())
        assertEquals(listOf("bin/run.sh", "listener/gradlew"), AdapterBundle.executables(dir.toFile(), files))
    }
}
