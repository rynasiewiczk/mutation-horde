package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.decoration.DocumentRanges
import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.Reconciler
import java.nio.file.Files

/**
 * One-mutant rerun ("Re-run this mutant", the CLI's confirm re-run): the single rule that reads its result.
 * [Verdict.status] keeps the underlying [MutantStatus], because the Explorer reports the new status. A kill counts
 * only when a stable test made it: killing test ids are resolved to names and matched against the source run's
 * stored `flakyTests`, never against status text. The words stay those of `CONTEXT.md` "Confirm re-run".
 */
object MutantRerun {
    /** Shown when a one-mutant rerun came back without a result for it. */
    const val NO_RERUN_RESULT = "Mutant not rerun: the source changed since the run, or the mutant is gone. Run the file again to refresh its mutants."

    sealed interface Verdict {
        /** The mutant's status in the rerun, when it produced one. */
        val status: MutantStatus?
    }

    /** The rerun answered: [Survived] or [Detected]. */
    sealed interface Settled : Verdict {
        override val status: MutantStatus
    }

    /** The mutant survived the rerun's tests. */
    data object Survived : Settled {
        override val status = MutantStatus.Survived
    }

    /** A stable test killed the mutant, or it timed out (a timeout is detected too). */
    data class Detected(override val status: MutantStatus) : Settled

    /**
     * The rerun could not decide, so the first run's result stands; [why] says why. [ran] is false when nothing was run
     * (the mutant is not in the report, no test is recorded, cancelled before it started, an error).
     */
    data class Inconclusive(val why: String, override val status: MutantStatus? = null, val noResult: Boolean = false, val ran: Boolean = true) : Verdict {
        /** The balloon text. */
        val message: String get() = if (noResult) NO_RERUN_RESULT else "Re-run inconclusive: $why. The mutant stays in the list."
    }

    /**
     * Reads a rerun. [outcome] is how the run ended, [partial] says its reconciled run was partial, [tested] the mutant's
     * last result (null when none came back). [flaky] are the source run's flaky test names and [names] maps a test id to
     * the names it may carry ([testNames]).
     */
    fun judge(outcome: RunOutcome, partial: Boolean, tested: MutantResult?, flaky: Set<String>, names: Map<String, List<String>>): Verdict {
        if (outcome !is RunOutcome.Finished) return Inconclusive(unfinished(outcome))
        if (partial) return Inconclusive("the re-run was partial")
        tested ?: return Inconclusive("the re-run produced no result for it", noResult = true)
        return when (val status = tested.status) {
            MutantStatus.Survived -> Survived
            MutantStatus.Timeout -> Detected(status)
            MutantStatus.Killed -> {
                val killers = tested.raw["killedBy"]?.map { it.asText() }.orEmpty()
                val stable = killers.filterNot { it in flaky || names[it].orEmpty().any { name -> name in flaky } }
                if (killers.isNotEmpty() && stable.isEmpty()) Inconclusive("it was killed only by flaky tests (${killers.joinToString()})", status) else Detected(status)
            }
            MutantStatus.NoCoverage -> Inconclusive("no selected test reached it", status)
            else -> Inconclusive("the re-run ended $status", status)
        }
    }

    /**
     * Judges a finished rerun of mutant [id] the one way both front-ends do. The mutant and `partial` come from [reconciled]
     * (the re-run's final report read against its events) when there is one, else from the last `mutantTested` event.
     * Killing test ids resolve through the re-run's own `testFiles` first, then [storedTestFiles] (the source run's), so a
     * run that numbers its tests per run is never read through another run's ids.
     */
    fun judgeRun(id: String, result: RunResult, reconciled: ReconciledRun?, flaky: Set<String>, storedTestFiles: JsonNode?): Verdict {
        val tested = if (reconciled != null) reconciled.mutants.firstOrNull { it.mutant.mutant.id == id }?.mutant?.mutant
        else result.events.filterIsInstance<AdapterEvent.MutantTested>().lastOrNull { it.mutant.mutant.id == id }?.mutant?.mutant
        return judge(result.outcome, reconciled?.partial == true, tested, flaky, testNames(storedTestFiles) + testNames(reconciled?.testFiles))
    }

