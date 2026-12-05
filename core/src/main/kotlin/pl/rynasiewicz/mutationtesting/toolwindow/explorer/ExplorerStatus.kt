package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.report.ScoreLevel

/** The icon a status row shows; the renderer maps each to a platform icon. [SCORE] keeps the score's own icon. */
enum class StatusIcon { TEST_UNKNOWN, TEST_NOT_RAN, INFORMATION, WARNING, SCORE }

/** How a status badge is coloured; the renderer maps each to a theme colour. */
enum class StatusTone { ERROR, WARNING, INFO, MUTED, NONE }

/**
 * One row's status as shown: its [icon], [tone], [severity], [label]
 * (null shows no badge) and the [tooltipAction] sentence that says what to do next.
 */
data class StatusPresentation(
    val icon: StatusIcon,
    val tone: StatusTone,
    val label: String?,
    val tooltipAction: String,
    /** Set from the severity order by [ExplorerStatus.presentation], higher needs attention sooner. */
    val severity: Int = 0,
)

/**
 * Every state a row can show. Sorting and roll-ups use a row's underlying state, not [PARENT_SCORED] (which
 * takes its parent's state when the parent run is outdated). The Explorer is a results view: progress of a
 * run is in the run console, so no row is marked as running.
 */
enum class RowStatus {
    NO_RELATED_TESTS, RUN_DISCARDED, SOURCE_CHANGED, TESTS_CHANGED, SETTINGS_CHANGED, PARTIAL_ONLY, IMPORTS_MAYBE, TESTS_ADDED, NOT_RUN, FRESH,
    PARENT_SCORED, DISMISSED,
}

/** The presentation of each [RowStatus] and the mapping from a [StaleReason] to one. */
object ExplorerStatus {
    /** Highest need first: the order of decision 5. Statuses outside it (parent-scored, dismissed) sort as fresh. */
    private val SEVERITY_ORDER = listOf(
        RowStatus.FRESH, RowStatus.NOT_RUN, RowStatus.RUN_DISCARDED, RowStatus.TESTS_ADDED, RowStatus.IMPORTS_MAYBE, RowStatus.PARTIAL_ONLY,
        RowStatus.SETTINGS_CHANGED, RowStatus.TESTS_CHANGED, RowStatus.SOURCE_CHANGED, RowStatus.NO_RELATED_TESTS,
    )

    /** The presentation of [state], with its severity from [SEVERITY_ORDER]. */
    fun presentation(state: RowStatus): StatusPresentation = table(state).copy(severity = maxOf(SEVERITY_ORDER.indexOf(state), 0))

    /** The `when` has no `else` branch: a new [RowStatus] fails compilation here. */
    private fun table(state: RowStatus): StatusPresentation = when (state) {
        RowStatus.NO_RELATED_TESTS -> StatusPresentation(
            StatusIcon.TEST_UNKNOWN, StatusTone.ERROR, "No related tests found",
            "Write a test, or add a related-test pattern",
        )
        RowStatus.RUN_DISCARDED -> StatusPresentation(
            StatusIcon.INFORMATION, StatusTone.INFO, "Last run unreadable", "Rerun to refresh the score",
        )
        RowStatus.SOURCE_CHANGED -> StatusPresentation(
            StatusIcon.WARNING, StatusTone.WARNING, "Outdated: source changed", "Rerun to refresh the score",
        )
        RowStatus.TESTS_CHANGED -> StatusPresentation(
            StatusIcon.WARNING, StatusTone.WARNING, "Outdated: tests changed", "Rerun, or dismiss to accept the score",
        )
        RowStatus.SETTINGS_CHANGED -> StatusPresentation(
            StatusIcon.INFORMATION, StatusTone.INFO, "Outdated: settings changed", "Rerun to refresh the score",
        )
        RowStatus.PARTIAL_ONLY -> StatusPresentation(
            StatusIcon.WARNING, StatusTone.WARNING, "Partial run only", "Run the whole target for a full score",
        )
        RowStatus.IMPORTS_MAYBE -> StatusPresentation(
            StatusIcon.INFORMATION, StatusTone.INFO, "Imports may have changed", "Rerun to refresh the score",
        )
        RowStatus.TESTS_ADDED -> StatusPresentation(
            StatusIcon.INFORMATION, StatusTone.INFO, "Outdated: tests added", "Rerun to include the new tests",
        )
        RowStatus.NOT_RUN -> StatusPresentation(
            StatusIcon.TEST_NOT_RAN, StatusTone.MUTED, "Not run yet", "Run mutation testing on it",
        )
        RowStatus.FRESH -> StatusPresentation(
            StatusIcon.SCORE, StatusTone.NONE, null, "Nothing to do",
        )
        RowStatus.PARENT_SCORED -> StatusPresentation(
            StatusIcon.SCORE, StatusTone.MUTED, "No own tests", "Run the parent folder to refresh the score",
        )
        RowStatus.DISMISSED -> StatusPresentation(
            StatusIcon.SCORE, StatusTone.MUTED, "Changes dismissed", "Rerun for an exact score",
        )
    }

