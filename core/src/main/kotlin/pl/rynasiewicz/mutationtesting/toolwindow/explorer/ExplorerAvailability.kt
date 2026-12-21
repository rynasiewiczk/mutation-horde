package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.SetupProblem

/** Every Explorer action whose enabled state or reason is decided by the session. */
enum class ExplorerAction {
    RUN, RUN_SINCE, RUN_OUTDATED, AUDIT_IGNORES, RUN_SURVIVORS, RERUN_MUTANT, IGNORE,
    OPEN_SOURCE, OPEN_TEST, PER_TEST_VIEW, OPEN_LAST_REPORT, DISMISS,

    /** The toolbar's and the survivors menu's Copy as Prompt: always enabled. */
    COPY_PROMPT,

    /** The tree menu's Copy as Prompt: needs a selected file or folder. */
    COPY_PROMPT_TREE,
    SURVIVOR_JUMP_TO_SOURCE, SURVIVOR_OPEN_TEST, SHOW_DIFF,
}

/** What the tree has selected: nothing, a workspace root, or a file or folder of a workspace. */
sealed interface ExplorerPick {
    data object None : ExplorerPick
    data class Root(val workspace: String, val nodes: List<ExplorerNode>) : ExplorerPick
    data class Target(val workspace: String, val node: ExplorerNode) : ExplorerPick
}

/**
 * The selection a session query is asked about. The session never holds it: the panel owns the tree, the survivors list,
 * the ticked tests and passes them in. [actionState] is the pooled job's last result; [isRunning] says whether a run is going
 * in a workspace now, so a run that starts after the load counts.
 */
class ExplorerQuery(
    val pick: ExplorerPick,
    /** The related tests the user switched off. */
    val unticked: Set<String>,
    val survivors: SurvivorList,
    /** The selected row of the survivors list. */
    val survivorRow: SurvivorRow?,
    val actionState: ExplorerActionState,
    /** The setup problem of the selected workspace's adapter, which blocks every run. */
    val setupProblem: SetupProblem? = null,
    val isRunning: (String) -> Boolean,
)

/**
 * Whether an action is shown and enabled, and the text for its tooltip: the reason when it is disabled, or its specific
 * tooltip. A null [description] leaves the action's own default text.
 */
data class Availability(val visible: Boolean, val enabled: Boolean, val description: String?)
