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
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":".","adapter":{"run":["x","${'$'}{sample}"],"capabilities":["sample"]},"defaults":{"sample":3,"jobs":4}}]}""",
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
    fun `a default sample is ignored for an adapter that does not declare sample`() {
        Files.writeString(
            root.resolve(ConfigFiles.COMMITTED),
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":".","adapter":{"run":["x"]},"defaults":{"sample":3}}]}""",
        )
        val load = ConfigLoader.load(root, emptyList())
        val request = RunRequest.of(RunSettings(workspace = "app"), load.config!!, root) { null }
        assertEquals(null, request.sampleSize)
        assertFalse("sample" in request.variables)
    }

    @Test
    fun `the sample help says per file and the timeout comment is one sentence`() {
        assertTrue(RunEditorComments.SAMPLE.contains("per file"), RunEditorComments.SAMPLE)
        assertTrue(pl.rynasiewicz.mutationtesting.config.ConfigLabels.forPointer("/workspaces/0/defaults/sample")!!.help.contains("per file"))
        assertEquals(1, RunEditorComments.TIMEOUT.split(". ").size - 1)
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
    fun `only a run with the re-run text is a single-mutant run, a multi-id rerun is not`() {
        writeConfig()
        val config = ConfigLoader.load(root, emptyList()).config!!
        val one = RunRequest.of(RunSettings(workspace = "app", target = "lib/a.dart", mutants = "m1", rerunOriginal = "+", rerunFlaky = listOf("t")), config, root) { null }
        assertEquals(pl.rynasiewicz.mutationtesting.controller.RerunTarget("m1", "+", listOf("t")), one.rerun)
        assertEquals(null, RunRequest.of(RunSettings(workspace = "app", target = "lib/a.dart", mutants = "1,2", subset = true), config, root) { null }.rerun)
        assertEquals(null, RunRequest.of(RunSettings(workspace = "app", rerunOriginal = "+"), config, root) { null }.rerun)
    }

    @Test
    fun `an empty sample field uses the config default sample`() {
        writeConfig(local = """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","defaults":{"sample":20}}]}""")
        val load = ConfigLoader.load(root, listOfNotNull(RunSettings(workspace = "app", sample = null).layer()))
        assertEquals(20, RunRequest.of(RunSettings(workspace = "app"), load.config!!, root) { null }.sampleSize)
        assertTrue(RunEditorComments.SAMPLE.contains("config"), RunEditorComments.SAMPLE)
        assertFalse(RunEditorComments.SAMPLE.contains("Empty runs them all"), RunEditorComments.SAMPLE)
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

class NestedChoiceTest {
    @Test
    fun `each choice round-trips to the stored value`() {
        assertEquals(null, NestedChoice.DEFAULT.stored)
        assertEquals(true, NestedChoice.YES.stored)
        assertEquals(false, NestedChoice.NO.stored)
        for (choice in NestedChoice.entries) assertEquals(choice, NestedChoice.of(choice.stored))
        for (choice in NestedChoice.entries) {
            val map = RunSettings(workspace = "app", nested = choice.stored).toMap()
            assertEquals(choice.stored, RunSettings.fromMap(map).nested)
        }
    }

    @Test
    fun `stored legacy values load as the matching choice`() {
        assertEquals(NestedChoice.DEFAULT, NestedChoice.of(RunSettings.fromMap(mapOf("workspace" to "app")).nested))
        assertEquals(NestedChoice.YES, NestedChoice.of(RunSettings.fromMap(mapOf("nested" to "true")).nested))
        assertEquals(NestedChoice.NO, NestedChoice.of(RunSettings.fromMap(mapOf("nested" to "false")).nested))
        assertEquals(mapOf("nested" to "true"), RunSettings(nested = NestedChoice.YES.stored).toMap())
        assertEquals(emptyMap<String, String>(), RunSettings(nested = NestedChoice.DEFAULT.stored).toMap())
    }

    @Test
    fun `the nested comment means subfolders, not higher-order mutation`() {
        assertTrue(RunEditorComments.NESTED.contains("subfolders"), RunEditorComments.NESTED)
        assertFalse(RunEditorComments.NESTED.contains("mutated code"), RunEditorComments.NESTED)
        val context = java.nio.file.Path.of("..", "CONTEXT.md").let { if (java.nio.file.Files.exists(it)) it else java.nio.file.Path.of("CONTEXT.md") }
        assertTrue(java.nio.file.Files.readString(context).contains("**Nested**"))
    }

    @Test
    fun `a stored yes or no keeps the nested field visible without the nested gate`() {
        assertTrue(NestedChoice.visible(gate = false, choice = NestedChoice.YES))
        assertTrue(NestedChoice.visible(gate = false, choice = NestedChoice.NO))
        assertFalse(NestedChoice.visible(gate = false, choice = NestedChoice.DEFAULT))
        assertTrue(NestedChoice.visible(gate = true, choice = NestedChoice.DEFAULT))
        assertFalse(NestedChoice.visible(gate = false, choice = null))
    }

    @Test
    fun `labels are words, not booleans or blanks`() {
        assertEquals(listOf("Default", "Yes", "No"), NestedChoice.entries.map { it.toString() })
    }

    @Test
    fun `every field comment is a sentence`() {
        for (c in listOf(RunEditorComments.TESTS, RunEditorComments.SAMPLE, RunEditorComments.NESTED, RunEditorComments.JOBS)) {
            assertTrue(c.isNotBlank() && c.endsWith("."), c)
        }
    }
}

class TargetChoicesErrorTest {
    private val workspace = pl.rynasiewicz.mutationtesting.config.Workspace(
        adapter = pl.rynasiewicz.mutationtesting.config.Adapter(listTargets = listOf("list")),
    )
    private val outcomes = listOf(
        pl.rynasiewicz.mutationtesting.controller.CaptureOutcome.Failed(3, listOf("dart", "run", "list_targets")),
        pl.rynasiewicz.mutationtesting.controller.CaptureOutcome.TimedOut(listOf("dart", "run", "list_targets")),
        pl.rynasiewicz.mutationtesting.controller.CaptureOutcome.Printed("""{"path":"RAWOUT"}"""),
        pl.rynasiewicz.mutationtesting.controller.CaptureOutcome.ConfigProblem("unknown variable \${nope}"),
    )

    @Test
    fun `a load-targets failure shows a sentence and keeps raw output in the details`() {
        for (outcome in outcomes) {
            val choices = TargetChoices.of(workspace, { true }, { outcome }, { error("not called") })
            val error = choices.error!!
            assertTrue(error.endsWith("."), error)
            for (raw in listOf("list_targets", "RAWOUT", "\${", "code 3", "Exception")) assertFalse(error.contains(raw), error)
            assertFalse(choices.details.isNullOrBlank())
        }
        val details = outcomes.map { TargetChoices.of(workspace, { true }, { it }, { error("not called") }).details!! }
        assertTrue(details[0].contains("3") && details[0].contains("Command: dart run list_targets"), details[0])
        assertTrue(details[1].contains("dart run list_targets"))
        assertTrue(details[2].contains("RAWOUT"))
        assertTrue(details[3].contains("\${nope}"))
    }

    @Test
    fun `the re-run text and flaky tests survive the string map, including separators in their text`() {
        val s = RunSettings(workspace = "ws", mutants = "m1", rerunOriginal = "a, \${'$'}{b};c  ", rerunFlaky = listOf("t/a_test.dart: x, y", "z"))
        assertEquals(s, RunSettings.fromMap(s.toMap()))
        assertEquals(emptyList<String>(), RunSettings.fromMap(RunSettings(workspace = "ws", rerunFlaky = emptyList()).toMap()).rerunFlaky)
        assertEquals(null, RunSettings.fromMap(RunSettings(workspace = "ws").toMap()).rerunOriginal)
    }

    @Test
    fun `a run configuration saved with extraArgv and no re-run text is flagged legacy`() {
        val legacy = RunSettings.fromMap(mapOf("workspace" to "ws", "mutants" to "m1", "extraArgv" to "--mutant"))
        assertTrue(legacy.legacyRerun)
        assertFalse(RunSettings.fromMap(RunSettings(workspace = "ws", mutants = "m1", rerunOriginal = "+").toMap()).legacyRerun)
        assertFalse(RunSettings.fromMap(mapOf("workspace" to "ws")).legacyRerun)
    }
}