    /** Whether [status] shows its score as approximate (`~`): any non-fresh status that still has a score. The one `~` rule. */
    fun approximate(status: RowStatus): Boolean = status != RowStatus.FRESH && status != RowStatus.NOT_RUN && status != RowStatus.NO_RELATED_TESTS

    /** The label of a parent-scored file: "No own tests · scored via X/". */
    fun parentScoredLabel(parent: String): String = "${presentation(RowStatus.PARENT_SCORED).label} · scored via $parent/"

    /** The state of a runnable file for [reason]; [testsAdded] only matters for [StaleReason.TESTS_CHANGED]. */
    fun state(reason: StaleReason, testsAdded: Boolean = false): RowStatus = when (reason) {
        StaleReason.NO_RUN -> RowStatus.NOT_RUN
        StaleReason.RUN_DISCARDED -> RowStatus.RUN_DISCARDED
        StaleReason.SOURCE_CHANGED -> RowStatus.SOURCE_CHANGED
        StaleReason.CONFIG_CHANGED -> RowStatus.SETTINGS_CHANGED
        StaleReason.TESTS_CHANGED -> if (testsAdded) RowStatus.TESTS_ADDED else RowStatus.TESTS_CHANGED
        StaleReason.PARTIAL_ONLY -> RowStatus.PARTIAL_ONLY
        StaleReason.DEPS_MAYBE -> RowStatus.IMPORTS_MAYBE
        StaleReason.FRESH -> RowStatus.FRESH
    }
}

/** The check a fully scored folder shows on its icon. */
object FolderCheck {
    /** HIGH when every file below [folder] scores HIGH, WARNING when none is LOW and some warn; null if any file is unscored or LOW. */
    fun level(folder: ExplorerFolder): ScoreLevel? {
        val levels = leaves(folder).map { it.score.level }
        if (levels.isEmpty() || levels.any { it == null || it == ScoreLevel.LOW }) return null
        return if (levels.all { it == ScoreLevel.HIGH }) ScoreLevel.HIGH else ScoreLevel.WARNING
    }

    private fun leaves(node: ExplorerNode): List<ExplorerNode> =
        if (node is ExplorerFolder) node.children.flatMap { leaves(it) } else listOf(node)
}

/** Whether a tests-changed reason came only from new tests, which can only lower a score. */
enum class TestChange {
    ADDED, CHANGED;

    companion object {
        /**
         * [ADDED] when every path in [changedPaths] is a test the last run did not record and no manifest;
         * [CHANGED] for a modified or removed test, a manifest, or no paths at all (the conservative default).
         */
        fun of(changedPaths: List<String>, recordedTests: Set<String>, manifests: Set<String>): TestChange =
            if (changedPaths.isNotEmpty() && changedPaths.none { it in recordedTests || it in manifests }) ADDED else CHANGED
    }
}
