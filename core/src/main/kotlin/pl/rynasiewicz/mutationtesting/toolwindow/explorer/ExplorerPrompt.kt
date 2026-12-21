package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.PromptException
import pl.rynasiewicz.mutationtesting.controller.PromptTemplate
import pl.rynasiewicz.mutationtesting.controller.PromptValues
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import java.nio.file.Files
import java.nio.file.Path

/** The workspace has no `prompts` template, so there is nothing to copy. */
class PromptTemplateMissing(val workspace: String?) : IllegalArgumentException("No prompt template under \"prompts\" for workspace $workspace")

/** What the user is told when a prompt cannot be built, and whether an "Open Config" link is offered. */
data class PromptFailure(val message: String, val offerOpenConfig: Boolean, val addDefaultFor: String? = null)

/**
 * "Copy as prompt": the workspace's first `prompts` template, filled for one target and its ticked tests.
 * `{survivors}` lists the Survivors pane's rows, so it comes from the same run as the score.
 */
object ExplorerPrompt {
    const val NO_REPORT = "No report yet; run mutation testing first"
    private const val GENERIC = "Could not build the prompt. Details are in the IDE log."

    fun text(workspace: Workspace, target: String, tests: List<String>, history: HistoryStore, workspaceRoot: Path): String {
        val template = workspace.prompts?.values?.firstOrNull() ?: throw PromptTemplateMissing(workspace.name)
        val survivors = ExplorerSurvivors.promptText(ExplorerSurvivors.rows(history.asRunHistory(), target, workspace.adapter?.reportRoot))
        return PromptTemplate.render(template, PromptValues.of(target, tests, history, workspaceRoot) + ("survivors" to survivors))
    }

    /**
     * The user-facing text for [error]; the exception itself always goes to [log], so class names and
     * stack traces stay out of the dialog.
     */
    fun failure(error: Throwable, log: (String, Throwable) -> Unit): PromptFailure {
        log("Copy as Prompt failed", error)
        return when (error) {
            is PromptTemplateMissing -> PromptFailure(
                "Workspace \"${error.workspace}\" has no prompt template. Add one under \"prompts\" in the mutation config.",
                offerOpenConfig = true,
                addDefaultFor = error.workspace,
            )
            is PromptException -> PromptFailure(error.message?.takeIf { it.isNotBlank() } ?: GENERIC, offerOpenConfig = false)
            else -> PromptFailure(GENERIC, offerOpenConfig = false)
        }
    }

    /** [NO_REPORT] when [file] is gone (never run, or deleted), else null. */
    fun reportMissing(file: Path): String? = if (Files.exists(file)) null else NO_REPORT
}
