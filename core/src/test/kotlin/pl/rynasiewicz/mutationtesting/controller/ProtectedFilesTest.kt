package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ProtectedFilesTest {
    @TempDir
    lateinit var root: Path

    private val sources = listOf("lib/a.dart", "lib/b.dart")

    private fun setUp(): Path {
        Files.createDirectories(root.resolve("lib"))
        sources.forEach { Files.writeString(root.resolve(it), "x") }
        return root.resolve("lib/a.dart")
    }

    @Test
    fun `a file target protects that file`() {
        val a = setUp()
        assertEquals(listOf(a), ProtectedFiles.of(root, "lib/a.dart") { sources }.files)
    }

    @Test
    fun `a directory target protects every file under it`() {
        setUp()
        assertEquals(sources.map(root::resolve).toSet(), ProtectedFiles.of(root, "lib") { sources }.files.toSet())
    }

    @Test
    fun `no target, a non-path id or a path outside the root protects every sources file`() {
        setUp()
        for (target in listOf(null, "", ".", "package:app/a", "../elsewhere", root.parent.toString())) {
            assertEquals(sources.map(root::resolve), ProtectedFiles.of(root, target) { sources }.files, "target=$target")
        }
    }

    @Test
    fun `a comma-separated rerun target protects each file once`() {
        setUp()
        assertEquals(sources.map(root::resolve), ProtectedFiles.of(root, "lib/a.dart,lib/b.dart,lib/a.dart") { emptyList() }.files)
    }

    @Test
    fun `only a target that names files is by path, so an id has no reuse inputs`() {
        setUp()
        assertEquals(true, ProtectedFiles.of(root, "lib") { sources }.byPath)
        assertEquals(true, ProtectedFiles.of(root, null) { sources }.byPath)
        assertEquals(false, ProtectedFiles.of(root, "package:app/a") { sources }.byPath)
        assertEquals(false, ProtectedFiles.of(root, "lib/a.dart,package:app/a") { sources }.byPath)
    }
}
