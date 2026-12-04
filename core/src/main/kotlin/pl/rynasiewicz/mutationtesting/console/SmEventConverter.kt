package pl.rynasiewicz.mutationtesting.console

import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.Display
import pl.rynasiewicz.mutationtesting.config.Grouping
import pl.rynasiewicz.mutationtesting.config.ReportStatus
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.FlakyNames
import pl.rynasiewicz.mutationtesting.controller.MutantResult
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.controller.PartialReason
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import pl.rynasiewicz.mutationtesting.controller.RunObserver
import pl.rynasiewicz.mutationtesting.report.MutantState
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.StatusMapping

/**
 * What the test console is told, in the test runner's own terms but without its classes, so the
 * mapping runs in a plain JVM. The IDE side turns each one into a service message.
 */
sealed interface SmEvent {
    data class TestCount(val count: Int) : SmEvent
    data class SuiteStarted(val nodeId: String, val parentId: String, val name: String, val location: String) : SmEvent
    data class SuiteFinished(val nodeId: String, val name: String) : SmEvent
    data class TestStarted(val nodeId: String, val parentId: String, val name: String, val location: String, val metainfo: String) : SmEvent

    /** A leaf's result: [output] is the leaf's own pane, [message] the failure or ignore reason. */
    data class TestFinished(val nodeId: String, val name: String, val display: Display, val message: String, val output: String) : SmEvent

    /** A line for the run's output pane. */
    data class Output(val text: String) : SmEvent

    /** More output for a leaf that already has its result. */
    data class TestOutput(val nodeId: String, val text: String) : SmEvent

    /** A label on the run's root: partial, invalid, sampled. */
    data class RootLabel(val text: String) : SmEvent
}

/** Root label of a diff run with no changed lines to mutate. */
const val NOTHING_TO_MUTATE = "nothing to mutate"

/** Root label of a diff run whose changed tests could not be tied to a source, so it has no score. */
const val TESTS_CHANGED_NO_SCORE = "tests changed, no score"

/** The console line for a run that stopped short, by cause; null when [outcome] is not a partial one. */
fun partialLine(outcome: RunOutcome): String? = (outcome as? RunOutcome.Partial)?.let {
    when (it.reason) {
        PartialReason.CANCELLED -> "Run cancelled: no score"
        PartialReason.TIMED_OUT -> "Run timed out: no score"
        PartialReason.CRASHED -> "The adapter ended without finishing the run" + it.exitCode?.let { code -> " (exit $code)" }.orEmpty() + ": no score"
        PartialReason.ADAPTER_REPORTED -> "Partial run: no score" + it.detail?.takeIf { d -> d.isNotBlank() }?.let { d -> ". The adapter said: $d" }.orEmpty()
    }
}

/** How a run ended, as far as the tree cares. */
sealed interface RunEnd {
    /**
     * The controller reconciled the run; a run without a report comes back with `partial` set. [partialLine] says why
     * a partial run stopped (see [partialLine]); null gives the plain "Partial run: no score".
     */
    data class Reconciled(val run: ReconciledRun, val invalid: Boolean, val sampleSize: Int?, val partialLine: String? = null) : RunEnd

    /** The run stopped before it finished and left no reconciled result; [line] is why, ending "no score". */
    data class Stopped(val line: String) : RunEnd

    /** The adapter's report failed validation; [error] is the schema error. */
    data class Rejected(val error: String) : RunEnd

    /** No result at all (cancelled before a plan, crashed); the event tree is all there is. */
    data object Incomplete : RunEnd

    /**
     * A diff run that mutated nothing; [reason] is the sentence shown, and it is no failure, so no extra "No score" line
     * follows (a reason that gives no score says so in its own sentence). [label] names the root.
     */
    data class Skipped(val reason: String, val label: String = NOTHING_TO_MUTATE) : RunEnd

    /** The run never reached the adapter's `run` (busy, config problem, `prepare` failed); the reason is already in the pane. */
    data object NotStarted : RunEnd
}

/**
 * Maps a run's adapter events to test-console events: run -> root, source file -> suite,
 * mutant -> test, status -> passed / failed / ignored through the workspace's `statusMap`. When the
 * run ends the final report patches the event-built tree in place, since the test runner can neither
 * remove nor re-status a node: report-only and unfinished mutants get the report's result, lost ones
 * are marked in their output, and a disagreement adds a "(final report)" sibling and marks the live
 * leaf superseded. Not thread-safe: one reader feeds it.
 */
class SmEventConverter(workspace: Workspace, private val audit: Boolean = false, private val sink: (SmEvent) -> Unit) : RunObserver {
    constructor(workspace: Workspace, sink: (SmEvent) -> Unit) : this(workspace, false, sink)

