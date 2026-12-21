package pl.rynasiewicz.mutationtesting.console

import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.SetupProblem
import pl.rynasiewicz.mutationtesting.controller.DescribeCache
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.runners.ProgramRunner
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.controller.ChangedLines
import pl.rynasiewicz.mutationtesting.controller.CancelToken
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.ProcessGitRunner
import pl.rynasiewicz.mutationtesting.controller.ControllerRun
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.MutationRunController
import pl.rynasiewicz.mutationtesting.controller.Prepared
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.ProtectedFiles
import pl.rynasiewicz.mutationtesting.controller.RunIntent
import pl.rynasiewicz.mutationtesting.controller.RunPreparation
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.controller.MutantRerun
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.history.AttemptStore
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryLoad
import pl.rynasiewicz.mutationtesting.history.text
import pl.rynasiewicz.mutationtesting.history.historyAt
import pl.rynasiewicz.mutationtesting.history.RecordResult
import pl.rynasiewicz.mutationtesting.history.RunDelta
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import pl.rynasiewicz.mutationtesting.runconfig.MutationRunConfiguration
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.runconfig.WorkspaceDiscovery
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.discovery.TestSelection
import pl.rynasiewicz.mutationtesting.MutationTerms
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings
import java.nio.file.Files
import java.nio.file.Path

/**
 * One mutation run in the Run window: the merged config resolved into a [RunRequest], the controller
 * on the handler's pooled thread, its events through [SmEventConverter] into an SMTRunner console.
 */
