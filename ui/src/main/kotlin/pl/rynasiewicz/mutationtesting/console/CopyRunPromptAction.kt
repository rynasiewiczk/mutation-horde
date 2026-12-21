package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.testframework.AbstractTestProxy
import com.intellij.execution.testframework.TestTreeView
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.ProgressManager
import pl.rynasiewicz.mutationtesting.config.isTrustedForMutationRuns
import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy
import com.intellij.openapi.project.DumbAwareAction
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.controller.PromptException
import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.history.history
import pl.rynasiewicz.mutationtesting.runconfig.MutationRuns
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.runconfig.WorkspaceDiscovery
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.ExplorerPrompt
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.showPromptFailure
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.withDefaultPrompt
import java.awt.datatransfer.StringSelection
import java.nio.file.Path

/** Which workspace path a Run window tree node stands for, as the target of "Copy as Prompt". */
object RunPrompt {
    private const val TARGET_SEPARATOR = ","

    /**
     * A node's [location] (`mutant://` hint) names its file or folder in report keys, rebased onto the
     * workspace by [reportRoot]; a mutant names its file. The root has no location and stands for
     * [runTarget] when that is one path. Null when the node names no single path.
     */
    fun target(location: String?, runTarget: String?, reportRoot: String?): String? {
        if (location == null) return runTarget?.trim()?.takeIf { it.isNotEmpty() && TARGET_SEPARATOR !in it }
        if (!location.startsWith(MutantUrl.SCHEME)) return null
        val file = MutantUrl.parse(location.removePrefix(MutantUrl.SCHEME)).file
        return ReportKeys.toWorkspace(file, reportRoot).takeIf { it.isNotEmpty() }
    }
}

/**
 * "Copy as Prompt" in a mutation run's tree: the Explorer's prompt for the selected node's file or
 * folder, with discovery's related tests for it.
 */
class CopyRunPromptAction : DumbAwareAction("Copy as Prompt", "Copies the workspace's prompt for the selected file or folder", com.intellij.icons.AllIcons.Actions.Copy) {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val properties = e.getData(TestTreeView.MODEL_DATA_KEY)?.properties as? MutationConsoleProperties
        e.presentation.isVisible = properties != null
        e.presentation.isEnabled = properties != null && target(properties, e.getData(AbstractTestProxy.DATA_KEY)) != null
    }

    override fun actionPerformed(e: AnActionEvent) = perform(e)

    private fun perform(e: AnActionEvent) {
        val project = e.project ?: return
        val properties = e.getData(TestTreeView.MODEL_DATA_KEY)?.properties as? MutationConsoleProperties ?: return
        val target = target(properties, e.getData(AbstractTestProxy.DATA_KEY)) ?: return
        val projectRoot = Path.of(project.basePath ?: return)
        if (!project.isTrustedForMutationRuns()) {
            com.intellij.openapi.ui.Messages.showInfoMessage(project, ExecutionPolicy.refusal(ExecutionPolicy.Reason.READ_TESTS), TITLE)
            return
        }
        val result = runCatching {
            ProgressManager.getInstance().runProcessWithProgressSynchronously<String, Exception>({
                val config = ConfigLoader.load(projectRoot, emptyList()).config ?: throw PromptException("No mutation config found. Run the setup wizard from the Mutation Explorer.")
                val workspace = config.workspaces.orEmpty().firstOrNull { it.name == properties.settings.workspace }
                    ?: throw PromptException("Workspace \"${properties.settings.workspace}\" is not in the mutation config. Edit the run configuration or add the workspace.")
                val wsRoot = RunRequest.workspaceRoot(projectRoot, workspace)
                val tests = WorkspaceDiscovery.of(project.service<MutationRuns>().slots, workspace, wsRoot).select(target).tests
                val history = workspace.history(projectRoot)
                withDefaultPrompt(projectRoot, workspace) { ExplorerPrompt.text(it, target, tests, history, wsRoot) }
            }, TITLE, true, project)
        }
        result.onSuccess {
            CopyPasteManager.getInstance().setContents(StringSelection(it))
            pl.rynasiewicz.mutationtesting.toolwindow.explorer.ExplorerLaunch.notifyPromptCopied(project)
        }
            .onFailure { showPromptFailure(project, projectRoot, ExplorerPrompt.failure(it, LOG::warn), TITLE) }
    }

    private fun target(properties: MutationConsoleProperties, proxy: AbstractTestProxy?): String? {
        proxy ?: return null
        val location = if (proxy.parent == null) null else proxy.locationUrl ?: return null
        return RunPrompt.target(location, properties.settings.target, properties.paths.reportRoot)
    }

    companion object {
        const val ID = "pl.rynasiewicz.mutationtesting.CopyRunPrompt"
        private const val TITLE = "Copy as Prompt"
        private val LOG = com.intellij.openapi.diagnostic.Logger.getInstance(CopyRunPromptAction::class.java)
    }
}
