package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.Concurrency
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.Workspace
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Path
import java.time.Duration

/** What an adapter's real `listImports` output gives the controller, and what reading closures costs a run. */
class ImportGraphCostTest {
    @TempDir
    lateinit var root: Path

    private var imports = "{}"

    private inner class FakeLauncher : ProcessLauncher {
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess = object : AdapterProcess {
            override val stdout: InputStream = ByteArrayInputStream((if (argv.first() == "imports") imports else "").toByteArray())
            override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
            override val tree: ProcNode = FakeNode(argv.first())
            override fun waitFor(timeout: Duration) = true
            override fun exitCode() = 0
        }
    }

    private object NoLock : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private val workspace = Workspace(
        name = "app",
        adapter = Adapter(
            run = listOf("run"), listImports = listOf("imports"), events = EventChannel.STDOUT, eventPrefix = "@@ ",
            capabilities = listOf(Capability.FILE_TARGET),
        ),
        concurrency = Concurrency(parallelRuns = 1),
    )
    private val commands by lazy { CommandRunner(FakeLauncher(), RunSlots(), NoLock) }

    @Test
    fun `the PIT ListImports output for the JVM fixture parses and links Shipping to Limits through its import`() {
        val output = javaClass.getResource("/list-imports/pit-jvm-fixture.json")!!.readText()
        val graph = ImportGraph.parse(output)
        assertTrue(graph.size > 10, graph.keys.toString())
        assertTrue(graph.keys.all { it.startsWith("src/") && '\\' !in it }, graph.keys.toString())
        assertTrue("src/main/java/shop/rules/Limits.java" in graph.getValue("src/main/java/shop/Shipping.java"), graph.toString())
        assertTrue(graph.values.flatten().all { it in graph.keys }, "every edge names a key")
    }

    @Test
    fun `a Dart-shaped run without --reuse hashes each closure member at most once`() {
        // Every file imports two shared utilities, a quarter of them also a sibling: a Dart file-level graph.
        val names = (1..800).map { "lib/f$it.dart" }
        val graph = names.mapIndexed { i, name ->
            name to (listOf("lib/util/a.dart", "lib/util/b.dart") + if (i % 4 == 0 && i > 0) listOf(names[i - 1]) else emptyList())
        }.toMap() + mapOf("lib/util/a.dart" to listOf("lib/util/b.dart"), "lib/util/b.dart" to emptyList(), "test/a_test.dart" to listOf("lib/f1.dart"))
        imports = ObjectMapper().writeValueAsString(graph)
        val reads = HashMap<String, Int>()
        val counting: (Set<String>) -> Map<String, String> = { paths ->
            paths.forEach { reads.merge(it, 1, Int::plus) }
            paths.associateWith { "h" }
        }
        val context = RunContext(root, mapOf("target" to "lib"), { null }, targetFiles = names.map(root::resolve))
        val inputs = ReuseWiring.inputs(commands, workspace, context, RecordingObserver(), names, { setOf("test/a_test.dart") },
            setOf("test/a_test.dart"), counting, announce = false)
        assertTrue(inputs.values.all { it.closure != null }, "every file has a closure")
        assertTrue(reads.values.all { it == 1 }, reads.filterValues { it != 1 }.toString())
        assertEquals(graph.keys, reads.keys)
    }
}
