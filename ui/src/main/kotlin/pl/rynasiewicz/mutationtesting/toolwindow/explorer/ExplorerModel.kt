package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.controller.Freshness
import pl.rynasiewicz.mutationtesting.controller.freshness
import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.report.Metrics
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.ScoreLevel
import pl.rynasiewicz.mutationtesting.report.level
import java.util.Locale

/** A workspace's stored runs, newest first, as the Explorer reads them. */
interface RunHistory {
    val entries: List<HistoryEntry>
    fun report(entry: HistoryEntry): MutationReport
}

fun HistoryStore.asRunHistory(): RunHistory = object : RunHistory {
    override val entries get() = load().entries
    override fun report(entry: HistoryEntry) = this@asRunHistory.report(entry)
}

/**
 * The run a path's results come from, shared by the Explorer, the Project view and the editor
 * highlights so they never disagree: the newest run that covers the path, either its own or one on
 * an enclosing folder whose report holds a file at or below the path. An older own run never hides a
 * newer folder run, which describes the code as it is now. [entries] is newest first.
 */
object RunResolver {
    fun resolve(history: RunHistory, entries: List<HistoryEntry>, path: String, reportRoot: String?): HistoryEntry? =
        entries.firstOrNull { it.target == path || (ReportKeys.encloses(it.target.orEmpty(), path) && holds(history.report(it), path, reportRoot)) }

    private fun holds(report: MutationReport, path: String, reportRoot: String?) =
        report.files.keys.any { ReportKeys.encloses(path, ReportKeys.toWorkspace(it, reportRoot)) }
}

/** What the Explorer needs of one workspace; [running] keeps its targets FRESH while a run edits them. */
data class WorkspaceView(
    val name: String,
    val discovery: Discovery,
    val history: RunHistory,
    val fingerprint: Map<String, String>,
    val running: Boolean,
    val thresholds: Thresholds,
    val reportRoot: String?,
    /** Current content hashes of the given workspace paths, for staleness when there are no `watch` globs. */
    val sourceHashes: (Set<String>) -> Map<String, String> = { emptyMap() },
)

/** A score as shown: [level] picks the colour and is null when there is no score. */
data class ScoreLabel(val text: String, val level: ScoreLevel?)

data class ExplorerTarget(val path: String, val freshness: Freshness, val score: ScoreLabel, val tests: List<RelatedTest>, val testsNote: String?)

/** [problems] say why the workspace's targets came from the built-in rules instead of `listTargets`. */
data class ExplorerRoot(val workspace: String, val targets: List<ExplorerTarget>, val problems: List<String> = emptyList())

/**
 * The Explorer's tree: one root per workspace, its discovered targets sorted. A target with no run of
 * its own shows its slice of the newest run on an enclosing folder, judged fresh or stale against that run.
 */
object ExplorerModel {
    const val NO_SCORE = "–"
    const val FALLBACK_NOTE = "no related tests, falls back to full set"

    fun roots(workspaces: List<WorkspaceView>): List<ExplorerRoot> = workspaces.map { view ->
        val entries = view.history.entries.filter { !it.subset }
        ExplorerRoot(view.name, view.discovery.targets.sortedBy { it.path }.map { target(view, entries, it.path, it.tests) }, view.discovery.problems)
    }

    private fun target(view: WorkspaceView, entries: List<HistoryEntry>, path: String, tests: List<RelatedTest>): ExplorerTarget {
        val scored = RunResolver.resolve(view.history, entries, path, view.reportRoot)
        val full = RunResolver.resolve(view.history, entries.filter { !it.sampled }, path, view.reportRoot)
        val score = scored?.let { entry ->
            val statuses = view.history.report(entry).mutants.filter { ReportKeys.encloses(path, ReportKeys.toWorkspace(it.file, view.reportRoot)) }.map { it.mutant.status }
            label(Metrics.of(statuses), entry, view.thresholds)
        } ?: ScoreLabel(NO_SCORE, null)
        val note = if (view.discovery.select(path).restricted) null else FALLBACK_NOTE
        return ExplorerTarget(path, freshness(full, view.fingerprint, view.running, view.sourceHashes), score, tests, note)
    }

    fun label(metrics: Metrics, entry: HistoryEntry, thresholds: Thresholds): ScoreLabel {
        val score = metrics.mutationScore ?: return ScoreLabel(NO_SCORE, null)
        val covered = if (metrics.showsCoveredCodeScore) ", covered " + percent(metrics.coveredCodeScore!!) else ""
        val sampled = if (entry.sampled) " (sampled, ${entry.sampleSize ?: "?"} mutants)" else ""
        return ScoreLabel(percent(score) + covered + sampled, thresholds.level(score))
    }

    private fun percent(value: Double) = "%.2f%%".format(Locale.ROOT, value)
}
