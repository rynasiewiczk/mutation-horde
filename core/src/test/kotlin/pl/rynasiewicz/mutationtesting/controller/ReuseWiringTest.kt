package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.Concurrency
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.writeText

/** The entry-point side of reuse: defaults, a fresh `describe`, closures from `listImports`, and a real two-run cycle. */
class ReuseWiringTest {
    @TempDir
    lateinit var root: Path

    private val prefix = "@@ "
    private val launched = mutableListOf<List<String>>()
    private val reports = mutableListOf<String>()
    private var importsExit = 0
    private var imports = """{"lib/a.dart":["lib/util.dart"],"lib/b.dart":[],"test/a_test.dart":["test/helper.dart"]}"""
    private val fingerprint = mapOf(Fingerprint.RUN_ARGV to "run")
    private val testPath = "test/a_test.dart"

    private inner class FakeLauncher : ProcessLauncher {
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            launched += argv
            val head = argv.first()
            if (head == "run") root.resolve("out").also(Files::createDirectories).resolve("report.json").writeText(reports.removeFirst())
            val stdout = when (head) {
                "run" -> "$prefix{\"type\":\"runFinished\",\"report\":\"out/report.json\"}\n"
                "imports" -> imports
                else -> ""
            }
            return object : AdapterProcess {
                override val stdout: InputStream = ByteArrayInputStream(stdout.toByteArray())
                override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
                override val tree: ProcNode = FakeNode(head)
                override fun waitFor(timeout: Duration) = true
                override fun exitCode() = if (head == "imports") importsExit else 0
            }
        }
    }

    private object NoLock : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private val workspace = Workspace(
        name = "app",
        adapter = Adapter(
            prepare = listOf("prepare"), run = listOf("run", "\${target}"), cleanup = listOf("cleanup"), listImports = listOf("imports"),
            events = EventChannel.STDOUT, eventPrefix = prefix, capabilities = listOf(Capability.FILE_TARGET),
        ),
        concurrency = Concurrency(parallelRuns = 1),
    )
    private val commands by lazy { CommandRunner(FakeLauncher(), RunSlots(), NoLock) }
    private val history by lazy { HistoryStore(root.resolve("history"), "app", Storage(reportName = "{runId}.json")) }
    private var clock = 1_000L
    private val observer = RecordingObserver()
    private val files = listOf("lib/a.dart", "lib/b.dart")
    private val hash = { paths: Set<String> -> Watch.hashFiles(root, paths) }

    private fun write(path: String, text: String) {
        root.resolve(path).also { Files.createDirectories(it.parent) }.writeText(text)
    }

    private fun mutant(id: String, status: String) =
        """{"id":"$id","mutatorName":"Arithmetic","replacement":"x","status":"$status",
            "location":{"start":{"line":1,"column":1},"end":{"line":1,"column":4}},"killedBy":["0"]}"""

    private fun report() = """{"schemaVersion":"2","thresholds":{"high":80,"low":60},
        "files":{"lib/a.dart":{"language":"dart","source":"a","mutants":[${mutant("0", "Killed")}]},
                 "lib/b.dart":{"language":"dart","source":"b","mutants":[${mutant("1", "Killed")}]}},
        "testFiles":{"$testPath":{"tests":[{"id":"0","name":"t"}]}}}"""

    private fun sources() {
        write("lib/a.dart", "a")
        write("lib/b.dart", "b")
        write("lib/util.dart", "u")
        write(testPath, "t")
        write("test/helper.dart", "h")
    }

    private fun inputs() = ReuseWiring.inputs(commands, workspace, context(), observer, files, { setOf(testPath) }, hash)

    private fun context() = RunContext(root, mapOf("target" to "lib"), { null }, targetFiles = files.map(root::resolve))

    private fun run(reuse: Boolean): ControllerRun {
        val fileInputs = inputs()
        val current = CurrentInputs(fingerprint = fingerprint, hashFiles = hash)
        return MutationRunController(commands) { clock++ }.run(
            workspace, "lib", context(), observer, history,
            fingerprint = RunFingerprint(fingerprint), usedTests = mapOf(testPath to listOf("import")),
            reuse = ReuseWiring.request(reuse, current, fileInputs), closures = ReuseWiring.closures(fileInputs),
        )
    }

    @Test
    fun `the IDE reuses by default and the CLI only with --reuse`() {
        assertTrue(ReuseWiring.wanted(EntryPoint.IDE))
        assertTrue(!ReuseWiring.wanted(EntryPoint.CLI))
        assertTrue(ReuseWiring.wanted(EntryPoint.CLI, explicit = true))
        assertTrue(!ReuseWiring.wanted(EntryPoint.IDE, explicit = false))
    }

    @Test
    fun `a request is built only when reuse is wanted`() {
        val current = CurrentInputs()
        val inputs = mapOf("lib/a.dart" to FileInputs(emptySet(), null))
        assertEquals(ReuseRequest(current, inputs), ReuseWiring.request(true, current, inputs))
        assertNull(ReuseWiring.request(false, current, inputs))
    }

    @Test
    fun `the closure holds the file, its tests and everything they import transitively`() {
        sources()
        write("lib/deep.dart", "d")
        val graph = mapOf(
            "lib/a.dart" to listOf("lib/util.dart"), "lib/util.dart" to listOf("lib/deep.dart"), "lib/deep.dart" to listOf("lib/a.dart"),
            testPath to listOf("test/helper.dart"),
        )
        val closure = ReuseWiring.closure(graph, "lib/a.dart", setOf(testPath), hash)!!
        assertEquals(setOf("lib/a.dart", "lib/util.dart", "lib/deep.dart", testPath, "test/helper.dart"), closure.keys)
        assertEquals(Watch.hashFiles(root, setOf("test/helper.dart")), closure.filterKeys { it == "test/helper.dart" })
    }

    @Test
    fun `a missing import fails the closure`() {
        sources()
        val graph = mapOf("lib/a.dart" to listOf("lib/util.dart", "lib/gone.dart"), "lib/util.dart" to emptyList(), testPath to emptyList())
        assertNull(ReuseWiring.closure(graph, "lib/a.dart", setOf(testPath), hash))
        java.nio.file.Files.delete(root.resolve(testPath))
        assertNull(ReuseWiring.closure(mapOf("lib/a.dart" to emptyList()), "lib/a.dart", setOf(testPath), hash))
    }

    @Test
    fun `an edit in a path dependency changes the closure`() {
        sources()
        val dep = "dep_${root.fileName}"
        write("../$dep/lib/core.dart", "v1")
        try {
            val graph = mapOf("lib/a.dart" to listOf("../$dep/lib/core.dart"), testPath to emptyList())
            fun closure() = ReuseWiring.closure(graph, "lib/a.dart", setOf(testPath), hash)!!
            val before = closure()
            assertTrue("../$dep/lib/core.dart" in before.keys)
            write("../$dep/lib/core.dart", "v2")
            assertTrue(before != closure())
        } finally {
            root.resolveSibling(dep).toFile().deleteRecursively()
        }
    }

    @Test
    fun `an import graph with a path that is not workspace relative is no graph`() {
        for (bad in listOf("""{"lib\\a.dart":[]}""", """{"lib/a.dart":["lib\\b.dart"]}""", """{"lib/a.dart":["/abs/b.dart"]}""",
            """{"C:/a.dart":[]}""")) {
            assertEquals(emptyMap<String, List<String>>(), ImportGraph.parse(bad), bad)
        }
        assertEquals(mapOf("lib/a.dart" to listOf("lib/b.dart")), ImportGraph.parse("""{"lib/a.dart":["lib/b.dart"]}"""))
    }

    @Test
    fun `content hashes ignore line endings`() {
        assertEquals(Watch.hash("a\nb\n".toByteArray()), Watch.hash("a\r\nb\r\n".toByteArray()))
        assertTrue(Watch.hash("a\nb".toByteArray()) != Watch.hash("a b".toByteArray()))
    }

    @Test
    fun `a file the graph does not know has no closure`() {
        sources()
        assertNull(ReuseWiring.closure(mapOf("lib/b.dart" to emptyList()), "lib/a.dart", emptySet(), hash))
        assertNull(ReuseWiring.closure(emptyMap(), "lib/a.dart", emptySet(), hash))
    }

    @Test
    fun `closures come from the adapter's listImports and are null without one`() {
        sources()
        assertEquals(setOf("lib/a.dart", "lib/util.dart", testPath, "test/helper.dart"), inputs().getValue("lib/a.dart").closure!!.keys)
        assertEquals(setOf("lib/b.dart", testPath, "test/helper.dart"), inputs().getValue("lib/b.dart").closure!!.keys)
        val without = workspace.copy(adapter = workspace.adapter!!.copy(listImports = null))
        val none = ReuseWiring.inputs(commands, without, context(), observer, files, { setOf(testPath) }, hash)
        assertEquals(listOf(null, null), none.values.map { it.closure })
        imports = "not json"
        assertEquals(listOf(null, null), inputs().values.map { it.closure })
    }

    @Test
    fun `a reuse run asks describe again, a plain one may use the cached answer`() {
        val cache = DescribeCache()
        var asked = 0
        val describe = { _: Workspace ->
            asked++
            CaptureOutcome.Printed("""{"adapter":{"id":"x","version":"1"}}""")
        }
        ReuseWiring.described(cache, workspace, root, fresh = false, describe)
        ReuseWiring.described(cache, workspace, root, fresh = false, describe)
        assertEquals(1, asked)
        ReuseWiring.described(cache, workspace, root, fresh = true, describe)
        assertEquals(2, asked)
    }

    @Test
    fun `every stored run records closures, so a second unchanged run reuses instead of re-testing for deps`() {
        sources()
        reports += report()
        val first = (run(reuse = false).record as RecordResult.Stored).entry
        assertEquals(setOf("lib/a.dart", "lib/b.dart"), first.closures!!.keys)
        launched.clear()
        val second = run(reuse = true)
        assertEquals(ReuseSummary(reused = 2, total = 2), second.reuse)
        assertTrue(launched.none { it.first() == "run" }, launched.toString())
    }

    @Test
    fun `a run that does not reuse keeps the chain intact for the next one`() {
        sources()
        reports += report()
        run(reuse = false)
        reports += report()
        val middle = (run(reuse = false).record as RecordResult.Stored).entry
        assertNotNull(middle.closures)
        launched.clear()
        assertEquals(ReuseSummary(reused = 2, total = 2), run(reuse = true).reuse)
    }

    @Test
    fun `a changed import re-tests only the file that imports it`() {
        sources()
        reports += report()
        run(reuse = false)
        write("lib/util.dart", "changed")
        launched.clear()
        reports += """{"schemaVersion":"2","thresholds":{"high":80,"low":60},
            "files":{"lib/a.dart":{"language":"dart","source":"a","mutants":[${mutant("0", "Killed")}]}},
            "testFiles":{"$testPath":{"tests":[{"id":"0","name":"t2"}]}}}"""
        val second = run(reuse = true)
        assertEquals(ReuseSummary(reused = 1, total = 2), second.reuse)
        assertEquals("lib/a.dart", launched.single { it.first() == "run" }[1])
    }

    @Test
    fun `an adapter without listImports turns reuse off with one line`() {
        val without = workspace.copy(adapter = workspace.adapter!!.copy(listImports = null))
        val quiet = RecordingObserver()
        assertTrue(ReuseWiring.listsImports(commands, workspace, quiet))
        assertEquals(emptyList<String>(), quiet.output)
        assertTrue(!ReuseWiring.listsImports(commands, without, observer))
        assertEquals(listOf(ReuseWiring.NO_IMPORTS_NOTE), observer.output)
    }

    @Test
    fun `a listImports with no usable graph says so once and offers no reuse`() {
        sources()
        imports = "not json"
        val fileInputs = inputs()
        assertEquals(listOf(ReuseWiring.NO_GRAPH_NOTE), observer.output)
        assertEquals("Reuse is off: List imports ran but printed no import graph, so every file is tested again", ReuseWiring.NO_GRAPH_NOTE)
        assertTrue(!ReuseWiring.known(fileInputs))
        imports = """{"lib/a.dart":[],"lib/b.dart":[]}"""
        assertTrue(ReuseWiring.known(inputs()))
        assertEquals(1, observer.output.size)
    }

    @Test
    fun `a failing listImports says it failed, not that the adapter has no command`() {
        sources()
        importsExit = 1
        inputs()
        assertEquals(listOf(ReuseWiring.IMPORTS_FAILED_NOTE), observer.output.filter { it.startsWith("Reuse is off") })
        assertEquals("Reuse is off: List imports failed, so every file is tested again", ReuseWiring.IMPORTS_FAILED_NOTE)
    }

    @Test
    fun `a run that did not ask for reuse is told nothing about reuse being off`() {
        sources()
        imports = "not json"
        val fileInputs = ReuseWiring.inputs(commands, workspace, context(), observer, files, { setOf(testPath) }, hash, announce = false)
        assertEquals(emptyList<String>(), observer.output.filter { it.startsWith("Reuse is off") })
        assertTrue(!ReuseWiring.known(fileInputs))
    }

    @Test
    fun `an adapter without listImports gets no forced describe, one with it does`() {
        val without = workspace.copy(adapter = workspace.adapter!!.copy(listImports = null))
        val cache = DescribeCache()
        var asked = 0
        val describe = { _: Workspace ->
            asked++
            CaptureOutcome.Printed("""{"adapter":{"id":"x","version":"1"}}""")
        }
        ReuseWiring.described(cache, without, root, fresh = false, describe)
        val forcedWithout = ReuseWiring.wanted(EntryPoint.IDE) && ReuseWiring.listsImports(commands, without, observer)
        ReuseWiring.described(cache, without, root, fresh = forcedWithout, describe)
        assertEquals(1, asked, "the cached answer stands")
        val forcedWith = ReuseWiring.wanted(EntryPoint.IDE) && ReuseWiring.listsImports(commands, workspace, observer)
        ReuseWiring.described(cache, workspace, root, fresh = forcedWith, describe)
        assertEquals(2, asked, "a reuse run asks describe again")
    }

    @Test
    fun `an adapter without a per-file target turns reuse off in the wizard's words`() {
        val whole = workspace.copy(adapter = workspace.adapter!!.copy(capabilities = emptyList()))
        sources()
        reports += report()
        val fileInputs = inputs()
        MutationRunController(commands) { clock++ }.run(
            whole, "lib", context(), observer, history,
            fingerprint = RunFingerprint(fingerprint), usedTests = mapOf(testPath to listOf("import")),
            reuse = ReuseWiring.request(true, CurrentInputs(fingerprint = fingerprint, hashFiles = hash), fileInputs), closures = ReuseWiring.closures(fileInputs),
        )
        assertEquals(listOf(ReuseWiring.NO_FILE_TARGET_NOTE), observer.output.filter { it.startsWith("Reuse is off") })
        assertEquals("Reuse is off: the adapter has no per-file target, so every file is tested again", ReuseWiring.NO_FILE_TARGET_NOTE)
    }
}
