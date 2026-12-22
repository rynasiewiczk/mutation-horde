package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.forOs
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.ArgvRules
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.VariableException
import pl.rynasiewicz.mutationtesting.config.Variables
import pl.rynasiewicz.mutationtesting.config.Workspace
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.concurrent.thread

/** A started adapter command. */
interface AdapterProcess {
    val stdout: InputStream
    val stderr: InputStream
    val tree: ProcNode

    /** Waits at most [timeout]; true once the process has exited. */
    fun waitFor(timeout: Duration): Boolean
    fun exitCode(): Int
}

/** Starts an argv without a shell; [env] is added to the inherited environment. */
fun interface ProcessLauncher {
    fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess

    /** As above, with the names in [remove] dropped from the inherited environment first; [env] wins over [remove]. */
    fun start(argv: List<String>, env: Map<String, String>, remove: Set<String>, workingDir: Path): AdapterProcess = start(argv, env, workingDir)
}

class JavaProcessLauncher : ProcessLauncher {
    override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess = start(argv, env, emptySet(), workingDir)

    override fun start(argv: List<String>, env: Map<String, String>, remove: Set<String>, workingDir: Path): AdapterProcess {
        val process = ProcessBuilder(argv).directory(workingDir.toFile()).also { it.environment().keys.removeAll(remove); it.environment().putAll(env) }.start()
        return object : AdapterProcess {
            override val stdout: InputStream = process.inputStream
            override val stderr: InputStream = process.errorStream
            override val tree: ProcNode = JavaProcNode(process.toHandle())
            override fun waitFor(timeout: Duration) = process.waitFor(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)
            override fun exitCode() = process.exitValue()
        }
    }
}

/** What a run tells its caller while it runs. */
interface RunObserver : EventListener

/** Cancels a run from another thread: the running command's process tree is killed. */
class CancelToken {
    @Volatile
    var cancelled = false
        private set

    fun cancel() {
        cancelled = true
    }
}

/** What the run needs beyond the merged workspace config. */
data class RunContext(
    val workspaceRoot: Path,
    /** Values for the run-time variables (`target`, `tests`, `eventsFile`, ...); `timeout` is added here. */
    val variables: Map<String, String>,
    val env: (String) -> String?,
    val targetFiles: List<Path> = emptyList(),
    val journal: Path? = null,
    /** An audit run: the adapter gets [CommandRunner.AUDIT_ENV] and tests ignored mutants. */
    val audit: Boolean = false,
    /** The user narrowed the tests by hand; an [audit] run then gives the adapter [CommandRunner.TESTS_NARROWED_ENV]. */
    val testsNarrowed: Boolean = false,
    /** The file the adapter gets as [CommandRunner.CHANGED_LINES_ENV]; set by the controller only for adapters declaring changedLines. */
    val changedLinesFile: Path? = null,
    /**
     * The one mutant this run tests (Re-run this mutant, Confirm re-run). Only a run that carries it is a single-mutant
     * run; an adapter declaring `mutantTarget` gets it as [CommandRunner.RERUN_ENV].
     */
    val rerun: RerunTarget? = null,
    /** The file holding [rerun] for the adapter; set by [CommandRunner.run] alone. */
    val rerunFile: Path? = null,
)

/** A single-mutant run's target: the mutant [id], the [original] text its span must still hold, and the run's [flaky] test ids. */
data class RerunTarget(val id: String, val original: String, val flaky: List<String> = emptyList())

/** [ADAPTER_REPORTED]: `runFinished` arrived with `partial: true`. */
enum class PartialReason { CANCELLED, TIMED_OUT, CRASHED, ADAPTER_REPORTED }

sealed interface RunOutcome {
    /** `runFinished` arrived; [report] is its path as the adapter gave it. */
    data class Finished(val report: String, val exitCode: Int) : RunOutcome

