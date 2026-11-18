package pl.rynasiewicz.mutationtesting.history

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.controller.ControllerRun
import pl.rynasiewicz.mutationtesting.controller.PartialReason
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import pl.rynasiewicz.mutationtesting.controller.RunResult
import java.nio.file.Path
import java.time.Instant

class AttemptStoreTest {
    @TempDir
    lateinit var dir: Path

    private fun run(outcome: RunOutcome, record: RecordResult? = null) = ControllerRun(RunResult(outcome, emptyList(), invalid = false), null, record)

    @Test
    fun `a crashed run with no report is summarised`() {
        assertEquals("no score: 0 mutants, adapter failed, no report", AttemptStore.summary(run(RunOutcome.Partial(PartialReason.CRASHED, 1))))
    }

    @Test
    fun `a rejected report gives the skip reason`() {
        assertEquals("no score: 0 mutants, the report failed validation", AttemptStore.summary(run(RunOutcome.Finished("r.json", 0), RecordResult.Skipped("the report failed validation"))))
    }

    @Test
    fun `a run that never started leaves no attempt`() {
        assertNull(AttemptStore.summary(run(RunOutcome.Busy)))
    }

    @Test
    fun `the newest attempt per target round-trips`() {
        var t = 1L
        val store = AttemptStore(dir, "app") { Instant.ofEpochMilli(t++) }
        store.record("lib/a.dart", "first")
        store.record("lib/a.dart", "second")
        store.record("lib/b", "other")
        assertEquals(mapOf("lib/a.dart" to Attempt("lib/a.dart", 2, "second"), "lib/b" to Attempt("lib/b", 3, "other")), store.load())
    }
}
