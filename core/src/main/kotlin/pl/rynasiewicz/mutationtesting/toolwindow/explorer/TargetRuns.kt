package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.history.HistoryEntry

/**
 * The stored runs a path's views come from, each picked by [RunResolver] with its own filter, so the
 * Explorer, the Project view, the editor and the actions never disagree about which run backs what.
 * Each pick is resolved on first use; [history] is one snapshot.
 */
class TargetRuns private constructor(private val history: RunHistory, private val path: String, private val reportRoot: String?) {
    private val scored: List<HistoryEntry> by lazy { history.entries.filter { it.scored } }

    private fun resolve(entries: List<HistoryEntry>) = RunResolver.resolve(history, entries, path, reportRoot)

    /** The newest scored run covering the path (may be narrowed); "Open Last Report" opens it. */
    val shown: HistoryEntry? by lazy { resolve(scored) }

    /** The newest scored run that was not partial. */
    val full: HistoryEntry? by lazy { resolve(scored.filter { !it.partial }) }

    /** The newest scored run whose tests were not narrowed: it may stand in for a full run. */
    val usable: HistoryEntry? by lazy { resolve(scored.filter { !it.narrowedRun }) }

    /** The newest partial run that is not an audit. */
    val partial: HistoryEntry? by lazy { resolve(history.entries.filter { it.partial && !it.audit }) }

    /** The newest audit run. */
    val audit: HistoryEntry? by lazy { resolve(history.entries.filter { it.audit }) }

    /** The run whose survivors the path shows ([RunResolver.resolveSurvivors]). */
    val survivors: HistoryEntry? get() = counted

    /** The run a folder score counts for the path: a full run, else a usable (sampled) one. */
    val counted: HistoryEntry? get() = full ?: usable

    companion object {
        fun of(history: RunHistory, path: String, reportRoot: String?) = TargetRuns(history, path, reportRoot)
    }
}
