package pl.rynasiewicz.mutationtesting.fake

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Timeouts
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.ControllerRun
import pl.rynasiewicz.mutationtesting.controller.RunSpec
import pl.rynasiewicz.mutationtesting.controller.EditorLock
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.MutationRunController
import pl.rynasiewicz.mutationtesting.controller.PartialReason
import pl.rynasiewicz.mutationtesting.controller.RecordingObserver
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import pl.rynasiewicz.mutationtesting.protocol.AdapterDriver
import pl.rynasiewicz.mutationtesting.protocol.AdapterRun
import pl.rynasiewicz.mutationtesting.protocol.ContractRule
import pl.rynasiewicz.mutationtesting.protocol.ContractSuite
import pl.rynasiewicz.mutationtesting.protocol.Severity
import pl.rynasiewicz.mutationtesting.report.MutantState
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Drives the scenario-file fake adapter as a real process through the whole controller cycle and the contract suite. */
class FakeAdapterTest {
    @TempDir
    lateinit var root: Path

    private val source = "int a() => 1;\nint b() => 2;\nint c() => 3;\n"
    private val prefix = "@@ "
    private val java = ProcessHandle.current().info().command().get()
    private val main = "pl.rynasiewicz.mutationtesting.fake.FakeAdapterMainKt"

    // Only where the fake's own classes come from, so the command line stays short on Windows.
    private val classpath = listOf(
        FakeAdapterTest::class.java, Unit::class.java, ObjectMapper::class.java, JsonFactory::class.java, JsonProperty::class.java,
    ).map(::classpathEntry).distinct().joinToString(File.pathSeparator)

    /** The jar or directory a class is loaded from; the platform's class loader leaves code sources empty. */
    private fun classpathEntry(type: Class<*>): String {
        val name = type.name.replace('.', '/') + ".class"
        val url = type.classLoader.getResource(name)!!
        return when (url.protocol) {
            "jar" -> File(URI(url.path.substringBefore("!/"))).path
            else -> File(url.toURI()).path.removeSuffix(File(name).path)
        }
    }

    private val target get() = root.resolve("lib/a.dart")
    private val eventsFile get() = root.resolve("events.jsonl")

    @BeforeEach
    fun source() {
        Files.createDirectories(target.parent)
        target.writeText(source)
    }

    private fun scenario(name: String) = Path.of("src/test/resources/fake-adapter/$name.json").toAbsolutePath()

    private fun argv(name: String, command: String) = listOf(java, "-cp", classpath, main, scenario(name).toString(), command, "\${eventsFile}")

    private fun workspace(name: String, inPlace: Boolean = false, capabilities: List<Capability> = emptyList(), runTimeout: Int? = null): Workspace {
        val tree = ConfigJson.read(Files.readString(scenario(name)))
        fun command(c: String) = if (tree.has(c)) argv(name, c) else null
        return Workspace(
            name = "app",
            adapter = Adapter(
                prepare = command("prepare"), listTargets = command("listTargets"), run = argv(name, "run"), cleanup = command("cleanup"),
                events = if (tree["channel"].asText() == "file") EventChannel.FILE else EventChannel.STDOUT,
                eventPrefix = prefix, mutatesInPlace = inPlace, capabilities = capabilities,
            ),
            timeouts = Timeouts(run = runTimeout),
            watch = listOf("lib/**"),
        )
    }

    private object NoLock : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private val history by lazy { HistoryStore(root.resolve("history"), "app", Storage(reportName = "{runId}.json")) }
    private val observer = RecordingObserver()

    private fun run(workspace: Workspace): ControllerRun {
        val context = RunContext(
            workspaceRoot = root,
            variables = mapOf("target" to "lib/a.dart", "eventsFile" to eventsFile.toString()),
            env = System::getenv,
            targetFiles = listOf(target),
            journal = root.resolve(".journal/run.json"),
        )
        return MutationRunController(CommandRunner(JavaProcessLauncher(), RunSlots(), NoLock)).run(RunSpec(workspace, "lib/a.dart", context), observer, history)
    }

