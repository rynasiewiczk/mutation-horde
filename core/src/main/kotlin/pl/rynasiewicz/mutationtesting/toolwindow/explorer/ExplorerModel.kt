package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.SetupProblem
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.controller.CurrentInputs
import pl.rynasiewicz.mutationtesting.controller.DepsCheck
import pl.rynasiewicz.mutationtesting.controller.StaleScope
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.controller.staleness
import pl.rynasiewicz.mutationtesting.decoration.FolderScores
import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.history.Attempt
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

    /** Rows that gave no entry (unreadable, newer plugin, unmigratable); they bound the Newly survived search. */
    val skipped: List<pl.rynasiewicz.mutationtesting.history.SkippedRow> get() = emptyList()
    fun report(entry: HistoryEntry): MutationReport
}

/**
 * One snapshot of a store: [entries] is read on first use and every report is parsed at most once, however many
 * nodes ask, so everything built from it agrees. Take a new snapshot to see newer runs.
 */
class SnapshotHistory(
    load: () -> List<HistoryEntry>,
    skippedRows: () -> List<pl.rynasiewicz.mutationtesting.history.SkippedRow> = { emptyList() },
    private val read: (HistoryEntry) -> MutationReport,
) : RunHistory {
    override val entries: List<HistoryEntry> by lazy(load)
    override val skipped: List<pl.rynasiewicz.mutationtesting.history.SkippedRow> by lazy(skippedRows)
    private val reports = HashMap<String, MutationReport>()

    @Synchronized
    override fun report(entry: HistoryEntry): MutationReport = reports.getOrPut(entry.report) { read(entry) }
}

fun HistoryStore.asRunHistory(): RunHistory {
    val loaded = lazy { load() }
    return SnapshotHistory({ loaded.value.entries }, { loaded.value.skipped }, ::report)
}

/**
 * The run a path's results come from, shared by the Explorer, the Project view and the editor
 * highlights so they never disagree: the newest run that covers the path, either its own or one on
 * an enclosing folder whose report holds a file at or below the path. An older own run never hides a
 * newer folder run, which describes the code as it is now. [entries] is newest first. A run of several
 * comma-separated targets ("Run Outdated") is a run of each of them.
 */
object RunResolver {
    fun resolve(history: RunHistory, entries: List<HistoryEntry>, path: String, reportRoot: String?): HistoryEntry? =
        entries.firstOrNull { entry ->
            val targets = entry.target.orEmpty().split(TARGET_SEPARATOR)
            path in targets || (targets.any { ReportKeys.encloses(it, path) } && holds(history.report(entry), path, reportRoot))
        }

    /**
     * The run whose survivors a target shows: the newest full run, else the newest sampled run. A narrowed run
     * never qualifies: with fewer tests it reports mutants as surviving that the full suite kills.
     */
    fun resolveSurvivors(history: RunHistory, path: String, reportRoot: String?): HistoryEntry? {
        val scored = history.entries.filter { it.scored }
        return resolve(history, scored.filter { !it.partial }, path, reportRoot)
            ?: resolve(history, scored.filter { !it.narrowedRun }, path, reportRoot)
    }

    private const val TARGET_SEPARATOR = ','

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
    /** The newest unscored run per target ([AttemptStore]); shown instead of [ExplorerModel.NO_SCORE] when newer than the scored run. */
    val attempts: Map<String, Attempt> = emptyMap(),
    /** The run fingerprint keys known now; a key left out is not compared. */
    val runFingerprint: Map<String, String> = emptyMap(),
    /** The dependency manifests' current content hashes. */
    val manifests: Map<String, String> = emptyMap(),
    /** The opt-in transitive-import check per target path; null when it is off. */
    val deps: ((String) -> DepsCheck)? = null,
    /** "Tests changed" badges dismissed for the tests' current content ([TestsChangedDismissal]). */
    val dismissed: Set<String> = emptySet(),
) {
    fun current() = CurrentInputs(fingerprint, runFingerprint, manifests, discovery.allTests, sourceHashes)
}

/**
 * A score as shown: [level] picks the colour and is null when there is no score; [tooltip] gives the counts behind it.
 * [source] is the enclosing run's target when the score is a slice of a folder run, null for a node's own run.
 */
