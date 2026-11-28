package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.FlakyNames
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness

/** What the Explorer shows of a node's [Staleness]: a short badge, a tooltip, a folder roll-up and the "Needs attention" filter. */
object ExplorerBadges {
    /** The badge after a row's name; null for FRESH, which shows none. */
    fun badge(reason: StaleReason, testChange: TestChange = TestChange.CHANGED): String? =
        ExplorerStatus.presentation(ExplorerStatus.state(reason, testChange == TestChange.ADDED)).label

    /**
     * A file's badge: "No related tests found" when it has no related tests, since it cannot be run and so
     * cannot leave NO_RUN; its reason's badge otherwise.
     */
    fun badge(file: ExplorerTarget): String? = when {
        runnable(file) && file.dismissed -> ExplorerStatus.presentation(RowStatus.DISMISSED).label
        runnable(file) -> badge(file.staleness.reason, file.testChange)
        file.score.source != null -> ExplorerStatus.parentScoredLabel(file.score.source)
        else -> ExplorerStatus.presentation(RowStatus.NO_RELATED_TESTS).label
    }

    /** A file's tooltip: one with no related tests says it cannot run instead of naming a reason. */
    fun tooltip(file: ExplorerTarget, scoreTooltip: String?): String =
        if (runnable(file) && file.dismissed) {
            val dismissed = ExplorerStatus.presentation(RowStatus.DISMISSED)
            listOfNotNull(dismissed.tooltipAction, "${dismissed.label}: the score may be optimistic", scoreTooltip).joinToString("\n")
        } else if (runnable(file)) tooltip(file.staleness, scoreTooltip, file.testChange)
        else {
            val action = ExplorerStatus.presentation(if (file.score.source != null) RowStatus.PARENT_SCORED else RowStatus.NO_RELATED_TESTS).tooltipAction
            val what = file.score.source?.let { listOf("$CANNOT_RUN on its own", "Score is this file's slice of the $it/ run") } ?: listOf(CANNOT_RUN)
            (listOf(action) + what + listOfNotNull(scoreTooltip)).joinToString("\n")
        }

    /**
     * The action sentence, what changed, the changed paths one per line, then [scoreTooltip]. FRESH says
     * only that the inputs are unchanged: timeouts and flaky tests can still differ on a rerun.
     */
    fun tooltip(staleness: Staleness, scoreTooltip: String?, testChange: TestChange = TestChange.CHANGED): String {
        val status = ExplorerStatus.presentation(ExplorerStatus.state(staleness.reason, testChange == TestChange.ADDED))
        val what = when (staleness.reason) {
            StaleReason.FRESH -> "Inputs unchanged since the last full run (not re-verified)"
            StaleReason.NO_RUN -> "No full run yet"
            else -> status.label + " since the last full run:"
        }
        return (listOf(status.tooltipAction, what) + staleness.changedPaths + listOfNotNull(scoreTooltip)).joinToString("\n")
    }

    /** The status a row shows. A folder follows its roll-up reason; a file with no related tests ignores its reason. */
    fun status(node: ExplorerNode): RowStatus = when {
        node is ExplorerTarget && !runnable(node) -> if (node.score.source != null) RowStatus.PARENT_SCORED else RowStatus.NO_RELATED_TESTS
        node is ExplorerTarget && node.dismissed -> RowStatus.DISMISSED
        node is ExplorerTarget -> ExplorerStatus.state(node.staleness.reason, node.testChange == TestChange.ADDED)
        else -> ExplorerStatus.state(node.staleness.reason)
    }

    /** How many files below a folder are not run, outdated, or have no related tests. */
    data class Kinds(val notRun: Int, val outdated: Int, val noTests: Int)

    /** The per-kind counts of the files below [node]; a fresh, dismissed or fresh parent-scored file is in none. */
    fun kinds(node: ExplorerNode): Kinds {
        val kinds = files(node).mapNotNull(::kind)
        return Kinds(kinds.count { it == RollKind.NOT_RUN }, kinds.count { it == RollKind.OUTDATED }, kinds.count { it == RollKind.NO_TESTS })
    }

