package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Tool output folders a descriptor names in `gitignore`, e.g. Stryker.NET's `StrykerOutput/` for a hand run. */
class GitIgnoreDirectoriesTest {
    private val base = ".mutation-controller.local.json\n.mutation-controller*.tmp\n.mutation/history/\n"
    private val dirs = listOf("StrykerOutput/")

    @Test
    fun `the stryker-net descriptor declares StrykerOutput`() {
        assertEquals(listOf("StrykerOutput/"), AdapterDescriptors.bundled().single { it.id == "stryker-net" }.gitignore)
        assertEquals(emptyList<String>(), AdapterDescriptors.bundled().single { it.id == "dart_mutant" }.gitignore)
    }

    @Test
    fun `a declared folder is appended once`() {
        val once = GitIgnoreEntry.apply("bin/\n", dirs)!!
        assertEquals("bin/\n${base}StrykerOutput/\n", once)
        assertNull(GitIgnoreEntry.apply(once, dirs))
    }

    @Test
    fun `CRLF line endings are kept`() {
        assertEquals("bin/\r\n" + "${base}StrykerOutput/\n".replace("\n", "\r\n"), GitIgnoreEntry.apply("bin/\r\n", dirs))
    }

    @Test
    fun `an existing entry in any spelling is left alone`() {
        for (existing in listOf("StrykerOutput/", "StrykerOutput", "/StrykerOutput/", "Stryker*/")) {
            assertNull(GitIgnoreEntry.apply("$base$existing\n", dirs), existing)
        }
    }

    @Test
    fun `a negated entry after it un-ignores, so the folder is added again`() {
        val text = "${base}StrykerOutput/\n!StrykerOutput/\n"
        assertEquals("${text}StrykerOutput/\n", GitIgnoreEntry.apply(text, dirs))
    }

    @Test
    fun `a commented-out entry does not count`() {
        assertEquals("$base# StrykerOutput/\nStrykerOutput/\n", GitIgnoreEntry.apply("$base# StrykerOutput/\n", dirs))
    }
}
