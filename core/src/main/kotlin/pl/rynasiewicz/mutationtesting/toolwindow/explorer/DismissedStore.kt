package pl.rynasiewicz.mutationtesting.toolwindow.explorer

/** The per-user list of dismissed "tests changed" keys, stored as `workspace|key` entries. */
class DismissedStore(private val read: () -> List<String>, private val write: (List<String>) -> Unit) {
    fun isEmpty(): Boolean = read().isEmpty()

    /** This workspace's keys, without the workspace prefix. */
    fun forWorkspace(workspace: String): Set<String> =
        read().filter { it.startsWith("$workspace|") }.map { it.removePrefix("$workspace|") }.toSet()

    fun add(entries: List<String>) = write((read() + entries).distinct().takeLast(MAX))

    /** Drops every entry, so the dismissed badges read as outdated again. */
    fun clear() = write(emptyList())

    companion object {
        const val KEY = "mutation.explorer.dismissedTestsChanged"
        const val MAX = 500
    }
}
