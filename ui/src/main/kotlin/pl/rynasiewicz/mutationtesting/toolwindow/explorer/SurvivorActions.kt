package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.console.MutantUrl
import pl.rynasiewicz.mutationtesting.console.RelatedTest
import pl.rynasiewicz.mutationtesting.console.RelatedTests
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.Reconciler

/**
 * What a Survivors pane row offers, resolved the way the Run window resolves the same mutant node:
 * its `mutant://` location hint (for [pl.rynasiewicz.mutationtesting.console.MutantLocator]) and
 * the tests its `killedBy`/`coveredBy` name ([RelatedTests.of] on the run as "Open report…" builds it).
 * Rerun Failed is not offered: like a report opened from file, the pane has no live run.
 */
object SurvivorActions {
    /** The location hint a mutant node in the Run window carries for the same mutant. */
    fun url(row: SurvivorRow): MutantUrl = MutantUrl(row.reportKey, row.line, row.column)

    /** The run as "Open report…" reconciles a stored report: no events, the report alone. */
    fun run(report: MutationReport, sampled: Boolean): ReconciledRun = Reconciler.reconcile(emptyList(), report, sampled)

    /** "Open Test" is enabled exactly when this is non-empty, as in the Run window. */
    fun tests(run: ReconciledRun, row: SurvivorRow, exists: (String) -> Boolean): List<RelatedTest> = RelatedTests.of(run, row.mutantId, exists)

    /** The pane's title: "Survivors (n) — Last run: 14 Nov 10:32", or the plain title with no run. */
    fun title(list: SurvivorList, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), now: java.time.Instant = java.time.Instant.now()): String =
        "Survivors (${list.rows.size})" + list.entry?.let { " — ${ExplorerSurvivors.lastRun(it, zone, now)}" }.orEmpty() +
            list.delta?.text?.let { " · $it" }.orEmpty()
}
