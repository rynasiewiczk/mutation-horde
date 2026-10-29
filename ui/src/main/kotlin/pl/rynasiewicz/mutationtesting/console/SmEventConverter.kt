package pl.rynasiewicz.mutationtesting.console

import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.Display
import pl.rynasiewicz.mutationtesting.config.Grouping
import pl.rynasiewicz.mutationtesting.config.ReportStatus
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.EventListener
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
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

    /** The tree built from events is dropped; the nodes that follow replace it. */
    data object Reset : SmEvent

    /** A label on the run's root: partial, invalid, sampled. */
    data class RootLabel(val text: String) : SmEvent
}

/** How a run ended, as far as the tree cares. */
sealed interface RunEnd {
    /** The controller reconciled the run; a run without a report comes back with `partial` set. */
    data class Reconciled(val run: ReconciledRun, val invalid: Boolean, val sampleSize: Int?) : RunEnd

    /** The adapter's report failed validation; [error] is the schema error. */
    data class Rejected(val error: String) : RunEnd

    /** No result at all (cancelled before a plan, crashed); the event tree is all there is. */
    data object Incomplete : RunEnd
}

/**
 * Maps a run's adapter events to test-console events: run -> root, source file -> suite,
 * mutant -> test, status -> passed / failed / ignored through the workspace's `statusMap`. The
 * final report replaces the event-built tree when the run ends. Not thread-safe: one reader feeds it.
 */
class SmEventConverter(workspace: Workspace, private val sink: (SmEvent) -> Unit) : EventListener {
    private val mapping = StatusMapping(workspace.results?.statusMap)
    private val thresholds = workspace.results?.thresholds ?: BuiltInDefaults.workspace.results!!.thresholds!!
    private val grouping = workspace.tree?.grouping ?: BuiltInDefaults.workspace.tree?.grouping ?: Grouping.FILE
    private val suites = linkedSetOf<String>()
    private val planned = mutableMapOf<String, FileMutant>()
    private val started = mutableSetOf<String>()

    fun start() = sink(SmEvent.Output(legend()))

    /** Opens the output pane, so "passed" is not read as "the mutant passed": it says what each tree state holds. */
    fun legend(): String {
        val by = ReportStatus.entries.groupBy(mapping::display)
        fun list(d: Display) = by[d].orEmpty().joinToString(", ").ifEmpty { "nothing" }
        return "Mutation run: passed = ${list(Display.PASSED)} (the tests caught the mutant); " +
            "failed = ${list(Display.FAILED)}; ignored = ${list(Display.IGNORED)}."
    }

    override fun event(event: AdapterEvent) = when (event) {
        is AdapterEvent.PlanReady -> {
            sink(SmEvent.TestCount(event.mutants.size))
            event.mutants.forEach { planned[it.mutant.id] = it }
            event.mutants.forEach(::leafStarted)
        }
        is AdapterEvent.MutantStarted -> planned[event.id]?.let(::leafStarted) ?: Unit
        is AdapterEvent.MutantTested -> {
            leafStarted(event.mutant)
            sink(finished(event.mutant, lost = false))
        }
        is AdapterEvent.RunFinished -> Unit
    }

    override fun output(line: String) = sink(SmEvent.Output(line))

    override fun warning(message: String) = sink(SmEvent.Output("Warning: $message"))

    fun finish(end: RunEnd) {
        when (end) {
            is RunEnd.Incomplete -> partial()
            is RunEnd.Rejected -> {
                sink(SmEvent.Output("The final report was rejected: ${end.error}"))
                sink(SmEvent.Output("No score"))
            }
            is RunEnd.Reconciled -> when {
                end.run.partial -> partial()
                else -> {
                    rebuild(end.run)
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

    private fun partial() {
        sink(SmEvent.RootLabel("partial"))
        sink(SmEvent.Output("Partial run: no score"))
    }

    private fun rebuild(run: ReconciledRun) {
        closeSuites()
        started.clear()
        sink(SmEvent.Reset)
        sink(SmEvent.TestCount(run.mutants.size))
        for (m in run.mutants) {
            leafStarted(m.mutant)
            sink(finished(m.mutant, lost = m.state == MutantState.LOST))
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
        sink(SmEvent.TestStarted(leafId(m), parent, name(m), "$SCHEME${m.file}:${start.line}:${start.column}", m.mutant.id))
    }

    /** Opens the suites a file sits in, outermost first, and returns the innermost one's id. */
    private fun suiteFor(file: String): String {
        var parent = ROOT
        if (grouping == Grouping.DIRECTORY) {
            val dir = file.substringBeforeLast('/', "")
            if (dir.isNotEmpty()) parent = suite("d:$dir", parent, dir, "$SCHEME$dir")
        }
        return suite("f:$file", parent, file.substringAfterLast('/').takeIf { grouping == Grouping.DIRECTORY } ?: file, "$SCHEME$file")
    }

    private fun suite(id: String, parent: String, name: String, location: String): String {
        if (suites.add(id)) sink(SmEvent.SuiteStarted(id, parent, name, location))
        return id
    }

    private fun finished(m: FileMutant, lost: Boolean): SmEvent.TestFinished {
        val r = m.mutant
        val status = r.status
        val display = if (status == MutantStatus.Pending) Display.IGNORED else mapping.display(ReportStatus.valueOf(status.name))
        val reason = r.raw["statusReason"]?.asText()
        val loc = r.location
        val output = buildString {
            appendLine("Status: $status" + if (lost) " (lost: in the events, missing from the final report)" else "")
            if (reason != null) appendLine("Reason: $reason")
            appendLine("Mutator: ${r.mutatorName}")
            appendLine("Replacement: ${r.replacement.orEmpty()}")
            appendLine("Location: ${m.file}:${loc.start.line}:${loc.start.column}-${loc.end.line}:${loc.end.column}")
        }
        val message = if (lost) "$status (lost)" else "$status: ${r.replacement.orEmpty()}"
        return SmEvent.TestFinished(leafId(m), name(m), display, message, output)
    }

    private fun leafId(m: FileMutant) = "m:${m.mutant.id}"

    private fun name(m: FileMutant): String {
        val start = m.mutant.location.start
        return "${m.mutant.mutatorName} @${start.line}:${start.column} -> ${m.mutant.replacement.orEmpty()}"
    }

    companion object {
        const val ROOT = "0"
        const val SCHEME = "mutant://"
    }
}
