package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigMerge
import pl.rynasiewicz.mutationtesting.config.ConfigSchema
import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import pl.rynasiewicz.mutationtesting.discovery.Glob
import java.nio.file.Files
import java.nio.file.Path

/** [ConfigGenerator.generate] for a model the test expects to be accepted. */
fun generated(model: ObjectNode): GeneratedConfig =
    ConfigGenerator.generate(model) as? GeneratedConfig ?: error("refused: ${ConfigGenerator.generate(model)}")

class ConfigGeneratorTest {
    @TempDir
    lateinit var tmp: Path

    private val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }
    private val pit = AdapterDescriptors.bundled().single { it.id == "pit-gradle" }

    /** A wizard model as the user confirmed it: a descriptor's workspace plus the asked values. */
    private fun model(
        descriptor: AdapterDescriptor = dart,
        jobs: Int = 3,
        timeout: Int? = 120,
        edit: (ObjectNode) -> Unit = {},
    ): ObjectNode {
        val answers = descriptor.questions.associate { it.id to "x" } + DescriptorWorkspace.defaultAnswers(descriptor, Path.of("."))
        val generated = DescriptorWorkspace.generate(descriptor, "app", ".", answers)
        // The wizard's model carries every built-in default; the generator trims them.
        val wrapper = ConfigJson.mapper.createObjectNode().also { it.putArray("workspaces").add(generated) }
        val workspace = ConfigMerge.merge(BuiltInDefaults.tree, listOf(wrapper))["workspaces"][0] as ObjectNode
        val defaults = workspace.with("defaults").put("jobs", jobs)
        if (timeout != null) defaults.put("timeout", timeout)
        edit(workspace)
        return ConfigJson.mapper.createObjectNode().put("configVersion", ConfigVersionGuard.CURRENT).put("protocolVersion", 1)
            .also { it.putArray("workspaces").add(workspace) }
    }

    private fun ObjectNode.workspace(): JsonNode = this["workspaces"][0]

    @Test
    fun `values equal to the built-in defaults are absent`() {
        val committed = generated(model()).committed.workspace()

        assertNull(committed["results"], committed.toString())
        assertNull(committed["storage"]?.get("reportName"), committed.toString())
        assertNull(committed["tests"]?.get("learn"), committed.toString())
    }

    @Test
    fun `a non-default value inside a defaulted object is kept alone`() {
        val generated = generated(model { it.with("results").with("thresholds").put("high", 90) })

        assertEquals("""{"thresholds":{"high":90}}""", generated.committed.workspace()["results"].toString())
    }

    @Test
    fun `jobs goes only to the local file`() {
        val generated = generated(model(jobs = 7))

        assertNull(generated.committed.workspace()["defaults"]?.get("jobs"))
        assertEquals(7, generated.local.workspace()["defaults"]["jobs"].asInt())
        assertEquals("app", generated.local.workspace()["name"].asText())
    }

    @Test
    fun `no absolute path is written to the committed file`() {
        val generated = generated(
            model {
                it.with("adapter").with("windows").put("executable", "C:\\tools\\dart\\bin\\dart.bat")
            },
        )

        val committedText = generated.committed.toString()
        assertFalse(committedText.contains("C:\\\\tools"), committedText)
        assertEquals("C:\\tools\\dart\\bin\\dart.bat", generated.local.workspace()["adapter"]["windows"]["executable"].asText())
    }

    @Test
    fun `a generated workspace always has listTargets and describe timeouts once merged`() {
        val generated = generated(model())

        val timeouts = ConfigMerge.merge(BuiltInDefaults.tree, listOf(generated.committed, generated.local))["workspaces"][0]["timeouts"]
        assertEquals(300, timeouts["listTargets"].asInt(), timeouts.toString())
        assertEquals(120, timeouts["describe"].asInt(), timeouts.toString())
    }

    @Test
    fun `an absolute path inside an argv is refused, naming the command and the element`() {
        for (element in listOf("/usr/local/bin/prep", "C:\\tools\\prep.exe", "--sdk=/opt/dart", "-Dhome=C:\\jdk", "~/bin/prep", "--x=~/y")) {
            val refused = assertInstanceOf(
                Generation.Refused::class.java,
                ConfigGenerator.generate(model { it.with("adapter").putArray("prepare").add(element).add("--quiet") }),
            )
            assertEquals("adapter.prepare" to element, refused.key to refused.element)
            assertTrue("adapter.prepare" in refused.message && element in refused.message, refused.message)
        }
    }

    @Test
    fun `cmd switches in an argv are not paths`() {
        val generated = generated(model { it.with("adapter").putArray("prepare").add("cmd").add("/c").add("x") })

        assertEquals(3, generated.committed.workspace()["adapter"]["prepare"].size())
    }

    @Test
    fun `an absolute path in a per-OS adapter argv is refused`() {
        val refused = assertInstanceOf(
            Generation.Refused::class.java,
            ConfigGenerator.generate(model { it.with("adapter").with("windows").putArray("run").add("C:\\tools\\run.exe") }),
        )
        assertEquals("adapter.windows.run" to "C:\\tools\\run.exe", refused.key to refused.element)
    }

    @Test
    fun `an array outside adapter commands is no argv, a machine path in it moves whole to the local file`() {
        val generated = generated(
            model {
                it.with("sources").putArray("include").add("lib/**").add("/build/**")
                it.with("output").putArray("noisePatterns").add("\\[INFO\\]")
            },
        )

        val workspace = generated.committed.workspace()
        assertNull(workspace["sources"]?.get("include"), workspace.toString())
        assertEquals(listOf("lib/**", "/build/**"), generated.local.workspace()["sources"]["include"].map { it.asText() })
        assertEquals("\\[INFO\\]",workspace["output"]["noisePatterns"][0].asText())
    }

    @Test
    fun `relative paths and references in an argv stay in the committed file, which keeps every argv`() {
        val generated = generated(
            model { it.with("adapter").putArray("prepare").add("tool/prep").add("--sdk=\${env:DART_HOME}").add("\${workspaceRoot}/x").add("a=b") },
        )

        val adapter = generated.committed.workspace()["adapter"]
        assertEquals(4, adapter["prepare"].size())
        for (argv in listOf("run", "describe")) assertTrue(adapter.has(argv), "committed file alone lacks adapter.$argv")
    }

    @Test
    fun `env references stay as references in the committed file`() {
        val generated = generated(model { it.with("adapter").with("env").put("TOKEN", "\${env:TOKEN}") })

        assertEquals("\${env:TOKEN}", generated.committed.workspace()["adapter"]["env"]["TOKEN"].asText())
    }

    @Test
    fun `both files carry configVersion and protocolVersion and are schema-valid`() {
        val generated = generated(model())

        for (file in listOf(generated.committed, generated.local)) {
            assertEquals(ConfigVersionGuard.CURRENT, file["configVersion"].asInt())
            assertEquals(1, file["protocolVersion"].asInt())
        }
        assertEquals(emptyList<Any>(), ConfigSchema.validate(generated.committed))
        assertEquals(emptyList<Any>(), ConfigSchema.validateLayer(generated.local))
    }

    @Test
    fun `committed and local merged equal the input model`() {
        val input = model { it.with("adapter").with("windows").put("executable", "D:/sdk/dart.bat") }

        val generated = generated(input)

        assertEquals(
            ConfigMerge.merge(BuiltInDefaults.tree, listOf(input)),
            ConfigMerge.merge(BuiltInDefaults.tree, listOf(generated.committed, generated.local)),
        )
    }

    @Test
    fun `a non-default value is written exactly once`() {
        val generated = generated(model(jobs = 5, timeout = 99))
        val both = generated.committed.toString() + generated.local.toString()

        assertEquals(1, Regex("\"timeout\":99").findAll(both).count(), both)
        assertEquals(1, Regex("\"jobs\":5").findAll(both).count(), both)
    }

    @Test
    fun `an adapter without mutantTimeout gets no timeout question and no timeout written`() {
        assertFalse(ConfigGenerator.asksTimeout(pit))
        assertTrue(ConfigGenerator.asksTimeout(dart))

        val generated = generated(model(descriptor = pit, timeout = 60))

        assertNull(generated.committed.workspace()["defaults"]?.get("timeout"))
        assertNull(generated.local.workspace()["defaults"]?.get("timeout"))
    }

    @Test
    fun `jobs is prefilled with a quarter of the cores, at least one`() {
        assertEquals(4, ConfigGenerator.defaultJobs(16))
        assertEquals(1, ConfigGenerator.defaultJobs(3))
        assertEquals(1, ConfigGenerator.defaultJobs(0))
    }

    @Test
    fun `the local file and the temp file pattern are added to gitignore`() {
        val both = ".mutation-controller.local.json\n.mutation-controller*.tmp\n.mutation/history/\n"
        assertEquals("build/\n$both", GitIgnoreEntry.apply("build/\n"))
        assertEquals(both, GitIgnoreEntry.apply(null))
        assertEquals("build/\r\n" + both.replace("\n", "\r\n"), GitIgnoreEntry.apply("build/\r\n"))
        assertEquals("build/\n$both", GitIgnoreEntry.apply("build/"))
    }

    @Test
    fun `the temp file pattern covers the atomic write's temp files for every file finish writes`() {
        for (config in listOf(ConfigFiles.COMMITTED, ConfigFiles.LOCAL, ".gitignore")) {
            val temp = Files.createTempFile(tmp, WizardFlow.tempPrefix(Path.of(config)), WizardFlow.TEMP_SUFFIX).fileName.toString()
            assertTrue(Glob.matches(GitIgnoreEntry.TEMP_PATTERN, temp), temp)
        }
    }

    @Test
    fun `adding the gitignore entries is idempotent`() {
        val once = GitIgnoreEntry.apply("build/\n")!!

        assertNull(GitIgnoreEntry.apply(once))
    }

    @Test
    fun `no entry is added when equivalent patterns already ignore both files`() {
        for (existing in listOf("/.mutation-controller.local.json\n*.tmp", "*.local.json\n.mutation-controller*.tmp", ".mutation-controller.*", "**/.mutation-controller.local.json\n**/*.tmp")) {
            assertNull(GitIgnoreEntry.apply("$existing\n.mutation/history/\n"), existing)
        }
    }

    @Test
    fun `the history folder of the controller is ignored in any spelling that covers it`() {
        val base = ".mutation-controller.local.json\n.mutation-controller*.tmp\n"
        assertEquals(base + ".mutation/history/\n", GitIgnoreEntry.apply(base))
        for (existing in listOf(".mutation/history/", "/.mutation/history", ".mutation/history")) {
            assertNull(GitIgnoreEntry.apply("$base$existing\n"), existing)
        }
    }

    @Test
    fun `each entry is added only when not already ignored`() {
        assertEquals("*.tmp\n.mutation-controller.local.json\n.mutation/history/\n", GitIgnoreEntry.apply("*.tmp\n"))
        assertEquals("*.local.json\n.mutation-controller*.tmp\n.mutation/history/\n", GitIgnoreEntry.apply("*.local.json\n"))
    }

    @Test
    fun `a negated pattern after a match means the file is not ignored`() {
        assertEquals(
            "*.json\n!.mutation-controller.local.json\n*.tmp\n.mutation-controller.local.json\n.mutation/history/\n",
            GitIgnoreEntry.apply("*.json\n!.mutation-controller.local.json\n*.tmp\n"),
        )
    }

    @Test
    fun `comments and patterns for other paths do not count`() {
        assertTrue(GitIgnoreEntry.apply("# .mutation-controller.local.json\nsub/.mutation-controller.local.json\n") != null)
    }

    @Test
    fun `a directory-only pattern for the local file name does not count as ignoring it`() {
        assertEquals(
            ".mutation-controller.local.json/\n.mutation-controller.local.json\n.mutation-controller*.tmp\n.mutation/history/\n",
            GitIgnoreEntry.apply(".mutation-controller.local.json/\n"),
        )
    }

    @Test
    fun `two errors are shown as two lines, not joined by a semicolon`() {
        val text = ConfigGenerator.errorList(listOf("First problem", "Second problem"))
        assertEquals(listOf("First problem", "Second problem"), text.lines())
        assertFalse(text.contains("; "))
    }

    @Test
    fun `no errors is empty text`() {
        assertEquals("", ConfigGenerator.errorList(emptyList()))
    }

    @Test
    fun `a refused machine path says to use a path relative to the workspace, with an example`() {
        val message = Generation.Refused("adapter.run", "/opt/tools/dart").message
        assertTrue(message.contains("Use a path relative to the workspace"), message)
        assertTrue(message.contains("for example"), message)
        assertTrue(message.contains("/opt/tools/dart"), message)
    }

    @Test
    fun `a finish failure is a sentence with the exception message as details`() {
        val failure = ConfigGenerator.finishFailure(IllegalStateException("disk full"))
        assertEquals("Nothing was written. The configuration files could not be saved.", failure.sentence)
        assertEquals("disk full", failure.details)
    }

    @Test
    fun `a finish failure without a message names the error type, never its toString`() {
        val e = java.io.IOException()
        val failure = ConfigGenerator.finishFailure(e)
        assertEquals("IOException", failure.details)
        assertFalse(failure.sentence.contains(e.toString()))
        assertFalse(failure.details.contains("java.io"))
    }
}