    /** A folder's "3 not run · 2 outdated · 1 no related tests", zero counts omitted; null when every file is up to date. */
    fun rollUp(folder: ExplorerFolder): String? {
        val k = kinds(folder)
        return listOfNotNull(
            "${k.notRun} not run".takeIf { k.notRun > 0 },
            "${k.outdated} outdated".takeIf { k.outdated > 0 },
            "${k.noTests} no related tests".takeIf { k.noTests > 0 },
        ).takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private enum class RollKind { NOT_RUN, OUTDATED, NO_TESTS }

    private fun kind(file: ExplorerTarget): RollKind? = when {
        !runnable(file) -> if (file.score.source != null) RollKind.OUTDATED.takeIf { file.staleness.reason.stale } else RollKind.NO_TESTS
        file.dismissed -> null
        file.staleness.reason == StaleReason.NO_RUN -> RollKind.NOT_RUN
        file.staleness.reason.stale -> RollKind.OUTDATED
        else -> null
    }

    /** Every file target that needs a run below [node], in tree order. */
    fun files(node: ExplorerNode): List<ExplorerTarget> = when (node) {
        is ExplorerTarget -> listOf(node)
        is ExplorerFolder -> node.children.flatMap(::files)
    }

    /** [roots] keeping only files that are not run, outdated or without related tests; folders or roots left empty are dropped. */
    fun needsAttention(roots: List<ExplorerRoot>): List<ExplorerRoot> = roots.mapNotNull { root ->
        val nodes = prune(root.nodes)
        if (nodes.isEmpty()) null else root.copy(targets = root.targets.filter { kind(it) != null }, nodes = nodes)
    }

    /**
     * The `${target}` for "Run Outdated": every file below [nodes] that needs a run and has related tests to
     * run it with, comma-separated in tree order; null when there is none.
     */
    fun staleTargets(nodes: List<ExplorerNode>): String? =
        nodes.flatMap(::files).filter(::needsRun).map { it.path }.distinct()
            .takeIf { it.isNotEmpty() }?.joinToString(TARGET_SEPARATOR)

    /** The run's flaky tests: [label] "2 flaky tests", [names] sorted, [rest] the other warnings. */
    data class FlakyNote(val label: String, val names: List<String>, val rest: List<String>) {
        /** The banner line: the [label] and what it means for the kills. */
        val line: String get() = "$label: kills may be unreliable"

        /** The names an expanded banner lists: the first [MAX_LISTED], then "...and N more". */
        val listed: List<String>
            get() = names.take(MAX_LISTED) + listOfNotNull((names.size - MAX_LISTED).takeIf { it > 0 }?.let { "...and $it more" })
    }

    private const val MAX_LISTED = 10

    /**
     * The flaky-test note for a run: the [eventNames] of its `flakyTests` events merged with the legacy
     * `flaky test: <name>` lines among [warnings]; null when there are none. Flaky tests only warn, they never change a status.
     */
    fun flaky(warnings: List<String>, eventNames: List<String> = emptyList()): FlakyNote? {
        val parsed = warnings.map { it to FlakyNames.legacyName(it) }
        val names = (FlakyNames.clean(eventNames) + parsed.mapNotNull { it.second }).distinct().sorted()
        if (names.isEmpty()) return null
        val label = if (names.size == 1) "1 flaky test" else "${names.size} flaky tests"
        return FlakyNote(label, names, parsed.filter { it.second == null }.map { it.first })
    }

    private const val TARGET_SEPARATOR = ","
    private const val CANNOT_RUN = "No related tests, cannot run"

    private fun runnable(node: ExplorerNode) = node.tests.isNotEmpty()

    /** Not FRESH and runnable: a file with no related tests can never be brought FRESH by a run. */
    private fun needsRun(node: ExplorerNode) = node.staleness.reason != StaleReason.FRESH && runnable(node)

    private fun prune(nodes: List<ExplorerNode>): List<ExplorerNode> = nodes.mapNotNull { node ->
        when (node) {
            is ExplorerTarget -> node.takeIf { kind(it) != null }
            is ExplorerFolder -> prune(node.children).takeIf { it.isNotEmpty() }?.let { node.copy(children = it) }
        }
    }
}
