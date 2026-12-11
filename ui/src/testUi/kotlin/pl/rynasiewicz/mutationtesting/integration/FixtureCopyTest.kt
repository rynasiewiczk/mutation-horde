package pl.rynasiewicz.mutationtesting.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The harness itself, no IDE: a copy is clean, isolated from developer state and has a space in its path. */
class FixtureCopyTest {
    @TempDir
    lateinit var fixtures: Path

    private fun plant(fixture: String) {
        val root = fixtures.resolve(fixture)
        Files.createDirectories(root.resolve("src"))
        Files.writeString(root.resolve("src/a.js"), "export const a = 1\n")
        Files.writeString(root.resolve("package.json"), "{}\n")
        for (leak in listOf("node_modules/x/index.js", "reports/r.json", ".stryker-tmp/t", "HISTORY.md", ".mutation-controller.local.json")) {
            Files.createDirectories(root.resolve(leak).parent)
            Files.writeString(root.resolve(leak), "leak")
        }
    }

    @Test
    fun `a copy skips developer state, holds a space and is a clean git repo`() {
        plant("js")
        val copy = FixtureCopy.of("js", fixtures)
        try {
            assertTrue(' ' in copy.toString(), "path must hold a space: $copy")
            assertTrue(Files.isRegularFile(copy.resolve("src/a.js")))
            for (leak in listOf("node_modules", "reports", ".stryker-tmp", "HISTORY.md", ".mutation-controller.local.json")) {
                assertFalse(Files.exists(copy.resolve(leak)), "$leak must not be copied")
            }
            assertEquals("", FixtureCopy.gitStatus(copy))
        } finally {
            FixtureCopy.delete(copy)
        }
    }

    @Test
    fun `a change after the copy shows in git status`() {
        plant("js")
        val copy = FixtureCopy.of("js", fixtures)
        try {
            Files.writeString(copy.resolve("src/a.js"), "export const a = 2\n")
            assertTrue(FixtureCopy.gitStatus(copy).contains("src/a.js"))
        } finally {
            FixtureCopy.delete(copy)
        }
    }

    @Test
    fun `delete removes the whole directory`() {
        val dir = FixtureCopy.empty("delete")
        Files.createDirectories(dir.resolve("a/b"))
        Files.writeString(dir.resolve("a/b/c.txt"), "x")
        FixtureCopy.delete(dir)
        assertFalse(Files.exists(dir))
    }
}
