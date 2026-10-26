package pl.rynasiewicz.mutationtesting.toolwindow

import pl.rynasiewicz.mutationtesting.model.FolderNode
import java.time.ZoneId

/** A ready-to-paste Claude Code prompt for a folder: its last run, the ticked tests and the survivors to kill. */
fun claudePrompt(folder: FolderNode, tests: List<String>, zone: ZoneId): String = buildString {
    appendLine("Mutation testing for `${folder.path}` (paths relative to mobile/app).")
    appendLine("Last run: ${lastRunLabel(folder.lastRun, zone)}")
    appendLine()
    appendLine("Related tests:")
    if (tests.isEmpty()) appendLine("- (none ticked)") else tests.forEach { appendLine("- $it") }
    val survivors = folder.lastRun?.survivors.orEmpty()
    if (survivors.isEmpty()) return@buildString
    appendLine()
    appendLine("Surviving mutants:")
    survivors.forEach { appendLine("- ${it.file}:${it.line}:${it.column} ${it.mutator}: ${it.description} (replaced with `${it.replacement}`)") }
    appendLine()
    append("Add or tighten tests in the related tests so each surviving mutant fails them, without changing lib/ behaviour.")
}