class MutationRunState(
    private val project: Project,
    private val configuration: MutationRunConfiguration,
    private val settings: RunSettings,
    private val projectRoot: Path,
    private val slots: RunSlots,
    private val launcher: ProcessLauncher = JavaProcessLauncher(),
    /** Lines shown before the run starts, such as the files Rerun Failed skipped. */
    private val notes: List<String> = emptyList(),
) : RunProfileState {
    /** The discovery `${tests}` was picked from, once a run needed it; its problems open the run output. */
    @Volatile
    private var discovered: Discovery? = null

    override fun execute(executor: Executor, runner: ProgramRunner<*>): ExecutionResult {
        val load = ConfigLoader.load(projectRoot, listOfNotNull(settings.layer()))
        val config = load.config ?: throw ExecutionException(load.errors.joinToString("\n") { "${it.pointer}: ${it.message}" })
        val selector = config.workspaces.orEmpty().firstOrNull { it.name == settings.workspace }?.let(::selector)
        val request = runCatching { RunRequest.of(settings, config, projectRoot, selector, System::getenv) }
            .getOrElse { throw ExecutionException(it.message ?: it.toString(), it) }
        val workspace = request.workspace
        val root = request.workspaceRoot
        val reports = root.resolve(workspace.storage!!.reports!!)
        val targetFiles = ProtectedFiles.of(root, request.target) { DefaultDiscovery.sourceFiles(workspace, root) }.files
        if (workspace.adapter?.mutatesInPlace == true && targetFiles.isEmpty()) throw ExecutionException(RunPreparation.NOTHING_TO_PROTECT)
        val paths = ReportPaths(root, workspace.adapter?.reportRoot)
        val capabilities = RerunCapabilities.of(workspace.adapter)
        val properties = MutationConsoleProperties(configuration, executor, MutantLocator(paths), settings, paths, capabilities)
        val handler = MutationProcessHandler { handler, cancel -> properties.lastRun = run(handler, cancel, request, reports, targetFiles) }
        val console = SMTestRunnerConnectionUtil.createAndAttachConsole(MutationConsoleProperties.FRAMEWORK, handler, properties)
        return result(console, handler, properties)
    }

    /** Picks `${tests}` from discovery, run only when the run configuration sets no tests. */
    private fun selector(workspace: Workspace): (String) -> TestSelection {
        val discovery by lazy { WorkspaceDiscovery.of(slots, workspace, RunRequest.workspaceRoot(projectRoot, workspace)).also { discovered = it } }
        return { target -> discovery.select(target) }
    }

    private fun run(handler: MutationProcessHandler, cancel: CancelToken, request: RunRequest, reports: Path, targetFiles: List<Path>): LastRun {
        val workspace = request.workspace
        val converter = SmEventConverter(workspace, request.audit) { event -> ServiceMessages.lines(event).forEach(handler::line) }
        val events = Files.createTempFile(EVENTS_PREFIX, EVENTS_SUFFIX)
        val report = Files.createTempFile(REPORT_PREFIX, REPORT_SUFFIX).also(Files::delete)
        val commands = CommandRunner(launcher, slots, DocumentEditorLock())
        val disposable = Disposer.newDisposable()
        try {
            SaveCapture(project, disposable, targetFiles) { path, bytes -> commands.userSaved(path, bytes) }
            converter.start()
            (notes + discovered?.problems.orEmpty()).forEach(converter::output)
            val context = RunContext(
                workspaceRoot = request.workspaceRoot,
                variables = runVariables(request.variables, events, report),
                env = System::getenv,
                targetFiles = targetFiles,
                journal = reports.resolve(workspace.name + JOURNAL_SUFFIX),
                audit = request.audit,
                rerun = request.rerun,
            )
            val history = workspace.historyAt(request.workspaceRoot)
            val describeCache = project.service<ProjectDescribeCache>().cache
            val discovery = { discovered ?: WorkspaceDiscovery.of(slots, workspace, request.workspaceRoot).also { discovered = it } }
            val intent = RunIntent(
                workspace, projectRoot, request.target, context, request.sampleSize, request.subset, request.testsRestricted,
                request.testProvenance, request.narrowed, request.since, reuse = true,
            )
            val spec = when (val prepared = RunPreparation(commands, describeCache, discovery, ProcessGitRunner(isCancelled = { cancel.cancelled })).prepare(intent, converter, cancel)) {
                is Prepared.Ready -> prepared.spec
                is Prepared.NothingChanged -> {
                    converter.finish(RunEnd.Skipped(ChangedLines.skipSentence(ChangedLines.NOTHING_CHANGED, request.target.orEmpty(), request.since.orEmpty(), prepared.outside), NOTHING_TO_MUTATE))
                    return LastRun(null, false)
                }
                is Prepared.BadBase -> {
                    converter.output(prepared.message)
                    converter.finish(RunEnd.NotStarted)
                    return LastRun(null, false)
                }
                is Prepared.BadTarget -> {
                    converter.output(prepared.message)
                    converter.finish(RunEnd.NotStarted)
                    return LastRun(null, false)
                }
                Prepared.Cancelled -> {
                    converter.finish(RunEnd.Incomplete)
                    return LastRun(null, false)
                }
            }
            val result = MutationRunController(commands).run(spec, converter, history, cancel)
            describeCache.invalidate()
            val setup = setupProblem(result)
            if (setup != null) describeCache.noteSetupProblem(workspace, setup)
            else if (result.run.outcome is RunOutcome.Finished) describeCache.clearSetupProblem(workspace)
            project.messageBus.syncPublisher(SetupProblemListener.TOPIC).setupProblemsChanged()
            AttemptStore.summary(result)?.let {
                AttemptStore(reports, workspace.name!!).record(request.target.orEmpty(), it)
                project.messageBus.syncPublisher(RunStoredListener.TOPIC).runStored(workspace.name!!)
            }
            request.variables[RunSettings.MUTANTS]?.takeIf { request.rerun != null }?.let { id ->
                val warn = { text: String ->
                    com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup(MutationTerms.NOTIFICATION_GROUP_ID)
                        ?.createNotification(text, com.intellij.notification.NotificationType.WARNING)?.notify(project)
                    Unit
                }
                when (val verdict = MutantRerun.judgeRun(id, result.run, result.reconciled, request.rerun!!.flaky.toSet(), null)) {
                    is MutantRerun.Settled -> project.messageBus.syncPublisher(MutantRerunListener.TOPIC).rerun(workspace.name!!, id, verdict.status)
                    is MutantRerun.Inconclusive -> warn(verdict.message)
                }
            }
            if (result.record is RecordResult.Stored) project.messageBus.syncPublisher(RunStoredListener.TOPIC).runStored(workspace.name!!)
            afterRunLines(result) { history.load() }.forEach(converter::output)
            converter.finish(end(result, request.sampleSize, request.target.orEmpty(), request.since))
            return LastRun(result.reconciled, result.run.invalid)
        } catch (e: Throwable) {
            converter.output("The run failed: $e")
            converter.finish(RunEnd.Incomplete)
            throw e
        } finally {
            Disposer.dispose(disposable)
            Files.deleteIfExists(events)
            Files.deleteIfExists(report)
        }
    }

    companion object {
        /**
         * The run's result with Rerun Failed Tests registered as its restart action: the Run window shows that button
         * only for a restart action of the result, as JUnit registers its own.
         */
        fun result(console: ConsoleView, handler: ProcessHandler, properties: MutationConsoleProperties): DefaultExecutionResult {
            val result = DefaultExecutionResult(console, handler)
            val rerunFailed = properties.createRerunFailedTestsAction(console)
            if (console is SMTRunnerConsoleView) rerunFailed.setModelProvider { console.resultsViewer }
            result.setRestartActions(rerunFailed)
            return result
        }

        private const val EVENTS_FILE = "eventsFile"
        private const val REPORT_PATH = "reportPath"
        private const val REPORT_PREFIX = "mutation-report"
        private const val REPORT_SUFFIX = ".json"

        /** The run-time variables only the run itself can supply: where the adapter writes its events and its final report. */
        fun runVariables(base: Map<String, String>, events: Path, report: Path): Map<String, String> =
            base + mapOf(EVENTS_FILE to events.toString(), REPORT_PATH to report.toString())
        private const val EVENTS_PREFIX = "mutation-events"
        private const val EVENTS_SUFFIX = ".jsonl"
        private const val JOURNAL_SUFFIX = ".journal"
        /** The run-summary line against the previous run of the same target; null unless the run was stored and something changed. */
        fun deltaLine(record: RecordResult?, load: () -> HistoryLoad): String? {
            val stored = record as? RecordResult.Stored ?: return null
            val history = load()
            return RunDelta.find(history.entries, history.skipped, stored.entry).text
        }

        /** The console lines that follow a run: its delta line, then why it produced no tree. */
        fun afterRunLines(result: ControllerRun, load: () -> HistoryLoad): List<String> =
            listOfNotNull(deltaLine(result.record, load), problem(result))

        fun end(result: ControllerRun, sampleSize: Int?, target: String = "", base: String? = null): RunEnd {
            result.reconciled?.let { return RunEnd.Reconciled(it, result.run.invalid, sampleSize, partialLine(result.run.outcome)) }
            result.skipped?.let {
                val label = if (it in ChangedLines.NO_SCORE_REASONS) TESTS_CHANGED_NO_SCORE else NOTHING_TO_MUTATE
                return RunEnd.Skipped(ChangedLines.skipSentence(it, target, base.orEmpty(), result.outside), label)
            }
            setupProblem(result)?.let { return RunEnd.Stopped(it.message) }
            return when (result.run.outcome) {
                is RunOutcome.Finished -> RunEnd.Rejected("the schema errors are listed above")
                is RunOutcome.ConfigProblem, is RunOutcome.PrepareFailed, RunOutcome.Busy -> RunEnd.NotStarted
                else -> partialLine(result.run.outcome)?.let(RunEnd::Stopped) ?: RunEnd.Incomplete
            }
        }

        /** The setup problem a stopped run's adapter reported in a `warning` event, which replaces "no score" as the reason. */
        fun setupProblem(result: ControllerRun): SetupProblem? =
            if (result.run.outcome !is RunOutcome.Partial) null
            else result.run.events.filterIsInstance<AdapterEvent.Warning>().firstNotNullOfOrNull { SetupProblem.parse(listOf(it.message)) }

        /** Why a run produced no tree, for the output pane. */
        fun problem(result: ControllerRun): String? = if (result.skipped != null) null else when (val outcome = result.run.outcome) {
            is RunOutcome.ConfigProblem -> "Config problem: ${outcome.message}"
            is RunOutcome.PrepareFailed -> "prepare exited with code ${outcome.exitCode}"
            RunOutcome.Busy -> "The workspace is already running as many runs as it allows"
            else -> null
        }
    }
}

/** One [DescribeCache] per project, so consecutive runs reuse an unchanged description. */
@Service(Service.Level.PROJECT)
class ProjectDescribeCache {
    val cache = DescribeCache()
}
