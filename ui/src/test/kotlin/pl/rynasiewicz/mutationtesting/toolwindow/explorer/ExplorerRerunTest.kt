package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import java.io.File
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

class ExplorerRerunTest {
    private class FakeWriter {
        val written = mutableListOf<String>()
        fun runWizard() { written += listOf("mutation.yaml", "workspace.yaml") }
    }

    @Test
    fun `confirm writes the same files as the re-run path`() {
        val rerun = FakeWriter().also { w -> ExplorerRerun.confirmAndRun(false, { true }, w::runWizard) }
        val update = FakeWriter().also { w -> ExplorerRerun.confirmAndRun(true, { true }, w::runWizard) }
        assertEquals(rerun.written, update.written)
        assertTrue(update.written.isNotEmpty())
    }

    @Test
    fun `cancel writes nothing`() {
        val w = FakeWriter()
        assertFalse(ExplorerRerun.confirmAndRun(true, { false }, w::runWizard))
        assertTrue(w.written.isEmpty())
    }

    @Test
    fun `the update link prompt is worded for an update`() {
        var seen: ExplorerRerun.Prompt? = null
        ExplorerRerun.confirmAndRun(true, { seen = it; false }) {}
        assertTrue(seen!!.message.startsWith("Update the adapters"))
        assertTrue(ExplorerRerun.prompt(false).message.startsWith("Re-run"))
    }

    @Test
    fun `update link and re-run button reach one confirmation call site`() {
        val panel = File("src/main/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerPanel.kt").readText()
        assertEquals(1, Regex("""ExplorerRerun\.Launcher\(""").findAll(panel).count())
        assertTrue("""addAction("Update") { rerunWizard(forUpdate = true) }""" in panel)
        assertTrue("{ rerunWizard(forUpdate = false) }" in panel)
    }

    @Test
    fun `superseded action text is gone from the plugin sources`() {
        val banned = listOf("\"Open Source\"", "Mutant timeout (seconds)", "\"Jobs:\"", "timeout (s)")
        val hits = listOf(File("src/main/kotlin"), File("../core/src/main/kotlin")).asSequence().flatMap { it.walk() }.filter { it.extension == "kt" }.flatMap { f ->
            val text = f.readText()
            banned.filter { it in text }.map { "${f.name}: $it" }
        }.toList()
        assertEquals(emptyList<String>(), hits)
    }

    private class CountingOpener : () -> Unit {
        var calls = 0
        override fun invoke() { calls++ }
    }

    @Test
    fun `update and re-run both invoke the one injected opener`() {
        val opener = CountingOpener()
        val launcher = ExplorerRerun.Launcher(confirm = { true }, openWizard = opener)
        assertTrue(launcher.rerun(forUpdate = true))
        assertTrue(launcher.rerun(forUpdate = false))
        assertEquals(2, opener.calls)
    }

    @Test
    fun `cancel invokes the opener zero times`() {
        val opener = CountingOpener()
        val launcher = ExplorerRerun.Launcher(confirm = { false }, openWizard = opener)
        assertFalse(launcher.rerun(forUpdate = true))
        assertFalse(launcher.rerun(forUpdate = false))
        assertEquals(0, opener.calls)
    }

    @Test
    fun `empty-state link confirms when a config file exists`() {
        val opener = CountingOpener()
        val asked = mutableListOf<ExplorerRerun.Prompt>()
        val launcher = ExplorerRerun.Launcher(confirm = { asked += it; false }, openWizard = opener)
        assertFalse(launcher.setUp(configExists = true))
        assertEquals(listOf(ExplorerRerun.prompt(false)), asked)
        assertEquals(0, opener.calls)
    }

    @Test
    fun `empty-state link without a config file opens the wizard directly`() {
        val opener = CountingOpener()
        val launcher = ExplorerRerun.Launcher(confirm = { error("no confirmation expected") }, openWizard = opener)
        assertTrue(launcher.setUp(configExists = false))
        assertEquals(1, opener.calls)
    }

    @Test
    fun `panel empty-state wizard link goes through the launcher`() {
        val panel = File("src/main/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerPanel.kt").readText()
        assertEquals(1, Regex("""WizardDialog\.show\(""").findAll(panel).count())
    }
}
