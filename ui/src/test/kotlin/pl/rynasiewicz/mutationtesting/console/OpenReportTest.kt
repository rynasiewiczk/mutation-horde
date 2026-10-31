package pl.rynasiewicz.mutationtesting.console

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Display
import pl.rynasiewicz.mutationtesting.config.ReportStatus
import pl.rynasiewicz.mutationtesting.config.Results
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.Metrics
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.Reconciler
import java.nio.file.Files
import java.nio.file.Path

class OpenReportTest {
    @TempDir
    lateinit var dir: Path

    private val workspace = Workspace(name = "app", storage = Storage(reports = "runs", reportName = "{runId}.json"))

    private fun write(tree: ObjectNode, name: String = "report.json"): Path =
        dir.resolve("elsewhere").also(Files::createDirectories).resolve(name).also { Files.writeString(it, ConfigJson.mapper.writeValueAsString(tree)) }

    private fun open(file: Path, ws: Workspace = workspace) = OpenReport.open(file, ws, dir.resolve("ws"))

    private fun withKey(key: String): ObjectNode {
        val tree = ProtocolFixtures.report("2")
        val files = tree["files"] as ObjectNode
        files.set<ObjectNode>(key, files.remove(ProtocolFixtures.FILE))
        return tree
    }

    private fun live(report: MutationReport, ws: Workspace = workspace): List<SmEvent> {
        val events = mutableListOf<SmEvent>()
        val converter = SmEventConverter(ws) { events += it }
        converter.start()
        converter.finish(RunEnd.Reconciled(Reconciler.reconcile(emptyList(), report, sampled = false), invalid = false, sampleSize = null))
        return events
    }

    private fun opened(file: Path, ws: Workspace = workspace) = open(file, ws) as OpenedReport.Opened

    @Test
    fun `a report gives the same events as a live run without events, plus the from-file label`() {
        val tree = ProtocolFixtures.report("2")
        val opened = opened(write(tree))
        assertEquals(SmEvent.RootLabel(OpenReport.FROM_FILE), opened.events.last())
        assertEquals(live(MutationReport.read(tree)), opened.events.dropLast(1))
    }

    @ParameterizedTest
    @ValueSource(strings = ["1", "2"])
    fun `schema versions 1 and 2 are accepted`(version: String) {
        assertTrue(open(write(ProtocolFixtures.report(version))) is OpenedReport.Opened)
    }

    @Test
    fun `an invalid report is rejected`() {
        val tree = ProtocolFixtures.report("2").also { it.remove("files") }
        assertTrue(open(write(tree)) is OpenedReport.Rejected)
        Files.writeString(dir.resolve("broken.json"), "{not json")
        assertTrue(open(dir.resolve("broken.json")) is OpenedReport.Rejected)
    }

    @Test
    fun `a Pending mutant is rejected`() {
        assertTrue(open(write(ProtocolFixtures.report("2", ProtocolFixtures.mutant("1", 1, "Pending")))) is OpenedReport.Rejected)
    }

    @ParameterizedTest
    @ValueSource(strings = ["../outside.dart", "lib/../../outside.dart", "/etc/a.dart", "C:/a.dart", "c:/a.dart", "lib\\a.dart", "LIB/../../a.dart"])
    fun `a key escaping the workspace is rejected`(key: String) {
        val result = open(write(withKey(key)))
        assertTrue(result is OpenedReport.Rejected, key)
    }

    @ParameterizedTest
    @ValueSource(strings = ["file:///etc/a.dart", "file:lib/a.dart", "FILE:/C:/a.dart", "", ".", "./", "lib/./a.dart", "lib//a.dart"])
    fun `a URI, empty or dot key is rejected`(key: String) {
        val result = open(write(withKey(key)))
        assertTrue(result is OpenedReport.Rejected, key)
    }

    @Test
    fun `two keys differing only in case alias one file and are rejected`() {
        val tree = withKey("lib/a.dart")
        val files = tree["files"] as ObjectNode
        files.set<ObjectNode>("LIB/A.dart", files["lib/a.dart"].deepCopy())
        assertTrue(open(write(tree)) is OpenedReport.Rejected)
    }

    @Test
    fun `the score equals the report's metrics`() {
        val tree = ProtocolFixtures.report("2", ProtocolFixtures.mutant("1", 1, "Killed"), ProtocolFixtures.mutant("2", 2, "Survived"))
        val opened = opened(write(tree))
        assertEquals(Metrics.of(listOf(MutantStatus.Killed, MutantStatus.Survived)), opened.run.metrics)
        assertTrue(opened.events.contains(SmEvent.Output("Mutation score: 50.00%, low")), opened.events.toString())
    }

    @Test
    fun `a stored history entry beside the report labels it sampled`() {
        val file = write(ProtocolFixtures.report("2"))
        Files.writeString(Path.of(file.toString() + HistoryStore.ENTRY_SUFFIX), ConfigJson.mapper.writeValueAsString(HistoryEntry(sampled = true, sampleSize = 20)))
        val opened = opened(file)
        assertEquals(SmEvent.RootLabel(OpenReport.FROM_FILE_SAMPLED), opened.events.last())
        assertTrue(opened.events.any { it is SmEvent.Output && it.text.contains("(sampled, 20 mutants)") })
    }

    @Test
    fun `a custom statusMap changes icons, not the score`() {
        val tree = ProtocolFixtures.report("2", ProtocolFixtures.mutant("1", 1, "Killed"), ProtocolFixtures.mutant("2", 2, "Survived"))
        val custom = workspace.copy(results = Results(statusMap = mapOf(ReportStatus.Survived to Display.IGNORED)))
        val plain = opened(write(tree))
        val mapped = opened(write(tree, "again.json"), custom)
        val display = { o: OpenedReport.Opened -> o.events.filterIsInstance<SmEvent.TestFinished>().map { it.display } }
        assertEquals(listOf(Display.PASSED, Display.FAILED), display(plain))
        assertEquals(listOf(Display.PASSED, Display.IGNORED), display(mapped))
        assertEquals(plain.events.filterIsInstance<SmEvent.Output>().filter { it.text.startsWith("Mutation score") }, mapped.events.filterIsInstance<SmEvent.Output>().filter { it.text.startsWith("Mutation score") })
    }

    @Test
    fun `mutant locations resolve against the chosen workspace, not the report's directory`() {
        val opened = opened(write(ProtocolFixtures.report("2")))
        val resolved = opened.paths.resolve(ProtocolFixtures.FILE)
        assertEquals(dir.resolve("ws").resolve("lib/a.dart").toAbsolutePath().normalize(), resolved)
    }

    @Test
    fun `opening writes no history`() {
        opened(write(ProtocolFixtures.report("2")))
        assertFalse(Files.exists(dir.resolve("ws").resolve("runs")))
    }
}