data class ScoreLabel(val text: String, val level: ScoreLevel?, val tooltip: String? = null, val source: String? = null)

/** A row of the Explorer tree: a target file or a folder of them, each runnable as `${target}`. */
sealed interface ExplorerNode {
    val path: String
    val staleness: Staleness
    val score: ScoreLabel
    val tests: List<RelatedTest>
    val testsNote: String?
    val name: String get() = path.substringAfterLast('/')
}

data class ExplorerTarget(
    override val path: String,
    override val staleness: Staleness,
    override val score: ScoreLabel,
    override val tests: List<RelatedTest>,
    override val testsNote: String?,
    /** Set while the badge is "tests changed": dismissing it records this key ([TestsChangedDismissal]). */
    val dismissKey: String? = null,
    /** Whether a tests-changed reason came only from added tests. */
    val testChange: TestChange = TestChange.CHANGED,
    /** Whether the user dismissed this file's "tests changed" badge; its [staleness] then reads FRESH. */
    val dismissed: Boolean = false,
    /** "reused - verified <date> (hop k/5)" when the shown score carries this file's results over from an earlier run. */
    val reuseNote: String? = null,
) : ExplorerNode

/** A folder of targets; its score sums the counts of the files below it in the run that covers it. */
data class ExplorerFolder(
    override val path: String,
    override val staleness: Staleness,
    override val score: ScoreLabel,
    override val tests: List<RelatedTest>,
    override val testsNote: String?,
    val children: List<ExplorerNode>,
) : ExplorerNode

/**
 * [targets] is the flat, sorted list; [nodes] nests it under folder nodes. [problems] say why the
 * workspace's targets came from the built-in rules instead of `listTargets`.
 */
data class ExplorerRoot(
    val workspace: String,
    val targets: List<ExplorerTarget>,
    val problems: List<String> = emptyList(),
    val nodes: List<ExplorerNode> = targets,
)

/**
 * The Explorer's tree: one root per workspace, its discovered targets sorted. A target with no run of
 * its own shows its slice of the newest run on an enclosing folder, judged fresh or stale against that run.
 */
object ExplorerModel {
    const val NO_SCORE = "–"
    const val NO_MUTANTS = "no mutants generated"
    const val FALLBACK_NOTE = "no related tests, cannot run"

    fun roots(workspaces: List<WorkspaceView>): List<ExplorerRoot> = workspaces.map { view ->
        val targets = view.discovery.targets.sortedBy { it.path }.map { target(view, it.path, it.tests) }
        ExplorerRoot(view.name, targets, view.discovery.problems, nest(view, "", targets))
    }

    /** The nodes directly under folder [prefix] (`""` for the workspace root): folders first, then files, each sorted. */
    private fun nest(view: WorkspaceView, prefix: String, targets: List<ExplorerTarget>): List<ExplorerNode> {
        val start = if (prefix.isEmpty()) "" else "$prefix/"
        val below = targets.filter { it.path.startsWith(start) }
        val (leaves, nested) = below.partition { '/' !in it.path.removePrefix(start) }
        val folderPaths = nested.map { start + it.path.removePrefix(start).substringBefore('/') }.distinct().sorted()
        // A folder listed as a target of its own is already the folder node, not a second, file-like row.
        val files = leaves.filter { it.path !in folderPaths }
        val folders = folderPaths.map { path ->
            val children = nest(view, path, nested)
            val all = nested.filter { it.path.startsWith("$path/") }
            val newest = view.history.entries.filter { it.scored }.firstOrNull { it.target == path || ReportKeys.encloses(it.target.orEmpty(), path) }
            val score = attempted(view, path, newest) ?: FolderScores.label(path, view.history, view.reportRoot, view.thresholds) ?: ScoreLabel(NO_SCORE, null)
            val note = if (view.discovery.select(path).tests.isNotEmpty()) null else FALLBACK_NOTE
            ExplorerFolder(path, folderStaleness(all), score, all.flatMap { it.tests }.distinctBy { it.path }.sortedBy { it.path }, note, children)
        }
        return folders + files
    }