    private val mapping = StatusMapping(workspace.results?.statusMap)
    private val thresholds = workspace.results?.thresholds ?: BuiltInDefaults.workspace.results!!.thresholds!!
    private val grouping = workspace.tree?.grouping ?: BuiltInDefaults.workspace.tree?.grouping ?: Grouping.FILE
    private val suites = linkedSetOf<String>()
    private val planned = mutableMapOf<String, FileMutant>()
    /** Flaky tests already shown, so one that arrives as an event and a legacy warning prints once. */
    private val flakyShown = mutableSetOf<String>()
    private val started = mutableSetOf<String>()
    private val results = mutableMapOf<String, MutantStatus>()
    private val verdicts = mutableMapOf<String, AuditVerdict?>()
    private var unknownVerdictWarned = false
    private var testCount = 0

    fun start() = sink(SmEvent.Output(legend()))

    /** Opens the output pane, so "passed" is not read as "the mutant passed": it says what each tree state holds. */
    fun legend(): String {
        val by = ReportStatus.entries.groupBy(mapping::display)
        fun list(d: Display) = by[d].orEmpty().joinToString(", ").ifEmpty { "nothing" }
        val caught = by[Display.PASSED].orEmpty().all { it == ReportStatus.Killed || it == ReportStatus.Timeout }
        return "Mutation run: passed = ${list(Display.PASSED)}${if (caught) " (the tests caught the mutant)" else ""}; " +
            "failed = ${list(Display.FAILED)}; ignored = ${list(Display.IGNORED)}."
    }

    override fun event(event: AdapterEvent) = when (event) {
        is AdapterEvent.PlanReady -> {
            testCount = event.mutants.size
            sink(SmEvent.TestCount(testCount))
            event.mutants.forEach { planned[it.mutant.id] = it }
            event.mutants.forEach(::leafStarted)
        }
        is AdapterEvent.MutantStarted -> planned[event.id]?.let(::leafStarted) ?: Unit
        is AdapterEvent.MutantTested -> {
            leafStarted(event.mutant)
            sink(finished(event.mutant, lost = false))
            results[event.mutant.mutant.id] = event.mutant.mutant.status
            verdicts[event.mutant.mutant.id] = event.mutant.mutant.auditVerdict(audit)
        }
        is AdapterEvent.Warning -> {
            val flaky = FlakyNames.legacyName(event.message)
            if (flaky == null || flakyShown.add(flaky)) sink(SmEvent.Output("Warning: " + listOfNotNull(event.source, event.message).joinToString(": ")))
            else Unit
        }
        is AdapterEvent.FlakyTests -> {
            val fresh = FlakyNames.clean(event.names).filter(flakyShown::add)
            if (fresh.isNotEmpty()) sink(SmEvent.Output("Flaky tests: " + fresh.joinToString(", ")))
            else Unit
        }
        is AdapterEvent.RunFinished -> Unit
    }

    override fun output(line: String) = sink(SmEvent.Output(line))

    override fun warning(message: String) = sink(SmEvent.Output("Warning: $message"))

    override fun commandLine(line: String) = sink(SmEvent.Output(line))

    fun finish(end: RunEnd) {
        when (end) {
            is RunEnd.Incomplete -> partial()
            is RunEnd.Stopped -> partial(end.line)
            is RunEnd.NotStarted -> sink(SmEvent.Output("No score"))
            is RunEnd.Skipped -> {
                sink(SmEvent.RootLabel(end.label))
                sink(SmEvent.Output(end.reason))
            }
            is RunEnd.Rejected -> {
                sink(SmEvent.RootLabel("report rejected"))
                sink(SmEvent.Output("The final report was rejected: ${end.error}"))
                sink(SmEvent.Output("No score"))
            }
            is RunEnd.Reconciled -> when {
                end.run.partial -> partial(end.partialLine)
                else -> {
                    patch(end.run)
                    if (end.invalid) {
                        sink(SmEvent.RootLabel("invalid"))
                        sink(SmEvent.Output("Invalid run: a target file was saved during the run; no score"))
                    } else {
                        if (end.run.sampled) sink(SmEvent.RootLabel("sampled"))
                        end.run.summary(thresholds, end.sampleSize).forEach { sink(SmEvent.Output(it)) }
                    }
                }
            }
        }
        closeSuites()
    }

    private fun partial(line: String? = null) {
        sink(SmEvent.RootLabel("partial"))
        sink(SmEvent.Output(line ?: "Partial run: no score"))
    }

