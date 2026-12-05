package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.forOs
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class StrykerJsDescriptorTest {
    @TempDir
    lateinit var root: Path

    private val all = AdapterDescriptors.bundled()
    private val js = all.single { it.id == "strykerjs-js" }
    private val ts = all.single { it.id == "strykerjs-ts" }

    private fun write(path: String, text: String = "{}") {
        val file = root.resolve(path)
        file.parent.createDirectories()
        file.writeText(text)
    }

    private fun proposals() = WorkspaceDetection.detect(root, listOf(js, ts), root).proposals.map { it.descriptor.id to it.root }

    private fun strings(node: com.fasterxml.jackson.databind.JsonNode) = node.map { it.asText() }

    @Test
    fun `both descriptors pass the schema and share the strykerjs adapter and extract`() {
        listOf("strykerjs-js", "strykerjs-ts").forEach {
            val loaded = AdapterDescriptors.parse(javaClass.getResource("${AdapterDescriptors.RESOURCE_ROOT}/$it.json")!!.readText())
            assertTrue(loaded is DescriptorLoad.Ok, loaded.toString())
            assertEquals("strykerjs", (loaded as DescriptorLoad.Ok).descriptor.adapter)
        }
        assertEquals(js.extractInclude, ts.extractInclude)
        assertEquals(js.extractExclude, ts.extractExclude)
        assertEquals(js.buildOutput, ts.buildOutput)
    }

    @Test
    fun `a package folder is proposed as JS, and as TS when a tsconfig sits beside it`() {
        write("a/package.json")
        write("b/package.json")
        write("b/tsconfig.json")
        assertEquals(listOf("strykerjs-js" to "a", "strykerjs-ts" to "b"), proposals())
    }

    @Test
    fun `a folder without Stryker anywhere is still proposed`() {
        write("package.json", """{"name":"x"}""")
        assertEquals(listOf("strykerjs-js" to "."), proposals())
        val report = PrerequisiteCheck.check(js, root, Os.LINUX, VersionProbe { _, _, _ -> VersionProbe.Output.NotStarted }).associateBy { it.prerequisite.id }
        assertEquals(PrerequisiteCheck.Status.MISSING, report.getValue("strykerCore").status)
    }

    @Test
    fun `prerequisites are node, core 10, a runner, and the checker for TS`() {
        assertEquals(listOf("node", "strykerCore", "strykerRunner"), js.prerequisites.map { it.id })
        assertEquals(listOf("node", "strykerCore", "strykerRunner", "strykerChecker"), ts.prerequisites.map { it.id })
        val node = ts.prerequisites.first() as Prerequisite.Tool
        assertEquals("22", node.minVersion)
        assertEquals(RunBy.USER, node.install?.runBy)
        val core = ts.prerequisites[1] as Prerequisite.BuildFileContains
        assertEquals(listOf("package.json"), core.files)
        assertEquals(SupportedRange("10.0.0", "11.0.0", "10.x"), core.supported)
        ts.prerequisites.drop(1).forEach {
            assertEquals(RunBy.USER, it.install?.runBy, it.id)
            assertTrue(it.install?.command?.take(3) == listOf("npm", "install", "--save-dev"), it.id)
        }
        assertEquals(listOf("npm", "install", "--save-dev", "@stryker-mutator/typescript-checker"), ts.prerequisites[3].install?.command)
    }

    @Test
    fun `no probe runs a repo-relative program`() {
        listOf(js, ts).forEach { d ->
            d.prerequisites.filterIsInstance<Prerequisite.Tool>().forEach {
                assertFalse(ExecutionPolicy.isRepoRelative(it.command.first()), it.id)
            }
        }
    }

    @Test
    fun `the workspace template follows the adapter contract`() {
        listOf(js, ts).forEach { d ->
            val adapter = d.workspace["adapter"]
            assertTrue(adapter["prepare"] == null)
            assertFalse(adapter["mutatesInPlace"].asBoolean())
            assertEquals("stryker-js", adapter["ignoreMarkerDialect"].asText())
            assertEquals("1.0.0", adapter["minAdapterVersion"].asText())
            assertEquals(MutatorSelectionMode.PRE_TEST_FILTER, d.mutatorSelection)
            assertEquals(
                setOf("liveEvents", "fileTarget", "mutantTimeout", "parallelJobs", "mutatorSelection", "ignores", "audit"),
                strings(adapter["capabilities"]).toSet(),
            )
            listOf("describe", "listTargets", "listImports", "run", "cleanup").forEach {
                assertEquals(listOf("node", "\${adapterDir}/src/cli.mjs", it), strings(adapter[it]).take(3), it)
            }
            assertTrue(d.workspace["defaults"]["timeout"].isInt)
            assertEquals(listOf(".stryker-tmp/", "reports/"), d.gitignore)
        }
        assertEquals("js", js.workspace["tests"]["preset"].asText())
        assertEquals("ts", ts.workspace["tests"]["preset"].asText())
    }

    @Test
    fun `manifests cover package, lockfiles, Stryker config and tsconfig`() {
        val manifests = strings(js.workspace["tests"]["manifests"]).joinToString(" ")
        listOf("package.json", "package-lock.json", "pnpm-lock.yaml", "yarn.lock", "stryker.config", "tsconfig").forEach {
            assertTrue(it in manifests, "$it in $manifests")
        }
    }

    @Test
    fun `Windows expansion runs node dot exe`() {
        val generated = DescriptorWorkspace.generate(ts, "w", ".", DescriptorWorkspace.defaultAnswers(ts, root))
        assertEquals("node.exe", generated["adapter"]["windows"]["executable"].asText())
        val adapter = pl.rynasiewicz.mutationtesting.config.ConfigJson.mapper.treeToValue(generated["adapter"], pl.rynasiewicz.mutationtesting.config.Adapter::class.java)
        val windows = adapter.forOs(Os.WINDOWS)
        listOf(windows.describe, windows.listTargets, windows.listImports, windows.run, windows.cleanup).forEach { assertEquals("node.exe", it!!.first()) }
        assertEquals("node", adapter.forOs(Os.LINUX).run!!.first())
    }
}
