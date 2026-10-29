package pl.rynasiewicz.mutationtesting.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class TargetFilesTest {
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
        assertEquals(listOf(a), MutationRunState.targetFiles(root, "lib/a.dart") { sources })
    }

    @Test
    fun `a directory target protects every file under it`() {
        setUp()
        assertEquals(sources.map(root::resolve).toSet(), MutationRunState.targetFiles(root, "lib") { sources }.toSet())
    }

    @Test
    fun `no target, a non-path id or a path outside the root protects every sources file`() {
        setUp()
        for (target in listOf(null, "package:app/a", "../elsewhere", root.parent.toString())) {
            assertEquals(sources.map(root::resolve), MutationRunState.targetFiles(root, target) { sources }, "target=$target")
        }
    }

    @Test
    fun `a comma-separated rerun target protects each file once`() {
        setUp()
        assertEquals(sources.map(root::resolve), MutationRunState.targetFiles(root, "lib/a.dart,lib/b.dart,lib/a.dart") { emptyList() })
    }
}