    /**
     * The roots narrowed to targets whose path contains [query], ignoring case: a matching file keeps
     * its ancestor folders, a matching folder its whole subtree. Folder scores stay those of all their
     * files. A blank query returns [roots] unchanged; roots left with no match are dropped.
     */
    fun filter(roots: List<ExplorerRoot>, query: String): List<ExplorerRoot> {
        val q = query.trim()
        if (q.isEmpty()) return roots
        return roots.mapNotNull { r ->
            val nodes = filterNodes(r.nodes, q)
            if (nodes.isEmpty()) null else r.copy(targets = r.targets.filter { it.path.contains(q, ignoreCase = true) }, nodes = nodes)
        }
    }

    /** Shown in the banner when a workspace's targets could not be listed: says what to do, with a button that opens the wizard. */
    const val SETUP_PROBLEM_TEXT = "Targets could not be listed. The adapter may be missing or out of date: re-run the setup wizard to install it."

    /** Whether any root's targets failed to list, so the Explorer offers the wizard. */
    fun needsWizard(roots: List<ExplorerRoot>, setupProblems: Map<String, SetupProblem> = emptyMap()): Boolean =
        roots.any { r -> r.workspace !in setupProblems && r.problems.any { it.startsWith("listTargets") } }

    /** The setup problems to show, one per broken workspace, in the tree's root order. */
    fun setupBanners(roots: List<ExplorerRoot>, setupProblems: Map<String, SetupProblem>): List<Pair<String, SetupProblem>> =
        roots.mapNotNull { r -> setupProblems[r.workspace]?.let { r.workspace to it } }

    const val LOADING_TEXT = "Building target tree…"

    /** The dimmed second line under [LOADING_TEXT]: says what is happening and that waiting is normal. */
    const val LOADING_HINT = "Scanning folders and test files — the first load can take a few seconds"

    /** Shown beside a workspace that has no targets and no reported problem. */
    const val NO_TARGETS_TEXT = "no targets found"

    /** The message shown for an empty tree: [LOADING_TEXT] until the first load lands, then the no-match text for [query]; null when neither applies. */
    fun emptyText(query: String, loading: Boolean = false): String? =
        if (loading) LOADING_TEXT else query.trim().takeIf { it.isNotEmpty() }?.let { "No targets match '$it'" }

    private fun filterNodes(nodes: List<ExplorerNode>, q: String): List<ExplorerNode> = nodes.mapNotNull { node ->
        when {
            node.path.contains(q, ignoreCase = true) -> node
            node is ExplorerFolder -> filterNodes(node.children, q).takeIf { it.isNotEmpty() }?.let { node.copy(children = it) }
            else -> null
        }
    }

    /** The highest-priority stale reason below the folder with every child's paths for it; FRESH only when every child is. */
    private fun folderStaleness(targets: List<ExplorerTarget>): Staleness {
        val stale = targets.map { it.staleness }.filter { it.reason.stale }
        val top = stale.minByOrNull { it.reason.ordinal }
        return when {
            top != null -> Staleness(top.reason, stale.filter { it.reason == top.reason }.flatMap { it.changedPaths }.distinct().sorted())
            targets.isNotEmpty() && targets.all { it.staleness.reason == StaleReason.FRESH } -> Staleness.FRESH
            else -> Staleness.NO_RUN
        }
    }

