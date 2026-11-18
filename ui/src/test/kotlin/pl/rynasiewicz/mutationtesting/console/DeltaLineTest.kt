package pl.rynasiewicz.mutationtesting.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.RecordResult

class DeltaLineTest {
    private fun entry(runId: String, status: MutantStatus) = HistoryEntry(
        runId = runId, target = "lib", sampled = false, subset = false, audit = false, narrowed = null,
        stableIds = true, statuses = mapOf("a" to status),
    )

    private val older = entry("1", MutantStatus.Killed)
    private val newer = entry("2", MutantStatus.Survived)

    @Test
    fun `a stored run that regressed against the previous run gets the delta line`() {
        assertEquals("1 newly survived", MutationRunState.deltaLine(RecordResult.Stored(newer)) { listOf(newer, older) })
    }

    @Test
    fun `a stored run with no change gets no line`() {
        assertNull(MutationRunState.deltaLine(RecordResult.Stored(newer)) { listOf(newer, entry("1", MutantStatus.Survived)) })
    }

    @Test
    fun `a run that was not stored gets no line and never reads the history`() {
        val record = RecordResult.Skipped("no report")
        assertNull(MutationRunState.deltaLine(record) { error("history must not be read") })
    }
}