    private fun patch(run: ReconciledRun) {
        var superseded = 0
        for (m in run.mutants) {
            val id = m.mutant.mutant.id
            val live = results[id]
            val verdict = m.mutant.mutant.auditVerdict(audit)
            if (live != null && live == m.mutant.mutant.status && verdict != verdicts[id]) {
                warnUnknownVerdict(m.mutant.mutant)
                sink(SmEvent.TestOutput(leafId(m.mutant), "Audit verdict (final report): ${verdict ?: "none"}\n"))
            }
            when {
                m.state == MutantState.LOST && live != null -> sink(SmEvent.TestOutput(leafId(m.mutant), "$LOST_NOTE\n"))
                live == null -> {
                    leafStarted(m.mutant)
                    sink(finished(m.mutant, lost = m.state == MutantState.LOST))
                }
                live != m.mutant.mutant.status -> {
                    val nodeId = leafId(m.mutant) + REPORT_SUFFIX
                    val name = name(m.mutant) + " (final report)"
                    val start = m.mutant.mutant.location.start
                    sink(SmEvent.TestStarted(nodeId, suiteFor(m.mutant.file), name, MutantUrl(m.mutant.file, start.line, start.column).toString(), id))
                    sink(finished(m.mutant, lost = false).copy(nodeId = nodeId, name = name))
                    sink(SmEvent.TestOutput(leafId(m.mutant), "Superseded by the final report: ${m.mutant.mutant.status}\n"))
                    superseded++
                }
            }
        }
        // Report-only, event-only and "(final report)" leaves, so progress never passes 100%.
        (started.size + superseded).let { if (it != testCount) sink(SmEvent.TestCount(it)) }
        if (superseded > 0) {
            sink(SmEvent.Output("The final report superseded $superseded live result(s); the tree's counts include both, the score only the report"))
        }
    }

    private fun closeSuites() {
        suites.reversed().forEach { sink(SmEvent.SuiteFinished(it, it.substringAfter(':'))) }
        suites.clear()
    }

    private fun leafStarted(m: FileMutant) {
        if (!started.add(m.mutant.id)) return
        val parent = suiteFor(m.file)
        val start = m.mutant.location.start
        sink(SmEvent.TestStarted(leafId(m), parent, name(m), MutantUrl(m.file, start.line, start.column).toString(), m.mutant.id))
    }

    /** Opens the suites a file sits in, outermost first, and returns the innermost one's id. */
    private fun suiteFor(file: String): String {
        var parent = ROOT
        if (grouping == Grouping.DIRECTORY) {
            val dir = file.substringBeforeLast('/', "")
            if (dir.isNotEmpty()) parent = suite("d:$dir", parent, dir, MutantUrl(dir).toString())
        }
        return suite("f:$file", parent, file.substringAfterLast('/').takeIf { grouping == Grouping.DIRECTORY } ?: file, MutantUrl(file).toString())
    }

    private fun suite(id: String, parent: String, name: String, location: String): String {
        if (suites.add(id)) sink(SmEvent.SuiteStarted(id, parent, name, location))
        return id
    }

    /** One warning per run for an `auditVerdict` value this controller does not know (read as inconclusive). */
    private fun warnUnknownVerdict(r: MutantResult) {
        if (!audit || !r.unknownAuditVerdict || unknownVerdictWarned) return
        unknownVerdictWarned = true
        warning("an adapter sent an auditVerdict this controller does not know; such mutants are shown as inconclusive")
    }

    private fun finished(m: FileMutant, lost: Boolean): SmEvent.TestFinished {
        val r = m.mutant
        val status = r.status
        val display = if (status == MutantStatus.Pending) Display.IGNORED else mapping.display(ReportStatus.valueOf(status.name))
        val reason = r.raw["statusReason"]?.asText()
        val loc = r.location
        warnUnknownVerdict(r)
        val ignore = if (status == MutantStatus.Ignored && reason != null) IgnoreReason.parse(reason) else null
        val output = buildString {
            appendLine("Status: $status" + if (lost) " ($LOST_NOTE)" else "")
            if (ignore != null) {
                appendLine("Ignore reason: ${ignore.reason}")
                ignore.source?.let { appendLine("Ignored by: $it") }
            } else if (reason != null) appendLine("Reason: $reason")
            r.auditVerdict(audit)?.let { appendLine("Audit verdict: $it") }
            appendLine("Mutator: ${r.mutatorName}")
            appendLine("Replacement: ${r.replacement.orEmpty()}")
            appendLine("Location: ${m.file}:${loc.start.line}:${loc.start.column}-${loc.end.line}:${loc.end.column}")
        }
        val message = when {
            lost -> "$status (lost)"
            ignore != null -> "Ignored: ${ignore.reason}" + (ignore.source?.let { " [$it]" } ?: "")
            else -> "$status → ${r.replacement.orEmpty()}"
        }
        return SmEvent.TestFinished(leafId(m), name(m), display, message, output)
    }

    private fun leafId(m: FileMutant) = "m:${m.mutant.id}"

    private fun name(m: FileMutant): String {
        val start = m.mutant.location.start
        return "${m.mutant.mutatorName} @${start.line}:${start.column} -> ${m.mutant.replacement.orEmpty()}"
    }

    companion object {
        const val ROOT = "0"
        private const val REPORT_SUFFIX = ":report"
        private const val LOST_NOTE = "lost: in the events, missing from the final report"
    }
}
