package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.console.MutantUrl
import pl.rynasiewicz.mutationtesting.console.RerunCapabilities
import pl.rynasiewicz.mutationtesting.console.RerunPlan
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.controller.RerunTests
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
        "Survivors (${list.rows.size})" + list.entry?.let { " — ${ExplorerSurvivors.lastRun(it, zone, now, list.newerIncomplete)}" }.orEmpty() +
            list.delta?.text?.let { " · $it" }.orEmpty()

    /** The status a pane row stands for: its mutant was Survived, or NoCoverage when no test reached it. */
    fun status(row: SurvivorRow): MutantStatus = if (row.noCoverage) MutantStatus.NoCoverage else MutantStatus.Survived

    /** Whether "Re-run this mutant" is offered for [row]: a row no test reached has nothing to rerun against. */
    fun rerunOffered(row: SurvivorRow?): Boolean = row != null && status(row) in RerunPlan.RERUNNABLE

    /**
     * The plan behind "Re-run this mutant". [tests] are the workspace paths of the tests that covered
     * the mutant; [unsavedBuffer] says whether its file has edits not yet on disk.
     */
    fun rerunPlan(row: SurvivorRow, tests: List<String>, capabilities: RerunCapabilities, unsavedBuffer: Boolean, flaky: List<String> = emptyList(), exists: (String) -> Boolean): RerunPlan =
        RerunPlan.ofMutant(status(row), row.mutantId, row.file, row.original, tests, capabilities, unsavedBuffer, flaky, exists)

    /**
     * The tests "Re-run this mutant" runs: [named], the ones the report links to the mutant, or, when the report links
     * none (dart_mutant records no coverage), the tests [entry]'s run used for the row's file.
     */
    fun rerunTests(row: SurvivorRow, named: List<String>, entry: pl.rynasiewicz.mutationtesting.history.HistoryEntry?): List<String> =
        RerunTests.forMutant(row.file, named, entry?.tests)

    /** The list after a rerun gave [mutantId] [status]: only a mutant that is now detected (Killed, Timeout) leaves it. */
    fun afterRerun(list: SurvivorList, mutantId: String, status: MutantStatus): SurvivorList =
        if (status == MutantStatus.Killed || status == MutantStatus.Timeout) list.copy(rows = list.rows.filterNot { it.mutantId == mutantId })
        else list

    /** What a one-mutant rerun settled, for the Explorer and the balloon. */
    sealed interface RerunReport {
        /** The rerun answered: [status] is Killed, Timeout or Survived. */
        data class Settled(val status: MutantStatus) : RerunReport

        /** The rerun could not decide, so the mutant stays listed; [message] is the balloon text. */
        data class Inconclusive(val message: String) : RerunReport

        /** The rerun came back without a result for the mutant. */
        data object NoResult : RerunReport
    }

    /** Text of a kill that only flaky tests caused, as an adapter words it. */
    private const val FLAKY_KILL = "killed only by flaky test"

    /**
     * Reads a one-mutant rerun: [status] is the mutant's result (null when none came back), [unfinished] says the run
     * ended early or was partial, [statusReason] the adapter's reason for it. Only a Killed (by a stable test),
     * Timeout or Survived result settles anything; anything else leaves the mutant listed, with a reason.
     */
    fun rerunReport(status: MutantStatus?, unfinished: Boolean, statusReason: String?): RerunReport {
        fun inconclusive(why: String) = RerunReport.Inconclusive("Re-run inconclusive: $why. The mutant stays in the list.")
        return when {
            unfinished -> inconclusive("the re-run did not finish")
            status == null -> RerunReport.NoResult
            status == MutantStatus.Killed && statusReason?.startsWith(FLAKY_KILL) == true -> inconclusive("only flaky tests killed it")
            status in setOf(MutantStatus.Killed, MutantStatus.Timeout, MutantStatus.Survived) -> RerunReport.Settled(status)
            else -> inconclusive("the mutant ended $status")
        }
    }

    /** The diff popup's content for [row] against the file's current text; a row without a span has nothing to diff. */
    fun diff(row: SurvivorRow, currentSource: CharSequence): MutantDiff {
        val location = row.location ?: return MutantDiff.SourceChanged
        return MutantDiff.of(currentSource, location, row.rawReplacement ?: row.replacement, row.original)
    }

    /** Shown when a one-mutant rerun came back without a result for it. */
    const val NO_RERUN_RESULT = "Mutant not rerun: the source changed since the run, or the mutant is gone. Run the file again to refresh its mutants."
}
