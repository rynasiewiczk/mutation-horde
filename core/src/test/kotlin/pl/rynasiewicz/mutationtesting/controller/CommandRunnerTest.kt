package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.OsOverride
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.Concurrency
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.RunDefaults
import pl.rynasiewicz.mutationtesting.config.Timeouts
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.readText
import kotlin.io.path.writeText

class CommandRunnerTest {
    @TempDir
    lateinit var root: Path

    private var now = 0L
    private val finished = ProtocolFixtures.runFinished("report.json").toString()
    private val tested = ProtocolFixtures.mutantTested(ProtocolFixtures.mutant("1", 1, "Killed")).toString()
    private val prefix = "@@ "

    /** One launched command: what it prints, how it ends; null [exit] hangs until killed. */
    private inner class Script(
        val stdout: String = "",
        val exit: Int? = 0,
        val tree: FakeNode = FakeNode("proc"),
        /** Replaces [stdout]; a stream whose writer never closes stands for a survivor holding the pipe. */
        val stdoutStream: (() -> InputStream)? = null,
        val onStart: () -> Unit = {},
    )

    private data class Launch(val argv: List<String>, val env: Map<String, String>, val workingDir: Path, val remove: Set<String> = emptySet()) {
        /** What the child would see given a parent environment holding [inherited]. */
        fun childEnv(inherited: Map<String, String>) = inherited - remove + env
    }

    private inner class FakeLauncher(val scripts: Map<String, Script>) : ProcessLauncher {
        val launches = mutableListOf<Launch>()
        val names get() = launches.map { it.argv.first() }

        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess = start(argv, env, emptySet(), workingDir)

        override fun start(argv: List<String>, env: Map<String, String>, remove: Set<String>, workingDir: Path): AdapterProcess {
            launches += Launch(argv, env, workingDir, remove)
            val script = scripts.getValue(argv.first())
            script.onStart()
            return object : AdapterProcess {
                override val stdout: InputStream = script.stdoutStream?.invoke() ?: ByteArrayInputStream(script.stdout.toByteArray())
                override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
                override val tree: ProcNode = script.tree
                override fun waitFor(timeout: Duration): Boolean {
                    if (script.exit != null || !script.tree.alive) return true
                    now += timeout.toNanos().coerceAtLeast(1)
                    return false
                }
                override fun exitCode() = if (script.tree.alive) script.exit!! else KILLED
            }
        }
    }

    private class FakeEditorLock : EditorLock {
        val locked = mutableSetOf<Path>()
        val history = mutableListOf<String>()
        override fun lock(files: List<Path>) {
            locked += files
            history += "lock"
        }
        override fun unlock(files: List<Path>) {
            locked -= files.toSet()
            history += "unlock"
        }
    }

    private val editor = FakeEditorLock()

    private fun runner(launcher: FakeLauncher, slots: RunSlots = RunSlots()) = CommandRunner(launcher, slots, editor) { now }

    private fun workspace(
        prepare: List<String>? = null,
        run: List<String> = listOf("run", "\${target}"),
        cleanup: List<String>? = listOf("cleanup"),
        listTargets: List<String>? = null,
        describe: List<String>? = null,
        capabilities: List<Capability> = emptyList(),
        inPlace: Boolean = false,
        events: EventChannel = EventChannel.STDOUT,
        env: Map<String, String>? = null,
        timeouts: Timeouts? = null,
        mutantRunInPlace: Boolean? = null,
        exclusiveRun: Boolean? = null,
        parallelRuns: Int = 1,
    ) = Workspace(
        name = "app",
        adapter = Adapter(
            prepare = prepare, listTargets = listTargets, describe = describe, run = run, cleanup = cleanup, events = events, eventPrefix = prefix,
            mutatesInPlace = inPlace, mutantRunMutatesInPlace = mutantRunInPlace, exclusiveRun = exclusiveRun, capabilities = capabilities, env = env,
        ),
        defaults = RunDefaults(timeout = 120),
        timeouts = timeouts,
        concurrency = Concurrency(parallelRuns = parallelRuns),
    )

    private fun target() = root.resolve("lib/a.dart").also { Files.createDirectories(it.parent); if (!Files.exists(it)) it.writeText("original") }

    private fun context(eventsFile: Path? = null) = RunContext(
        workspaceRoot = root,
        variables = mapOf("target" to "lib/a.dart") + listOfNotNull(eventsFile?.let { "eventsFile" to it.toString() }),
        env = { if (it == "HOME_DIR") "/home/me" else null },
        targetFiles = listOf(target()),
        journal = root.resolve(".journal/run.json"),
    )

    private fun ok(events: String = "$prefix$tested\n$prefix$finished\n") = Script(stdout = events)

    private val inherited = mapOf(
        CommandRunner.CHANGED_LINES_ENV to "/stale/lines.json",
        CommandRunner.AUDIT_ENV to "1",
        CommandRunner.NESTED_ROOTS_ENV to "stale",
        CommandRunner.RERUN_ENV to "/stale/rerun.json",
        CommandRunner.BASELINE_RUNS_ENV to "9",
        CommandRunner.TESTS_NARROWED_ENV to "1",
        MutatorEnv.NAME to "{}",
        "PATH" to "/bin",
    )

    private fun everyCommandWorkspace() = workspace(
        prepare = listOf("prepare"), listTargets = listOf("list"), describe = listOf("describe"),
    ).let { w -> w.copy(adapter = w.adapter!!.copy(listImports = listOf("imports"))) }

