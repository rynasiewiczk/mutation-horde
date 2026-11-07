package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AdapterTreeHashTest {
    private fun write(root: Path, relative: String, text: String) {
        val file = root.resolve(relative)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    private fun tree(root: Path, eol: String = "\n") {
        write(root, "bin/run.dart", "void main() {${eol}  run();${eol}}$eol")
        write(root, "pubspec.yaml", "name: adapter$eol")
    }

    @Test
    fun `one changed byte in any file changes the hash`(@TempDir dir: Path) {
        tree(dir)
        val before = AdapterTreeHash.of(dir)
        write(dir, "bin/run.dart", "void main() {\n  run( );\n}\n")
        assertNotEquals(before, AdapterTreeHash.of(dir))
    }

    @Test
    fun `CRLF and LF line endings hash equal`(@TempDir lf: Path, @TempDir crlf: Path) {
        tree(lf, "\n")
        tree(crlf, "\r\n")
        assertEquals(AdapterTreeHash.of(lf), AdapterTreeHash.of(crlf))
    }

    @Test
    fun `creation order does not matter`(@TempDir a: Path, @TempDir b: Path) {
        write(a, "x/one.txt", "1")
        write(a, "two.txt", "2")
        write(b, "two.txt", "2")
        write(b, "x/one.txt", "1")
        assertEquals(AdapterTreeHash.of(a), AdapterTreeHash.of(b))
    }

    @Test
    fun `a renamed file changes the hash`(@TempDir a: Path, @TempDir b: Path) {
        write(a, "x/one.txt", "1")
        write(b, "x/uno.txt", "1")
        assertNotEquals(AdapterTreeHash.of(a), AdapterTreeHash.of(b))
    }

    @Test
    fun `a deleted file changes the hash`(@TempDir dir: Path) {
        tree(dir)
        val before = AdapterTreeHash.of(dir)
        Files.delete(dir.resolve("pubspec.yaml"))
        assertNotEquals(before, AdapterTreeHash.of(dir))
    }

    @Test
    fun `the stamp file itself is excluded`(@TempDir dir: Path) {
        tree(dir)
        val before = AdapterTreeHash.of(dir)
        write(dir, AdapterStamp.FILE_NAME, "{\"version\": \"1\", \"hash\": \"anything\"}")
        assertEquals(before, AdapterTreeHash.of(dir))
    }

    @Test
    fun `relative paths use forward slashes`(@TempDir dir: Path) {
        tree(dir)
        assertEquals(listOf("bin/run.dart", "pubspec.yaml"), AdapterTreeHash.files(dir))
    }

    @Test
    fun `stamp matching the files is not modified, an edit is`(@TempDir root: Path) {
        val dir = AdapterStamp.path(root, "dart_mutant").parent
        tree(dir)
        write(dir, AdapterStamp.FILE_NAME, "{\"version\": \"1\", \"hash\": \"${AdapterTreeHash.of(dir)}\"}")
        assertFalse(AdapterStamp.modified(root, "dart_mutant"))
        write(dir, "pubspec.yaml", "name: edited\n")
        assertTrue(AdapterStamp.modified(root, "dart_mutant"))
    }

    @Test
    fun `build output and tool caches created after extraction change neither modified nor the hash`(@TempDir root: Path) {
        val dir = AdapterStamp.path(root, "pit").parent
        tree(dir)
        val before = AdapterTreeHash.of(dir)
        write(dir, AdapterStamp.FILE_NAME, "{\"version\": \"1\", \"hash\": \"$before\"}")
        write(dir, ".dart_tool/x", "cache")
        write(dir, "build/x", "out")
        write(dir, "listener/.gradle/x", "cache")
        assertEquals(before, AdapterTreeHash.of(dir))
        assertFalse(AdapterStamp.modified(root, "pit"))
    }

    @Test
    fun `the tree hash excludes the same segments the bundle task does`() {
        val bundled = javaClass.getResource("/bundled-adapters/excluded-segments.json")
        assertTrue(bundled != null, "bundleAdapters writes excluded-segments.json")
        val segments = pl.rynasiewicz.mutationtesting.config.ConfigJson.read(bundled!!.readText()).map { it.asText() }.toSet()
        assertEquals(segments, AdapterTreeHash.excludedSegments)
        assertTrue(segments.containsAll(setOf("build", ".dart_tool", ".gradle")))
    }
}
