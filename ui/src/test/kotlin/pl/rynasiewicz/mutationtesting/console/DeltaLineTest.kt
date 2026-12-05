package pl.rynasiewicz.mutationtesting.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.ControllerRun
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import pl.rynasiewicz.mutationtesting.controller.RunResult
import pl.rynasiewicz.mutationtesting.controller.AdapterDescription
import pl.rynasiewicz.mutationtesting.controller.RunFingerprint
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryLoad
import pl.rynasiewicz.mutationtesting.history.SkippedRow
import pl.rynasiewicz.mutationtesting.history.RecordResult

class DeltaLineTest {
    private fun entry(runId: String, status: MutantStatus) = HistoryEntry(
        runId = runId, target = "lib", sampled = false, subset = false, audit = false, narrowed = null,
        stableIds = true, statuses = mapOf("a" to status),
    )

    private fun load(vararg entries: HistoryEntry, skipped: List<SkippedRow> = emptyList()) = HistoryLoad(entries.toList(), emptyList(), skipped)

    private val older = entry("1", MutantStatus.Killed)
    private val newer = entry("2", MutantStatus.Survived)

    @Test
    fun `a stored run that regressed against the previous run gets the delta line`() {
        assertEquals("1 newly survived", MutationRunState.deltaLine(RecordResult.Stored(newer)) { load(newer, older) })
    }

    @Test
    fun `a stored run with no change gets no line`() {
        assertNull(MutationRunState.deltaLine(RecordResult.Stored(newer)) { load(newer, entry("1", MutantStatus.Survived)) })
    }

    @Test
    fun `a run that was not stored gets no line and never reads the history`() {
        val record = RecordResult.Skipped("no report")
        assertNull(MutationRunState.deltaLine(record) { error("history must not be read") })
    }

    private fun controllerRun(record: RecordResult?, outcome: RunOutcome = RunOutcome.Busy) = ControllerRun(RunResult(outcome, emptyList(), invalid = false), null, record)

    @Test
    fun `the lines after a stored changed run include the delta line`() {
        val lines = MutationRunState.afterRunLines(controllerRun(RecordResult.Stored(newer))) { load(newer, older) }
        assertEquals(listOf("1 newly survived", MutationRunState.problem(controllerRun(null))), lines)
    }

    @Test
    fun `the lines after a skipped run carry no delta line`() {
        val lines = MutationRunState.afterRunLines(controllerRun(RecordResult.Skipped("no report"))) { load(newer, older) }
        assertEquals(listOf(MutationRunState.problem(controllerRun(null))), lines)
    }

    @Test
    fun `the console line follows the baseline rules, not the nearest older row`() {
        val sampled = entry("1b", MutantStatus.Killed).copy(sampled = true, finishedAtMillis = 2)
        val full = older.copy(finishedAtMillis = 1)
        val now = newer.copy(finishedAtMillis = 3)
        assertEquals("1 newly survived", MutationRunState.deltaLine(RecordResult.Stored(now)) { load(now, sampled, full) })
    }

    @Test
    fun `a version change, or a discarded row between the runs, prints the notice instead of a count`() {
        val full = older.copy(finishedAtMillis = 1)
        val now = newer.copy(finishedAtMillis = 3)
        assertEquals(
            "no newly survived count: fresh baseline, a history row was discarded",
            MutationRunState.deltaLine(RecordResult.Stored(now)) { load(now, full, skipped = listOf(SkippedRow(SkippedRow.Kind.CORRUPT, 2, "x"))) },
        )
        val fingerprinted = { v: String -> RunFingerprint(mapOf(AdapterDescription.ADAPTER_VERSION to v, AdapterDescription.TOOL_VERSION to "1")) }
        assertEquals(
            "no newly survived count: adapter version changed",
            MutationRunState.deltaLine(RecordResult.Stored(now.copy(fingerprint = fingerprinted("2.0.0")))) { load(now.copy(fingerprint = fingerprinted("2.0.0")), full.copy(fingerprint = fingerprinted("1.0.0"))) },
        )
    }
}
