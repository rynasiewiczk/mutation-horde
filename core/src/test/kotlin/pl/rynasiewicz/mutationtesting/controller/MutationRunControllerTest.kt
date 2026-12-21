package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.Concurrency
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.MutatorSelection
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.Reconciler
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.writeText

class MutationRunControllerTest {
    @TempDir
    lateinit var root: Path

    private val prefix = "@@ "
    private val steps = mutableListOf<String>()
    private val envs = mutableMapOf<String, Map<String, String>>()

    private class Script(val stdout: String = "", val exit: Int? = 0, val onStart: () -> Unit = {})

    private inner class FakeLauncher(val scripts: Map<String, Script>) : ProcessLauncher {
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            val script = scripts.getValue(argv.first())
            script.onStart()
            steps += argv.first()
            envs[argv.first()] = env
            val node = FakeNode(argv.first())
            return object : AdapterProcess {
                override val stdout: InputStream = ByteArrayInputStream(script.stdout.toByteArray())
                override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
                override val tree: ProcNode = node
                override fun waitFor(timeout: Duration) = script.exit != null || !node.alive
                override fun exitCode() = script.exit ?: -1
            }
        }
    }

    private object NoLock : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private fun workspace() = Workspace(
        name = "app",
        adapter = Adapter(
            prepare = listOf("prepare"), run = listOf("run"), cleanup = listOf("cleanup"), events = EventChannel.STDOUT, eventPrefix = prefix,
            capabilities = listOf(Capability.LIVE_EVENTS, Capability.STABLE_IDS),
        ),
        concurrency = Concurrency(parallelRuns = 1),
        watch = listOf("lib/**"),
    )

    private val history by lazy { HistoryStore(root.resolve("history"), "app", Storage(reportName = "{runId}.json")) }
    private val context by lazy { RunContext(root, mapOf("target" to "lib"), { null }) }

    private fun controller(scripts: Map<String, Script>) = MutationRunController(CommandRunner(FakeLauncher(scripts), RunSlots(), NoLock))

    private fun runScript(report: String = ProtocolFixtures.report().toString(), extra: String = "") = Script(
        stdout = "$prefix${ProtocolFixtures.mutantTested(ProtocolFixtures.mutant("1", 1, "Killed"))}\n$extra$prefix${ProtocolFixtures.runFinished("out/report.json")}\n",
        onStart = { root.resolve("out").also(Files::createDirectories).resolve("report.json").writeText(report) },
    )

    @Test
    fun `a run goes prepare, run, reconcile, store, cleanup`() {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("a")
        val scripts = mapOf(
            "prepare" to Script(), "run" to runScript(),
            "cleanup" to Script(onStart = { steps += "stored=" + history.load().entries.size }),
        )
        val result = controller(scripts).run(RunSpec(workspace(), "lib", context), RecordingObserver(), history)
        assertEquals(listOf("prepare", "run", "stored=1", "cleanup"), steps)
        val stored = (result.record as RecordResult.Stored).entry
        assertEquals("lib", stored.target)
        assertEquals(setOf("lib/a.dart"), stored.watched.keys)
        assertEquals(2, result.reconciled!!.mutants.size)
    }

    private fun storedFor(mode: RunMode): pl.rynasiewicz.mutationtesting.history.HistoryEntry {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("a")
        val scripts = mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())
        return (controller(scripts).run(RunSpec(workspace(), "lib", context, mode), RecordingObserver(), history).record as RecordResult.Stored).entry
    }

    @Test
    fun `an unsampled Full run stores its closures and is not a subset`() {
        val entry = storedFor(RunMode.Full(closures = mapOf("lib/a.dart" to "digest")))
        assertFalse(entry.subset)
        assertNull(entry.sampleSize)
        assertEquals(mapOf("lib/a.dart" to "digest"), entry.closureDigests)
    }

    @Test
    fun `a Subset run is stored as a subset with no closures`() {
        val entry = storedFor(RunMode.Subset(sampleSize = 5))
        assertTrue(entry.subset)
        assertEquals(5, entry.sampleSize)
        assertNull(entry.closureDigests)
    }

    @Test
    fun `a Diff mode carries only the changed lines and the related-sources mapping`() {
        assertEquals(setOf("changed", "related"), RunMode.Diff::class.java.declaredFields.map { it.name }.toSet())
        assertEquals(setOf("sampleSize"), RunMode.Subset::class.java.declaredFields.map { it.name }.toSet())
    }

    private fun runWith(finished: Any, exit: Int = 0): Pair<ControllerRun, HistoryStore> {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("a")
        val script = Script(
            stdout = "$prefix${ProtocolFixtures.mutantTested(ProtocolFixtures.mutant("1", 1, "Killed"))}\n$prefix$finished\n",
            exit = exit,
            onStart = { root.resolve("out").also(Files::createDirectories).resolve("report.json").writeText(ProtocolFixtures.report().toString()) },
        )
        val result = controller(mapOf("prepare" to Script(), "run" to script, "cleanup" to Script())).run(RunSpec(workspace(), "lib", context), RecordingObserver(), history)
        return result to history
    }

    @Test
    fun `a partial runFinished is stored as partial, never latest-full, with the adapter's reason`() {
        val (result, store) = runWith(ProtocolFixtures.partialRunFinished("out/report.json", true, "red baseline"))
        assertTrue(result.run.outcome is RunOutcome.Partial)
        val entry = (result.record as RecordResult.Stored).entry
        assertTrue(entry.partial)
        assertEquals("red baseline", entry.partialReason)
        assertTrue(result.reconciled!!.partial)
        assertNull(result.reconciled!!.metrics)
        assertNull(store.lastFullFor("lib"))
        assertNull(store.lastScore())
    }

    @Test
    fun `a runFinished with a non-zero exit code and no partial field is never stored as a full run`() {
        val (result, store) = runWith(ProtocolFixtures.runFinished("out/report.json"), exit = 3)
        assertTrue(result.run.outcome is RunOutcome.Finished)
        assertTrue((result.record as RecordResult.Stored).entry.partial)
        assertTrue(result.reconciled!!.partial)
        assertNull(store.lastFullFor("lib"))
    }

    @Test
    fun `a clean runFinished is still stored as a full run`() {
        val (result, store) = runWith(ProtocolFixtures.runFinished("out/report.json"))
        assertFalse((result.record as RecordResult.Stored).entry.partial)
        assertFalse(result.reconciled!!.partial)
        assertEquals((result.record as RecordResult.Stored).entry.runId, store.lastFullFor("lib")!!.runId)
    }

    @Test
    fun `an audit run asks the adapter with MUTATION_AUDIT and is stored flagged audit`() {
        val scripts = mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())
        val auditing = workspace().let { it.copy(adapter = it.adapter!!.copy(capabilities = it.adapter!!.capabilities.orEmpty() + Capability.AUDIT)) }
        val stored = (controller(scripts).run(RunSpec(auditing, "lib", context.copy(audit = true)), RecordingObserver(), history).record as RecordResult.Stored).entry
        assertEquals("1", envs.getValue("run")[CommandRunner.AUDIT_ENV])
        assertTrue(stored.audit)
    }

    @Test
    fun `an audit run on an adapter without the audit capability stores no history entry`() {
        val scripts = mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())
        val run = controller(scripts).run(RunSpec(workspace(), "lib", context.copy(audit = true)), RecordingObserver(), history)
        assertTrue(run.run.outcome is RunOutcome.ConfigProblem)
        assertTrue(history.load().entries.isEmpty())
        assertFalse(envs.containsKey("run"))
    }

    private fun mutatorEnv(selection: MutatorSelection?, vararg caps: Capability): Pair<String?, RecordingObserver> {
        val ws = workspace().let { it.copy(mutators = selection, adapter = it.adapter!!.copy(capabilities = it.adapter!!.capabilities.orEmpty() + caps)) }
        val observer = RecordingObserver()
        controller(mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())).run(RunSpec(ws, "lib", context), observer, history)
        return envs.getValue("run")[MutatorEnv.NAME] to observer
    }

    private fun baselineEnv(runs: Int?, declared: Boolean = true): String? {
        val base = workspace()
        val ws = base.copy(baselineRuns = runs, adapter = base.adapter!!.copy(capabilities = base.adapter!!.capabilities.orEmpty() + listOfNotNull(Capability.BASELINE_RUNS.takeIf { declared })))
        controller(mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())).run(RunSpec(ws, "lib", context), RecordingObserver(), history)
        return envs.getValue("run")[CommandRunner.BASELINE_RUNS_ENV]
    }

    @Test
    fun `an adapter that fails closed on a malformed ignore file is a partial run with that one warning and no stored score`() {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("a")
        val warning = ProtocolFixtures.warning("mutation-ignore.json: not valid JSON").toString()
        val finished = ProtocolFixtures.partialRunFinished("out/report.json", true, "mutation-ignore.json is malformed; no ignore rule was applied").toString()
        val script = Script(
            stdout = "$prefix$warning\n$prefix$finished\n",
            onStart = { root.resolve("out").also(Files::createDirectories).resolve("report.json").writeText(ProtocolFixtures.report().toString()) },
        )
        val observer = RecordingObserver()
        val result = controller(mapOf("prepare" to Script(), "run" to script, "cleanup" to Script())).run(RunSpec(workspace(), "lib", context), observer, history)
        val outcome = result.run.outcome as RunOutcome.Partial
        assertEquals(PartialReason.ADAPTER_REPORTED, outcome.reason)
        assertTrue("malformed" in outcome.detail.orEmpty(), outcome.detail.toString())
        assertEquals(1, observer.events.count { it is AdapterEvent.Warning })
        assertTrue(result.reconciled!!.partial)
        assertTrue((result.record as RecordResult.Stored).entry.partialRun, "stored as partial, never the shown score")
    }

    @Test
    fun `an adapter that errors on a malformed re-run file ends without a run and is never a stored full run`() {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("a")
        val result = controller(mapOf("prepare" to Script(), "run" to Script(exit = 64), "cleanup" to Script())).run(RunSpec(workspace(), "lib", context), RecordingObserver(), history)
        assertTrue(result.run.outcome is RunOutcome.Partial, result.run.outcome.toString())
        assertEquals(PartialReason.CRASHED, (result.run.outcome as RunOutcome.Partial).reason)
        assertTrue(result.record == null || result.record is RecordResult.Skipped || (result.record as? RecordResult.Stored)?.entry?.partialRun == true)
        assertTrue(history.load().entries.none { !it.partialRun }, "no full run stored")
    }

    private fun versionRun(minimum: String?, reported: String?): Pair<RunResult, List<String>> {
        val base = workspace()
        val ws = base.copy(adapter = base.adapter!!.copy(minAdapterVersion = minimum))
        steps.clear()
        val keys = reported?.let { mapOf(AdapterDescription.ADAPTER_VERSION to it) }.orEmpty()
        val run = controller(mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script()))
            .run(RunSpec(ws, "lib", context, fingerprint = RunFingerprint(keys)), RecordingObserver(), history)
        return run.run to steps.toList()
    }

    @Test
    fun `no minAdapterVersion means no check, whatever describe reported`() {
        val (result, launched) = versionRun(null, null)
        assertTrue(result.outcome is RunOutcome.Finished, result.outcome.toString())
        assertEquals(listOf("prepare", "run", "cleanup"), launched)
    }

    @Test
    fun `an equal or newer adapter version lets the run proceed`() {
        listOf("1.1.0", "1.2.0", "1.10.0").forEach {
            assertTrue(versionRun("1.1.0", it).first.outcome is RunOutcome.Finished, it)
        }
    }

    @Test
    fun `an older or unreported adapter version is a config problem naming both versions, and nothing is launched`() {
        val (older, launchedOlder) = versionRun("1.1.0", "1.0.0")
        val problem = older.outcome as RunOutcome.ConfigProblem
        assertTrue("1.0.0" in problem.message && "1.1.0" in problem.message, problem.message)
        assertEquals(emptyList<String>(), launchedOlder)
        val (absent, launchedAbsent) = versionRun("1.1.0", null)
        assertTrue((absent.outcome as RunOutcome.ConfigProblem).message.contains("1.1.0"))
        assertEquals(emptyList<String>(), launchedAbsent)
    }

    @Test
    fun `an adapter version passed explicitly is checked instead of the fingerprint's`() {
        val base = workspace()
        val ws = base.copy(adapter = base.adapter!!.copy(minAdapterVersion = "2.0.0"))
        val result = controller(mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script()))
            .run(RunSpec(ws, "lib", context, adapterVersion = "1.0.0"), RecordingObserver(), history)
        assertTrue(result.run.outcome is RunOutcome.ConfigProblem)
    }

    @Test
    fun `an absent baselineRuns sets no variable so the adapter default applies`() {
        assertNull(baselineEnv(null))
    }

    @Test
    fun `baselineRuns is not passed to an adapter that does not declare the capability`() {
        assertNull(baselineEnv(3, declared = false))
    }

    @Test
    fun `baselineRuns is passed as MUTATION_BASELINE_RUNS`() {
        assertEquals("1", baselineEnv(1))
        assertEquals("4", baselineEnv(4))
    }

    @Test
    fun `no mutator selection sets no variable and warns nothing`() {
        val (value, observer) = mutatorEnv(null, Capability.MUTATOR_SELECTION)
        assertNull(value)
        assertEquals(emptyList<String>(), observer.warnings)
    }

    @Test
    fun `an include only selection is passed as JSON`() {
        assertEquals("""{"include":["Math*"]}""", mutatorEnv(MutatorSelection(include = listOf("Math*")), Capability.MUTATOR_SELECTION).first)
    }

    @Test
    fun `an exclude only selection is passed as JSON`() {
        assertEquals("""{"exclude":["Void*"]}""", mutatorEnv(MutatorSelection(exclude = listOf("Void*")), Capability.MUTATOR_SELECTION).first)
    }

    @Test
    fun `both lists are passed, leaving exclude to win in the adapter`() {
        assertEquals(
            """{"include":["Math*"],"exclude":["MathFoo"]}""",
            mutatorEnv(MutatorSelection(listOf("Math*"), listOf("MathFoo")), Capability.MUTATOR_SELECTION).first,
        )
    }

    @Test
    fun `an adapter without mutatorSelection gets no variable, a warning, and the run proceeds`() {
        val (value, observer) = mutatorEnv(MutatorSelection(exclude = listOf("Void*")))
        assertNull(value)
        assertTrue(observer.warnings.any { "mutator selection not supported" in it }, observer.warnings.toString())
        assertTrue(envs.containsKey("run"))
    }

    @Test
    fun `an ordinary run sets no audit variable and is not flagged`() {
        val scripts = mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())
        val stored = (controller(scripts).run(RunSpec(workspace(), "lib", context), RecordingObserver(), history).record as RecordResult.Stored).entry
        assertFalse(CommandRunner.AUDIT_ENV in envs.getValue("run"))
        assertFalse(stored.audit)
    }

    @Test
    fun `the run's warning events are stored on its history entry`() {
        val extra = "$prefix${ProtocolFixtures.warning("rule matched nothing", "mutation-ignore.json#0")}\n$prefix${ProtocolFixtures.warning("bare")}\n"
        val scripts = mapOf("prepare" to Script(), "run" to runScript(extra = extra), "cleanup" to Script())
        val stored = (controller(scripts).run(RunSpec(workspace(), "lib", context), RecordingObserver(), history).record as RecordResult.Stored).entry
        assertEquals(listOf(RunWarning("rule matched nothing", "mutation-ignore.json#0"), RunWarning("bare", null)), stored.warnings)
        assertEquals(stored.warnings, history.load().entries.single().warnings)
    }

    @Test
    fun `flakyTests events are stored sorted and unioned with the legacy warning, and never make the run partial`() {
        val extra = "$prefix${ProtocolFixtures.flakyTests("b", "a")}\n$prefix${ProtocolFixtures.flakyTests("a", "c")}\n$prefix${ProtocolFixtures.warning("flaky test: d")}\n"
        val scripts = mapOf("prepare" to Script(), "run" to runScript(extra = extra), "cleanup" to Script())
        val stored = (controller(scripts).run(RunSpec(workspace(), "lib", context), RecordingObserver(), history).record as RecordResult.Stored).entry
        assertEquals(listOf("a", "b", "c", "d"), stored.flakyTests)
        assertEquals(stored.flakyTests, history.load().entries.single().flakyTests)
        assertFalse(stored.partialRun)
    }

    @Test
    fun `an empty flakyTests event stores no names`() {
        val extra = "$prefix${ProtocolFixtures.flakyTests()}\n"
        val scripts = mapOf("prepare" to Script(), "run" to runScript(extra = extra), "cleanup" to Script())
        val stored = (controller(scripts).run(RunSpec(workspace(), "lib", context), RecordingObserver(), history).record as RecordResult.Stored).entry
        assertEquals(emptyList<String>(), stored.flakyTests)
    }

    @Test
    fun `a run with no warning events stores an empty warning list`() {
        val scripts = mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())
        val stored = (controller(scripts).run(RunSpec(workspace(), "lib", context), RecordingObserver(), history).record as RecordResult.Stored).entry
        assertEquals(emptyList<RunWarning>(), stored.warnings)
    }

    @Test
    fun `every report file's content hash is recorded, watch globs or not`() {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("a")
        root.resolve("lib/unreported.dart").writeText("b")
        val scripts = mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())
        val result = controller(scripts).run(RunSpec(workspace().copy(watch = null), "lib", context), RecordingObserver(), history)
        val stored = (result.record as RecordResult.Stored).entry
        assertEquals(mapOf("lib/a.dart" to Watch.hash("a".toByteArray())), stored.sources)
        assertTrue(stored.watched.isEmpty())
    }

    @Test
    fun `a whole-workspace run hashes the report's files once the run has ended, not the tree before it`() {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("before")
        val run = runScript().let { Script(it.stdout, onStart = { it.onStart(); root.resolve("lib/a.dart").writeText("a") }) }
        val scripts = mapOf("prepare" to Script(), "run" to run, "cleanup" to Script())
        val result = controller(scripts).run(RunSpec(workspace().copy(watch = null), "", context), RecordingObserver(), history)
        val stored = (result.record as RecordResult.Stored).entry
        assertEquals(mapOf("lib/a.dart" to Watch.hash("a".toByteArray())), stored.sources)
    }

    private fun editingRun(path: String, content: String) =
        runScript().let { Script(it.stdout, onStart = { it.onStart(); root.resolve(path).writeText(content) }) }

    private fun targetContext(vararg files: String) = RunContext(root, mapOf("target" to "lib"), { null }, targetFiles = files.map(root::resolve))

    @Test
    fun `a target source edited while the run is in progress is recorded as it was when the run started`() {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("before")
        val scripts = mapOf("prepare" to Script(), "run" to editingRun("lib/a.dart", "saved during the run"), "cleanup" to Script())
        val result = controller(scripts).run(RunSpec(workspace().copy(watch = null), "lib", targetContext("lib/a.dart")), RecordingObserver(), history)
        val stored = (result.record as RecordResult.Stored).entry
        assertEquals(mapOf("lib/a.dart" to Watch.hash("before".toByteArray())), stored.sources)
    }

    @Test
    fun `only the target's files are hashed before the run, not the whole workspace`() {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("a")
        root.resolve("lib/b.dart").writeText("b")
        root.resolve("lib/unrelated.dart").writeText("u")
        val scripts = mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())
        val result = controller(scripts).run(RunSpec(workspace().copy(watch = null), "lib", targetContext("lib/a.dart", "lib/b.dart")), RecordingObserver(), history)
        val stored = (result.record as RecordResult.Stored).entry
        assertEquals(setOf("lib/a.dart", "lib/b.dart"), stored.sources.keys)
    }

    @Test
    fun `a report file outside the target is still hashed after the run`() {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("before")
        root.resolve("lib/b.dart").writeText("b")
        val scripts = mapOf("prepare" to Script(), "run" to editingRun("lib/a.dart", "a"), "cleanup" to Script())
        val result = controller(scripts).run(RunSpec(workspace().copy(watch = null), "lib", targetContext("lib/b.dart")), RecordingObserver(), history)
        val stored = (result.record as RecordResult.Stored).entry
        assertEquals(Watch.hash("a".toByteArray()), stored.sources["lib/a.dart"])
        assertEquals(Watch.hash("b".toByteArray()), stored.sources["lib/b.dart"])
    }

    @Test
    fun `cancel while prepare runs skips run and still runs cleanup`() {
        val cancel = CancelToken()
        val scripts = mapOf("prepare" to Script(exit = null, onStart = cancel::cancel), "run" to runScript(), "cleanup" to Script())
        val result = controller(scripts).run(RunSpec(workspace(), "lib", context), RecordingObserver(), history, cancel)
        assertEquals(listOf("prepare", "cleanup"), steps)
        assertTrue(result.run.outcome is RunOutcome.Partial)
        assertTrue(history.load().entries.isEmpty())
    }

    @Test
    fun `a report failing validation is not stored`() {
        val scripts = mapOf("prepare" to Script(), "run" to runScript(report = """{"schemaVersion":"2"}"""), "cleanup" to Script())
        val result = controller(scripts).run(RunSpec(workspace(), "lib", context), RecordingObserver(), history)
        assertTrue((result.record as RecordResult.Skipped).reason.contains("report"))
        assertTrue(history.load().entries.isEmpty())
    }

    @Test
    fun `a run without runFinished is partial and not stored`() {
        val scripts = mapOf("prepare" to Script(), "run" to Script(exit = 1), "cleanup" to Script())
        val result = controller(scripts).run(RunSpec(workspace(), "lib", context), RecordingObserver(), history)
        assertTrue(result.reconciled!!.partial)
        assertNull(history.lastFor("lib"))
    }

    @Test
    fun `the controller loads without the IntelliJ platform on the classpath`() {
        val urls = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }
        val loader = object : URLClassLoader(urls.toTypedArray(), ClassLoader.getPlatformClassLoader()) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name.startsWith("com.intellij.")) throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        listOf(MutationRunController::class, CommandRunner::class, HistoryStore::class, Reconciler::class, PromptTemplate::class, Watch::class).forEach {
            val loaded = Class.forName(it.java.name, true, loader)
            loaded.declaredMethods
            loaded.declaredFields
        }
    }

    @Test
    fun `the used tests and the manifests the config names are hashed and recorded`() {
        Files.createDirectories(root.resolve("lib"))
        Files.createDirectories(root.resolve("test"))
        root.resolve("lib/a.dart").writeText("a")
        root.resolve("test/a_test.dart").writeText("t")
        root.resolve("pubspec.lock").writeText("lock")
        root.resolve("other.lock").writeText("x")
        val ws = workspace().copy(tests = TestFiles(manifests = listOf("pubspec.lock")))
        val scripts = mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())
        val used = mapOf("test/a_test.dart" to listOf("naming:a"))
        val stored = (controller(scripts).run(RunSpec(ws, "lib", context, usedTests = used), RecordingObserver(), history).record as RecordResult.Stored).entry
        assertEquals(mapOf("test/a_test.dart" to UsedTest(Watch.hash("t".toByteArray()), listOf("naming:a"))), stored.tests)
        assertEquals(mapOf("pubspec.lock" to Watch.hash("lock".toByteArray())), stored.manifests)
    }

    @Test
    fun `a run that used no test records an empty set, not an unrecorded one`() {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("a")
        val scripts = mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())
        val stored = (controller(scripts).run(RunSpec(workspace(), "lib", context, usedTests = null), RecordingObserver(), history).record as RecordResult.Stored).entry
        assertEquals(emptyMap<String, UsedTest>(), stored.tests)
    }

    private fun historyWorkspace() = workspace().let { it.copy(adapter = it.adapter!!.copy(env = mapOf("HIST" to "\${historyDir}"))) }

    @Test
    fun `historyDir expands to a per-adapter directory that is emptied when the fingerprint changes`() {
        val scripts = mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())
        fun fp(value: String) = RunFingerprint(mapOf(AdapterDescription.ADAPTER_ID to "stryker_net", "run.argv" to value))
        controller(scripts).run(RunSpec(historyWorkspace(), "lib", context, fingerprint = fp("a")), RecordingObserver(), history)
        val dir = Path.of(envs.getValue("run").getValue("HIST"))
        assertEquals(root.resolve(".mutation/history/stryker_net/app/data").toAbsolutePath(), dir.toAbsolutePath())
        dir.resolve("baseline.json").writeText("kept")
        controller(scripts).run(RunSpec(historyWorkspace(), "lib", context, fingerprint = fp("a")), RecordingObserver(), history)
        assertTrue(Files.exists(dir.resolve("baseline.json")))
        controller(scripts).run(RunSpec(historyWorkspace(), "lib", context, fingerprint = fp("b")), RecordingObserver(), history)
        assertFalse(Files.exists(dir.resolve("baseline.json")))
    }

    @Test
    fun `an adapter without historyDir gets no history directory`() {
        val scripts = mapOf("prepare" to Script(), "run" to runScript(), "cleanup" to Script())
        controller(scripts).run(RunSpec(workspace(), "lib", context, fingerprint = RunFingerprint(mapOf(AdapterDescription.ADAPTER_ID to "x"))), RecordingObserver(), history)
        assertFalse(Files.exists(root.resolve(".mutation/history")))
    }
}
