package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness

/** What the Explorer shows of a node's [Staleness]: a short badge, a tooltip, a folder roll-up and the "Stale only" filter. */
object ExplorerBadges {
    /** The badge after a row's name; null for FRESH, which shows none. */
    fun badge(reason: StaleReason): String? = when (reason) {
        StaleReason.NO_RUN -> "no run"
        StaleReason.SOURCE_CHANGED -> "source changed"
        StaleReason.CONFIG_CHANGED -> "config changed"
        StaleReason.TESTS_CHANGED -> "tests changed"
        StaleReason.PARTIAL_ONLY -> "partial run only"
        StaleReason.DEPS_MAYBE -> "imports changed?"
        StaleReason.FRESH -> null
    }

    /**
     * A file's badge: "no tests" when it has no related tests, since it cannot be run and so cannot
     * leave NO_RUN; its reason's badge otherwise.
     */
    fun badge(file: ExplorerTarget): String? = when {
        runnable(file) -> badge(file.staleness.reason)
        file.score.source != null -> "$NO_OWN_TESTS · scored by ${file.score.source}/ run"
        else -> NO_TESTS
    }

    /** A file's tooltip: one with no related tests says it cannot run instead of naming a reason. */
    fun tooltip(file: ExplorerTarget, scoreTooltip: String?): String =
        if (runnable(file)) tooltip(file.staleness, scoreTooltip)
        else file.score.source?.let { source ->
            (listOf("$CANNOT_RUN on its own", "Score is this file's slice of the $source/ run") + listOfNotNull(scoreTooltip)).joinToString("\n")
        } ?: (listOf(CANNOT_RUN) + listOfNotNull(scoreTooltip)).joinToString("\n")

    /**
     * The reason with its changed paths one per line, then [scoreTooltip]. FRESH says only that the inputs
     * are unchanged: timeouts and flaky tests can still differ on a rerun.
     */
    fun tooltip(staleness: Staleness, scoreTooltip: String?): String {
        val head = when (staleness.reason) {
            StaleReason.FRESH -> "Inputs unchanged since the last full run (not re-verified)"
            StaleReason.NO_RUN -> "No full run yet"
            else -> badge(staleness.reason)!!.replaceFirstChar(Char::uppercaseChar) + " since the last full run:"
        }
        return (listOf(head) + staleness.changedPaths + listOfNotNull(scoreTooltip)).joinToString("\n")
    }

    /** The runnable files below [node] (or [node] itself) per reason, FRESH left out. */
    fun counts(node: ExplorerNode): Map<StaleReason, Int> =
        files(node).filter(::runnable).map { it.staleness.reason }.filter { it != StaleReason.FRESH }.groupingBy { it }.eachCount().toSortedMap()

    /** A folder's "N/M need a run" (M = its runnable files), or null when every file below it is FRESH. */
    fun rollUp(folder: ExplorerFolder): String? =
        counts(folder).values.sum().takeIf { it > 0 }?.let { "$it/${files(folder).count(::runnable)} need a run" }

    /** Every file target that needs a run below [node], in tree order. */
    fun files(node: ExplorerNode): List<ExplorerTarget> = when (node) {
        is ExplorerTarget -> listOf(node)
        is ExplorerFolder -> node.children.flatMap(::files)
    }

    /** [roots] without FRESH files, folders left empty or roots left empty. */
    fun staleOnly(roots: List<ExplorerRoot>): List<ExplorerRoot> = roots.mapNotNull { root ->
        val nodes = prune(root.nodes)
        if (nodes.isEmpty()) null else root.copy(targets = root.targets.filter { needsRun(it) }, nodes = nodes)
    }

    /**
     * The `${target}` for "Run stale": every file below [nodes] that needs a run and has related tests to
     * run it with, comma-separated in tree order; null when there is none.
     */
    fun staleTargets(nodes: List<ExplorerNode>): String? =
        nodes.flatMap(::files).filter(::needsRun).map { it.path }.distinct()
            .takeIf { it.isNotEmpty() }?.joinToString(TARGET_SEPARATOR)

    private const val TARGET_SEPARATOR = ","
    private const val NO_TESTS = "no tests"
    private const val NO_OWN_TESTS = "no tests of its own"
    private const val CANNOT_RUN = "No related tests, cannot run"

    private fun runnable(node: ExplorerNode) = node.tests.isNotEmpty()

    /** Not FRESH and runnable: a file with no related tests can never be brought FRESH by a run. */
    private fun needsRun(node: ExplorerNode) = node.staleness.reason != StaleReason.FRESH && runnable(node)

    private fun prune(nodes: List<ExplorerNode>): List<ExplorerNode> = nodes.mapNotNull { node ->
        when (node) {
            is ExplorerTarget -> node.takeIf(::needsRun)
            is ExplorerFolder -> prune(node.children).takeIf { it.isNotEmpty() }?.let { node.copy(children = it) }
        }
    }
}
