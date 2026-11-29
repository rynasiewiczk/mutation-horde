package pl.rynasiewicz.mutationtesting.console

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.Reconciler
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import java.nio.file.Files
import java.nio.file.Path

sealed interface OpenedReport {
    /** [events] build the tree exactly as a run without live events would, then label the root as from file. */
    data class Opened(val run: ReconciledRun, val events: List<SmEvent>, val paths: ReportPaths) : OpenedReport

    data class Rejected(val reason: String) : OpenedReport
}

/**
 * "Open report...": a report file shown as a run of a chosen workspace. Its keys resolve against that
 * workspace, never the report's directory, and nothing is stored or learned. The report is labelled
 * sampled only when a history entry stored beside it says so, since the report schema has no such field.
 */
object OpenReport {
    const val FROM_FILE = "from file"
    const val FROM_FILE_SAMPLED = "from file, sampled"
    private const val SEPARATOR = '/'
    private const val BACKSLASH = '\\'
    private const val COLON = ':'
    private const val CURRENT = "."
    private const val PARENT = ".."

    fun paths(workspaceRoot: Path, workspace: Workspace) = ReportPaths(workspaceRoot, workspace.adapter?.reportRoot)

    fun open(file: Path, workspace: Workspace, workspaceRoot: Path): OpenedReport {
        val report = runCatching { MutationReport.read(Files.readString(file)) }
            .getOrElse { return OpenedReport.Rejected("Not a valid mutation report: ${it.message}") }
        if (report.mutants.any { it.mutant.status == MutantStatus.Pending }) {
            return OpenedReport.Rejected("The report has Pending mutants, so it is not a final report")
        }
        val paths = paths(workspaceRoot, workspace)
        report.files.keys.firstOrNull { !inside(it, paths) }?.let { return OpenedReport.Rejected("Report file '$it' is not a path inside the workspace") }
        // On a case-insensitive file system two such keys name one file, so their mutants would merge.
        report.files.keys.groupBy { it.lowercase() }.values.firstOrNull { it.size > 1 }
            ?.let { return OpenedReport.Rejected("Report files ${it.joinToString { k -> "'$k'" }} differ only in case") }
        val entry = entry(file)
        val sampled = entry?.sampled == true
        val run = Reconciler.reconcile(emptyList(), report, sampled)
        val events = mutableListOf<SmEvent>()
        val converter = SmEventConverter(workspace) { events += it }
        converter.start()
        converter.finish(RunEnd.Reconciled(run, invalid = false, sampleSize = entry?.sampleSize))
        events += SmEvent.RootLabel(if (sampled) FROM_FILE_SAMPLED else FROM_FILE)
        return OpenedReport.Opened(run, events, paths)
    }

    /**
     * A workspace-relative `/` key: not absolute, no colon (drive or URI scheme), no backslash, and
     * every segment a name (not empty, `.` or `..`), resolving inside the workspace.
     */
    private fun inside(key: String, paths: ReportPaths): Boolean {
        if (key.startsWith(SEPARATOR) || COLON in key || BACKSLASH in key) return false
        if (key.split(SEPARATOR).any { it.isEmpty() || it == CURRENT || it == PARENT }) return false
        return runCatching { paths.resolve(key) }.isSuccess
    }

    private fun entry(file: Path): HistoryEntry? {
        val sibling = Path.of(file.toString() + HistoryStore.ENTRY_SUFFIX)
        if (!Files.isRegularFile(sibling)) return null
        return runCatching { ConfigJson.mapper.readValue(sibling.toFile(), HistoryEntry::class.java) }.getOrNull()
    }
}
