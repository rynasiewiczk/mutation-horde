package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.console.MutantUrl
import pl.rynasiewicz.mutationtesting.console.RerunPlan
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.decoration.MutantDiff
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

    /** The status a pane row stands for: its mutant was Survived, or NoCoverage when no test reached it. */
    fun status(row: SurvivorRow): MutantStatus = if (row.noCoverage) MutantStatus.NoCoverage else MutantStatus.Survived

    /** Whether "Re-run this mutant" is offered for [row]: a row no test reached has nothing to rerun against. */
    fun rerunOffered(row: SurvivorRow?): Boolean = row != null && status(row) in RerunPlan.RERUNNABLE

    /**
     * The plan behind "Re-run this mutant". [tests] are the workspace paths of the tests that covered
     * the mutant; [unsavedBuffer] says whether its file has edits not yet on disk.
     */
    fun rerunPlan(row: SurvivorRow, tests: List<String>, capabilities: Set<Capability>, unsavedBuffer: Boolean, exists: (String) -> Boolean): RerunPlan =
        RerunPlan.ofMutant(status(row), row.mutantId, row.file, row.original, tests, capabilities, unsavedBuffer, exists)

    /** The list after a rerun gave [mutantId] [status]: a mutant that is no longer undetected leaves it. */
    fun afterRerun(list: SurvivorList, mutantId: String, status: MutantStatus): SurvivorList =
        if (status == MutantStatus.Survived || status == MutantStatus.NoCoverage) list
        else list.copy(rows = list.rows.filterNot { it.mutantId == mutantId })

    /** The diff popup's content for [row] against the file's current text; a row without a span has nothing to diff. */
    fun diff(row: SurvivorRow, currentSource: CharSequence): MutantDiff {
        val location = row.location ?: return MutantDiff.SourceChanged
        return MutantDiff.of(currentSource, location, row.rawReplacement ?: row.replacement, row.original)
    }

    /** Shown when a one-mutant rerun came back without a result for it. */
    const val NO_RERUN_RESULT = "Mutant not rerun: the source changed since the run, or the mutant is gone. Run the file again to refresh its mutants."
}
