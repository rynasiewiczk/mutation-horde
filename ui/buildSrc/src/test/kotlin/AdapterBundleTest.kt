import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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
        write("listener/build.gradle.kts")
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
            listOf("bin/adapter.dart", "lib/src/a.dart", "listener/build.gradle.kts", "listener/src/main/java/A.java", "pubspec.yaml"),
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
                "README.md", "bin/adapter.dart", "lib/src/a.dart", "listener/build.gradle.kts", "listener/src/main/java/A.java",
                "presets/gradle/gradlew", "pubspec.yaml",
            ),
            AdapterBundle.files(dir.toFile()),
        )
    }

    private fun git(vararg args: String) {
        val process = ProcessBuilder("git", *args).directory(dir.toFile()).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "git ${args.joinToString(" ")}: $output" }
    }

    @Test
    fun `in a Git work tree only tracked files are bundled`() {
        tree()
        write("notes.local.md")
        write("bin/scratch.dart")
        git("init", "-q")
        git("add", "bin/adapter.dart", "lib/src/a.dart", "pubspec.yaml", "listener/build.gradle.kts", "listener/src/main/java/A.java")
        assertEquals(
            listOf("bin/adapter.dart", "lib/src/a.dart", "listener/build.gradle.kts", "listener/src/main/java/A.java", "pubspec.yaml"),
            AdapterBundle.files(dir.toFile()),
        )
    }

    @Test
    fun `a tracked file deleted from the working tree is not bundled`() {
        write("bin/adapter.dart")
        write("bin/gone.dart")
        git("init", "-q")
        git("add", ".")
        Files.delete(dir.resolve("bin/gone.dart"))
        assertEquals(listOf("bin/adapter.dart"), AdapterBundle.files(dir.toFile()))
    }

    @Test
    fun `tracked files in excluded folders stay out`() {
        tree()
        git("init", "-q")
        git("add", "-f", ".")
        assertEquals(
            listOf("bin/adapter.dart", "lib/src/a.dart", "listener/build.gradle.kts", "listener/src/main/java/A.java", "pubspec.yaml"),
            AdapterBundle.files(dir.toFile()),
        )
    }

    @Test
    fun `only test folders of a project root are left out, not every folder named test`() {
        write("pubspec.yaml")
        write("test/a_test.dart")
        write("lib/src/test/helper.dart")
        write("listener/build.gradle.kts")
        write("listener/src/test/java/ATest.java")
        write("listener/src/main/java/a/test/Fixture.java")
        write("presets/maven/pom.xml")
        write("presets/maven/src/test/java/BTest.java")
        write("docs/test/notes.md")
        assertEquals(
            listOf(
                "docs/test/notes.md", "lib/src/test/helper.dart", "listener/build.gradle.kts",
                "listener/src/main/java/a/test/Fixture.java", "presets/maven/pom.xml", "pubspec.yaml",
            ),
            AdapterBundle.files(dir.toFile()),
        )
    }

    @Test
    fun `the task inputs exclude no file the bundle ships`() {
        assertEquals(
            AdapterBundle.excludedSegments.map { "**/$it/**" }.toSet() + "test/**",
            AdapterBundle.inputExcludes.toSet(),
        )
        assertTrue(AdapterBundle.inputExcludes.none { "src/test" in it })
    }

    @Test
    fun `an adapter with no tracked file fails, naming it and git add`() {
        write("bin/adapter.dart")
        git("init", "-q")
        val error = org.junit.jupiter.api.assertThrows<IllegalStateException> { AdapterBundle.files(dir.toFile()) }
        assertTrue(dir.fileName.toString() in error.message!! && "git add" in error.message!!, error.message)
    }

    @Test
    fun `without git every file is bundled and a warning says so`() {
        write("bin/adapter.dart")
        write("scratch.txt")
        val warnings = mutableListOf<String>()
        val files = AdapterBundle.files(dir.toFile(), git = "no-such-git-executable", warn = warnings::add)
        assertEquals(listOf("bin/adapter.dart", "scratch.txt"), files)
        assertEquals(1, warnings.size)
        assertTrue("untracked" in warnings.single(), warnings.single())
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
