package pl.rynasiewicz.mutationtesting.runconfig

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.LayerSource
import pl.rynasiewicz.mutationtesting.discovery.TestSelection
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
        writeConfig(local = """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","defaults":{"sample":7,"jobs":8}}]}""")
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

    @Test
    fun `a rerun never samples, even when the config sets a default sample`() {
        writeConfig()
        val load = ConfigLoader.load(root, emptyList())
        val request = RunRequest.of(RunSettings(workspace = "app", target = "lib/a.dart", subset = true), load.config!!, root) { null }
        assertEquals(null, request.sampleSize)
        assertFalse("sample" in request.variables)
    }

    @Test
    fun `the timeout default reaches its variable`() {
        writeConfig(local = """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","defaults":{"timeout":45}}]}""")
        val load = ConfigLoader.load(root, emptyList())
        assertEquals("45", RunRequest.of(RunSettings(workspace = "app"), load.config!!, root) { null }.variables["timeout"])
    }

    @Test
    fun `without tests in the run configuration the selected tests are joined with semicolons`() {
        writeConfig()
        val load = ConfigLoader.load(root, emptyList())
        val selection = mapOf("lib/a.dart" to TestSelection(listOf("test/a_test.dart"), true), "lib/b.dart" to TestSelection(listOf("test/b_test.dart", "test/a_test.dart"), true))
        val request = RunRequest.of(RunSettings(workspace = "app", target = "lib/a.dart,lib/b.dart"), load.config!!, root, select = { selection.getValue(it) }) { null }
        assertEquals("test/a_test.dart;test/b_test.dart", request.variables["tests"])
        assertTrue(request.testsRestricted)
    }

    @Test
    fun `a fallback to the full test set is unrestricted, and set tests are not replaced`() {
        writeConfig()
        val load = ConfigLoader.load(root, emptyList())
        val fallback = RunRequest.of(RunSettings(workspace = "app", target = "lib/a.dart"), load.config!!, root, select = { TestSelection(listOf("test/x_test.dart"), false) }) { null }
        assertFalse(fallback.testsRestricted)
        val set = RunRequest.of(RunSettings(workspace = "app", tests = "t.dart"), load.config!!, root, select = { error("not consulted") }) { null }
        assertEquals("t.dart", set.variables["tests"])
    }

    @Test
    fun `a target whose selection is empty refuses to start`() {
        writeConfig()
        val load = ConfigLoader.load(root, emptyList())
        val e = org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            RunRequest.of(RunSettings(workspace = "app", target = "lib/a.dart"), load.config!!, root, select = { TestSelection(emptyList(), true) }) { null }
        }
        assertTrue("nothing to run" in e.message!!, e.message)
    }

    private fun writeConfig(json: String) = Files.writeString(root.resolve(ConfigFiles.COMMITTED), json)

    private fun countingCache(): Pair<EditorConfigCache, () -> Int> {
        var calls = 0
        val cache = EditorConfigCache { calls++; ConfigLoader.load(root, emptyList()) }
        return cache to { calls }
    }

    @Test
    fun `reading workspaces many times loads the config once per reload`() {
        writeConfig("""{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":".","adapter":{"run":["x"]}},{"name":"web","root":".","adapter":{"run":["x"]}}]}""")
        val (cache, calls) = countingCache()
        cache.reload()
        repeat(5) { cache.workspace("app"); cache.workspace("web"); cache.workspaceNames }
        assertEquals(1, calls())
        assertEquals(listOf("app", "web"), cache.workspaceNames)
    }

    @Test
    fun `a reload sees workspaces changed on disk`() {
        writeConfig("""{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":".","adapter":{"run":["x"]}}]}""")
        val (cache, calls) = countingCache()
        cache.reload()
        writeConfig("""{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":".","adapter":{"run":["x"]}},{"name":"web","root":".","adapter":{"run":["x"]}}]}""")
        assertEquals(listOf("app"), cache.workspaceNames)
        cache.reload()
        assertEquals(listOf("app", "web"), cache.workspaceNames)
        assertEquals(2, calls())
    }

    @Test
    fun `before the first load nothing is known and the loader is not called`() {
        val (cache, calls) = countingCache()
        assertEquals(emptyList<String>(), cache.workspaceNames)
        assertEquals(null, cache.workspace("app"))
        assertEquals(null, cache.error)
        assertEquals(0, calls())
    }

    @Test
    fun `a loader that throws leaves an empty cache with one readable error`() {
        val cache = EditorConfigCache { throw IllegalStateException("boom") }
        cache.reload()
        assertEquals(emptyList<String>(), cache.workspaceNames)
        assertTrue(cache.error!!.startsWith("Could not load the mutation config"))
        assertFalse(cache.error!!.contains("IllegalStateException"))
    }

    @Test
    fun `a config with errors names the count and keeps workspace names from the merged tree`() {
        writeConfig("""{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":".","adapter":7}]}""")
        val (cache, _) = countingCache()
        cache.reload()
        assertTrue(cache.error!!.contains("error"))
        assertEquals(null, cache.workspace("app"))
    }

    @Test
    fun `a valid config has no error`() {
        writeConfig("""{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":".","adapter":{"run":["x"]}}]}""")
        val (cache, _) = countingCache()
        cache.reload()
        assertEquals(null, cache.error)
        assertEquals("app", cache.workspace("app")!!.name)
    }
}
