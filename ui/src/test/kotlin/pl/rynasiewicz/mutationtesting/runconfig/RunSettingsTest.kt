package pl.rynasiewicz.mutationtesting.runconfig

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.LayerSource
import java.nio.file.Files
import java.nio.file.Path

class RunSettingsTest {
    @TempDir
    lateinit var root: Path

    private val full = RunSettings(workspace = "app", target = "lib/a", tests = "test/a_test.dart", sample = 5, nested = true, timeout = 30, jobs = 2, mutants = "1,2", subset = true)

    @Test
    fun `write then read gives an equal object`() {
        assertEquals(full, RunSettings.fromMap(full.toMap()))
    }

    @Test
    fun `an absent field stays absent after a round trip`() {
        val sparse = RunSettings(workspace = "app")
        assertEquals(setOf("workspace"), sparse.toMap().keys)
        assertEquals(sparse, RunSettings.fromMap(sparse.toMap()))
    }

    @Test
    fun `the layer holds only the workspace name and the overrides it sets`() {
        val layer = RunSettings(workspace = "app", sample = 5).layer()!!
        assertEquals(LayerSource.RUN_CONFIGURATION, layer.source)
        val workspace = layer.tree["workspaces"].single()
        assertEquals("app", workspace["name"].asText())
        assertEquals(5, workspace["defaults"]["sample"].asInt())
        assertFalse(workspace["defaults"].has("timeout"))
    }

    @Test
    fun `no workspace gives no layer`() {
        assertEquals(null, RunSettings().layer())
    }

    private fun writeConfig(local: String? = null) {
        Files.writeString(
            root.resolve(ConfigFiles.COMMITTED),
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":".","adapter":{"run":["x"]},"defaults":{"sample":3,"jobs":4}}]}""",
        )
        local?.let { Files.writeString(root.resolve(ConfigFiles.LOCAL), it) }
    }

    @Test
    fun `a set value overrides the local file and an unset one does not`() {
        writeConfig(local = """{"workspaces":[{"name":"app","defaults":{"sample":7,"jobs":8}}]}""")
        val merged = ConfigLoader.load(root, listOfNotNull(RunSettings(workspace = "app", sample = 9).layer()))
        val defaults = merged.config!!.workspaces!!.single().defaults!!
        assertEquals(9, defaults.sample)
        assertEquals(8, defaults.jobs)
    }

    @Test
    fun `target and tests expand variables by the argv rules`() {
        writeConfig()
        val load = ConfigLoader.load(root, emptyList())
        val request = RunRequest.of(RunSettings(workspace = "app", target = "\${workspaceRoot}/lib"), load.config!!, root) { null }
        assertTrue(request.target!!.endsWith("/lib") || request.target!!.endsWith("\\lib"))
    }

    @Test
    fun `an unknown variable in the target is an error naming it`() {
        writeConfig()
        val load = ConfigLoader.load(root, emptyList())
        val error = runCatching { RunRequest.of(RunSettings(workspace = "app", target = "\${nope}"), load.config!!, root) { null } }.exceptionOrNull()
        assertTrue(error!!.message!!.contains("nope"))
    }

    @Test
    fun `a sampled run carries its sample size so it is labelled sampled`() {
        writeConfig()
        val load = ConfigLoader.load(root, listOfNotNull(RunSettings(workspace = "app", sample = 5).layer()))
        assertEquals(5, RunRequest.of(RunSettings(workspace = "app"), load.config!!, root) { null }.sampleSize)
    }

    @Test
    fun `a rerun carries its mutant ids and subset flag into the request`() {
        writeConfig()
        val load = ConfigLoader.load(root, emptyList())
        val request = RunRequest.of(RunSettings(workspace = "app", target = "lib/a.dart", mutants = "1,2", subset = true), load.config!!, root) { null }
        assertEquals("1,2", request.variables["mutants"])
        assertTrue(request.subset)
        assertFalse(RunRequest.of(RunSettings(workspace = "app"), load.config!!, root) { null }.subset)
    }
}