    /**
     * The run is partial: without `runFinished` the event-built results are kept; with [PartialReason.ADAPTER_REPORTED]
     * the adapter did finish, [report] is its report path and [detail] its `partialReason`.
     */
    data class Partial(val reason: PartialReason, val exitCode: Int?, val report: String? = null, val detail: String? = null) : RunOutcome
    data class PrepareFailed(val exitCode: Int) : RunOutcome
    data class ConfigProblem(val message: String) : RunOutcome

    /** The workspace already runs as many runs as it allows. */
    data object Busy : RunOutcome
}

data class RunResult(val outcome: RunOutcome, val events: List<AdapterEvent>, val invalid: Boolean)

/** A program the launcher could not start: [program] is argv[0] as displayed (variables unexpanded), [cause] the launcher's message. */
data class StartFailure(val program: String, val cause: String?) {
    /** The console/log line for [argv], the command as displayed. */
    fun text(argv: List<String>) = "could not start ${argv.joinToString(" ")}: $cause"
}

/** The result of a command whose stdout is its whole answer (`listTargets`, `describe`). */
sealed interface CaptureOutcome {
    data class Printed(val output: String) : CaptureOutcome
    /** [argv] is the command as shown to the user: an `${env:NAME}` reference stays as written, never its value. */
    /** [stderrTail] is the last lines the command wrote to stderr, for the failure message. */
    data class Failed(val exitCode: Int, val argv: List<String> = emptyList(), val stderrTail: List<String> = emptyList()) : CaptureOutcome
    data class TimedOut(val argv: List<String> = emptyList()) : CaptureOutcome
    /** [startFailure] is set when the program could not be launched, so callers need not parse [message]. */
    data class ConfigProblem(val message: String, val startFailure: StartFailure? = null) : CaptureOutcome
}

/**
 * Runs an adapter's commands as argv in `${workspaceRoot}`: `prepare`, then `run` with its events
 * read from stdout or `${eventsFile}`, then `cleanup` exactly once on every path. It enforces the
 * `listTargets` and whole-run timeouts itself and passes the per-mutant one to the adapter as
 * `${timeout}`, only when the adapter declares `mutantTimeout`. For an adapter that mutates in place
 * the target files are journalled, locked in the editor and restored on every exit.
 */
/** How many trailing stderr lines a failed capture keeps for its message. */
private const val STDERR_TAIL = 10

