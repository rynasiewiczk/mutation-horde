import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AdapterBundleTest {
    @TempDir
    lateinit var dir: Path

    private val OUTPUT = listOf("**/build/**", "**/.dart_tool/**", "**/.gradle/**", "**/target/**")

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
        write("tests/fixture/A.cs")
        write("lib/tests/b.dart")
        write("listener/build.gradle.kts")
        write("listener/src/main/java/A.java")
        write("listener/src/test/java/ATest.java")
        write("listener/build/libs/a.jar")
        write("listener/.gradle/cache")
        write("presets/gradle/target/classes/A.class")
    }

    @Test
    fun `build output, tool caches and test folders are left out`() {
        tree()
        assertEquals(
            listOf("bin/adapter.dart", "lib/src/a.dart", "lib/tests/b.dart", "listener/build.gradle.kts", "listener/src/main/java/A.java", "pubspec.yaml"),
            AdapterBundle.files(dir.toFile(), OUTPUT),
        )
    }

    @Test
    fun `every other file is bundled`() {
        tree()
        write("README.md")
        write("presets/gradle/gradlew")
        assertEquals(
            listOf(
                "README.md", "bin/adapter.dart", "lib/src/a.dart", "lib/tests/b.dart", "listener/build.gradle.kts", "listener/src/main/java/A.java",
                "presets/gradle/gradlew", "pubspec.yaml",
            ),
            AdapterBundle.files(dir.toFile(), OUTPUT),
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
            AdapterBundle.files(dir.toFile(), OUTPUT),
        )
    }

    @Test
    fun `a tracked file deleted from the working tree is not bundled`() {
        write("bin/adapter.dart")
        write("bin/gone.dart")
        git("init", "-q")
        git("add", ".")
        Files.delete(dir.resolve("bin/gone.dart"))
        assertEquals(listOf("bin/adapter.dart"), AdapterBundle.files(dir.toFile(), OUTPUT))
    }

    @Test
    fun `tracked files in excluded folders stay out`() {
        tree()
        git("init", "-q")
        git("add", "-f", ".")
        assertEquals(
            listOf("bin/adapter.dart", "lib/src/a.dart", "lib/tests/b.dart", "listener/build.gradle.kts", "listener/src/main/java/A.java", "pubspec.yaml"),
            AdapterBundle.files(dir.toFile(), OUTPUT),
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
        write("presets/gradle/build.gradle.kts")
        write("presets/gradle/src/test/java/BTest.java")
        write("docs/test/notes.md")
        assertEquals(
            listOf(
                "docs/test/notes.md", "lib/src/test/helper.dart", "listener/build.gradle.kts",
                "listener/src/main/java/a/test/Fixture.java", "presets/gradle/build.gradle.kts", "pubspec.yaml",
            ),
            AdapterBundle.files(dir.toFile(), OUTPUT),
        )
    }

    @Test
    fun `the task inputs exclude the declared build output and the root test folders only`() {
        assertEquals(OUTPUT + "test/**" + "tests/**", AdapterBundle.inputExcludes(OUTPUT))
        assertTrue(AdapterBundle.inputExcludes(OUTPUT).none { "src/test" in it })
    }

    @Test
    fun `nested bin and obj declared as build output are left out while a root bin of another adapter ships`() {
        write("src/Adapter/Adapter.csproj")
        write("src/Adapter/Run.cs")
        write("src/Adapter/bin/Release/Adapter.dll")
        write("src/Adapter/obj/project.assets.json")
        write("Adapter.sln")
        assertEquals(
            listOf("Adapter.sln", "src/Adapter/Adapter.csproj", "src/Adapter/Run.cs"),
            AdapterBundle.files(dir.toFile(), listOf("**/bin/**", "**/obj/**")),
        )
        write("bin/adapter.dart")
        assertTrue("bin/adapter.dart" in AdapterBundle.files(dir.toFile(), OUTPUT))
    }

    @Test
    fun `a root-anchored glob leaves out only the root folder`() {
        write("build/x")
        write("lib/build/y.dart")
        assertEquals(listOf("lib/build/y.dart"), AdapterBundle.files(dir.toFile(), listOf("build/**")))
    }

    private fun descriptor(name: String, adapter: String, output: String) =
        write("descriptors/$name.json", """{ "id": "$name", "adapter": "$adapter", "extract": { "include": ["**"], "buildOutput": $output } }""")

    @Test
    fun `build output per adapter comes from the descriptors the index lists`() {
        write("descriptors/index.json", """["a-one", "a-two", "b"]""")
        descriptor("a-one", "a", """["**/bin/**"]""")
        descriptor("a-two", "a", """["**/bin/**"]""")
        descriptor("b", "b", """[]""")
        descriptor("unlisted", "c", """["x/**"]""")
        assertEquals(mapOf("a" to listOf("**/bin/**"), "b" to emptyList()), AdapterBundle.buildOutputByAdapter(dir.resolve("descriptors").toFile()))
    }

    @Test
    fun `descriptors of one adapter declaring different build output fail naming the adapter`() {
        write("descriptors/index.json", """["a-one", "a-two"]""")
        descriptor("a-one", "a", """["**/bin/**"]""")
        descriptor("a-two", "a", """["**/obj/**"]""")
        val error = org.junit.jupiter.api.assertThrows<IllegalStateException> { AdapterBundle.buildOutputByAdapter(dir.resolve("descriptors").toFile()) }
        assertTrue("a" in error.message!!, error.message)
    }

    @Test
    fun `an adapter with no tracked file fails, naming it and git add`() {
        write("bin/adapter.dart")
        git("init", "-q")
        val error = org.junit.jupiter.api.assertThrows<IllegalStateException> { AdapterBundle.files(dir.toFile(), OUTPUT) }
        assertTrue(dir.fileName.toString() in error.message!! && "git add" in error.message!!, error.message)
    }

    @Test
    fun `without git every file is bundled and a warning says so`() {
        write("bin/adapter.dart")
        write("scratch.txt")
        val warnings = mutableListOf<String>()
        val files = AdapterBundle.files(dir.toFile(), OUTPUT, git = "no-such-git-executable", warn = warnings::add)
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
        val files = AdapterBundle.files(dir.toFile(), OUTPUT)
        assertEquals(listOf("bin/run.sh", "listener/gradlew"), AdapterBundle.executables(dir.toFile(), files))
    }

    @Test
    fun `an extra file is zipped at its entry path and the zip is identical between builds`() {
        write("bin/adapter.dart")
        write("built/pit-listener-1.jar", "jar-bytes")
        val extra = mapOf("lib/pit-listener-1.jar" to dir.resolve("built/pit-listener-1.jar").toFile())
        val first = dir.resolve("a.zip").toFile()
        val second = dir.resolve("b.zip").toFile()
        AdapterBundle.writeZip(dir.toFile(), listOf("bin/adapter.dart"), first, extra)
        AdapterBundle.writeZip(dir.toFile(), listOf("bin/adapter.dart"), second, extra)
        assertEquals(first.readBytes().toList(), second.readBytes().toList())
        java.util.zip.ZipFile(first).use { zip ->
            assertEquals(listOf("bin/adapter.dart", "lib/pit-listener-1.jar"), zip.entries().toList().map { it.name })
            assertEquals("jar-bytes", zip.getInputStream(zip.getEntry("lib/pit-listener-1.jar")).readBytes().toString(Charsets.UTF_8))
        }
    }
}