    @Test
    fun `every command strips inherited controller variables the controller does not set`() {
        val launcher = FakeLauncher(
            mapOf("prepare" to Script(), "list" to Script(stdout = "[]"), "describe" to Script(stdout = "{}"), "imports" to Script(stdout = "{}"), "run" to ok(), "cleanup" to Script()),
        )
        val runner = runner(launcher)
        val ws = everyCommandWorkspace()
        runner.listTargets(ws, context(), RecordingObserver())
        runner.describe(ws, context(), RecordingObserver())
        runner.listImports(ws, context(), RecordingObserver())
        runner.prepare(ws, context(), RecordingObserver(), 30)
        runner.run(ws, context(), RecordingObserver())
        assertEquals(listOf("list", "describe", "imports", "prepare", "prepare", "run", "cleanup"), launcher.names)
        launcher.launches.forEach { launch ->
            val child = launch.childEnv(inherited)
            assertFalse(CommandRunner.CHANGED_LINES_ENV in child, "${launch.argv.first()} kept ${CommandRunner.CHANGED_LINES_ENV}")
            assertFalse(CommandRunner.AUDIT_ENV in child, "${launch.argv.first()} kept ${CommandRunner.AUDIT_ENV}")
            assertFalse(CommandRunner.NESTED_ROOTS_ENV in child, "${launch.argv.first()} kept ${CommandRunner.NESTED_ROOTS_ENV}")
            CommandRunner.CONTROLLER_ENV.forEach { assertFalse(it in child, "${launch.argv.first()} kept $it") }
            assertEquals("/bin", child["PATH"])
        }
    }

    @Test
    fun `every const val ending in _ENV in CommandRunner, and MutatorEnv's name, is a stripped controller variable`() {
        val declared = CommandRunner.Companion::class.java.declaringClass.declaredFields
            .filter { it.name.endsWith("_ENV") && java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { f -> f.isAccessible = true; f.get(null) as String }
        assertTrue(declared.size >= 5, declared.toString())
        val missing = (declared + MutatorEnv.NAME).filterNot { it in CommandRunner.CONTROLLER_ENV }
        assertEquals(emptyList<String>(), missing, "missing from CONTROLLER_ENV")
    }

    @Test
    fun `an adapter env entry passes through, and one named like a stripped name is dropped`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        runner(launcher).run(workspace(env = mapOf("MY_TOOL" to "x", MutatorEnv.NAME to "adapter-set")), context(), RecordingObserver())
        val child = launcher.launches.first().childEnv(inherited)
        assertEquals("x", child["MY_TOOL"])
        assertFalse(MutatorEnv.NAME in child)
    }

