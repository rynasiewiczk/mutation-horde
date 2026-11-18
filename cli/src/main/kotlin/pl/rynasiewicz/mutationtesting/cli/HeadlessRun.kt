package pl.rynasiewicz.mutationtesting.cli

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.ConfigSchema
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.CancelToken
import pl.rynasiewicz.mutationtesting.controller.CaptureOutcome
import pl.rynasiewicz.mutationtesting.controller.ChangedLines
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.ControllerRun
import pl.rynasiewicz.mutationtesting.controller.DiffBaseException
import pl.rynasiewicz.mutationtesting.controller.EditorLock
import pl.rynasiewicz.mutationtesting.controller.GitChangedLines
import pl.rynasiewicz.mutationtesting.controller.GitRunner
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.MutationRunController
import pl.rynasiewicz.mutationtesting.controller.PartialReason
import pl.rynasiewicz.mutationtesting.controller.ProcessGitRunner
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.controller.RunObserver
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTests
import pl.rynasiewicz.mutationtesting.discovery.TestSelection
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** The parsed arguments of `run`. */
data class HeadlessOptions(
    val workspace: String,
    val target: String,
    val breakAt: Int?,
    val coveredScore: Boolean?,
    val reportOut: Path?,
    /** A diff run: only lines changed against the merge-base with this ref are mutated. */
    val since: String? = null,
) {
    companion object {
        const val WORKSPACE = "--workspace"
        const val TARGET = "--target"
        const val BREAK = "--break"
        const val COVERED_SCORE = "--covered-score"
        const val REPORT_OUT = "--report-out"
        const val SINCE = "--since"
        private const val MAX_BREAK = 100

        /** Throws [IllegalArgumentException] with a one-line message for anything the command cannot run with. */
        fun parse(args: List<String>): HeadlessOptions {
            val values = mutableMapOf<String, String>()
            var covered: Boolean? = null
            var i = 0
            while (i < args.size) {
                when (val arg = args[i]) {
                    COVERED_SCORE -> covered = true
                    "$COVERED_SCORE=true" -> covered = true
                    "$COVERED_SCORE=false" -> covered = false
                    WORKSPACE, TARGET, BREAK, REPORT_OUT, SINCE -> {
                        require(i + 1 < args.size) { "$arg needs a value" }
                        values[arg] = args[++i]
                    }
                    else -> throw IllegalArgumentException("unknown option: $arg")
                }
                i++
            }
            val breakAt = values[BREAK]?.let {
                it.toIntOrNull()?.takeIf { n -> n in 0..MAX_BREAK } ?: throw IllegalArgumentException("$BREAK must be a whole number from 0 to $MAX_BREAK")
            }
            return HeadlessOptions(
                workspace = requireNotNull(values[WORKSPACE]) { "$WORKSPACE is required" },
                target = requireNotNull(values[TARGET]) { "$TARGET is required" },
                breakAt = breakAt,
                coveredScore = covered,
                reportOut = values[REPORT_OUT]?.let(Path::of),
                since = values[SINCE]?.also { require(it.isNotBlank() && !it.startsWith("-")) { "$SINCE needs a base ref, not '$it'" } },
            )
        }
    }
}

/**
 * The IDE's run without the IDE: the same [MutationRunController] and [HistoryStore], so a stored run is the one
 * the plugin would have stored. Returns the process exit code (ADR 0029); never calls `exitProcess`.
 */
