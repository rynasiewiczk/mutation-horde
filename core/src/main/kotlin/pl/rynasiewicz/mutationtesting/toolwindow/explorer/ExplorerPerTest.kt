package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.report.TestMatrix

/** One popup row: [file] is the test file to open, or null for a header or caveat line that is not selectable. */
data class PerTestItem(val text: String, val file: String?)

sealed interface PerTestView {
    data class Entries(val items: List<PerTestItem>) : PerTestView

    /** The action has nothing to show; [reason] is told to the user instead of an empty popup. */
    data class Unavailable(val reason: String) : PerTestView
}

/** The Per-test view's plain logic: rows come from [TestMatrix], text from [ExplorerTestLines.matrixLines]'s rules. */
object ExplorerPerTest {
    const val NO_RUN = "No scored run yet for this target"
    const val UNREADABLE = "The last report could not be read"
    const val NO_TESTS = "The last report lists no tests"

    fun noKillers(workspace: String) = "The $workspace adapter doesn't report which test killed a mutant"

    fun title(target: String) = "Per-Test View: ${target.substringAfterLast('/')}"

    /** The view of [report] for [path]: only its mutants count, and test files are workspace paths through [reportRoot]. */
    fun forTarget(report: pl.rynasiewicz.mutationtesting.report.MutationReport, path: String, reportRoot: String?, workspace: String): PerTestView =
        of(
            TestMatrix.of(report) { pl.rynasiewicz.mutationtesting.decoration.ReportKeys.encloses(path, pl.rynasiewicz.mutationtesting.decoration.ReportKeys.toWorkspace(it, reportRoot)) },
            workspace,
        ) { pl.rynasiewicz.mutationtesting.decoration.ReportKeys.toWorkspace(it, reportRoot) }

    fun of(matrix: TestMatrix, workspace: String, toWorkspace: (String) -> String = { it }): PerTestView {
        if (matrix.rows.isEmpty()) return PerTestView.Unavailable(NO_TESTS)
        if (!matrix.reportsKillers) return PerTestView.Unavailable(noKillers(workspace))
        val killers = matrix.rows.filter { it.kills > 0 }.map { PerTestItem("${it.name}: kills ${it.kills}", toWorkspace(it.file)) }
        val never = matrix.neverKill
        if (never.isEmpty() || !matrix.listsAllTests) return PerTestView.Entries(killers)
        val rows = never.map {
            val text = when {
                !matrix.reportsCoverage -> it.name
                it.covered == 0 -> "${it.name}: covers nothing"
                else -> "${it.name}: covers ${it.covered}"
            }
            PerTestItem(text, toWorkspace(it.file))
        }
        val caveat = if (matrix.reportsCoverage) emptyList() else listOf(PerTestItem("(${ExplorerTestLines.NO_COVERAGE})", null))
        return PerTestView.Entries(killers + PerTestItem("Killed no mutants (${never.size})", null) + caveat + rows)
    }
}
