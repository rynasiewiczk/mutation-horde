package pl.rynasiewicz.mutationtesting.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RunPromptTest {
    @Test
    fun `a mutant leaf targets its file`() {
        assertEquals("lib/a.dart", RunPrompt.target("mutant://lib/a.dart:3:7", "lib", null))
    }

    @Test
    fun `a file or folder suite targets its path, rebased from the report root`() {
        assertEquals("lib/a.dart", RunPrompt.target("mutant://lib/a.dart", null, null))
        assertEquals("app/lib/x", RunPrompt.target("mutant://lib/x", null, "app"))
    }

    @Test
    fun `the root targets the run's single target`() {
        assertEquals("lib/a", RunPrompt.target(null, "lib/a", null))
    }

    @Test
    fun `a root of a whole-workspace or comma-separated run has no target`() {
        assertNull(RunPrompt.target(null, null, null))
        assertNull(RunPrompt.target(null, " ", null))
        assertNull(RunPrompt.target(null, "lib/a.dart,lib/b.dart", null))
    }

    @Test
    fun `a location that is not a mutant url has no target`() {
        assertNull(RunPrompt.target("file://lib/a.dart", "lib", null))
    }
}
