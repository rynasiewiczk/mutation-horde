package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.report.ScoreLevel
import java.nio.file.Files
import java.nio.file.Path

class StatusStyleTest {
    @Test
    fun `every status with a badge has a badge colour from the theme, fresh has none`() {
        RowStatus.entries.forEach { status ->
            val presentation = ExplorerStatus.presentation(status)
            val colour = StatusStyle.badgeColor(presentation.tone)
            if (presentation.label == null) assertNull(colour, status.name) else assertNotNull(colour, status.name)
            colour?.let { assertTrue(it.key.isNotBlank() && it.light != it.dark, status.name) }
        }
    }

    @Test
    fun `severity order matches tone order from error down to muted`() {
        fun tone(s: RowStatus) = ExplorerStatus.presentation(s).tone
        assertEquals(StatusTone.ERROR, tone(RowStatus.NO_RELATED_TESTS))
        assertEquals(StatusTone.WARNING, tone(RowStatus.SOURCE_CHANGED))
        assertEquals(StatusTone.INFO, tone(RowStatus.TESTS_ADDED))
        assertEquals(StatusTone.MUTED, tone(RowStatus.NOT_RUN))
    }

    @Test
    fun `an approximate score is grey whatever its level, an exact one takes the level colour`() {
        val grey = StatusStyle.badgeColor(StatusTone.MUTED)
        ScoreLevel.entries.forEach { assertEquals(grey, StatusStyle.scoreColor(it, approximate = true)) }
        assertEquals(3, ScoreLevel.entries.map { StatusStyle.scoreColor(it, approximate = false) }.toSet().size)
        assertFalse(StatusStyle.approximate(RowStatus.FRESH))
        assertTrue(StatusStyle.approximate(RowStatus.SOURCE_CHANGED))
        assertTrue(StatusStyle.approximate(RowStatus.DISMISSED))
    }

    @Test
    fun `the panel uses no raw JBColor green, orange or red`() {
        val panel = Files.readString(Path.of("src/main/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerPanel.kt"))
        assertFalse(Regex("""JBColor\.(GREEN|ORANGE|RED)""").containsMatchIn(panel))
    }

    @Test
    fun `a row's status follows its file kind`() {
        val test = RelatedTest("test/a_test.dart", listOf("import"))
        fun file(tests: List<RelatedTest>, reason: StaleReason, source: String? = null) =
            ExplorerTarget("lib/a.dart", Staleness(reason), ScoreLabel("-", null, source = source), tests, null)
        assertEquals(RowStatus.NO_RELATED_TESTS, ExplorerBadges.status(file(emptyList(), StaleReason.SOURCE_CHANGED)))
        assertEquals(RowStatus.PARENT_SCORED, ExplorerBadges.status(file(emptyList(), StaleReason.NO_RUN, source = "lib")))
        assertEquals(RowStatus.NOT_RUN, ExplorerBadges.status(file(listOf(test), StaleReason.NO_RUN)))
        assertEquals(RowStatus.TESTS_ADDED, ExplorerBadges.status(file(listOf(test), StaleReason.TESTS_CHANGED).copy(testChange = TestChange.ADDED)))
    }

    @Test
    fun `score display strips the sampled suffix and keeps messages`() {
        assertEquals("72.00% · sampled", ScoreText.display(RowStatus.FRESH, ScoreLabel("72.00% (sampled, 50 mutants)", ScoreLevel.HIGH)))
        assertEquals("~72.00%", ScoreText.display(RowStatus.SOURCE_CHANGED, ScoreLabel("72.00%", ScoreLevel.HIGH)))
        assertEquals("", ScoreText.display(RowStatus.NOT_RUN, ScoreLabel(ExplorerModel.NO_SCORE, null)))
        assertEquals("no mutants generated", ScoreText.display(RowStatus.FRESH, ScoreLabel(ExplorerModel.NO_MUTANTS, null)))
    }
}