class HeadlessRun(
    private val projectRoot: Path,
    private val out: PrintStream,
    private val err: PrintStream,
    private val launcher: ProcessLauncher = JavaProcessLauncher(),
    private val env: (String) -> String? = System::getenv,
    private val git: GitRunner = ProcessGitRunner,
) {
    private object NoLock : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private inner class Printer : RunObserver {
        override fun event(event: AdapterEvent) = Unit
        override fun output(line: String) = out.println(line)
        override fun warning(message: String) = err.println("warning: $message")
    }

    fun run(options: HeadlessOptions, cancel: CancelToken = CancelToken()): Int {
        var events: Path? = null
        var report: Path? = null
        try {
            val load = ConfigLoader.load(projectRoot, emptyList())
            val config = load.config ?: return usage(load.errors.joinToString("\n") { "${it.pointer}: ${it.message}".trim(' ', ':') })
            load.merged?.let(ConfigSchema::warnings)?.forEach { err.println("warning: ${it.pointer}: ${it.message}") }
            val workspace = config.workspaces.orEmpty().firstOrNull { it.name == options.workspace }
                ?: return usage("unknown workspace '${options.workspace}'; the config has: ${config.workspaces.orEmpty().joinToString { it.name.orEmpty() }}")
            val adapter = workspace.adapter?.takeIf { it.run != null }
            if (adapter == null) return usage("workspace '${options.workspace}' declares no adapter run command")
            val root = projectRoot.resolve(workspace.root.orEmpty()).toAbsolutePath().normalize()
            val targetFiles = targetFiles(root, options.target)
            if (adapter.mutatesInPlace == true && targetFiles.isEmpty()) {
                return usage("target '${options.target}' names no file under $root, and the adapter mutates in place")
            }
            val changed = options.since?.let { GitChangedLines.compute(root, it, git) }
            if (changed != null && changed.isEmpty) {
                out.println(ChangedLines.NOTHING_CHANGED)
                return GateDecision.PASS
            }
            val selection = selectTests(workspace, root, options.target)
            if (selection.tests.isEmpty()) return usage("No related tests for ${options.target}: nothing to run")
            val thresholds = (workspace.results?.thresholds ?: Thresholds()).withOverrides(options.breakAt, options.coveredScore)
            val storage = workspace.storage
            val reports = root.resolve(storage?.reports ?: return usage("workspace '${options.workspace}' declares no storage.reports"))
            val history = HistoryStore(reports, workspace.name.orEmpty(), storage)
            val commands = CommandRunner(launcher, RunSlots(), NoLock)
            val eventsFile = Files.createTempFile("mutation-events", ".jsonl").also { events = it }
            val reportFile = Files.createTempFile("mutation-report", ".json").also { report = it }.also(Files::delete)
            val sample = workspace.defaults?.sample?.takeIf { Capability.SAMPLE in adapter.capabilities.orEmpty() }
            val context = RunContext(
                workspaceRoot = root,
                variables = variables(workspace, options.target, selection.tests, sample, eventsFile, reportFile),
                env = env,
                targetFiles = targetFiles,
                journal = reports.resolve(workspace.name + ".journal"),
            )
            val result = MutationRunController(commands).run(
                workspace, options.target, context, Printer(), history, cancel,
                sampleSize = sample, testsRestricted = selection.restricted, narrowed = false, changed = changed,
            )
            return verdict(result, thresholds, options, cancel, history)
        } catch (e: DiffBaseException) {
            return usage(e.message.orEmpty())
        } catch (e: Exception) {
            return crash(e.toString())
        } finally {
            events?.let(Files::deleteIfExists)
            report?.let(Files::deleteIfExists)
        }
    }

    private fun verdict(result: ControllerRun, thresholds: Thresholds, options: HeadlessOptions, cancel: CancelToken, history: HistoryStore): Int {
        if (cancel.cancelled) return EXIT_INTERRUPTED
        result.skipped?.let {
            out.println(it)
            return GateDecision.PASS
        }
        when (val outcome = result.run.outcome) {
            is RunOutcome.Finished -> Unit
            is RunOutcome.Partial -> return when (outcome.reason) {
                PartialReason.CANCELLED -> EXIT_INTERRUPTED
                // A non-zero exit means the adapter broke; a clean exit without runFinished is an unfinished run.
                PartialReason.CRASHED ->
                    if (outcome.exitCode == 0) incomplete("the adapter exited without finishing the run")
                    else crash("the adapter ended without finishing the run (exit ${outcome.exitCode})")
                PartialReason.TIMED_OUT -> incomplete("the run timed out")
            }
            is RunOutcome.PrepareFailed -> return crash("prepare failed with exit ${outcome.exitCode}")
            is RunOutcome.ConfigProblem -> return crash(outcome.message)
            RunOutcome.Busy -> return crash("the workspace is already running")
        }
        val stored = result.record as? RecordResult.Stored
            ?: return crash("the run was not stored: ${(result.record as? RecordResult.Skipped)?.reason ?: "no record"}")
        val reconciled = result.reconciled ?: return crash("the run produced no report")
        options.reportOut?.let { target ->
            target.toAbsolutePath().parent?.let(Files::createDirectories)
            Files.copy(history.reportPath(stored.entry), target, StandardCopyOption.REPLACE_EXISTING)
        }
        val metrics = reconciled.metrics ?: return incomplete("the run did not finish")
        val gate = if (options.since != null) {
            GateDecision.decideDiff(GateDecision.diffMetrics(reconciled) ?: metrics, thresholds.`break`, thresholds.usesCoveredScore())
        } else GateDecision.decide(metrics, thresholds.`break`, thresholds.usesCoveredScore(), sampled = reconciled.sampled)
        (if (gate.exitCode == GateDecision.PASS) out else err).println(gate.reason)
        return gate.exitCode
    }

    private fun usage(message: String): Int {
        err.println("error: $message")
        return EXIT_USAGE
    }

    private fun crash(message: String): Int {
        err.println("error: $message")
        return EXIT_CRASH
    }

    private fun incomplete(message: String): Int {
        err.println("incomplete: $message")
        return GateDecision.INCOMPLETE
    }

    /** The tests a run on [target] passes; each comma-separated target is selected on its own. */
    private fun selectTests(workspace: Workspace, root: Path, target: String): TestSelection {
        val discovery = discovery(workspace, root)
        val selections = target.split(',').map(discovery::select)
        return TestSelection(selections.flatMap { it.tests }.distinct().sorted(), selections.all { it.restricted })
    }

    private fun variables(workspace: Workspace, target: String, tests: List<String>, sample: Int?, events: Path, report: Path): Map<String, String> {
        val defaults = workspace.defaults
        return listOfNotNull(
            "target" to target,
            "tests" to tests.joinToString(";"),
            sample?.let { "sample" to it.toString() },
            defaults?.jobs?.let { "jobs" to it.toString() },
            defaults?.timeout?.let { "timeout" to it.toString() },
            "eventsFile" to events.toString(),
            "reportPath" to report.toString(),
        ).toMap()
    }

    private fun discovery(workspace: Workspace, root: Path): Discovery = RelatedTests(DefaultDiscovery, learned = { _, _ -> emptyList() }) {
        val runner = CommandRunner(launcher, RunSlots(), NoLock)
        when (val outcome = runner.listTargets(it, RunContext(root, emptyMap(), env), Printer())) {
            is CaptureOutcome.Printed -> Discovery.fromListTargets(outcome.output)
            else -> Discovery(emptyList(), emptyList())
        }
    }.of(workspace, root)

    /** The target as a file, or every file under it; empty when it is neither (an adapter-specific id). */
    private fun targetFiles(root: Path, target: String): List<Path> = target.split(',').flatMap { part ->
        val path = runCatching { root.resolve(part).normalize() }.getOrNull()?.takeIf { it.startsWith(root) }
        when {
            path == null -> emptyList()
            Files.isRegularFile(path) -> listOf(path)
            Files.isDirectory(path) -> Files.walk(path).use { stream -> stream.filter { Files.isRegularFile(it) }.toList() }
            else -> emptyList()
        }
    }.distinct()

    companion object {
        const val EXIT_CRASH = 1
        const val EXIT_USAGE = 64
        const val EXIT_INTERRUPTED = 130
    }
}
