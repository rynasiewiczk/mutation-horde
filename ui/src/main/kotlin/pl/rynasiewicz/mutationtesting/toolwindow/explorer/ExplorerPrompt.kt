package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.PromptException
import pl.rynasiewicz.mutationtesting.controller.PromptTemplate
import pl.rynasiewicz.mutationtesting.controller.PromptValues
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import java.nio.file.Path

/** "Copy as prompt": the workspace's first `prompts` template, filled for one target and its ticked tests. */
object ExplorerPrompt {
    fun text(workspace: Workspace, target: String, tests: List<String>, history: HistoryStore, workspaceRoot: Path): String {
        val template = workspace.prompts?.values?.firstOrNull() ?: throw PromptException("No prompt template under \"prompts\" for workspace ${workspace.name}")
        return PromptTemplate.render(template, PromptValues.of(target, tests, history, workspaceRoot))
    }
}
