package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.controller.Freshness
import pl.rynasiewicz.mutationtesting.controller.freshness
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

/** What the Explorer needs of one workspace; [running] keeps its targets FRESH while a run edits them. */
data class WorkspaceView(
    val name: String,
    val discovery: Discovery,
    val history: RunHistory,
    val fingerprint: Map<String, String>,
    val running: Boolean,
    val thresholds: Thresholds,
    val reportRoot: String?,
)

/** A score as shown: [level] picks the colour and is null when there is no score. */
data class ScoreLabel(val text: String, val level: ScoreLevel?)

data class ExplorerTarget(val path: String, val freshness: Freshness, val score: ScoreLabel, val tests: List<RelatedTest>, val testsNote: String?)

data class ExplorerRoot(val workspace: String, val targets: List<ExplorerTarget>)

/**
 * The Explorer's tree: one root per workspace, its discovered targets sorted. A target with no run of
 * its own shows its slice of the newest run on an enclosing folder, judged fresh or stale against that run.
 */
object ExplorerModel {
    const val NO_SCORE = "–"
    const val FALLBACK_NOTE = "no related tests, falls back to full set"
    private const val SEPARATOR = "/"

    fun roots(workspaces: List<WorkspaceView>): List<ExplorerRoot> = workspaces.map { view ->
        val entries = view.history.entries.filter { !it.subset }
        ExplorerRoot(view.name, view.discovery.targets.sortedBy { it.path }.map { target(view, entries, it.path, it.tests) })
    }

    private fun target(view: WorkspaceView, entries: List<HistoryEntry>, path: String, tests: List<RelatedTest>): ExplorerTarget {
        val scored = run(entries, path)
        val full = run(entries.filter { !it.sampled }, path)
        val score = scored?.let { entry ->
            val statuses = view.history.report(entry).mutants.filter { encloses(path, workspacePath(it.file, view.reportRoot)) }.map { it.mutant.status }
            label(Metrics.of(statuses), entry, view.thresholds)
        } ?: ScoreLabel(NO_SCORE, null)
        val note = if (view.discovery.select(path).restricted) null else FALLBACK_NOTE
        return ExplorerTarget(path, freshness(full, view.fingerprint, view.running), score, tests, note)
    }

    /** The target's own newest run, else the newest run on a folder enclosing it. */
    private fun run(entries: List<HistoryEntry>, path: String): HistoryEntry? =
        entries.firstOrNull { it.target == path } ?: entries.firstOrNull { encloses(it.target.orEmpty(), path) }

    private fun encloses(target: String, path: String) = target.isEmpty() || path == target || path.startsWith(target + SEPARATOR)

    private fun workspacePath(key: String, reportRoot: String?) =
        (reportRoot.orEmpty().split(SEPARATOR) + key.split(SEPARATOR)).filter { it.isNotEmpty() }.joinToString(SEPARATOR)

    fun label(metrics: Metrics, entry: HistoryEntry, thresholds: Thresholds): ScoreLabel {
        val score = metrics.mutationScore ?: return ScoreLabel(NO_SCORE, null)
        val covered = if (metrics.showsCoveredCodeScore) ", covered " + percent(metrics.coveredCodeScore!!) else ""
        val sampled = if (entry.sampled) " (sampled, ${entry.sampleSize ?: "?"} mutants)" else ""
        return ScoreLabel(percent(score) + covered + sampled, thresholds.level(score))
    }

    private fun percent(value: Double) = "%.2f%%".format(Locale.ROOT, value)
}
