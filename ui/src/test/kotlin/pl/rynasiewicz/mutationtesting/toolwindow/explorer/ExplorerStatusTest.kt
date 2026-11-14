package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import java.nio.file.Files
import java.nio.file.Path

class ExplorerStatusTest {
    private val all = RowStatus.entries.associateWith(ExplorerStatus::presentation)

    @Test
    fun `the presentation mapping has no else branch`() {
        val source = Files.readString(Path.of("src/main/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerStatus.kt"))
        val block = source.substringAfter("fun presentation(").substringBefore("fun parentScoredLabel")
        assertTrue(block.contains("RowStatus.RUNNING ->"))
        assertFalse(Regex("""\belse\s*->""").containsMatchIn(block))
    }

    @Test
    fun `every label is distinct`() {
        val labels = all.values.mapNotNull { it.label }
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test
    fun `severity follows the documented order and is strict`() {
        val order = listOf(
            RowStatus.NO_RELATED_TESTS, RowStatus.SOURCE_CHANGED, RowStatus.TESTS_CHANGED, RowStatus.SETTINGS_CHANGED,
            RowStatus.PARTIAL_ONLY, RowStatus.IMPORTS_MAYBE, RowStatus.TESTS_ADDED, RowStatus.NOT_RUN, RowStatus.FRESH,
        )
        val severities = order.map { all.getValue(it).severity }
        assertEquals(severities.sortedDescending(), severities)
        assertEquals(severities.size, severities.toSet().size)
        val fresh = all.getValue(RowStatus.FRESH).severity
        listOf(RowStatus.PARENT_SCORED, RowStatus.DISMISSED, RowStatus.RUNNING).forEach {
            assertEquals(fresh, all.getValue(it).severity)
        }
    }

    @Test
    fun `labels are those of the spec`() {
        val labels = RowStatus.entries.associateWith { all.getValue(it).label }
        assertEquals("Not run yet", labels[RowStatus.NOT_RUN])
        assertEquals("Outdated: source changed", labels[RowStatus.SOURCE_CHANGED])
        assertEquals("Outdated: tests changed", labels[RowStatus.TESTS_CHANGED])
        assertEquals("Outdated: tests added", labels[RowStatus.TESTS_ADDED])
        assertEquals("Outdated: settings changed", labels[RowStatus.SETTINGS_CHANGED])
        assertEquals("Partial run only", labels[RowStatus.PARTIAL_ONLY])
        assertEquals("Imports may have changed", labels[RowStatus.IMPORTS_MAYBE])
        assertEquals("No related tests found", labels[RowStatus.NO_RELATED_TESTS])
        assertEquals("Test changes dismissed", labels[RowStatus.DISMISSED])
        assertEquals("Running…", labels[RowStatus.RUNNING])
        assertNull(labels[RowStatus.FRESH])
        assertEquals("No own tests · scored via lib/x/", ExplorerStatus.parentScoredLabel("lib/x"))
        assertEquals("Write a test, or add a related-test pattern", all.getValue(RowStatus.NO_RELATED_TESTS).tooltipAction)
    }

    @Test
    fun `icons follow the grouping`() {
        fun icon(s: RowStatus) = all.getValue(s).icon
        assertEquals(StatusIcon.TEST_UNKNOWN, icon(RowStatus.NO_RELATED_TESTS))
        assertEquals(listOf(RowStatus.NOT_RUN), RowStatus.entries.filter { icon(it) == StatusIcon.TEST_NOT_RAN })
        listOf(RowStatus.TESTS_ADDED, RowStatus.SETTINGS_CHANGED, RowStatus.IMPORTS_MAYBE).forEach { assertEquals(StatusIcon.INFORMATION, icon(it)) }
        listOf(RowStatus.SOURCE_CHANGED, RowStatus.TESTS_CHANGED, RowStatus.PARTIAL_ONLY).forEach { assertEquals(StatusIcon.WARNING, icon(it)) }
        assertEquals(StatusIcon.SCORE, icon(RowStatus.FRESH))
    }

    @Test
    fun `a file with no related tests keeps its name ungreyed`() {
        assertFalse(all.getValue(RowStatus.NO_RELATED_TESTS).greyName)
    }

    @Test
    fun `every reason maps to a state, tests changed split by whether tests were only added`() {
        val states = StaleReason.entries.map { ExplorerStatus.state(it) }
        assertEquals(StaleReason.entries.size, states.toSet().size)
        assertEquals(RowStatus.TESTS_ADDED, ExplorerStatus.state(StaleReason.TESTS_CHANGED, testsAdded = true))
        assertEquals(RowStatus.TESTS_CHANGED, ExplorerStatus.state(StaleReason.TESTS_CHANGED, testsAdded = false))
    }
}
