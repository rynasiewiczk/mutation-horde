package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ConfigOverviewTest {
    @TempDir
    lateinit var root: Path

    private val committed get() = root.resolve(ConfigFiles.COMMITTED)
    private val local get() = root.resolve(ConfigFiles.LOCAL)

    private fun write(path: Path, text: String) = Files.writeString(path, text.trimIndent().replace('\'', '"'))

    private fun overview() = ConfigOverview.of(ConfigLoader.load(root, extraLayers = emptyList()))

    private fun rows() = (overview() as ConfigOverview.Values).rows.associateBy { it.pointer }

    private fun writeBoth() {
        write(
            committed,
            """
            {
              'configVersion': 1,
              'protocolVersion': 1,
              'workspaces': [{
                'name': 'app',
                'root': 'mobile/app',
                'adapter': {
                  'run': ['bash', 'run.sh'],
                  'windows': { 'env': { 'BASH': '${'$'}{env:GIT_BASH}' } }
                },
                'defaults': { 'sample': 30, 'timeout': 120 }
              }]
            }
            """,
        )
        write(
            local,
            """
            {
              'workspaces': [{
                'name': 'app',
                'defaults': { 'timeout': 60 }
              }]
            }
            """,
        )
    }

    @Test
    fun `each leaf shows the layer that set it and where`() {
        writeBoth()
        val rows = rows()
        val sample = rows.getValue("/workspaces/0/defaults/sample")
        assertEquals("30", sample.value)
        assertEquals(LayerSource.COMMITTED, sample.source)
        assertEquals(FileLocation(committed, 11, 29), sample.location)
        val killed = rows.getValue("/workspaces/0/results/statusMap/Killed")
        assertEquals(LayerSource.DEFAULTS, killed.source)
        assertNull(killed.location)
    }

    @Test
    fun `a value set in two layers shows the winning one`() {
        writeBoth()
        val timeout = rows().getValue("/workspaces/0/defaults/timeout")
        assertEquals("60", timeout.value)
        assertEquals(LayerSource.LOCAL, timeout.source)
        assertEquals(local, timeout.location!!.file)
        assertEquals(4, timeout.location!!.line)
    }

    @Test
    fun `an argv is one row`() {
        writeBoth()
        assertEquals("[\"bash\",\"run.sh\"]", rows().getValue("/workspaces/0/adapter/run").value)
    }

    @Test
    fun `values from an OS override say so`() {
        writeBoth()
        val rows = rows()
        assertEquals(Os.WINDOWS, rows.getValue("/workspaces/0/adapter/windows/env/BASH").osOverride)
        assertNull(rows.getValue("/workspaces/0/adapter/run").osOverride)
    }

    @Test
    fun `env references are shown unexpanded`() {
        writeBoth()
        assertEquals("\"\${env:GIT_BASH}\"", rows().getValue("/workspaces/0/adapter/windows/env/BASH").value)
    }

    @Test
    fun `labels name the layer and the line`() {
        writeBoth()
        val rows = rows()
        assertEquals(".mutation-controller.local.json:4", rows.getValue("/workspaces/0/defaults/timeout").sourceLabel)
        assertEquals("built-in default", rows.getValue("/workspaces/0/results/statusMap/Killed").sourceLabel)
    }

    @Test
    fun `an invalid config shows its errors instead of values`() {
        write(committed, "{ 'configVersion': 2, 'protocolVersion': 1, 'workspaces': [] }")
        val overview = overview()
        assertTrue(overview is ConfigOverview.Errors)
        assertFalse((overview as ConfigOverview.Errors).errors.isEmpty())
    }

    @Test
    fun `saving a config file reloads the page, other files do not`() {
        assertTrue(ConfigOverview.needsReload(listOf("src/a.kt", ".mutation-controller.local.json")))
        assertTrue(ConfigOverview.needsReload(listOf(".mutation-controller.json")))
        assertFalse(ConfigOverview.needsReload(listOf("build.gradle.kts")))
    }

    @Test
    fun `the page is never modified`() {
        val page = ConfigOverviewConfigurable(load = { ConfigLoader.load(root, emptyList()) })
        assertFalse(page.isModified)
    }
}
