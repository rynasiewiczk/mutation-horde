package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Os
import java.nio.file.Path

class PrerequisiteGuideTest {
    @TempDir
    lateinit var root: Path

    private val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }
    private val pit = AdapterDescriptors.bundled().single { it.id == "pit-gradle" }

    private fun ok(stdout: String, stderr: String = "") = VersionProbe.Output.Exited(0, stdout, stderr)

    private fun probe(vararg outputs: Pair<String, VersionProbe.Output>) = VersionProbe { argv, _ ->
        outputs.toMap()[argv.first()] ?: VersionProbe.Output.NotStarted
    }

    private val allDart = probe("dart_mutant" to ok("dart_mutant 1.2.3"), "flutter" to ok("Flutter 3.38.1"))

    private fun guide(
        vararg ws: PrerequisiteGuide.Workspace,
        probe: VersionProbe = allDart,
        os: Os = Os.LINUX,
        trusted: Boolean = true,
    ) = PrerequisiteGuide(ws.toList(), os, probe) { trusted }

    private fun ws(name: String = "app", descriptor: AdapterDescriptor = dart, dir: String = name) =
        PrerequisiteGuide.Workspace(name, root.resolve(dir), descriptor)

    private fun PrerequisiteGuide.row(id: String, workspace: String = "app") =
        rows.single { it.result.prerequisite.id == id && it.workspace.name == workspace }

    @Test
    fun `one row per prerequisite per checked workspace`() {
        val g = guide(ws("a"), ws("b", pit), probe = probe())

        assertEquals(dart.prerequisites.size + pit.prerequisites.size, g.rows.size)
        assertEquals(dart.prerequisites.map { it.id }, g.rows.filter { it.workspace.name == "a" }.map { it.result.prerequisite.id })
    }

    @Test
    fun `no rows and no warning when no workspace has a descriptor`() {
        val g = guide()

        assertTrue(g.rows.isEmpty())
        assertNull(g.warning)
    }

    @Test
    fun `open docs only when docs is set`() {
        val g = guide(ws())

        assertEquals("https://pub.dev/packages/dart_mutant", g.row("dartMutant").docs)
        assertNull(g.row("adapterPubGet").docs)
    }

    @Test
    fun `copy gives the expanded argv for the current os`() {
        val linux = guide(ws(), os = Os.LINUX)
        val windows = guide(ws(), os = Os.WINDOWS)
        val adapterDir = root.resolve("app").resolve(DescriptorWorkspace.adapterDir(dart.adapter)).toString()

        assertEquals(listOf("dart", "pub", "get", "--directory", adapterDir), linux.row("adapterPubGet").command)
        assertEquals("dart.bat pub get --directory $adapterDir", windows.row("adapterPubGet").copyText)
        assertNull(linux.row("flutter").copyText)
    }

    @Test
    fun `run is offered only for runBy wizard and enabled when trusted`() {
        val g = guide(ws())

        assertNull(g.row("dartMutant").run)
        assertNull(g.row("flutter").run)
        assertEquals(PrerequisiteGuide.RunAction(true, null), g.row("adapterPubGet").run)
    }

    @Test
    fun `untrusted shows run disabled with a reason`() {
        val run = guide(ws(), trusted = false).row("adapterPubGet").run

        assertNotNull(run)
        assertFalse(run!!.enabled)
        assertEquals(PrerequisiteGuide.UNTRUSTED, run.disabledReason)
    }

    @Test
    fun `missing warns and names the prerequisite`() {
        val g = guide(ws(), probe = probe("flutter" to ok("Flutter 3.38.1")))

        assertEquals(PrerequisiteCheck.Status.MISSING, g.row("dartMutant").status)
        assertTrue(g.warning!!.contains(dart.prerequisites.single { it.id == "dartMutant" }.description))
    }

    @Test
    fun `too old warns`() {
        val g = guide(ws("j", pit), probe = probe("java" to ok("", "openjdk version \"17.0.2\"")))

        assertEquals(PrerequisiteCheck.Status.TOO_OLD, g.row("java", "j").status)
        assertNotNull(g.warning)
    }

    @Test
    fun `will run in setup does not warn`() {
        val g = guide(ws())

        assertEquals(PrerequisiteCheck.Status.WILL_RUN_IN_SETUP, g.row("adapterPubGet").status)
        assertNull(g.warning)
    }

    @Test
    fun `same prerequisite in two workspaces gives two rows with distinct argv`() {
        val g = guide(ws("a"), ws("b"))

        assertNotEquals(g.row("adapterPubGet", "a").command, g.row("adapterPubGet", "b").command)
    }
}
