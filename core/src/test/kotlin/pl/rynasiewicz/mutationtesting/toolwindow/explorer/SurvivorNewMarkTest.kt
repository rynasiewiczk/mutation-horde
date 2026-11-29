package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.history.RunDelta

class SurvivorNewMarkTest {
    private fun row(isNew: Boolean) = SurvivorRow("a.kt", "k", "1", 3, 1, "M", "x", "y", false, null, isNew = isNew)

    @Test
    fun `a newly survived row is marked new and others are not`() {
        assertEquals("line 3 · Replaced x with y · new", row(true).text)
        assertEquals("line 3 · Replaced x with y", row(false).text)
    }

    @Test
    fun `the pane title carries the delta text`() {
        val list = SurvivorList(null, null, null, emptyList(), delta = RunDelta(setOf("a"), emptySet(), false))
        assertEquals("Survivors (0) · 1 newly survived", SurvivorActions.title(list))
    }
}
