package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.console.TargetTest
import pl.rynasiewicz.mutationtesting.report.TestMatrix

/** A related test as "Open Test" offers it: workspace path, 1-based line, and kills in the last report. */
data class OpenableTest(val path: String, val line: Int, val kills: Int)

/** Where to open a target's related tests: the last report's line first, a text scan of the test file otherwise. */
object ExplorerTestLines {
    /**
     * The 1-based line of the first line in [text] mentioning [target]'s base name, as written or in
     * PascalCase as a class would be (`map_screen` / `MapScreen`), else 1. No language's test syntax
     * is assumed: the controller serves any adapter.
     */
    fun line(text: String, target: String): Int {
        val name = target.substringAfterLast('/').substringBeforeLast('.')
        val pascal = name.split('_').joinToString("") { part -> part.replaceFirstChar { it.uppercaseChar() } }
        val hit = text.lines().indexOfFirst { it.contains(name) || it.contains(pascal) }
        return if (hit >= 0) hit + 1 else 1
    }

    /**
     * The union of [report]'s test files and [discovered] ones, killers first in report order, then the
     * rest by path. [read] gives a file's text, or null when it is gone, which drops it.
     */
    fun resolve(target: String, discovered: List<String>, report: List<TargetTest>, read: (String) -> String?): List<OpenableTest> {
        val fromReport = report.map { it.file }.toSet()
        val rest = discovered.filter { it !in fromReport }.sorted().map { TargetTest(it, null, 0) }
        return (report + rest).mapNotNull { t ->
            val text = read(t.file) ?: return@mapNotNull null
            OpenableTest(t.file, t.line ?: line(text, target), t.kills)
        }
    }

    const val NO_COVERAGE = "coverage not reported by this tool"

    const val NO_KILLERS = "This tool doesn't report which test killed a mutant"

    /**
     * The per-test tab's text: tests with kills, then the group of tests that killed no mutant (covering something,
     * or nothing), under a count header. The coverage caveat is said once, not on every row. The group is left out when
     * the adapter did not list every test, since it would look empty for the wrong reason.
     */
    fun matrixLines(matrix: TestMatrix): List<String> {
        if (!matrix.reportsKillers) return listOf(NO_KILLERS)
        val killers = matrix.rows.filter { it.kills > 0 }.map { "${it.name}: kills ${it.kills}" }
        val never = matrix.neverKill
        if (never.isEmpty() || !matrix.listsAllTests) return killers
        val rows = never.map { if (!matrix.reportsCoverage) it.name else if (it.covered == 0) "${it.name}: covers nothing" else "${it.name}: covers ${it.covered}" }
        return killers + "Killed no mutants (${never.size})" + (if (matrix.reportsCoverage) emptyList() else listOf("($NO_COVERAGE)")) + rows
    }
}