    /** Runs each declared command as a plain process, for the contract suite. */
    private inner class ProcessDriver(val name: String, override val capabilities: Set<Capability>) : AdapterDriver {
        private val workspace = workspace(name)
        override val mutatesInPlace = false
        override val workspaceRoot: Path get() = root
        override val targetFiles: List<Path> get() = listOf(target)

        private fun exec(argv: List<String>): Pair<List<String>, Int> {
            val process = ProcessBuilder(argv.map { it.replace("\${eventsFile}", eventsFile.toString()) }).directory(root.toFile()).start()
            val lines = process.inputStream.bufferedReader().readLines()
            assertTrue(process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS))
            return lines to process.exitValue()
        }

        override fun prepare() = workspace.adapter!!.prepare?.let { exec(it).second }
        override fun listTargets() = workspace.adapter!!.listTargets?.let { exec(it).first.joinToString("\n") }
        override fun cleanup() = workspace.adapter!!.cleanup?.let { exec(it).second }
        override fun run(): AdapterRun {
            Files.deleteIfExists(eventsFile)
            val (stdout, code) = exec(workspace.adapter!!.run!!)
            val events = if (workspace.adapter!!.events == EventChannel.FILE) Files.readAllLines(eventsFile)
            else stdout.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
            return AdapterRun(events, code)
        }
    }

    private fun contract(name: String, vararg capabilities: Capability) = ContractSuite().check(ProcessDriver(name, capabilities.toSet()))

    @Test
    fun `the fake adapter is a plain JVM process launched without a shell`() {
        val run = workspace("basic").adapter!!.run!!
        assertEquals(java, run.first())
        assertFalse(run.any { it == "sh" || it == "bash" || it == "cmd" || it == "/c" || it == "-c" })
    }

    @Test
    fun `the fake adapter's behaviour comes from scenario files, not code branches`() {
        val code = Files.readString(Path.of("src/test/kotlin/pl/rynasiewicz/mutationtesting/fake/FakeAdapterMain.kt"))
        Files.list(scenario("basic").parent).use { it.toList() }.map { it.fileName.toString().removeSuffix(".json") }.forEach {
            assertFalse(it in code, it)
        }
    }

    @Test
    fun `basic tier, a report and runFinished only`() {
        val result = run(workspace("basic"))
        assertTrue(result.run.outcome is RunOutcome.Finished)
        assertEquals(listOf(MutantState.REPORTED, MutantState.REPORTED), result.reconciled!!.mutants.map { it.state })
        assertTrue(result.record is RecordResult.Stored)
        assertTrue(contract("basic").passed)
    }

    @Test
    fun `live tier with planReady and mutantStarted, prepare, listTargets and cleanup`() {
        val result = run(workspace("live-full", capabilities = listOf(Capability.LIVE_EVENTS)))
        val types = result.run.events.map { it::class }
        assertTrue(AdapterEvent.PlanReady::class in types && AdapterEvent.MutantStarted::class in types)
        assertTrue("noise" in observer.output && "preparing" in observer.output)
        val contract = contract("live-full", Capability.LIVE_EVENTS, Capability.STABLE_IDS)
        assertTrue(contract.passed, contract.findings.toString())
    }

    @Test
    fun `live tier with mutantTested only`() {
        val result = run(workspace("live-tested-only", capabilities = listOf(Capability.LIVE_EVENTS)))
        assertEquals(0, result.reconciled!!.mismatches)
        assertTrue(contract("live-tested-only", Capability.LIVE_EVENTS).passed)
    }

    @Test
    fun `events through the events file`() {
        val result = run(workspace("file-channel", capabilities = listOf(Capability.LIVE_EVENTS)))
        assertEquals(2, result.run.events.count { it is AdapterEvent.MutantTested })
        assertTrue(result.record is RecordResult.Stored)
        assertTrue(contract("file-channel", Capability.LIVE_EVENTS).passed)
    }

    @Test
    fun `the full cycle, an in-place adapter gives the tree, the score, a history entry and restored files`() {
        val result = run(workspace("in-place", inPlace = true, capabilities = listOf(Capability.LIVE_EVENTS, Capability.STABLE_IDS)))
        assertTrue(result.run.outcome is RunOutcome.Finished)
        val tree = result.reconciled!!.mutants.associate { it.mutant.mutant.id to it.mutant.mutant.status.name }
        assertEquals(mapOf("1" to "Killed", "2" to "Survived"), tree)
        assertEquals(50.0, result.reconciled!!.metrics!!.mutationScore)
        val entry = (result.record as RecordResult.Stored).entry
        assertEquals("lib/a.dart", entry.target)
        assertEquals(50.0, entry.mutationScore)
        assertEquals(source, target.readText())
        assertFalse(Files.exists(root.resolve(".journal/run.json")))
    }

    @Test
    fun `a hang past the whole-run timeout kills the child-process tree`() {
        val result = run(workspace("hang-tree", runTimeout = HANG_TIMEOUT_SECONDS))
        assertEquals(RunOutcome.Partial(PartialReason.TIMED_OUT, null), result.run.outcome)
        val pids = Files.readAllLines(root.resolve("pids.txt")).filter { it.isNotBlank() }.map { it.trim().toLong() }
        assertEquals(2, pids.size)
        pids.forEach { pid ->
            ProcessHandle.of(pid).ifPresent { it.onExit().get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
            assertFalse(ProcessHandle.of(pid).map { it.isAlive }.orElse(false), "pid $pid survived")
        }
    }

    @Test
    fun `a crash mid-run without runFinished is partial and not stored`() {
        val result = run(workspace("crash", capabilities = listOf(Capability.LIVE_EVENTS)))
        assertEquals(RunOutcome.Partial(PartialReason.CRASHED, 3), result.run.outcome)
        val states = result.reconciled!!.mutants.associate { it.mutant.mutant.id to it.state }
        assertEquals(mapOf("1" to MutantState.PARTIAL, "2" to MutantState.UNFINISHED), states)
        assertTrue(history.load().entries.isEmpty())
    }

    @Test
    fun `lost and unseen mutants are reconciled and fail the contract`() {
        val result = run(workspace("lost-unseen", capabilities = listOf(Capability.LIVE_EVENTS)))
        assertEquals(1, result.reconciled!!.lost)
        assertEquals(1, result.reconciled!!.added)
        assertTrue(contract("lost-unseen", Capability.LIVE_EVENTS).failures.any { it.rule == ContractRule.UNKNOWN_EVENT_ID })
    }

    @Test
    fun `a Pending mutant in the final report is rejected`() {
        val result = run(workspace("pending-report"))
        assertTrue(result.record is RecordResult.Skipped)
        assertTrue(contract("pending-report").failures.any { it.rule == ContractRule.REPORT_SCHEMA })
    }

    @Test
    fun `version skew, an unknown event type is ignored and a wrong protocolVersion is named`() {
        val result = run(workspace("version-skew", capabilities = listOf(Capability.LIVE_EVENTS)))
        assertTrue(observer.warnings.any { "futureEvent" in it })
        assertTrue(result.record is RecordResult.Stored)
        val contract = contract("version-skew", Capability.LIVE_EVENTS)
        assertTrue(contract.findings.any { it.rule == ContractRule.UNKNOWN_EVENT_TYPE && it.severity == Severity.WARNING })
        assertTrue(contract.failures.any { it.rule == ContractRule.PROTOCOL_VERSION })
    }

    @Test
    fun `schemaVersion 1 and 2 reports are both stored`() {
        assertTrue(run(workspace("schema-v1")).record is RecordResult.Stored)
        assertTrue(run(workspace("basic")).record is RecordResult.Stored)
        assertEquals(2, history.load().entries.size)
    }

    private companion object {
        const val TIMEOUT_SECONDS = 30L
        const val HANG_TIMEOUT_SECONDS = 10
    }
}
