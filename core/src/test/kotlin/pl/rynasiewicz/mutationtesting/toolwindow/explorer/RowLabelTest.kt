package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.report.ScoreLevel

class RowLabelTest {
    private val test = RelatedTest("test/a_test.dart", listOf("import"))
    private val score = ScoreLabel("72.00%", ScoreLevel.WARNING, "3 killed / 1 survived / 0 excluded")

    private fun file(
        reason: StaleReason,
        tests: List<RelatedTest> = listOf(test),
        label: ScoreLabel = score,
        dismissKey: String? = null,
        dismissed: Boolean = false,
        reuseNote: String? = null,
    ) = ExplorerTarget("lib/a.dart", Staleness(reason), label, tests, null, dismissKey, dismissed = dismissed, reuseNote = reuseNote)

    @Test
    fun `a fresh file shows its plain score, no badge and no note`() {
        val row = RowLabel.of(file(StaleReason.FRESH))

        assertEquals("72.00%", row.score)
        assertFalse(row.approximate)
        assertNull(row.badge)
        assertNull(row.badgeTone)
        assertEquals(StatusIcon.SCORE, row.icon)
        assertFalse(row.bold)
        assertFalse(row.folder)
        assertTrue(row.tooltip.startsWith("Nothing to do"), row.tooltip)
    }

    @Test
    fun `an outdated score has the tilde once and its badge and tone`() {
        for ((reason, badge, tone) in listOf(
            Triple(StaleReason.SOURCE_CHANGED, "Outdated: source changed", StatusTone.WARNING),
            Triple(StaleReason.CONFIG_CHANGED, "Outdated: settings changed", StatusTone.INFO),
            Triple(StaleReason.PARTIAL_ONLY, "Partial run only", StatusTone.WARNING),
        )) {
            val row = RowLabel.of(file(reason))

            assertEquals("~72.00%", row.score, reason.name)
            assertTrue(row.approximate)
            assertEquals(badge, row.badge, reason.name)
            assertEquals(tone, row.badgeTone, reason.name)
        }
    }

    @Test
    fun `a file never run has no score and a muted badge`() {
        val row = RowLabel.of(file(StaleReason.NO_RUN, label = ScoreLabel(ExplorerModel.NO_SCORE, null)))

        assertEquals("", row.score)
        assertEquals("Not run yet", row.badge)
        assertEquals(StatusTone.MUTED, row.badgeTone)
        assertEquals(StatusIcon.TEST_NOT_RAN, row.icon)
    }

    @Test
    fun `a file with no related tests says so and cannot be dismissed`() {
        val row = RowLabel.of(file(StaleReason.SOURCE_CHANGED, tests = emptyList(), label = ScoreLabel(ExplorerModel.NO_SCORE, null)))

        assertEquals("No related tests found", row.badge)
        assertEquals(StatusTone.ERROR, row.badgeTone)
        assertEquals("", row.score)
        assertFalse(row.dismissable)
        assertTrue("cannot run" in row.tooltip, row.tooltip)
    }

    @Test
    fun `a parent-scored file names its parent and shows the slice with a tilde`() {
        val row = RowLabel.of(file(StaleReason.NO_RUN, tests = emptyList(), label = score.copy(source = "lib")))

        assertEquals("No own tests · scored via lib/", row.badge)
        assertEquals("~72.00%", row.score)
    }

    @Test
    fun `a dismissed file reads as dismissed with a tilde, a tests-changed file offers dismiss`() {
        val dismissed = RowLabel.of(file(StaleReason.FRESH, dismissed = true))
        val changed = RowLabel.of(file(StaleReason.TESTS_CHANGED, dismissKey = "lib/a.dart|h1"))

        assertEquals("Changes dismissed", dismissed.badge)
        assertEquals("~72.00%", dismissed.score)
        assertFalse(dismissed.dismissable)
        assertTrue(changed.dismissable)
        assertEquals("Outdated: tests changed", changed.badge)
    }

    @Test
    fun `a reused file carries its note`() {
        assertEquals("reused - verified today", RowLabel.of(file(StaleReason.FRESH, reuseNote = "reused - verified today")).note)
    }

    @Test
    fun `a folder is bold, rolls up its files, grey, with a check only when every file is scored`() {
        val scored = file(StaleReason.FRESH, label = ScoreLabel("95.00%", ScoreLevel.HIGH))
        val notRun = file(StaleReason.NO_RUN, label = ScoreLabel(ExplorerModel.NO_SCORE, null))
        val outdated = file(StaleReason.SOURCE_CHANGED)
        fun folder(vararg children: ExplorerNode) =
            ExplorerFolder("lib", Staleness(StaleReason.SOURCE_CHANGED), score, emptyList(), null, children.toList())

        val row = RowLabel.of(folder(notRun, outdated, scored))
        val whole = RowLabel.of(folder(scored))

        assertTrue(row.folder && row.bold)
        assertEquals("1 not run · 1 outdated", row.badge)
        assertNull(row.badgeTone)
        assertNull(row.folderCheck)
        assertEquals(ScoreLevel.HIGH, whole.folderCheck)
        assertNull(whole.note)
        assertFalse(whole.dismissable)
    }
}
