package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.controller.AdapterTreeHash
import java.nio.file.Files
import java.nio.file.Path

class BundledAdaptersTest {
    private val excluded = Regex("""(^|/)(build|target|\.dart_tool|\.gradle|test)/""")

    @Test
    fun `both reference adapters are bundled`() {
        assertEquals(listOf("dart_mutant", "pit"), BundledAdapters.names())
    }

    @Test
    fun `the bundle leaves out build output and tests`() {
        for (name in BundledAdapters.names()) {
            val files = BundledAdapters.bundle(name).files
            assertTrue(files.isNotEmpty(), name)
            assertEquals(emptyList<String>(), files.filter { excluded.containsMatchIn(it) }, name)
        }
    }

    @Test
    fun `the bundle holds the adapter's entry points`() {
        val dart = BundledAdapters.bundle("dart_mutant").files
        assertTrue("bin/adapter.dart" in dart && "bin/describe.dart" in dart && "pubspec.yaml" in dart, dart.toString())
        val pit = BundledAdapters.bundle("pit").files
        assertTrue("listener/build.gradle.kts" in pit && pit.any { it.startsWith("listener/src/main/java/") }, pit.toString())
    }

    @Test
    fun `the bundle matches the source tree apart from what is excluded`() {
        val sources = Path.of("../adapters")
        for (name in BundledAdapters.names()) {
            val tracked = ProcessBuilder("git", "ls-files", ".").directory(sources.resolve(name).toFile()).start()
                .inputStream.bufferedReader().readLines()
                .filterNot { excluded.containsMatchIn(it) }
                .sorted()
            assertEquals(tracked, BundledAdapters.bundle(name).files, name)
        }
    }

    @Test
    fun `the version is the content hash of the bundled files`(@TempDir dir: Path) {
        for (name in BundledAdapters.names()) {
            val bundle = BundledAdapters.bundle(name)
            val copy = dir.resolve(name)
            val contents = BundledAdapters.contents(name)
            assertEquals(bundle.files, contents.keys.sorted(), name)
            for ((file, bytes) in contents) {
                val target = copy.resolve(file)
                Files.createDirectories(target.parent)
                Files.write(target, bytes)
            }
            assertEquals(AdapterTreeHash.of(copy), bundle.version, name)
        }
    }
}
