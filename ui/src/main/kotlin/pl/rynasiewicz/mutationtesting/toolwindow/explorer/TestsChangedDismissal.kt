package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.controller.Watch

/**
 * A "tests changed" badge the user dismissed for the tests as they are now. The key binds the target's
 * path to each changed path's current content hash, so any further change to those tests (or a new
 * changed path) gives a new key and the badge comes back.
 */
object TestsChangedDismissal {
    /** The dismissal key for [staleness] of [path]; null unless it is [StaleReason.TESTS_CHANGED]. */
    fun key(path: String, staleness: Staleness, hashes: (Set<String>) -> Map<String, String>): String? {
        if (staleness.reason != StaleReason.TESTS_CHANGED) return null
        val current = hashes(staleness.changedPaths.toSet())
        val state = staleness.changedPaths.sorted().joinToString("\n") { "$it=${current[it] ?: GONE}" }
        return "$path|" + Watch.hash(state.toByteArray())
    }

    /** [staleness], or FRESH when its key is in [dismissed]. */
    fun apply(staleness: Staleness, key: String?, dismissed: Set<String>): Staleness =
        if (key != null && key in dismissed) Staleness.FRESH else staleness

    /** The keys of the "tests changed" files at or below [node], to dismiss together. */
    fun keys(node: ExplorerNode): List<String> = ExplorerBadges.files(node).mapNotNull { it.dismissKey }

    private const val GONE = "-"
}
