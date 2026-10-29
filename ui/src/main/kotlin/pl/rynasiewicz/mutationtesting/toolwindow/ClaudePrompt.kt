package pl.rynasiewicz.mutationtesting.toolwindow

import pl.rynasiewicz.mutationtesting.controller.PromptTemplate
import pl.rynasiewicz.mutationtesting.model.FolderNode
import java.time.ZoneId

/** Fills a configured `prompts` [template] with a folder's last run, the ticked tests and the survivors to kill. */
fun claudePrompt(template: String, folder: FolderNode, tests: List<String>, zone: ZoneId, workspaceRoot: String): String =
    PromptTemplate.render(
        template,
        mapOf(
            "target" to folder.path,
            "tests" to tests.joinToString("\n") { "- $it" },
            "survivors" to folder.lastRun?.survivors.orEmpty().joinToString("\n") {
                "- ${it.file}:${it.line}:${it.column} ${it.mutator}: ${it.description} -> ${it.replacement}"
            },
            "lastRun" to lastRunLabel(folder.lastRun, zone),
            "workspaceRoot" to workspaceRoot,
        ),
    )