    /** Test id to the names a flaky test may carry in [testFiles]: its bare name and the `file: name` form. */
    fun testNames(testFiles: JsonNode?): Map<String, List<String>> =
        testFiles?.properties().orEmpty().flatMap { (file, node) ->
            node.path("tests").map { it.path("id").asText() to listOf(it.path("name").asText(), "$file: ${it.path("name").asText()}") }
        }.toMap()

    /**
     * Reruns [mutant] of the stored [report] alone, against the tests that covered it (or [entry]'s tests for its file) and
     * judges the result. [flaky] is the source run's stored `flakyTests`; [baselineKillers] the test files the baseline's
     * `killedBy` named, so [warn] can say which of them the rerun did not run. Nothing runs, and the verdict is
     * inconclusive, when the mutant is not in the report, no test is recorded for it, or [cancel] is set.
     */
    fun run(
        commands: CommandRunner, workspace: Workspace, context: RunContext, observer: RunObserver, cancel: CancelToken,
        report: MutationReport, mutant: FileMutant?, entry: HistoryEntry, flaky: Set<String>, baselineKillers: () -> List<String>?, warn: (String) -> Unit,
    ): Verdict {
        if (cancel.cancelled) return Inconclusive("the run was interrupted", ran = false)
        mutant ?: return Inconclusive("it is not in the stored report", ran = false)
        val id = mutant.mutant.id
        val source = report.files.getValue(mutant.file).source
        val file = ReportKeys.toWorkspace(mutant.file, workspace.adapter?.reportRoot)
        val covering = mutant.mutant.raw["coveredBy"]?.map { it.asText() }.orEmpty().toSet()
        val tests = RerunTests.forMutant(file, RerunTests.coveringFiles(covering, report.testFiles), entry.tests)
        if (tests.isEmpty()) return Inconclusive("no test is recorded for it", ran = false)
        baselineKillers()?.let { killers -> RerunTests.missingKillers(killers, tests).forEach { warn("baseline killer $it was not run") } }
        val original = source.substring(DocumentRanges.range(source, mutant.mutant.location))
        val events = Files.createTempFile("mutation-events", ".jsonl")
        val reportFile = Files.createTempFile("mutation-report", ".json").also(Files::delete)
        try {
            val rerunContext = context.copy(
                variables = context.variables - "sample" + mapOf(
                    "target" to file, "tests" to tests.joinToString(";"), "mutants" to id,
                    "eventsFile" to events.toString(), "reportPath" to reportFile.toString(),
                ),
                targetFiles = listOf(context.workspaceRoot.resolve(file)),
                rerun = RerunTarget(id, original, flaky.toList()),
            )
            val result = commands.run(workspace, rerunContext, observer, cancel)
            val reconciled = (result.outcome as? RunOutcome.Finished)?.let { finished ->
                runCatching { Reconciler.reconcile(result.events, MutationReport.read(Files.readString(context.workspaceRoot.resolve(finished.report))), false) }.getOrNull()
            }
            return judgeRun(id, result, reconciled, flaky, report.testFiles)
        } finally {
            Files.deleteIfExists(events)
            Files.deleteIfExists(reportFile)
        }
    }

    fun unfinished(outcome: RunOutcome): String = when (outcome) {
        is RunOutcome.Partial -> when (outcome.reason) {
            PartialReason.TIMED_OUT -> "the re-run timed out"
            PartialReason.CANCELLED -> "the re-run was interrupted"
            PartialReason.CRASHED -> "the re-run crashed (exit ${outcome.exitCode})"
            PartialReason.ADAPTER_REPORTED -> "the adapter reported a partial re-run" + outcome.detail?.let { ": $it" }.orEmpty()
        }
        is RunOutcome.PrepareFailed -> "prepare failed with exit ${outcome.exitCode}"
        is RunOutcome.ConfigProblem -> outcome.message
        else -> "the workspace is busy"
    }
}
