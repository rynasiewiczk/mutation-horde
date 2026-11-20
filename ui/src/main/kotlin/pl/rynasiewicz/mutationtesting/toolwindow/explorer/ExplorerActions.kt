package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.icons.AllIcons
import pl.rynasiewicz.mutationtesting.MutationTerms
import javax.swing.Icon

/** Text and icon of the Explorer's actions, in the badges' vocabulary; the panel only wires behaviour. */
object ExplorerActions {
    data class Spec(val text: String, val icon: Icon)

    const val RUN_OUTDATED = "Run Outdated"
    const val DISMISS = "Dismiss 'Outdated: tests changed'"
    const val RESTORE_DISMISSED = "Restore Dismissed Badges"
    const val SETTINGS = "Settings"
    const val RUN_SINCE = "Run on Changes Since…"
    const val RERUN_MUTANT = "Re-run this mutant"

    /** The run settings of a Diff run over [base], the Run settings narrowed to the lines changed since it; null for a blank or option-like base. */
    fun sinceSettings(run: pl.rynasiewicz.mutationtesting.runconfig.RunSettings, base: String): pl.rynasiewicz.mutationtesting.runconfig.RunSettings? =
        base.takeIf { DiffBase.validate(it) == null }?.let { run.copy(since = it.trim(), subset = true) }

    val specs: Map<String, Spec> = listOf(
        Spec("Run", AllIcons.Actions.Execute),
        Spec(RUN_OUTDATED, AllIcons.Actions.Rerun),
        Spec(RUN_SINCE, AllIcons.Vcs.Branch),
        Spec(SurvivorRun.TEXT, AllIcons.RunConfigurations.RerunFailedTests),
        Spec(RERUN_MUTANT, AllIcons.Actions.Rerun),
        Spec(SETTINGS, AllIcons.General.Settings),
        Spec(MutationTerms.RERUN_WIZARD, AllIcons.Actions.Lightning),
        Spec(RESTORE_DISMISSED, AllIcons.Actions.Undo),
        Spec(DISMISS, AllIcons.Actions.Close),
    ).associateBy { it.text }

    /** The gear dropdown, in order. */
    val gear: List<String> = listOf(SETTINGS, MutationTerms.RERUN_WIZARD, RESTORE_DISMISSED)

    fun spec(text: String): Spec = specs.getValue(text)

    /** Whether the row's hover Dismiss shows: only a target whose badge reads tests changed or tests added. */
    fun dismissOnHover(node: ExplorerNode?): Boolean = node is ExplorerTarget && node.dismissKey != null

    /** The persisted `workspace|key` entries dismissing [node]; the hover and the menu action both use these. */
    fun dismissEntries(workspace: String, node: ExplorerNode): List<String> =
        TestsChangedDismissal.keys(node).map { "$workspace|$it" }
}