    private fun target(view: WorkspaceView, path: String, tests: List<RelatedTest>): ExplorerTarget {
        val runs = TargetRuns.of(view.history, path, view.reportRoot)
        val scored = runs.shown
        val full = runs.full
        val partial = runs.partial
        fun metricsOf(entry: HistoryEntry) = Metrics.of(view.history.report(entry).mutants.filter { ReportKeys.encloses(path, ReportKeys.toWorkspace(it.file, view.reportRoot)) }.map { it.mutant.status })
        val usable = runs.usable
        val shownEntry = full ?: usable?.takeIf { !it.sampled }
        val sampledNewer = usable?.takeIf { full != null && it !== full && it.sampled }
        val score = attempted(view, path, scored) ?: shownEntry?.let { entry ->
            val from = entry.target.orEmpty().split(',').takeIf { path !in it }?.firstOrNull { ReportKeys.encloses(it, path) }
            val label = label(metricsOf(entry), entry, view.thresholds).copy(source = from)
                .let { l -> l.copy(tooltip = ReuseText.join(l.tooltip, ReuseText.runNote(from == null, entry.reused.orEmpty().values.toList(), view.history.report(entry).files.size))) }
            val slice = sampledNewer?.let(::metricsOf)
            val estimate = slice?.mutationScore?.takeIf { label.level != null }
            if (estimate == null) label else label.copy(text = label.text + " · " + ScoreText.sampledNote(percent(estimate), slice.detected + slice.undetected))
        } ?: ScoreLabel(NO_SCORE, null)
        val selected = view.discovery.select(path).tests
        val note = if (selected.isNotEmpty()) null else FALLBACK_NOTE
        val computed = discardedNewest(view, path, listOfNotNull(full, partial))
            ?: staleness(full, view.current(), view.running, partial, view.deps?.invoke(path), StaleScope(path, selected.toSet()))
        val key = TestsChangedDismissal.key(path, computed, view.sourceHashes)
        val shown = TestsChangedDismissal.apply(computed, key, view.dismissed)
        // TEMP-DEBUG (remove): trace why a settings-changed badge flips to dismissed.
        if (computed.reason == pl.rynasiewicz.mutationtesting.controller.StaleReason.CONFIG_CHANGED) {
            runCatching {
                java.io.File(System.getProperty("java.io.tmpdir"), "mutation-explorer-debug.log").appendText(
                    "${java.time.Instant.now()} $path reason=${computed.reason} dismissed=${shown !== computed} key=$key " +
                        "inDismissed=${key in view.dismissed} described=${view.current().fingerprint.keys.size} diff=${computed.changedPaths.sorted()}\n",
                )
            }
        }
        val change = TestChange.of(shown.changedPaths, full?.tests?.keys.orEmpty(), full?.manifests?.keys.orEmpty())
        val reuseNote = shownEntry?.takeIf { score.level != null }?.reused?.get(path)?.let(ReuseText::fileNote)
        return ExplorerTarget(path, shown, score, tests, note, key.takeIf { shown === computed }, change, dismissed = shown !== computed, reuseNote = reuseNote)
    }

    /**
     * [Staleness] of [StaleReason.RUN_DISCARDED] when a History row of [path] that could not be used (newer plugin, not
     * migratable) is newer than every usable run [runs]: the target is shown neither Outdated nor up to date. A row whose
     * target is unknown (unparseable) is not attributed to any target.
     */
    private fun discardedNewest(view: WorkspaceView, path: String, runs: List<HistoryEntry>): Staleness? {
        if (view.running) return null
        val newest = runs.maxOfOrNull { it.finishedAtMillis } ?: Long.MIN_VALUE
        val hidden = view.history.skipped.any { row ->
            val targets = row.target?.split(',') ?: return@any false
            row.atMillis > newest && (path in targets || targets.any { ReportKeys.encloses(it, path) })
        }
        return if (hidden) Staleness(StaleReason.RUN_DISCARDED) else null
    }

    /** The newest unscored run of [path] when it is newer than [scored]: the reason it has no score. */
    private fun attempted(view: WorkspaceView, path: String, scored: HistoryEntry?): ScoreLabel? =
        view.attempts[path]?.takeIf { scored == null || it.finishedAtMillis > scored.finishedAtMillis }?.let { ScoreLabel(it.summary, null) }

    fun label(metrics: Metrics, entry: HistoryEntry, thresholds: Thresholds): ScoreLabel {
        val score = metrics.mutationScore ?: return ScoreLabel(if (metrics.counts.values.sum() == 0) NO_MUTANTS else NO_SCORE, null)
        val covered = if (metrics.showsCoveredCodeScore) ", covered " + percent(metrics.coveredCodeScore!!) else ""
        val sampled = if (entry.sampled) " (${entry.sampleText})" else ""
        val counts = "${metrics.detected} killed / ${metrics.undetected} survived / ${metrics.count(MutantStatus.Ignored)} excluded"
        return ScoreLabel(percent(score) + covered + sampled, thresholds.level(score), counts)
    }

    private fun percent(value: Double) = "%.2f%%".format(Locale.ROOT, value)
}
