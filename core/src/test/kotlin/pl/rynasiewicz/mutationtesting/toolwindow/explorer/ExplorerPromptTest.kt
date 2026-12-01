package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.RunRecord
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.Metrics
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.Reconciler
import pl.rynasiewicz.mutationtesting.controller.PromptException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

class ExplorerPromptTest {
    @TempDir
    lateinit var root: Path

    private val workspace = Workspace(name = "app", prompts = mapOf("p" to "S:{survivors}|"))

    private fun store(target: String, vararg statuses: String): HistoryStore {
        val store = HistoryStore(root, "app", Storage(reportName = "{runId}.json")) { Instant.parse("2026-11-06T10:00:00Z") }
        val mutants = statuses.mapIndexed { i, s -> ProtocolFixtures.mutant("${i + 1}", i + 1, s, replacement = "r${i + 1}") }.toTypedArray()
        val report = MutationReport.read(ProtocolFixtures.report("2", *mutants))
        store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, invalid = false, stableIds = true, sampleSize = null, target = target))
        return store
    }

    @Test
    fun `survivors renders one line per Survivors pane row`() {
        val text = ExplorerPrompt.text(workspace, ProtocolFixtures.FILE, emptyList(), store(ProtocolFixtures.FILE, "Killed", "Survived", "NoCoverage"), root)
        assertEquals("S:- ${ProtocolFixtures.FILE}:2:1 ArithmeticOperator int -> r2\n- ${ProtocolFixtures.FILE}:3:1 ArithmeticOperator int -> r3 [NoCoverage]|", text)
    }

    @Test
    fun `a folder run covering the target supplies its survivors`() {
        val folder = ProtocolFixtures.FILE.substringBeforeLast('/')
        val text = ExplorerPrompt.text(workspace, ProtocolFixtures.FILE, emptyList(), store(folder, "Survived"), root)
        assertEquals("S:- ${ProtocolFixtures.FILE}:1:1 ArithmeticOperator int -> r1|", text)
    }

    @Test
    fun `tests renders the no-related-tests text when discovery found none, else one line per test`() {
        val tests = Workspace(name = "app", prompts = mapOf("p" to "T:{tests}|"))
        val history = store(ProtocolFixtures.FILE, "Survived")
        assertEquals("T:No related tests found|", ExplorerPrompt.text(tests, ProtocolFixtures.FILE, emptyList(), history, root))
        assertEquals("T:- a_test.dart\n- b_test.dart|", ExplorerPrompt.text(tests, ProtocolFixtures.FILE, listOf("a_test.dart", "b_test.dart"), history, root))
    }

    @Test
    fun `no survivors renders an empty string`() {
        assertEquals("S:|", ExplorerPrompt.text(workspace, ProtocolFixtures.FILE, emptyList(), store(ProtocolFixtures.FILE, "Killed"), root))
    }

    @Test
    fun `the score tooltip counts killed, survived and excluded from the same Metrics`() {
        val statuses = listOf(MutantStatus.Killed, MutantStatus.Timeout, MutantStatus.Survived, MutantStatus.NoCoverage, MutantStatus.NoCoverage, MutantStatus.Ignored, MutantStatus.CompileError)
        val label = ExplorerModel.label(Metrics.of(statuses), HistoryEntry(runId = "r1"), Thresholds(high = 80, low = 60))
        assertEquals("2 killed / 3 survived / 1 excluded", label.tooltip)
    }

    private class FakeLog {
        val logged = mutableListOf<Pair<String, Throwable>>()
        fun log(message: String, error: Throwable) { logged += message to error }
    }

    @Test
    fun `a missing prompt template names what to add and offers Open config`() {
        val error = assertThrows(PromptTemplateMissing::class.java) {
            ExplorerPrompt.text(Workspace(name = "app"), ProtocolFixtures.FILE, emptyList(), store(ProtocolFixtures.FILE, "Killed"), root)
        }
        val failure = ExplorerPrompt.failure(error, FakeLog()::log)
        assertTrue(failure.offerOpenConfig)
        assertTrue("prompts" in failure.message, failure.message)
        assertTrue("Add" in failure.message, failure.message)
    }

    @Test
    fun `an exception with no message shows no class name to the user`() {
        val failure = ExplorerPrompt.failure(IllegalStateException(), FakeLog()::log)
        assertFalse("Exception" in failure.message, failure.message)
        assertFalse("java." in failure.message, failure.message)
        assertTrue("IDE log" in failure.message, failure.message)
        assertFalse(failure.offerOpenConfig)
    }

    @Test
    fun `a prompt error keeps its readable message`() {
        assertEquals("No mutation config", ExplorerPrompt.failure(PromptException("No mutation config"), FakeLog()::log).message)
    }

    @Test
    fun `the original exception goes to the logger`() {
        val log = FakeLog()
        val error = IllegalStateException()
        ExplorerPrompt.failure(error, log::log)
        assertEquals(1, log.logged.size)
        assertSame(error, log.logged.single().second)
    }

    @Test
    fun `a missing report file says to run mutation testing first`() {
        assertEquals("No report yet; run mutation testing first", ExplorerPrompt.reportMissing(root.resolve("absent.json")))
    }

    @Test
    fun `an existing report file is not reported missing`() {
        val file = Files.writeString(root.resolve("r.json"), "{}")
        assertNull(ExplorerPrompt.reportMissing(file))
    }
}
