package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.discovery.DiscoveredTarget
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.nio.file.Path

/** [ExplorerSession.survivorsFor] over a real report, and the in-place rerun result a reload replaces. */
class ExplorerSessionSurvivorsTest {
    private val project = Path.of("proj").toAbsolutePath()

    private fun report(vararg ids: String): MutationReport {
        val tree = ProtocolFixtures.report("2")
        val file = (tree["files"] as ObjectNode)[ProtocolFixtures.FILE] as ObjectNode
        (file.putArray("mutants") as ArrayNode).addAll(ids.mapIndexed { i, id -> ProtocolFixtures.mutant(id, i + 1, "Survived") })
        (tree["files"] as ObjectNode).removeAll()
        (tree["files"] as ObjectNode).set<ObjectNode>("lib/a.dart", file)
        return MutationReport.read(tree)
    }

    private class FakeHistory(val entry: HistoryEntry, val report: MutationReport) : RunHistory {
        override val entries get() = listOf(entry)
        override fun report(entry: HistoryEntry) = report
    }

    private val entry = HistoryEntry(runId = "r1", target = "lib/a.dart", finishedAtMillis = 1_000_000_000_000)

    private fun session(history: RunHistory): ExplorerSession {
        val view = WorkspaceView("app", Discovery(listOf(DiscoveredTarget("lib/a.dart", listOf(RelatedTest("test/a_test.dart", listOf("import"))))), emptyList()), history, emptyMap(), false, Thresholds(high = 80, low = 60), null)
        val config = MutationConfig(workspaces = listOf(Workspace(name = "app", root = ".", adapter = Adapter(run = listOf("x")))))
        return ExplorerSession(true, emptyList(), null, null, config, listOf(view), project)
    }

    @Test
    fun `survivors of a target with a run come through as rows with no audit pane before any audit`() {
        val read = session(FakeHistory(entry, report("m1", "m2"))).survivorsFor("app", "lib/a.dart", { true })
        assertEquals(listOf("m1", "m2"), read.list.rows.map { it.mutantId })
        assertEquals(null, read.audit)
    }

    @Test
    fun `a rerun result removes only a detected mutant from the list and the next load reads the survivors afresh`() {
        val s = session(FakeHistory(entry, report("m1", "m2")))
        val loaded = s.survivorsFor("app", "lib/a.dart", { true }).list
        assertEquals(listOf("m2"), SurvivorActions.afterRerun(loaded, "m1", MutantStatus.Killed).rows.map { it.mutantId })
        assertEquals(listOf("m1", "m2"), SurvivorActions.afterRerun(loaded, "m1", MutantStatus.Survived).rows.map { it.mutantId })
        // A reload builds a new session and reads the report again, so the edit above does not outlive it.
        val reloaded = session(FakeHistory(entry, report("m1", "m2"))).survivorsFor("app", "lib/a.dart", { true }).list
        assertEquals(listOf("m1", "m2"), reloaded.rows.map { it.mutantId })
    }
}
