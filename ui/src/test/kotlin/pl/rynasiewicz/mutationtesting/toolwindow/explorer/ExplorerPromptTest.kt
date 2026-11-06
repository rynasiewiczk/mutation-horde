package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.Metrics
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.Reconciler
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
        store.record(Reconciler.reconcile(emptyList(), report, false), report, invalid = false, stableIds = true, sampleSize = null, target = target)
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
    fun `no survivors renders an empty string`() {
        assertEquals("S:|", ExplorerPrompt.text(workspace, ProtocolFixtures.FILE, emptyList(), store(ProtocolFixtures.FILE, "Killed"), root))
    }

    @Test
    fun `the score tooltip counts killed, survived and excluded from the same Metrics`() {
        val statuses = listOf(MutantStatus.Killed, MutantStatus.Timeout, MutantStatus.Survived, MutantStatus.NoCoverage, MutantStatus.NoCoverage, MutantStatus.Ignored, MutantStatus.CompileError)
        val label = ExplorerModel.label(Metrics.of(statuses), HistoryEntry(runId = "r1"), Thresholds(high = 80, low = 60))
        assertEquals("2 killed / 3 survived / 1 excluded", label.tooltip)
    }
}