    @Test
    fun `a diff run, an audit run and nested roots still set their own values over inherited ones`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val lines = root.resolve("lines.json")
        val ws = workspace(capabilities = listOf(Capability.AUDIT)).copy(nestedRoots = listOf("a/b"))
        runner(launcher).run(ws, context().copy(audit = true, changedLinesFile = lines), RecordingObserver())
        launcher.launches.forEach { launch ->
            val child = launch.childEnv(inherited)
            assertEquals(lines.toAbsolutePath().toString(), child[CommandRunner.CHANGED_LINES_ENV])
            assertEquals("1", child[CommandRunner.AUDIT_ENV])
            assertEquals("a/b", child[CommandRunner.NESTED_ROOTS_ENV])
        }
    }

    @Test
    fun `the OS override replaces every command it gives, for runs and listTargets`() {
        val ws = workspace(listTargets = listOf("tree")).let { w ->
            w.copy(adapter = w.adapter!!.copy(windows = OsOverride(listTargets = listOf("tree.bat"), run = listOf("run.bat", "\${target}"))))
        }
        val windows = FakeLauncher(mapOf("tree.bat" to Script(stdout = "[]"), "run.bat" to ok(), "cleanup" to Script()))
        CommandRunner(windows, RunSlots(), editor, Os.WINDOWS) { now }.listTargets(ws, context(), RecordingObserver())
        CommandRunner(windows, RunSlots(), editor, Os.WINDOWS) { now }.run(ws, context(), RecordingObserver())
        assertEquals(listOf("tree.bat", "run.bat", "cleanup"), windows.launches.map { it.argv.first() })
        val unix = FakeLauncher(mapOf("tree" to Script(stdout = "[]")))
        CommandRunner(unix, RunSlots(), editor, Os.LINUX) { now }.listTargets(ws, context(), RecordingObserver())
        assertEquals(listOf("tree"), unix.launches.map { it.argv.first() })
    }

    @Test
    fun `workspace roots nested in this one are passed to the adapter, newline-separated`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        runner(launcher).run(workspace().copy(nestedRoots = listOf("Clients/FlutterApp", "tools/x")), context(), RecordingObserver())
        assertEquals("Clients/FlutterApp\ntools/x", launcher.launches.first().env[CommandRunner.NESTED_ROOTS_ENV])
    }

    @Test
    fun `an adapter env entry named like a controller variable is dropped with one warning naming it, in any case`() {
        CommandRunner.CONTROLLER_ENV.forEach { name ->
            listOf(name, name.lowercase(), name.mapIndexed { i, c -> if (i % 2 == 0) c.lowercaseChar() else c.uppercaseChar() }.joinToString("")).forEach { key ->
                val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
                val observer = RecordingObserver()
                runner(launcher).run(workspace(env = mapOf(key to "x", "KEEP" to "v")), context(), observer)
                launcher.launches.forEach { launch ->
                    assertFalse(launch.env.keys.any { it.equals(name, ignoreCase = true) }, "$key reached ${launch.argv.first()}")
                    assertEquals("v", launch.env["KEEP"])
                }
                assertEquals(1, observer.warnings.count { key in it }, "$key: ${observer.warnings}")
            }
        }
    }

    @Test
    fun `adapter env cannot override a value the controller sets`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val ws = workspace(env = mapOf(CommandRunner.NESTED_ROOTS_ENV to "evil")).copy(nestedRoots = listOf("a"))
        runner(launcher).run(ws, context(), RecordingObserver())
        assertEquals("a", launcher.launches.first().env[CommandRunner.NESTED_ROOTS_ENV])
    }

    @Test
    fun `adapter env without a controller name passes through with no warning`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val observer = RecordingObserver()
        runner(launcher).run(workspace(env = mapOf("KEEP" to "v")), context(), observer)
        assertEquals("v", launcher.launches.first().env["KEEP"])
        assertTrue(observer.warnings.isEmpty(), observer.warnings.toString())
    }

    @Test
    fun `no nested roots sets no variable`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        runner(launcher).run(workspace(), context(), RecordingObserver())
        assertFalse(CommandRunner.NESTED_ROOTS_ENV in launcher.launches.first().env)
    }

    @Test
    fun `commands launch as argv in the workspace root with the merged env`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val result = runner(launcher).run(workspace(env = mapOf("HOME" to "\${env:HOME_DIR}", "MODE" to "a b; c")), context(), RecordingObserver())
        val run = launcher.launches.first()
        assertEquals(listOf("run", "lib/a.dart"), run.argv)
        assertEquals(root, run.workingDir)
        assertEquals(mapOf("HOME" to "/home/me", "MODE" to "a b; c"), run.env)
        assertTrue(result.outcome is RunOutcome.Finished)
    }

    private val rerunTarget = RerunTarget("7", "a \"q\" \\ \u017c ", listOf("t/a_test.dart: x"))

    private fun rerunWorkspace(capabilities: List<Capability> = listOf(Capability.MUTANT_TARGET)) = workspace(capabilities = capabilities)

    /** Runs [context] and returns the env's `MUTATION_RERUN` path and the file's text as the adapter would read them. */
    private fun rerunSeen(workspace: Workspace, context: RunContext): Pair<String?, String?> {
        var seen: Pair<String?, String?> = null to null
        lateinit var launcher: FakeLauncher
        launcher = FakeLauncher(
            mapOf(
                "run" to Script(stdout = "$prefix$finished\n", onStart = {
                    val path = launcher.launches.last().env[CommandRunner.RERUN_ENV]
                    seen = path to path?.let { Path.of(it).readText() }
                }),
                "cleanup" to Script(),
            ),
        )
        runner(launcher).run(workspace, context, RecordingObserver())
        return seen
    }

    @Test
    fun `an audit run on an adapter without the audit capability is a config problem that launches nothing`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        var recorded = false
        val result = runner(launcher).run(workspace(capabilities = listOf(Capability.IGNORES)), context().copy(audit = true), RecordingObserver()) { recorded = true }
        val outcome = result.outcome as RunOutcome.ConfigProblem
        assertTrue(outcome.message.contains("audit"), outcome.message)
        assertTrue(launcher.launches.isEmpty())
        assertFalse(recorded)
    }

    @Test
    fun `an audit run on an adapter with the audit capability sets MUTATION_AUDIT, and a plain run does not`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        runner(launcher).run(workspace(capabilities = listOf(Capability.AUDIT)), context().copy(audit = true), RecordingObserver())
        assertEquals("1", launcher.launches.first { it.argv.first() == "run" }.env[CommandRunner.AUDIT_ENV])
        val plain = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        runner(plain).run(workspace(capabilities = listOf(Capability.AUDIT)), context(), RecordingObserver())
        assertEquals(null, plain.launches.first { it.argv.first() == "run" }.env[CommandRunner.AUDIT_ENV])
    }

    @Test
    fun `MUTATION_TESTS_NARROWED is set only for an audit run over narrowed tests on an audit adapter`() {
        fun narrowed(context: RunContext, caps: List<Capability> = listOf(Capability.AUDIT)): String? {
            val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
            runner(launcher).run(workspace(capabilities = caps), context, RecordingObserver())
            return launcher.launches.firstOrNull { it.argv.first() == "run" }?.childEnv(mapOf(CommandRunner.TESTS_NARROWED_ENV to "1"))?.get(CommandRunner.TESTS_NARROWED_ENV)
        }
        assertEquals("1", narrowed(context().copy(audit = true, testsNarrowed = true)))
        assertEquals(null, narrowed(context().copy(testsNarrowed = true)), "normal run")
        assertEquals(null, narrowed(context().copy(audit = true, testsNarrowed = true), caps = listOf(Capability.IGNORES)), "no audit capability")
        assertEquals(null, narrowed(context().copy(audit = true)), "all tests")
        assertTrue(CommandRunner.TESTS_NARROWED_ENV in CommandRunner.CONTROLLER_ENV)
    }

    @Test
    fun `a run carrying a re-run target gives a mutantTarget adapter an absolute MUTATION_RERUN file holding it`() {
        val (path, text) = rerunSeen(rerunWorkspace(), context().copy(rerun = rerunTarget))
        assertTrue(Path.of(path!!).isAbsolute)
        val json = com.fasterxml.jackson.databind.ObjectMapper().readTree(text)
        assertEquals("7", json["id"].asText())
        assertEquals(rerunTarget.original, json["original"].asText())
        assertEquals(listOf("t/a_test.dart: x"), json["flaky"].map { it.asText() })
        assertFalse(Files.exists(Path.of(path)), "the file is removed once the run ends")
    }

    @Test
    fun `an empty flaky list is written as an empty array, not absent`() {
        val (_, text) = rerunSeen(rerunWorkspace(), context().copy(rerun = RerunTarget("7", "+")))
        assertEquals("[]", com.fasterxml.jackson.databind.ObjectMapper().readTree(text)["flaky"].toString())
    }

    @Test
    fun `no re-run file without a target, without mutantTarget, or for a multi-id run that only sets mutants`() {
        assertEquals(null to null, rerunSeen(rerunWorkspace(), context()))
        assertEquals(null to null, rerunSeen(rerunWorkspace(), context().let { it.copy(variables = it.variables + ("mutants" to "1,2")) }))
    }

    @Test
    fun `a stale MUTATION_RERUN in the parent environment is stripped from every command`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        runner(launcher).run(rerunWorkspace(), context(), RecordingObserver())
        launcher.launches.forEach { assertFalse(CommandRunner.RERUN_ENV in it.childEnv(mapOf(CommandRunner.RERUN_ENV to "/stale.json"))) }
    }

    @Test
    fun `a re-run adds nothing to the run argv`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        runner(launcher).run(rerunWorkspace(), context().copy(rerun = rerunTarget), RecordingObserver())
        assertEquals(listOf("run", "lib/a.dart"), launcher.launches.first().argv)
    }

    @Test
    fun `timeout is passed only to an adapter declaring mutantTimeout`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        runner(launcher).run(workspace(run = listOf("run", "--timeout", "\${timeout}"), capabilities = listOf(Capability.MUTANT_TIMEOUT)), context(), RecordingObserver())
        assertEquals(listOf("run", "--timeout", "120"), launcher.launches.first().argv)
    }

    @Test
    fun `jobs reaches the adapter only when it declares parallelJobs`() {
        val argv = listOf("run", "--jobs", "\${jobs}", "--x")
        val withJobs = context().let { it.copy(variables = it.variables + ("jobs" to "2")) }
        val declared = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        runner(declared).run(workspace(run = argv, capabilities = listOf(Capability.PARALLEL_JOBS)), withJobs, RecordingObserver())
        assertEquals(listOf("run", "--jobs", "2", "--x"), declared.launches.first().argv)
        val undeclared = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val result = runner(undeclared).run(workspace(run = argv), withJobs, RecordingObserver())
        assertEquals(listOf("run", "--x"), undeclared.launches.first().argv)
        assertTrue(result.outcome is RunOutcome.Finished)
    }

    @Test
    fun `a timeout reference without mutantTimeout is a config error and nothing starts`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val result = runner(launcher).run(workspace(run = listOf("run", "\${timeout}")), context(), RecordingObserver())
        val problem = result.outcome as RunOutcome.ConfigProblem
        assertTrue("mutantTimeout" in problem.message)
        assertEquals(emptyList<Launch>(), launcher.launches)
    }

    @Test
    fun `a failing prepare stops the run before run and still runs cleanup`() {
        val launcher = FakeLauncher(mapOf("prepare" to Script(exit = 2), "run" to ok(), "cleanup" to Script()))
        val result = runner(launcher).run(workspace(prepare = listOf("prepare")), context(), RecordingObserver())
        assertEquals(RunOutcome.PrepareFailed(2), result.outcome)
        assertEquals(listOf("prepare", "cleanup"), launcher.names)
    }

    @Test
    fun `run exiting non-zero after runFinished keeps the report and logs the code`() {
        val launcher = FakeLauncher(mapOf("run" to Script(stdout = "$prefix$finished\n", exit = 3), "cleanup" to Script()))
        val observer = RecordingObserver()
        val result = runner(launcher).run(workspace(), context(), observer)
        assertEquals(RunOutcome.Finished("report.json", 3), result.outcome)
        assertTrue(observer.warnings.any { "3" in it })
    }

    private fun partialFinished(value: Boolean) = ProtocolFixtures.partialRunFinished("report.json", value, "red baseline").toString()

    @Test
    fun `runFinished with partial true is Partial AdapterReported and keeps the report path`() {
        val launcher = FakeLauncher(mapOf("run" to Script(stdout = "$prefix${partialFinished(true)}\n"), "cleanup" to Script()))
        val result = runner(launcher).run(workspace(), context(), RecordingObserver())
        assertEquals(RunOutcome.Partial(PartialReason.ADAPTER_REPORTED, 0, report = "report.json", detail = "red baseline"), result.outcome)
    }

    @Test
    fun `runFinished with partial false or absent is Finished`() {
        listOf(partialFinished(false), finished).forEach { line ->
            val launcher = FakeLauncher(mapOf("run" to Script(stdout = "$prefix$line\n"), "cleanup" to Script()))
            assertEquals(RunOutcome.Finished("report.json", 0), runner(launcher).run(workspace(), context(), RecordingObserver()).outcome)
        }
    }

    @Test
    fun `run exiting non-zero without runFinished is partial and keeps its events`() {
        val launcher = FakeLauncher(mapOf("run" to Script(stdout = "$prefix$tested\n", exit = 1), "cleanup" to Script()))
        val result = runner(launcher).run(workspace(), context(), RecordingObserver())
        assertEquals(RunOutcome.Partial(PartialReason.CRASHED, 1), result.outcome)
        assertEquals(1, result.events.size)
    }

    @Test
    fun `cleanup runs exactly once after a normal end, a cancel, a crash and a timeout`() {
        val cases = listOf(
            ok(),
            Script(exit = 1),
            Script(exit = null),
        )
        cases.forEach { script ->
            val launcher = FakeLauncher(mapOf("run" to script, "cleanup" to Script()))
            runner(launcher).run(workspace(timeouts = Timeouts(run = 5)), context(), RecordingObserver())
            assertEquals(1, launcher.names.count { it == "cleanup" })
        }
        val cancel = CancelToken()
        val launcher = FakeLauncher(mapOf("run" to Script(exit = null, onStart = cancel::cancel), "cleanup" to Script()))
        val result = runner(launcher).run(workspace(), context(), RecordingObserver(), cancel)
        assertEquals(PartialReason.CANCELLED, (result.outcome as RunOutcome.Partial).reason)
        assertEquals(1, launcher.names.count { it == "cleanup" })
    }

    @Test
    fun `a failing cleanup is logged without masking the run's result`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script(exit = 9)))
        val observer = RecordingObserver()
        val result = runner(launcher).run(workspace(), context(), observer)
        assertTrue(result.outcome is RunOutcome.Finished)
        assertTrue(observer.warnings.any { "cleanup" in it && "9" in it })
    }

    @Test
    fun `a run command that cannot start is a config problem, and the result, restore and cleanup still happen`() {
        val file = target()
        var seen: RunResult? = null
        val launcher = FakeLauncher(
            mapOf(
                "prepare" to Script(),
                "run" to Script(onStart = { throw java.io.IOException("no such file") }),
                "cleanup" to Script(),
            ),
        )
        val result = runner(launcher).run(workspace(prepare = listOf("prepare"), inPlace = true), context(), RecordingObserver(), beforeCleanup = { seen = it })
        val problem = result.outcome as RunOutcome.ConfigProblem
        assertTrue(problem.message.startsWith("could not start run"), problem.message)
        assertEquals(result.outcome, seen?.outcome)
        assertEquals(listOf("prepare", "run", "cleanup"), launcher.names)
        assertEquals("original", file.readText())
        assertFalse(Files.exists(context().journal!!))
        assertTrue(editor.locked.isEmpty())
    }

    @Test
    fun `the console shows the expanded command line before the command starts`() {
        val observer = RecordingObserver()
        runner(FakeLauncher(mapOf("run" to ok(), "cleanup" to ok()))).run(workspace(run = listOf("run", "--out", "\${workspaceRoot}")), context(), observer)
        assertEquals(listOf("> run --out $root"), observer.commandLines.filter { it.startsWith("> run") })
        assertEquals("> run --out $root", observer.commandLines.first { it.startsWith("> run") })
    }

    @Test
    fun `an env-derived value is masked in the console line and in a could-not-start message`() {
        val observer = RecordingObserver()
        val launcher = FakeLauncher(mapOf("run" to Script(onStart = { throw java.io.IOException("boom") }), "cleanup" to ok()))
        val result = runner(launcher).run(workspace(run = listOf("run", "--token", "\${env:HOME_DIR}")), context(), observer)
        val message = (result.outcome as RunOutcome.ConfigProblem).message
        assertTrue("\${env:HOME_DIR}" in message && "/home/me" !in message, message)
        assertTrue(observer.commandLines.none { "/home/me" in it }, observer.commandLines.toString())
        assertTrue(observer.commandLines.any { it.startsWith("> run --token \${env:HOME_DIR}") })
    }

    @Test
    fun `a cleanup that cannot start is a warning and leaves the outcome unchanged`() {
        val launcher = FakeLauncher(
            mapOf(
                "run" to Script(onStart = { throw java.io.IOException("no such file") }),
                "cleanup" to Script(onStart = { throw java.io.IOException("gone") }),
            ),
        )
        val observer = RecordingObserver()
        val result = runner(launcher).run(workspace(), context(), observer)
        assertTrue(result.outcome is RunOutcome.ConfigProblem, result.outcome.toString())
        assertTrue(observer.warnings.any { "cleanup" in it && "gone" in it }, observer.warnings.toString())
    }

    @Test
    fun `cancel while prepare runs skips run and still runs cleanup`() {
        val cancel = CancelToken()
        val launcher = FakeLauncher(mapOf("prepare" to Script(exit = null, onStart = cancel::cancel), "run" to ok(), "cleanup" to Script()))
        val result = runner(launcher).run(workspace(prepare = listOf("prepare")), context(), RecordingObserver(), cancel)
        assertEquals(PartialReason.CANCELLED, (result.outcome as RunOutcome.Partial).reason)
        assertEquals(listOf("prepare", "cleanup"), launcher.names)
    }

    @Test
    fun `listTargets past its timeout is killed and reported, and no run starts`() {
        val tree = FakeNode("list", listOf(FakeNode("child")))
        val launcher = FakeLauncher(mapOf("list" to Script(exit = null, tree = tree)))
        val observer = RecordingObserver()
        val outcome = runner(launcher).listTargets(workspace(listTargets = listOf("list"), timeouts = Timeouts(listTargets = 3)), context(), observer)
        assertInstanceOf(CaptureOutcome.TimedOut::class.java, outcome)
        assertTrue(tree.all().none { it.alive })
        assertEquals(listOf("list"), launcher.names)
        assertTrue(observer.warnings.single().contains("listTargets"))
    }

    @Test
    fun `describe returns its stdout, and the OS override replaces it`() {
        val json = """{"adapter":{"id":"a","version":"1"}}"""
        val ws = workspace(describe = listOf("desc")).let { w -> w.copy(adapter = w.adapter!!.copy(windows = OsOverride(describe = listOf("desc.bat")))) }
        val launcher = FakeLauncher(mapOf("desc" to Script(stdout = json), "desc.bat" to Script(stdout = json)))
        assertEquals(CaptureOutcome.Printed(json), CommandRunner(launcher, RunSlots(), editor, Os.WINDOWS) { now }.describe(ws, context(), RecordingObserver()))
        assertEquals(listOf("desc.bat"), launcher.names)
    }

    @Test
    fun `describe without the command returns null and launches nothing`() {
        val launcher = FakeLauncher(emptyMap())
        assertEquals(null, runner(launcher).describe(workspace(), context(), RecordingObserver()))
        assertTrue(launcher.launches.isEmpty())
    }

    @Test
    fun `listImports returns its stdout, the OS override replaces it, and without the command it is null`() {
        val json = """{"lib/a.dart":["lib/b.dart"]}"""
        val ws = workspace().let { w -> w.copy(adapter = w.adapter!!.copy(listImports = listOf("imp"), windows = OsOverride(listImports = listOf("imp.bat")))) }
        val launcher = FakeLauncher(mapOf("imp" to Script(stdout = json), "imp.bat" to Script(stdout = json)))
        assertEquals(CaptureOutcome.Printed(json), CommandRunner(launcher, RunSlots(), editor, Os.WINDOWS) { now }.listImports(ws, context(), RecordingObserver()))
        assertEquals(listOf("imp.bat"), launcher.names)
        assertEquals(null, runner(FakeLauncher(emptyMap())).listImports(workspace(), context(), RecordingObserver()))
    }

    @Test
    fun `describe past its timeout is killed and reported`() {
        val launcher = FakeLauncher(mapOf("desc" to Script(exit = null)))
        val observer = RecordingObserver()
        val outcome = runner(launcher).describe(workspace(describe = listOf("desc"), timeouts = Timeouts(describe = 2)), context(), observer)
        assertInstanceOf(CaptureOutcome.TimedOut::class.java, outcome)
        assertTrue(observer.warnings.single().contains("describe"))
    }

    @Test
    fun `listTargets returns its stdout`() {
        val json = """[{"target":"lib/a.dart","tests":[]}]"""
        val launcher = FakeLauncher(mapOf("list" to Script(stdout = json)))
        assertEquals(CaptureOutcome.Printed(json), runner(launcher).listTargets(workspace(listTargets = listOf("list")), context(), RecordingObserver()))
    }

    @Test
    fun `on whole-run expiry the tree is killed, the snapshot restored and cleanup run`() {
        val grandchild = FakeNode("flutter_tester")
        val tree = FakeNode("adapter", listOf(FakeNode("tool", listOf(grandchild))))
        val file = target()
        val launcher = FakeLauncher(mapOf("run" to Script(exit = null, tree = tree, onStart = { file.writeText("mutated") }), "cleanup" to Script()))
        val result = runner(launcher).run(workspace(inPlace = true, timeouts = Timeouts(run = 60)), context(), RecordingObserver())
        assertEquals(RunOutcome.Partial(PartialReason.TIMED_OUT, null), result.outcome)
        assertTrue(tree.all().none { it.alive })
        assertEquals("original", file.readText())
        assertEquals(listOf("run", "cleanup"), launcher.names)
    }

    @Test
    fun `the journal is flushed before run starts and deleted after the restore`() {
        val journal = context().journal!!
        var journalAtStart = false
        val launcher = FakeLauncher(mapOf("run" to Script(exit = 1, onStart = { journalAtStart = Files.exists(journal); target().writeText("mutated") }), "cleanup" to Script()))
        runner(launcher).run(workspace(inPlace = true), context(), RecordingObserver())
        assertTrue(journalAtStart)
        assertFalse(Files.exists(journal))
        assertEquals("original", target().readText())
    }

    @Test
    fun `target files are read-only during the run and writable after it on every exit path`() {
        listOf(ok(), Script(exit = 1), Script(exit = null)).forEach { script ->
            var lockedDuringRun = false
            val wrapped = Script(script.stdout, script.exit, script.tree) { lockedDuringRun = target() in editor.locked }
            val launcher = FakeLauncher(mapOf("run" to wrapped, "cleanup" to Script()))
            runner(launcher).run(workspace(inPlace = true, timeouts = Timeouts(run = 5)), context(), RecordingObserver())
            assertTrue(lockedDuringRun)
            assertTrue(editor.locked.isEmpty())
        }
        val launcher = FakeLauncher(mapOf("prepare" to Script(exit = 1), "run" to ok(), "cleanup" to Script()))
        runner(launcher).run(workspace(prepare = listOf("prepare"), inPlace = true), context(), RecordingObserver())
        assertTrue(editor.locked.isEmpty())
    }

    @Test
    fun `a target saved during the run is kept as a backup and the run is invalid`() {
        lateinit var runner: CommandRunner
        val file = target()
        val launcher = FakeLauncher(
            mapOf(
                "run" to ok().let { Script(it.stdout, it.exit, it.tree) { file.writeText("mutated"); runner.userSaved(file, "user work".toByteArray()) } },
                "cleanup" to Script(),
            ),
        )
        runner = runner(launcher)
        val result = runner.run(workspace(inPlace = true), context(), RecordingObserver())
        assertTrue(result.invalid)
        assertEquals("user work", file.resolveSibling(file.fileName.toString() + InPlaceGuard.BACKUP_SUFFIX).readText())
        assertEquals("original", file.readText())
    }

    @Test
    fun `an in-place workspace refuses a second run while one is going`() {
        val slots = RunSlots()
        lateinit var second: RunResult
        val inner = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val outer = FakeLauncher(mapOf("run" to Script(stdout = "$prefix$finished\n") { second = runner(inner, slots).run(workspace(inPlace = true), context(), RecordingObserver()) }, "cleanup" to Script()))
        runner(outer, slots).run(workspace(inPlace = true), context(), RecordingObserver())
        assertEquals(RunOutcome.Busy, second.outcome)
        assertEquals(emptyList<Launch>(), inner.launches)
    }

    private fun mutantRun() = workspace(run = listOf("run", "\${mutants}"), capabilities = listOf(Capability.MUTANT_TARGET), inPlace = false, mutantRunInPlace = true)

    private fun mutantContext() = context().let { it.copy(variables = it.variables + ("mutants" to "7"), rerun = RerunTarget("7", "+")) }

    @Test
    fun `a mutant run of an adapter that declares mutantTarget is snapshotted, locked and restored on cancel`() {
        val journal = context().journal!!
        val file = target()
        val cancel = CancelToken()
        var journalAtStart = false
        var lockedAtStart = false
        val launcher = FakeLauncher(
            mapOf(
                "run" to Script(exit = null, onStart = { journalAtStart = Files.exists(journal); lockedAtStart = file in editor.locked; file.writeText("mutated"); cancel.cancel() }),
                "cleanup" to Script(),
            ),
        )
        val result = runner(launcher).run(mutantRun(), mutantContext(), RecordingObserver(), cancel)
        assertEquals(RunOutcome.Partial(PartialReason.CANCELLED, null), result.outcome)
        assertTrue(journalAtStart)
        assertTrue(lockedAtStart)
        assertEquals("original", file.readText())
        assertFalse(Files.exists(journal))
        assertTrue(editor.locked.isEmpty())
    }

    /** Whether a mutant run of [workspace] was journalled and locked while its command ran. */
    private fun mutantRunIsInPlace(workspace: Workspace): Boolean {
        val journal = context().journal!!
        var inPlace = false
        val file = target()
        val launcher = FakeLauncher(mapOf("run" to Script(stdout = "$prefix$finished\n") { inPlace = Files.exists(journal) && file in editor.locked }, "cleanup" to Script()))
        runner(launcher).run(workspace, mutantContext(), RecordingObserver())
        return inPlace
    }

    @Test
    fun `an absent mutantRunMutatesInPlace is in place for a mutantTarget adapter, the fail-closed default for configs written before the key`() {
        val capabilities = listOf(Capability.MUTANT_TARGET)
        assertTrue(mutantRunIsInPlace(workspace(capabilities = capabilities, inPlace = true)))
        assertTrue(mutantRunIsInPlace(workspace(capabilities = capabilities, inPlace = false)))
    }

    @Test
    fun `a re-run on an adapter without mutantTarget is a config problem and launches nothing`() {
        val launcher = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val result = runner(launcher).run(workspace(), context().copy(rerun = rerunTarget), RecordingObserver())
        assertTrue((result.outcome as RunOutcome.ConfigProblem).message.contains("mutantTarget"))
        assertEquals(emptyList<Launch>(), launcher.launches)
    }

    @Test
    fun `the re-run file sits beside the run journal, not in the system temp folder`() {
        val (path, _) = rerunSeen(rerunWorkspace(), context().copy(rerun = rerunTarget))
        assertEquals(context().journal!!.parent.toAbsolutePath(), Path.of(path!!).parent.toAbsolutePath())
    }

    @Test
    fun `an explicit mutantRunMutatesInPlace wins over mutatesInPlace for a mutant run only`() {
        val capabilities = listOf(Capability.MUTANT_TARGET)
        assertTrue(mutantRunIsInPlace(workspace(capabilities = capabilities, inPlace = false, mutantRunInPlace = true)))
        assertFalse(mutantRunIsInPlace(workspace(capabilities = capabilities, inPlace = true, mutantRunInPlace = false)))
        val journal = context().journal!!
        var journalAtStart = false
        val launcher = FakeLauncher(mapOf("run" to Script(stdout = "$prefix$finished\n") { journalAtStart = Files.exists(journal) }, "cleanup" to Script()))
        runner(launcher).run(workspace(capabilities = capabilities, inPlace = true, mutantRunInPlace = false), context(), RecordingObserver())
        assertTrue(journalAtStart, "a whole run of an in-place adapter is still in place")
    }

    private fun fullRun() = workspace(capabilities = listOf(Capability.MUTANT_TARGET), mutantRunInPlace = false, parallelRuns = 3)

    private fun notInPlaceMutantRun() = workspace(run = listOf("run", "\${mutants}"), capabilities = listOf(Capability.MUTANT_TARGET), mutantRunInPlace = false, parallelRuns = 3)

    @Test
    fun `a mutant run that is not in place is refused as Busy while a full run goes, and a full run is refused while it goes`() {
        val slots = RunSlots()
        lateinit var second: RunResult
        val inner = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val outer = FakeLauncher(mapOf("run" to Script(stdout = "$prefix$finished\n") { second = runner(inner, slots).run(notInPlaceMutantRun(), mutantContext(), RecordingObserver()) }, "cleanup" to Script()))
        runner(outer, slots).run(fullRun(), context(), RecordingObserver())
        assertEquals(RunOutcome.Busy, second.outcome)
        assertEquals(emptyList<Launch>(), inner.launches)

        lateinit var third: RunResult
        val inner2 = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val outer2 = FakeLauncher(mapOf("run" to Script(stdout = "$prefix$finished\n") { third = runner(inner2, slots).run(fullRun(), context(), RecordingObserver()) }, "cleanup" to Script()))
        runner(outer2, slots).run(notInPlaceMutantRun(), mutantContext(), RecordingObserver())
        assertEquals(RunOutcome.Busy, third.outcome, "a full run never starts alongside a mutant run")
    }

    @Test
    fun `an exclusiveRun adapter refuses a second run of the workspace although parallelRuns allows it`() {
        val slots = RunSlots()
        val workspace = workspace(exclusiveRun = true, parallelRuns = 4)
        lateinit var second: RunResult
        val inner = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val outer = FakeLauncher(mapOf("run" to Script(stdout = "$prefix$finished\n") { second = runner(inner, slots).run(workspace, context(), RecordingObserver()) }, "cleanup" to Script()))
        runner(outer, slots).run(workspace, context(), RecordingObserver())
        assertEquals(RunOutcome.Busy, second.outcome)
        assertFalse(mutantRunIsInPlace(workspace), "exclusiveRun alone does not lock the editor")
    }

    @Test
    fun `a mutant run leaves a journal that restores the file after a simulated IDE crash`() {
        val journal = context().journal!!
        val file = target()
        val crashed = root.resolve("crashed-journal.json")
        val launcher = FakeLauncher(mapOf("run" to Script(exit = 1, onStart = { Files.copy(journal, crashed); file.writeText("mutated") }), "cleanup" to Script()))
        runner(launcher).run(mutantRun(), mutantContext(), RecordingObserver())
        file.writeText("mutated")
        assertEquals(Recovery.Restored(listOf(file.toAbsolutePath())), InPlaceGuard.recover(crashed))
        assertEquals("original", file.readText())
    }

    @Test
    fun `a mutant run refuses a second run in the workspace while it goes`() {
        val slots = RunSlots()
        lateinit var second: RunResult
        val inner = FakeLauncher(mapOf("run" to ok(), "cleanup" to Script()))
        val outer = FakeLauncher(mapOf("run" to Script(stdout = "$prefix$finished\n") { second = runner(inner, slots).run(mutantRun(), mutantContext(), RecordingObserver()) }, "cleanup" to Script()))
        runner(outer, slots).run(mutantRun(), mutantContext(), RecordingObserver())
        assertEquals(RunOutcome.Busy, second.outcome)
    }

    @Test
    fun `a whole-file run of the same adapter is neither journalled nor locked`() {
        val journal = context().journal!!
        var journalAtStart = true
        var lockedAtStart = true
        val launcher = FakeLauncher(mapOf("run" to Script(stdout = "$prefix$finished\n") { journalAtStart = Files.exists(journal); lockedAtStart = target() in editor.locked }, "cleanup" to Script()))
        runner(launcher).run(workspace(capabilities = listOf(Capability.MUTANT_TARGET)), context(), RecordingObserver())
        assertFalse(journalAtStart)
        assertFalse(lockedAtStart)
        assertTrue(editor.history.isEmpty())
    }

    @Test
    fun `file channel events are read from the events file and drained after exit`() {
        val eventsFile = root.resolve("events.ndjson")
        val launcher = FakeLauncher(mapOf("run" to Script(stdout = "tool says hi\n", onStart = { eventsFile.writeText("$tested\n$finished") }), "cleanup" to Script()))
        val observer = RecordingObserver()
        val result = runner(launcher).run(workspace(events = EventChannel.FILE), context(eventsFile), observer)
        assertEquals(RunOutcome.Finished("report.json", 0), result.outcome)
        assertEquals(2, result.events.size)
        assertEquals(listOf("tool says hi"), observer.output)
    }

    @Test
    fun `an output pipe held open by a surviving process does not stop the run from ending or cleaning up`() {
        val held = PipedOutputStream()
        val launcher = FakeLauncher(mapOf("run" to Script(stdoutStream = { PipedInputStream(held) }), "cleanup" to Script()))
        val runner = CommandRunner(launcher, RunSlots(), editor, outputGrace = Duration.ofMillis(200)) { now }
        val observer = RecordingObserver()
        assertTimeoutPreemptively(Duration.ofSeconds(10)) { runner.run(workspace(), context(), observer) }
        assertEquals(listOf("run", "cleanup"), launcher.names)
        assertTrue(observer.warnings.any { it.contains("output") })
        held.close()
    }

    private companion object {
        const val KILLED = 137
    }

    @Test
    fun `a failed or timed out command carries the masked argv, never the expanded env value`() {
        val ws = workspace(listTargets = listOf("list", "--token", "\${env:HOME_DIR}"))
        val failing = FakeLauncher(mapOf("list" to Script(exit = 3)))
        val failed = runner(failing).listTargets(ws, context(), RecordingObserver()) as CaptureOutcome.Failed
        assertEquals(listOf("list", "--token", "\${env:HOME_DIR}"), failed.argv)
        val hanging = FakeLauncher(mapOf("list" to Script(exit = null)))
        val timed = runner(hanging).command("listTargets", ws, listOf("list", "--token", "\${env:HOME_DIR}"), 0, context(), RecordingObserver())
        assertTrue(timed is CaptureOutcome.TimedOut && timed.argv.none { "/home/me" in it }, timed.toString())
    }
}
