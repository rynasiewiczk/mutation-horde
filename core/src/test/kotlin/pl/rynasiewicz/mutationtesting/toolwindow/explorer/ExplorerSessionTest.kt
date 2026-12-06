package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.LocatedError
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.discovery.DiscoveredTarget
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.nio.file.Path

class ExplorerSessionTest {
    private val project = Path.of("proj").toAbsolutePath()
    private val test = RelatedTest("test/a_test.dart", listOf("import"))

    private object NoRuns : RunHistory {
        override val entries: List<HistoryEntry> = emptyList()
        override fun report(entry: HistoryEntry): MutationReport = error("no runs")
    }

    private fun view(name: String, vararg paths: String) =
        WorkspaceView(name, Discovery(paths.map { DiscoveredTarget(it, listOf(test)) }, emptyList()), NoRuns, emptyMap(), false, Thresholds(), null)

    private fun config(vararg names: String) =
        MutationConfig(workspaces = names.map { Workspace(name = it, root = ".", adapter = Adapter(run = listOf("x"))) })

    private fun session(
        views: List<WorkspaceView>,
        config: MutationConfig? = config(*views.map { it.name }.toTypedArray()),
        trusted: Boolean = true,
        errors: List<LocatedError> = emptyList(),
        refusal: String? = null,
        notice: String? = null,
    ) = ExplorerSession(trusted, errors, refusal, notice, config, views, project)

    private fun firstRun(s: ExplorerSession, searching: Boolean = false) =
        FirstRunView.of(FirstRunView.Inputs(project, s.firstRun, s.roots.isEmpty(), searching))

    @Test
    fun `with no runs the roots list the workspace and no first-run text replaces the tree`() {
        val s = session(listOf(view("app", "lib/a.dart")))
        assertEquals(listOf("app"), s.roots.map { it.workspace })
        assertNull(firstRun(s))
        assertFalse(s.firstRun.hasRuns)
    }

    @Test
    fun `one workspace and many workspaces give one root each, in order`() {
        assertEquals(listOf("app"), session(listOf(view("app", "lib/a.dart"))).roots.map { it.workspace })
        val many = session(listOf(view("app", "lib/a.dart"), view("web", "lib/b.dart")))
        assertEquals(listOf("app", "web"), many.roots.map { it.workspace })
        assertEquals(listOf("lib/b.dart"), many.roots[1].targets.map { it.path })
        assertEquals("web", many.view("web")?.name)
        assertNull(many.view("none"))
    }

    @Test
    fun `untrusted lists no targets, whatever the config holds`() {
        val s = session(listOf(view("app", "lib/a.dart")), trusted = false)
        assertTrue(s.roots.isEmpty())
        assertEquals(FirstRunView.State.UNTRUSTED, firstRun(s)?.state)
        assertNull(s.view("app"))
    }

    @Test
    fun `a config error gives the config-errors view and a newer config the version-refusal one`() {
        val error = listOf(LocatedError("/", "bad value", null))
        val broken = session(emptyList(), config = null, errors = error)
        assertTrue(broken.roots.isEmpty())
        assertEquals(FirstRunView.State.CONFIG_ERRORS, firstRun(broken)?.state)
        val newer = session(emptyList(), config = null, errors = error, refusal = "version 9 is newer than this plugin")
        assertEquals(FirstRunView.State.NEWER_CONFIG, firstRun(newer)?.state)
    }

    @Test
    fun `the whole load is one value, so a reader never sees trust from one load and roots from another`() {
        val s = session(listOf(view("app", "lib/a.dart")), notice = "update available")
        assertEquals("update available", s.updateNotice)
        assertTrue(s.firstRun.trusted)
        assertEquals(s.roots, ExplorerModel.roots(listOf(view("app", "lib/a.dart"))))
    }

    @Test
    fun `new dismissals re-badge the roots and keep everything else`() {
        val s = session(listOf(view("app", "lib/a.dart")), notice = "n")
        val after = s.withDismissed { setOf("k-$it") }
        assertEquals(setOf("k-app"), after.view("app")?.dismissed)
        assertEquals("n", after.updateNotice)
        assertEquals(after.roots, ExplorerModel.roots(listOf(view("app", "lib/a.dart").copy(dismissed = setOf("k-app")))))
        assertEquals(emptySet<String>(), s.view("app")?.dismissed)
    }

    @Test
    fun `the snapshot carries no function of its own, the I-O-backed ones are named WorkspaceView fields`() {
        val fields = ExplorerSession::class.java.declaredFields
        assertFalse(fields.any { Function::class.java.isAssignableFrom(it.type) })
        assertFalse(fields.any { it.type.name.startsWith("com.intellij") })
        assertEquals(setOf("sourceHashes", "deps"), WorkspaceView::class.java.declaredFields.filter { Function::class.java.isAssignableFrom(it.type) }.map { it.name }.toSet())
    }

    @Test
    fun `workspace lookups come from the loaded config`() {
        val s = session(listOf(view("app", "lib/a.dart")))
        assertEquals("app", s.workspace("app")?.name)
        assertEquals(listOf("x"), s.adapterOf("app")?.run)
        assertNull(s.adapterOf("none"))
        assertEquals(project, s.workspaceRoot("app"))
    }

    @Test
    fun `before the first load the session claims nothing`() {
        val empty = ExplorerSession.empty(project)
        assertEquals(FirstRunView.Loaded.NONE, empty.firstRun)
        assertTrue(empty.roots.isEmpty())
        assertNull(empty.updateNotice)
    }
}
