package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.wizard.AdapterDescriptors
import java.nio.file.Files
import java.nio.file.Path

class AdapterTreeHashTest {
    private val NONE = emptyList<String>()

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
        val before = AdapterTreeHash.of(dir, NONE)
        write(dir, "bin/run.dart", "void main() {\n  run( );\n}\n")
        assertNotEquals(before, AdapterTreeHash.of(dir, NONE))
    }

    @Test
    fun `CRLF and LF line endings hash equal`(@TempDir lf: Path, @TempDir crlf: Path) {
        tree(lf, "\n")
        tree(crlf, "\r\n")
        assertEquals(AdapterTreeHash.of(lf, NONE), AdapterTreeHash.of(crlf, NONE))
    }

    @Test
    fun `creation order does not matter`(@TempDir a: Path, @TempDir b: Path) {
        write(a, "x/one.txt", "1")
        write(a, "two.txt", "2")
        write(b, "two.txt", "2")
        write(b, "x/one.txt", "1")
        assertEquals(AdapterTreeHash.of(a, NONE), AdapterTreeHash.of(b, NONE))
    }

    @Test
    fun `a renamed file changes the hash`(@TempDir a: Path, @TempDir b: Path) {
        write(a, "x/one.txt", "1")
        write(b, "x/uno.txt", "1")
        assertNotEquals(AdapterTreeHash.of(a, NONE), AdapterTreeHash.of(b, NONE))
    }

    @Test
    fun `a deleted file changes the hash`(@TempDir dir: Path) {
        tree(dir)
        val before = AdapterTreeHash.of(dir, NONE)
        Files.delete(dir.resolve("pubspec.yaml"))
        assertNotEquals(before, AdapterTreeHash.of(dir, NONE))
    }

    @Test
    fun `the stamp file itself is excluded`(@TempDir dir: Path) {
        tree(dir)
        val before = AdapterTreeHash.of(dir, NONE)
        write(dir, AdapterStamp.FILE_NAME, "{\"version\": \"1\", \"hash\": \"anything\"}")
        assertEquals(before, AdapterTreeHash.of(dir, NONE))
    }

    @Test
    fun `relative paths use forward slashes`(@TempDir dir: Path) {
        tree(dir)
        assertEquals(listOf("bin/run.dart", "pubspec.yaml"), AdapterTreeHash.files(dir, NONE))
    }

    @Test
    fun `stamp matching the files is not modified, an edit is`(@TempDir root: Path) {
        val dir = AdapterStamp.path(root, "dart_mutant").parent
        tree(dir)
        write(dir, AdapterStamp.FILE_NAME, "{\"version\": \"1\", \"hash\": \"${AdapterTreeHash.of(dir, NONE)}\"}")
        assertFalse(AdapterStamp.modified(root, "dart_mutant"))
        write(dir, "pubspec.yaml", "name: edited\n")
        assertTrue(AdapterStamp.modified(root, "dart_mutant"))
    }

    @Test
    fun `build output and tool caches created after extraction change neither modified nor the hash`(@TempDir root: Path) {
        val dir = AdapterStamp.path(root, "pit").parent
        tree(dir)
        val pit = AdapterDescriptors.buildOutput("pit")
        val before = AdapterTreeHash.of(dir, pit)
        write(dir, AdapterStamp.FILE_NAME, "{\"version\": \"1\", \"hash\": \"$before\"}")
        write(dir, "build/x", "out")
        write(dir, "listener/.gradle/x", "cache")
        write(dir, "listener/target/x", "out")
        assertEquals(before, AdapterTreeHash.of(dir, pit))
        assertFalse(AdapterStamp.modified(root, "pit"))
    }

    @Test
    fun `nested build output an adapter declares changes neither the hash nor modified`(@TempDir root: Path) {
        val dir = AdapterStamp.path(root, "sample").parent
        write(dir, "src/A/A.cs", "class A {}")
        val output = listOf("**/bin/**", "**/obj/**")
        val before = AdapterTreeHash.of(dir, output)
        write(dir, "src/A/bin/Release/A.dll", "binary")
        write(dir, "src/A/obj/project.assets.json", "{}")
        assertEquals(before, AdapterTreeHash.of(dir, output))
        assertEquals(listOf("src/A/A.cs"), AdapterTreeHash.files(dir, output))
    }

    @Test
    fun `a root bin folder is hashed for an adapter that does not declare it`(@TempDir dir: Path) {
        tree(dir)
        val dart = AdapterDescriptors.buildOutput("dart_mutant")
        val before = AdapterTreeHash.of(dir, dart)
        write(dir, "bin/run.dart", "void main() {}\n")
        assertNotEquals(before, AdapterTreeHash.of(dir, dart))
    }

    @Test
    fun `dart_mutant declares build and dart_tool as build output`() {
        val dart = AdapterDescriptors.buildOutput("dart_mutant")
        assertTrue(dart.containsAll(listOf("**/build/**", "**/.dart_tool/**")), dart.toString())
    }

    @Test
    fun `an adapter without a bundled descriptor declares no build output`() {
        assertEquals(emptyList<String>(), AdapterDescriptors.buildOutput("custom_thing"))
    }
}
