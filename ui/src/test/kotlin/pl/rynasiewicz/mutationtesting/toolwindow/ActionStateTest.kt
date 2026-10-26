package pl.rynasiewicz.mutationtesting.toolwindow

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.toolwindow.RunAction.CANCEL
import pl.rynasiewicz.mutationtesting.toolwindow.RunAction.MUTATION_RUN
import pl.rynasiewicz.mutationtesting.toolwindow.RunAction.TEST_RUN

class ActionStateTest {
    @Test
    fun `folder with ticked tests allows both runs`() {
        assertEquals(setOf(MUTATION_RUN, TEST_RUN), enabledActions(Selection.Folder(tickedTests = 2), running = false))
    }

    @Test
    fun `folder with nothing ticked allows no run`() {
        assertEquals(emptySet<RunAction>(), enabledActions(Selection.Folder(tickedTests = 0), running = false))
    }

    @Test
    fun `test file allows a plain test run only`() {
        assertEquals(setOf(TEST_RUN), enabledActions(Selection.TestFile, running = false))
    }

    @Test
    fun `nothing selected allows nothing`() {
        assertEquals(emptySet<RunAction>(), enabledActions(Selection.None, running = false))
    }

    @Test
    fun `while running only cancel is enabled`() {
        for (s in listOf(Selection.None, Selection.TestFile, Selection.Folder(3))) {
            assertEquals(setOf(CANCEL), enabledActions(s, running = true))
        }
    }

    @Test
    fun `sample text parses to a size or none`() {
        assertEquals(null, parseSample(""))
        assertEquals(null, parseSample("  "))
        assertEquals(5, parseSample(" 5 "))
    }

    @Test
    fun `folder is ticked only when every child is`() {
        assertEquals(true, folderChecked(listOf(true, true)))
        assertEquals(false, folderChecked(listOf(true, false)))
    }

    @Test
    fun `empty folder counts as ticked`() {
        assertEquals(true, folderChecked(emptyList()))
    }

    @Test
    fun `inline buttons are labelled per run kind`() {
        assertEquals("\u25B6 Mutate", inlineButtonLabel(MUTATION_RUN))
        assertEquals("\u25B6 Test", inlineButtonLabel(TEST_RUN))
    }
}
