package pl.rynasiewicz.mutationtesting.console

import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.controller.DescribeCache
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import pl.rynasiewicz.mutationtesting.controller.EntryPoint
import pl.rynasiewicz.mutationtesting.controller.Fingerprint
import pl.rynasiewicz.mutationtesting.controller.ReuseWiring
import pl.rynasiewicz.mutationtesting.controller.Watch
import pl.rynasiewicz.mutationtesting.controller.UsedTests
import pl.rynasiewicz.mutationtesting.protocol.ProtocolSchema
import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.runners.ProgramRunner
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.controller.ChangedLines
import pl.rynasiewicz.mutationtesting.controller.CancelToken
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.DiffBaseException
import pl.rynasiewicz.mutationtesting.controller.GitCancelledException
import pl.rynasiewicz.mutationtesting.controller.GitChangedLines
import pl.rynasiewicz.mutationtesting.controller.ProcessGitRunner
import pl.rynasiewicz.mutationtesting.controller.ControllerRun
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.MutationRunController
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RelatedSources
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.controller.RunMode
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import pl.rynasiewicz.mutationtesting.controller.RunSpec
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.history.AttemptStore
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import pl.rynasiewicz.mutationtesting.history.RunDelta
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.SurvivorActions
import pl.rynasiewicz.mutationtesting.runconfig.MutationRunConfiguration
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.runconfig.WorkspaceDiscovery
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.discovery.TestSelection
import pl.rynasiewicz.mutationtesting.MutationTerms
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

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
        val targetFiles = targetFiles(root, request.target) { DefaultDiscovery.sourceFiles(workspace, root) }
        if (workspace.adapter?.mutatesInPlace == true && targetFiles.isEmpty()) {
            throw ExecutionException("Nothing to protect: the adapter mutates in place, but neither the target nor the sources globs name a file")
        }
        val paths = ReportPaths(root, workspace.adapter?.reportRoot)
        val capabilities = RerunPlan.capabilities(workspace.adapter)
        val properties = MutationConsoleProperties(configuration, executor, MutantLocator(paths), settings, paths, capabilities)
        val handler = MutationProcessHandler { handler, cancel -> properties.lastRun = run(handler, cancel, request, reports, targetFiles) }
        val console = SMTestRunnerConnectionUtil.createAndAttachConsole(MutationConsoleProperties.FRAMEWORK, handler, properties)
        return DefaultExecutionResult(console, handler)
    }

    /** Picks `${tests}` from discovery, run only when the run configuration sets no tests. */
    private fun selector(workspace: Workspace): (String) -> TestSelection {
        val discovery by lazy { WorkspaceDiscovery.of(slots, workspace, RunRequest.workspaceRoot(projectRoot, workspace)).also { discovered = it } }
        return { target -> discovery.select(target) }
    }

    private fun run(handler: MutationProcessHandler, cancel: CancelToken, request: RunRequest, reports: Path, targetFiles: List<Path>): LastRun {
        val workspace = request.workspace
        val converter = SmEventConverter(workspace) { event -> ServiceMessages.lines(event).forEach(handler::line) }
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
            val history = HistoryStore(reports, workspace.name!!, workspace.storage!!)
            val describeCache = project.service<ProjectDescribeCache>().cache
            val reuse = ReuseWiring.wanted(EntryPoint.IDE) && canReuse(request.since != null, request.audit, request.sampleSize, request.narrowed) &&
                ReuseWiring.listsImports(commands, workspace, converter)
            val described = ReuseWiring.described(describeCache, workspace, request.workspaceRoot, fresh = reuse) { commands.describe(it, context, converter) }
            described.problem?.let { converter.output("The run fingerprint is untracked: $it") }
            val fingerprint = Fingerprint.of(workspace, projectRoot, described.keys, ProtocolSchema.protocolVersion, Os.current(), request.workspaceRoot, audit = request.audit)
            val used = usedTests(request)
            val files = if (reuse) {
                val discovery = discovered ?: WorkspaceDiscovery.of(slots, workspace, request.workspaceRoot).also { discovered = it }
                val fileKeys = targetFiles.map { request.workspaceRoot.relativize(it.toAbsolutePath()).joinToString("/") }
                ReuseWiring.inputs(commands, workspace, context, converter, fileKeys, { discovery.select(it).tests.toSet() }, used?.keys, { Watch.hashFiles(request.workspaceRoot, it) })
            } else {
                emptyMap()
            }
            val reuseRequest = if (reuse && ReuseWiring.known(files)) {
                ReuseWiring.request(true, ReuseWiring.current(workspace, request.workspaceRoot, fingerprint.keys, DefaultDiscovery.testSet(workspace, request.workspaceRoot).second), files)
            } else {
                null
            }
            val changed = try {
                request.since?.let { base -> GitChangedLines.compute(request.workspaceRoot, base, ProcessGitRunner(isCancelled = { cancel.cancelled })) }
            } catch (e: DiffBaseException) {
                converter.output(diffBaseProblem(e, request.since.orEmpty()))
                converter.finish(RunEnd.NotStarted)
                return LastRun(null, false)
            } catch (e: GitCancelledException) {
                converter.finish(RunEnd.Incomplete)
                return LastRun(null, false)
            }
            val mode = when {
                changed != null -> RunMode.Diff(changed, RelatedSources.fromDiscovery(workspace) { discovered ?: WorkspaceDiscovery.of(slots, workspace, request.workspaceRoot).also { discovered = it } })
                request.subset -> RunMode.Subset(request.sampleSize)
                else -> RunMode.Full(request.sampleSize, reuseRequest, ReuseWiring.closures(files))
            }
            val spec = RunSpec(workspace, request.target.orEmpty(), context, mode, request.testsRestricted, fingerprint, used, request.narrowed)
            val result = MutationRunController(commands).run(spec, converter, history, cancel)
            describeCache.invalidate()
            AttemptStore.summary(result)?.let {
                AttemptStore(reports, workspace.name!!).record(request.target.orEmpty(), it)
                project.messageBus.syncPublisher(RunStoredListener.TOPIC).runStored(workspace.name!!)
            }
            request.variables[RunSettings.MUTANTS]?.takeIf { request.rerun != null }?.let { id ->
                val found = result.reconciled?.mutants?.firstOrNull { it.mutant.mutant.id == id }?.mutant?.mutant
                val unfinished = result.run.outcome !is RunOutcome.Finished || result.reconciled?.partial == true
                val warn = { text: String ->
                    com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup(MutationTerms.NOTIFICATION_GROUP_ID)
                        ?.createNotification(text, com.intellij.notification.NotificationType.WARNING)?.notify(project)
                    Unit
                }
                when (val report = SurvivorActions.rerunReport(found?.status, unfinished, found?.raw?.get("statusReason")?.asText())) {
                    is SurvivorActions.RerunReport.Settled -> project.messageBus.syncPublisher(MutantRerunListener.TOPIC).rerun(workspace.name!!, id, report.status)
                    is SurvivorActions.RerunReport.Inconclusive -> warn(report.message)
                    SurvivorActions.RerunReport.NoResult -> warn(SurvivorActions.NO_RERUN_RESULT)
                }
            }
            if (result.record is RecordResult.Stored) project.messageBus.syncPublisher(RunStoredListener.TOPIC).runStored(workspace.name!!)
            afterRunLines(result) { history.load().entries }.forEach(converter::output)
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

    /** The tests the run depends on ([UsedTests.ofRun]); the full test set is read only when the run uses it. */
    private fun usedTests(request: RunRequest): Map<String, List<String>>? {
        val selects = Capability.TEST_SELECTION in request.workspace.adapter?.capabilities.orEmpty()
        val all = if (request.testsRestricted && selects) emptyList() else DefaultDiscovery.testSet(request.workspace, request.workspaceRoot).second
        return UsedTests.ofRun(request.testsRestricted, selects, request.testProvenance, all)
    }

    companion object {
        /** What the console says when the diff base cannot be used: git's own explanation, with no exception class. */
        fun diffBaseProblem(e: DiffBaseException, base: String): String =
            e.message?.takeIf { it.isNotBlank() } ?: "The diff base '$base' cannot be used"

        /**
         * Whether the run can become a full run whose results a later run reuses; a Diff, audit, sampled or narrowed run
         * never is, so it skips the adapter's `listImports` and the forced `describe`.
         */
        fun canReuse(diff: Boolean, audit: Boolean, sampleSize: Int?, narrowed: Boolean): Boolean =
            !diff && !audit && sampleSize == null && !narrowed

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
        private const val TARGET_SEPARATOR = ','

        /**
         * The files an in-place adapter may rewrite: the target itself, or every file under a target
         * directory; a comma-separated target (a Rerun Failed file list) protects each part. A missing
         * target, an id that is not a path, or a path outside [root] protects every [sources] file
         * instead (`/` paths relative to [root]).
         */
        fun targetFiles(root: Path, target: String?, sources: () -> List<String>): List<Path> =
            (target?.split(TARGET_SEPARATOR) ?: listOf(null)).flatMap { oneTarget(root, it, sources) }.distinct()

        private fun oneTarget(root: Path, target: String?, sources: () -> List<String>): List<Path> {
            val path = target?.let { runCatching { root.resolve(it).normalize() }.getOrNull() }?.takeIf { it.startsWith(root) }
            return when {
                path == null -> sources().map { root.resolve(it).normalize() }
                path.isRegularFile() -> listOf(path)
                Files.isDirectory(path) -> Files.walk(path).use { stream -> stream.filter { it.isRegularFile() }.toList() }
                else -> sources().map { root.resolve(it).normalize() }
            }
        }

        /** The run-summary line against the previous run of the same target; null unless the run was stored and something changed. */
        fun deltaLine(record: RecordResult?, entries: () -> List<HistoryEntry>): String? {
            val stored = record as? RecordResult.Stored ?: return null
            return RunDelta.between(RunDelta.previous(entries(), stored.entry), stored.entry)?.text
        }

        /** The console lines that follow a run: its delta line, then why it produced no tree. */
        fun afterRunLines(result: ControllerRun, entries: () -> List<HistoryEntry>): List<String> =
            listOfNotNull(deltaLine(result.record, entries), problem(result))

        fun end(result: ControllerRun, sampleSize: Int?, target: String = "", base: String? = null): RunEnd {
            result.reconciled?.let { return RunEnd.Reconciled(it, result.run.invalid, sampleSize, partialLine(result.run.outcome)) }
            result.skipped?.let {
                val label = if (it in ChangedLines.NO_SCORE_REASONS) TESTS_CHANGED_NO_SCORE else NOTHING_TO_MUTATE
                return RunEnd.Skipped(ChangedLines.skipSentence(it, target, base.orEmpty(), result.outside), label)
            }
            return when (result.run.outcome) {
                is RunOutcome.Finished -> RunEnd.Rejected("the schema errors are listed above")
                is RunOutcome.ConfigProblem, is RunOutcome.PrepareFailed, RunOutcome.Busy -> RunEnd.NotStarted
                else -> partialLine(result.run.outcome)?.let(RunEnd::Stopped) ?: RunEnd.Incomplete
            }
        }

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
