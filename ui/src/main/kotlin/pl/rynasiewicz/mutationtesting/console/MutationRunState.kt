package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.runners.ProgramRunner
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.controller.CancelToken
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.ControllerRun
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.MutationRunController
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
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
    private val configuration: RunConfiguration,
    private val settings: RunSettings,
    private val projectRoot: Path,
    private val slots: RunSlots,
    private val launcher: ProcessLauncher = JavaProcessLauncher(),
) : RunProfileState {
    override fun execute(executor: Executor, runner: ProgramRunner<*>): ExecutionResult {
        val load = ConfigLoader.load(projectRoot, listOfNotNull(settings.layer()))
        val config = load.config ?: throw ExecutionException(load.errors.joinToString("\n") { "${it.pointer}: ${it.message}" })
        val request = runCatching { RunRequest.of(settings, config, projectRoot, System::getenv) }
            .getOrElse { throw ExecutionException(it.message ?: it.toString(), it) }
        val workspace = request.workspace
        val root = request.workspaceRoot
        val reports = root.resolve(workspace.storage!!.reports!!)
        val targetFiles = targetFiles(root, request.target)
        val handler = MutationProcessHandler { handler, cancel -> run(handler, cancel, request, reports, targetFiles) }
        val locator = MutantLocator(ReportPaths(root, workspace.adapter?.reportRoot))
        val console = SMTestRunnerConnectionUtil.createAndAttachConsole(
            MutationConsoleProperties.FRAMEWORK,
            handler,
            MutationConsoleProperties(configuration, executor, locator),
        )
        return DefaultExecutionResult(console, handler)
    }

    private fun run(handler: MutationProcessHandler, cancel: CancelToken, request: RunRequest, reports: Path, targetFiles: List<Path>) {
        val workspace = request.workspace
        val converter = SmEventConverter(workspace) { event -> ServiceMessages.lines(event).forEach(handler::line) }
        val events = Files.createTempFile(EVENTS_PREFIX, EVENTS_SUFFIX)
        val commands = CommandRunner(launcher, slots, DocumentEditorLock())
        val disposable = Disposer.newDisposable()
        try {
            SaveCapture(project, disposable, targetFiles) { path, bytes -> commands.userSaved(path, bytes) }
            converter.start()
            val context = RunContext(
                workspaceRoot = request.workspaceRoot,
                variables = request.variables + (EVENTS_FILE to events.toString()),
                env = System::getenv,
                targetFiles = targetFiles,
                journal = reports.resolve(workspace.name + JOURNAL_SUFFIX),
            )
            val history = HistoryStore(reports, workspace.name!!, workspace.storage!!)
            val result = MutationRunController(commands).run(workspace, request.target.orEmpty(), context, converter, history, cancel, request.sampleSize)
            problem(result)?.let { converter.output(it) }
            converter.finish(end(result, request.sampleSize))
        } finally {
            Disposer.dispose(disposable)
            Files.deleteIfExists(events)
        }
    }

    companion object {
        private const val EVENTS_FILE = "eventsFile"
        private const val EVENTS_PREFIX = "mutation-events"
        private const val EVENTS_SUFFIX = ".jsonl"
        private const val JOURNAL_SUFFIX = ".journal"

        /** The files an in-place adapter may rewrite: the target itself, or every file under a target directory. */
        fun targetFiles(root: Path, target: String?): List<Path> {
            val path = root.resolve(target ?: return emptyList()).normalize()
            if (path.isRegularFile()) return listOf(path)
            if (!Files.isDirectory(path)) return emptyList()
            return Files.walk(path).use { stream -> stream.filter { it.isRegularFile() }.toList() }
        }

        fun end(result: ControllerRun, sampleSize: Int?): RunEnd {
            result.reconciled?.let { return RunEnd.Reconciled(it, result.run.invalid, sampleSize) }
            return if (result.run.outcome is RunOutcome.Finished) RunEnd.Rejected("the schema errors are listed above") else RunEnd.Incomplete
        }

        /** Why a run produced no tree, for the output pane. */
        fun problem(result: ControllerRun): String? = when (val outcome = result.run.outcome) {
            is RunOutcome.ConfigProblem -> "Config problem: ${outcome.message}"
            is RunOutcome.PrepareFailed -> "prepare exited with code ${outcome.exitCode}"
            RunOutcome.Busy -> "The workspace is already running as many runs as it allows"
            else -> null
        }
    }
}