class CommandRunner(
    private val launcher: ProcessLauncher,
    private val slots: RunSlots,
    private val editorLock: EditorLock,
    /** Picks the adapter's `windows` or `unix` override for every command. */
    private val os: Os = Os.current(),
    /** How long the output readers may run on after the process has ended or been killed. */
    private val outputGrace: Duration = OUTPUT_GRACE,
    private val clock: () -> Long = System::nanoTime,
) {
    private fun Workspace.onOs() = copy(adapter = adapter!!.forOs(os))

    fun listTargets(configured: Workspace, context: RunContext, observer: RunObserver): CaptureOutcome {
        val workspace = configured.onOs()
        return capture(LIST_TARGETS, workspace, workspace.adapter!!.listTargets!!, workspace.timeouts?.listTargets, context, observer)
    }

    /** The adapter's `describe` output, or null when it declares no `describe` command. */
    fun describe(configured: Workspace, context: RunContext, observer: RunObserver): CaptureOutcome? {
        val workspace = configured.onOs()
        val argv = workspace.adapter!!.describe ?: return null
        return capture(DESCRIBE, workspace, argv, workspace.timeouts?.describe, context, observer)
    }

    /** The adapter's `prepare` run on its own under [timeoutSeconds], or null when it declares none. */
    fun prepare(configured: Workspace, context: RunContext, observer: RunObserver, timeoutSeconds: Int): CaptureOutcome? {
        val workspace = configured.onOs()
        val argv = workspace.adapter!!.prepare ?: return null
        return capture(PREPARE, workspace, argv, timeoutSeconds, context, observer)
    }

    /** Any [argv] run like a capture command in `${workspaceRoot}`, its stdout discarded by most callers. */
    fun command(name: String, configured: Workspace, argv: List<String>, timeoutSeconds: Int, context: RunContext, observer: RunObserver): CaptureOutcome =
        capture(name, configured, argv, timeoutSeconds, context, observer)

    /** Whether the adapter declares a `listImports` command for this OS. */
    fun declaresListImports(configured: Workspace): Boolean = configured.onOs().adapter!!.listImports != null

    /** The adapter's `listImports` output, or null when it declares no `listImports` command. */
    fun listImports(configured: Workspace, context: RunContext, observer: RunObserver): CaptureOutcome? {
        val workspace = configured.onOs()
        val argv = workspace.adapter!!.listImports ?: return null
        return capture(LIST_IMPORTS, workspace, argv, workspace.timeouts?.listImports, context, observer)
    }

    /** Runs a command whose whole stdout is its result, killing it after [timeoutSeconds]. */
    private fun capture(name: String, workspace: Workspace, argv: List<String>, timeoutSeconds: Int?, context: RunContext, observer: RunObserver): CaptureOutcome {
        if (argv.isEmpty()) return CaptureOutcome.ConfigProblem(emptyArgv(name))
        val (expanded, env) = try {
            expand(workspace, context, argv)
        } catch (e: VariableException) {
            return CaptureOutcome.ConfigProblem(e.message!!)
        }
        val display = displayArgv(workspace, context, argv)
        observer.commandLine(commandLine(display))
        // A missing executable (not on PATH, wrong name) is the usual first-run failure: report it, don't throw.
        val process = try {
            launcher.start(expanded, env, CONTROLLER_ENV, context.workspaceRoot)
        } catch (e: IOException) {
            val failure = startFailure(display, e)
            return CaptureOutcome.ConfigProblem(failure.text(display), failure)
        }
        val out = StringBuilder()
        val tail = ArrayDeque<String>()
        val stderr = LineSplitter { line ->
            observer.output(line)
            synchronized(tail) {
                tail.addLast(line)
                if (tail.size > STDERR_TAIL) tail.removeFirst()
            }
        }
        val readers = listOf(pump(process.stdout) { out.append(it) }, pump(process.stderr, stderr::feed))
        val timeout = timeoutSeconds?.let { Duration.ofSeconds(it.toLong()) }
        if (!waitUntil(process, timeout, CancelToken())) {
            killTree(process.tree)
            readers.forEach { it.join() }
            observer.warning("$name did not finish within ${timeout!!.seconds} s and was stopped")
            return CaptureOutcome.TimedOut(display)
        }
        readers.forEach { it.join() }
        stderr.finish()
        val code = process.exitCode()
        return if (code == 0) CaptureOutcome.Printed(out.toString()) else CaptureOutcome.Failed(code, display, synchronized(tail) { tail.toList() })
    }

    /**
     * [beforeCleanup] gets the run's result once the in-place files are restored and before `cleanup`
     * starts, so the report is read while the adapter's output is still there.
     */
    fun run(
        configured: Workspace,
        context: RunContext,
        observer: RunObserver,
        cancel: CancelToken = CancelToken(),
        beforeCleanup: (RunResult) -> Unit = {},
    ): RunResult {
        if (context.audit && Capability.AUDIT !in configured.adapter?.capabilities.orEmpty()) {
            return RunResult(RunOutcome.ConfigProblem("the adapter does not declare audit, so it cannot run an audit"), emptyList(), invalid = false)
        }
        val target = context.rerun
            ?: return runWith(configured, context.copy(rerunFile = null), observer, cancel, beforeCleanup)
        if (Capability.MUTANT_TARGET !in configured.adapter?.capabilities.orEmpty()) {
            return RunResult(RunOutcome.ConfigProblem("the adapter does not declare mutantTarget, so it cannot run a single mutant"), emptyList(), invalid = false)
        }
        val file = try {
            // Beside the run's journal (the reports folder) rather than the system temp folder: it holds source text.
            val dir = context.journal?.parent?.also(Files::createDirectories)
            (if (dir != null) Files.createTempFile(dir, "mutation-rerun", ".json") else Files.createTempFile("mutation-rerun", ".json"))
                .also { Files.writeString(it, RerunTests.signalJson(target)) }
        } catch (e: IOException) {
            return RunResult(RunOutcome.ConfigProblem("cannot write the re-run file: ${e.message}"), emptyList(), invalid = false)
        }
        try {
            return runWith(configured, context.copy(rerunFile = file), observer, cancel, beforeCleanup)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    private fun runWith(
        configured: Workspace,
        context: RunContext,
        observer: RunObserver,
        cancel: CancelToken,
        beforeCleanup: (RunResult) -> Unit,
    ): RunResult {
        val workspace = configured.onOs()
        val adapter = workspace.adapter!!
        // Whether a single-mutant run rewrites the real source is mutantRunMutatesInPlace; absent, a mutantTarget adapter is assumed to (the fail-closed default: guarding costs only a lock).
        val mutantRun = context.rerunFile != null
        val inPlace = if (mutantRun) adapter.mutantRunMutatesInPlace ?: (adapter.mutatesInPlace == true || Capability.MUTANT_TARGET in adapter.capabilities.orEmpty()) else adapter.mutatesInPlace == true
        val exclusive = inPlace || mutantRun || adapter.exclusiveRun == true
        val events = mutableListOf<AdapterEvent>()
        val recording = object : RunObserver {
            override fun event(event: AdapterEvent) {
                synchronized(events) { events += event }
                observer.event(event)
            }
            override fun output(line: String) = observer.output(line)
            override fun warning(message: String) = observer.warning(message)
            override fun commandLine(line: String) = observer.commandLine(line)
        }
        // Every argv is expanded up front, so a config problem stops the run before anything starts.
        listOf(PREPARE to adapter.prepare, RUN to adapter.run, CLEANUP to adapter.cleanup)
            .firstOrNull { it.second?.isEmpty() == true }
            ?.let { return RunResult(RunOutcome.ConfigProblem(emptyArgv(it.first)), emptyList(), invalid = false) }
        try {
            listOfNotNull(adapter.prepare, adapter.run, adapter.cleanup).forEach { expand(workspace, context, it) }
        } catch (e: VariableException) {
            return RunResult(RunOutcome.ConfigProblem(e.message!!), emptyList(), invalid = false)
        }
        adapter.env.orEmpty().keys.filter(::isControllerEnv).forEach {
            observer.warning("adapter.env entry $it is set only by the controller and was dropped")
        }
        val slot = slots.acquire(workspace.name!!, exclusive, workspace.concurrency?.parallelRuns ?: 1)
            ?: return RunResult(RunOutcome.Busy, emptyList(), invalid = false)
        val guard = if (inPlace) context.journal?.let(::InPlaceGuard) else null
        val deadline = workspace.timeouts?.run?.let { clock() + Duration.ofSeconds(it.toLong()).toNanos() }
        if (inPlace) editorLock.lock(context.targetFiles)
        try {
            var outcome: RunOutcome? = null
            try {
                outcome = try {
                    steps(workspace, context, recording, cancel, guard, deadline)
                } catch (e: Unstartable) {
                    RunOutcome.ConfigProblem(e.message!!)
                }
            } finally {
                guard?.restore()?.let { if (it is Recovery.Corrupt) observer.warning("Could not restore from ${it.journal}: ${it.reason}") }
                // A failure here must not skip cleanup.
                outcome?.let { o ->
                    runCatching { beforeCleanup(RunResult(o, synchronized(events) { events.toList() }, guard?.invalid == true)) }
                        .onFailure { observer.warning("Could not process the run's result: ${it.message}") }
                }
                adapter.cleanup?.let { argv ->
                    try {
                        val code = execute(workspace, context, argv, recording, CancelToken(), null)
                        if (code != 0) observer.warning("cleanup exited with code $code")
                    } catch (e: Unstartable) {
                        observer.warning(e.message!!)
                    }
                }
            }
            return RunResult(outcome!!, synchronized(events) { events.toList() }, guard?.invalid == true)
        } finally {
            activeGuard = null
            if (inPlace) editorLock.unlock(context.targetFiles)
            slot.release()
        }
    }

    private fun steps(
        workspace: Workspace,
        context: RunContext,
        observer: RunObserver,
        cancel: CancelToken,
        guard: InPlaceGuard?,
        deadline: Long?,
    ): RunOutcome {
        val adapter = workspace.adapter!!
        adapter.prepare?.let { argv ->
            val code = execute(workspace, context, argv, observer, cancel, deadline)
            when {
                cancel.cancelled -> return RunOutcome.Partial(PartialReason.CANCELLED, null)
                code == null -> return RunOutcome.Partial(PartialReason.TIMED_OUT, null)
                code != 0 -> return RunOutcome.PrepareFailed(code)
            }
        }
        guard?.let { activeGuard = it; it.snapshot(context.targetFiles) }
        if (cancel.cancelled) return RunOutcome.Partial(PartialReason.CANCELLED, null)

        var finished: AdapterEvent.RunFinished? = null
        val watching = object : RunObserver by observer {
            override fun event(event: AdapterEvent) {
                if (event is AdapterEvent.RunFinished) finished = event
                observer.event(event)
            }
        }
        val stdoutEvents = adapter.events == EventChannel.STDOUT
        val stdout = StdoutEventReader(if (stdoutEvents) adapter.eventPrefix else null, workspace.output?.noisePatterns.orEmpty(), watching)
        val fileReader = if (stdoutEvents) null else context.variables[EVENTS_FILE]?.let { FileEventReader(Path.of(it), watching) }
        val code = execute(workspace, context, adapter.run!!, watching, cancel, deadline, stdout, fileReader)
        fileReader?.drain()
        val done = finished
        return when {
            done != null -> {
                if (code != null && code != 0) observer.warning("run exited with code $code after runFinished; the report is kept")
                if (done.partial) RunOutcome.Partial(PartialReason.ADAPTER_REPORTED, code, done.report, done.partialReason)
                else RunOutcome.Finished(done.report, code ?: -1)
            }
            cancel.cancelled -> RunOutcome.Partial(PartialReason.CANCELLED, code)
            code == null -> RunOutcome.Partial(PartialReason.TIMED_OUT, null)
            else -> RunOutcome.Partial(PartialReason.CRASHED, code)
        }
    }

    private fun startFailure(argv: List<String>, e: IOException) = StartFailure(argv.first(), e.message)

    /** A command the launcher could not start: a config problem for prepare/run, a warning for cleanup. */
    private class Unstartable(message: String) : Exception(message)

    @Volatile
    private var activeGuard: InPlaceGuard? = null

    /**
     * The IDE's save listener calls this when the user saves [file] during a run; the content is kept
     * as a backup next to the file before any restore can erase it.
     */
    fun userSaved(file: Path, content: ByteArray): Path? = activeGuard?.captureUserSave(file, content)

    /** Runs one command to its end; null when it was killed for a cancel or the deadline. */
    private fun execute(
        workspace: Workspace,
        context: RunContext,
        argv: List<String>,
        observer: RunObserver,
        cancel: CancelToken,
        deadline: Long?,
        stdout: StdoutEventReader = StdoutEventReader(null, workspace.output?.noisePatterns.orEmpty(), observer),
        fileReader: FileEventReader? = null,
    ): Int? {
        val (expanded, env) = expand(workspace, context, argv)
        val display = displayArgv(workspace, context, argv)
        observer.commandLine(commandLine(display))
        val process = try {
            launcher.start(expanded, env, CONTROLLER_ENV, context.workspaceRoot)
        } catch (e: IOException) {
            throw Unstartable(startFailure(display, e).text(display))
        }
        val stderr = LineSplitter(observer::output)
        val readers = listOf(pump(process.stdout, stdout::feed), pump(process.stderr, stderr::feed))
        val exited = waitUntil(process, deadline?.let { Duration.ofNanos(it - clock()) }, cancel) { fileReader?.poll() }
        if (!exited) killTree(process.tree)
        awaitOutput(readers, listOf(process.stdout, process.stderr), observer)
        stdout.finish()
        stderr.finish()
        return if (exited && !cancel.cancelled) process.exitCode() else null
    }

    /**
     * Waits for the output readers. A process outside the killed tree can still hold the pipes, so
     * after [outputGrace] the streams are closed off-thread and the run moves on to cleanup.
     */
    private fun awaitOutput(readers: List<Thread>, streams: List<InputStream>, observer: RunObserver) {
        val end = System.nanoTime() + outputGrace.toNanos()
        readers.forEach { it.join(maxOf(1L, (end - System.nanoTime()) / 1_000_000)) }
        if (readers.none { it.isAlive }) return
        observer.warning("adapter output was still open ${outputGrace.toSeconds()}s after it ended; a leftover process may hold it")
        thread(isDaemon = true) { streams.forEach { runCatching { it.close() } } }
    }

    /** Polls until the process exits (true), the timeout passes or [cancel] is set (false). */
    private fun waitUntil(process: AdapterProcess, timeout: Duration?, cancel: CancelToken, tick: () -> Unit = {}): Boolean {
        val end = timeout?.let { clock() + it.toNanos() }
        while (true) {
            if (cancel.cancelled) return false
            val step = end?.let { Duration.ofNanos(maxOf(0L, it - clock())).coerceAtMost(POLL) } ?: POLL
            if (process.waitFor(step)) return true
            tick()
            if (end != null && clock() >= end) return false
        }
    }

    /** The command line as the console shows it, first, before the command starts. */
    private fun commandLine(display: List<String>) = "> " + display.joinToString(" ")

    /**
     * [argv] expanded like [expand], but an `${env:NAME}` reference stays as written, so a secret taken from the
     * environment never reaches the console or a "could not start" message.
     */
    private fun displayArgv(workspace: Workspace, context: RunContext, argv: List<String>): List<String> =
        runCatching { expand(workspace, context, argv, maskEnv = true).first }.getOrDefault(argv)

    private fun emptyArgv(name: String) = "adapter.$name is empty; fill describe/run first"

    private fun expand(workspace: Workspace, context: RunContext, argv: List<String>, maskEnv: Boolean = false): Pair<List<String>, Map<String, String>> {
        val adapter = workspace.adapter!!
        val perMutant = Capability.MUTANT_TIMEOUT in adapter.capabilities.orEmpty()
        ArgvRules.problem(adapter, argv)?.let { throw VariableException(it) }
        val parallel = Capability.PARALLEL_JOBS in adapter.capabilities.orEmpty()
        val values = (if (parallel) context.variables else context.variables - JOBS) + listOfNotNull(
            "workspaceRoot" to context.workspaceRoot.toString(),
            workspace.defaults?.timeout?.takeIf { perMutant }?.let { TIMEOUT to it.toString() },
        )
        val variables = Variables(values, if (maskEnv) { name -> "\${env:$name}" } else context.env)
        val nested = workspace.nestedRoots.takeIf { it.isNotEmpty() }?.let { mapOf(NESTED_ROOTS_ENV to it.joinToString("\n")) }.orEmpty()
        val audit = if (context.audit) mapOf(AUDIT_ENV to "1") + narrowedEnv(context, adapter) else emptyMap()
        val rerun = context.rerunFile?.let { mapOf(RERUN_ENV to it.toAbsolutePath().toString()) }.orEmpty()
        val changed = context.changedLinesFile?.let { mapOf(CHANGED_LINES_ENV to it.toAbsolutePath().toString()) }.orEmpty()
        val mutators = MutatorEnv.value(workspace)?.let { mapOf(MutatorEnv.NAME to it) }.orEmpty()
        val baseline = workspace.baselineRuns?.takeIf { Capability.BASELINE_RUNS in adapter.capabilities.orEmpty() }?.let { mapOf(BASELINE_RUNS_ENV to it.toString()) }.orEmpty()
        return variables.expandArgv(if (parallel) argv else ArgvRules.withoutJobs(argv)) to nested + audit + changed + rerun + mutators + baseline + adapter.env.orEmpty().filterKeys { !isControllerEnv(it) }.mapValues { variables.expand(it.value) }
    }

    private fun narrowedEnv(context: RunContext, adapter: Adapter) =
        if (context.testsNarrowed && Capability.AUDIT in adapter.capabilities.orEmpty()) mapOf(TESTS_NARROWED_ENV to "1") else emptyMap()

    /** A controller-only name cannot come from `adapter.env`, whatever its letter case (Windows names ignore case). */
    private fun isControllerEnv(name: String) = ExecutionPolicy.isReservedEnv(name, CONTROLLER_ENV)

    private fun pump(stream: InputStream, sink: (String) -> Unit): Thread = thread(isDaemon = true) {
        stream.reader(StandardCharsets.UTF_8).use { reader ->
            val buffer = CharArray(BUFFER)
            while (true) {
                val n = reader.read(buffer)
                if (n < 0) break
                sink(String(buffer, 0, n))
            }
        }
    }

    companion object {
        /**
         * Newline-separated `/` paths, relative to `${workspaceRoot}`, of other workspaces' roots inside
         * this one; set only when there are any. An adapter that walks its root skips these trees.
         */
        const val NESTED_ROOTS_ENV = "MUTATION_NESTED_ROOTS"
        /** Set to `1` for an audit run, only for an adapter with the `audit` capability (ADR 0001). */
        const val AUDIT_ENV = "MUTATION_AUDIT"
        /** Set to `1` for an audit run over hand-narrowed tests, only for an adapter with `audit`: a survivor then proves nothing (ADR 0001). */
        const val TESTS_NARROWED_ENV = "MUTATION_TESTS_NARROWED"
        const val BASELINE_RUNS_ENV = "MUTATION_BASELINE_RUNS"
        const val CHANGED_LINES_ENV = "MUTATION_CHANGED_LINES"
        /** The JSON file `{"id", "original", "flaky": [...]}` of a single-mutant run, set only for an adapter with `mutantTarget`. */
        const val RERUN_ENV = "MUTATION_RERUN"

        /**
         * Variables only the controller sets; an inherited copy must not reach any command. Every `*_ENV` constant of
         * this class and [MutatorEnv.NAME] belongs here (a test scans for a missing one).
         */
        internal val CONTROLLER_ENV = setOf(NESTED_ROOTS_ENV, AUDIT_ENV, TESTS_NARROWED_ENV, CHANGED_LINES_ENV, RERUN_ENV, BASELINE_RUNS_ENV, MutatorEnv.NAME)

        const val TIMEOUT = "timeout"
        private const val JOBS = "jobs"
        const val EVENTS_FILE = "eventsFile"
        const val LIST_TARGETS = "listTargets"
        const val DESCRIBE = "describe"
        const val LIST_IMPORTS = "listImports"
        const val PREPARE = "prepare"
        const val RUN = "run"
        const val CLEANUP = "cleanup"

        /** How often a waiting run checks for cancel, the deadline and new lines in the events file. */
        val POLL: Duration = Duration.ofMillis(50)
        const val BUFFER = 8192
    }
}

/** How long output readers may run on after their process has ended; a survivor can hold the pipe open. */
val OUTPUT_GRACE: Duration = Duration.ofSeconds(5)
