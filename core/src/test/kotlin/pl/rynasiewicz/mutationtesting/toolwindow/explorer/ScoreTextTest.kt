package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ScoreTextTest {
    private fun text(status: RowStatus, score: String? = "72%", sampled: Boolean = false) = ScoreText.text(status, score, sampled)

    @Test
    fun `fresh shows the plain score`() = assertEquals("72%", text(RowStatus.FRESH))

    @Test
    fun `fresh but sampled says so`() = assertEquals("72% · sampled", text(RowStatus.FRESH, sampled = true))

    @Test
    fun `a sampled run beside the score is noted as an estimate`() {
        assertEquals("sampled ≈ 64% (20 mutants)", ScoreText.sampledNote("64%", 20))
    }

    @Test
    fun `a missing sample size is omitted without a dangling bracket`() {
        assertEquals("sampled ≈ 64%", ScoreText.sampledNote("64%", null))
        assertEquals("sampled ≈ 64%", ScoreText.sampledNote("64%"))
    }

    @Test
    fun `source, tests and settings changes mark the score approximate`() {
        listOf(RowStatus.SOURCE_CHANGED, RowStatus.TESTS_CHANGED, RowStatus.TESTS_ADDED, RowStatus.SETTINGS_CHANGED).forEach {
            assertEquals("~72%", text(it), it.name)
        }
    }

    @Test
    fun `a partial run with an older full score, imports and dismissal are approximate`() {
        listOf(RowStatus.PARTIAL_ONLY, RowStatus.IMPORTS_MAYBE, RowStatus.DISMISSED).forEach { assertEquals("~72%", text(it), it.name) }
    }

    @Test
    fun `no run, no related tests and a partial run without a score show nothing`() {
        assertEquals("", text(RowStatus.NOT_RUN))
        assertEquals("", text(RowStatus.NO_RELATED_TESTS))
        assertEquals("", text(RowStatus.PARTIAL_ONLY, score = null))
    }

    @Test
    fun `an entry whose report is missing shows nothing and explains why`() {
        assertEquals("", text(RowStatus.FRESH, score = null))
        assertEquals("Report missing or unreadable", ScoreText.emptyTooltip(entryExists = true, score = null))
        assertNull(ScoreText.emptyTooltip(entryExists = false, score = null))
        assertNull(ScoreText.emptyTooltip(entryExists = true, score = "72%"))
    }

    @Test
    fun `a running row keeps its last score text and only the badge changes`() {
        assertEquals("~72%", text(RowStatus.SOURCE_CHANGED))
        assertEquals("Running…", ExplorerStatus.presentation(RowStatus.RUNNING).label)
    }

    @Test
    fun `a single sampled mutant is singular`() {
        assertEquals("sampled ≈ 64% (1 mutant)", ScoreText.sampledNote("64%", 1))
    }
}
