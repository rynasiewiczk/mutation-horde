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

    fun noKillers(adapter: String) = "$adapter doesn't report which test killed a mutant"

    fun title(target: String) = "Per-Test View: ${target.substringAfterLast('/')}"

    fun of(matrix: TestMatrix, adapter: String): PerTestView {
        if (matrix.rows.isEmpty()) return PerTestView.Unavailable(NO_TESTS)
        if (!matrix.reportsKillers) return PerTestView.Unavailable(noKillers(adapter))
        val killers = matrix.rows.filter { it.kills > 0 }.map { PerTestItem("${it.name}: kills ${it.kills}", it.file) }
        val never = matrix.neverKill
        if (never.isEmpty() || !matrix.listsAllTests) return PerTestView.Entries(killers)
        val rows = never.map {
            val text = when {
                !matrix.reportsCoverage -> it.name
                it.covered == 0 -> "${it.name}: covers nothing"
                else -> "${it.name}: covers ${it.covered}"
            }
            PerTestItem(text, it.file)
        }
        val caveat = if (matrix.reportsCoverage) emptyList() else listOf(PerTestItem("(${ExplorerTestLines.NO_COVERAGE})", null))
        return PerTestView.Entries(killers + PerTestItem("Killed no mutants (${never.size})", null) + caveat + rows)
    }
}
