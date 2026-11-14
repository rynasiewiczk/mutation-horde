package pl.rynasiewicz.mutationtesting.toolwindow.explorer

/** The "Sort by Status" order of Explorer siblings: most urgent first, then by name. */
object ExplorerSort {
    const val KEY = "mutation.explorer.sortByStatus"

    /** [nodes] and every folder's children ordered by severity (a folder by its worst descendant), then name. */
    fun byStatus(nodes: List<ExplorerNode>): List<ExplorerNode> = nodes
        .map { if (it is ExplorerFolder) it.copy(children = byStatus(it.children)) else it }
        .sortedWith(compareByDescending<ExplorerNode> { severity(it) }.thenBy { it.name.lowercase() })

    private fun severity(node: ExplorerNode): Int =
        ExplorerBadges.files(node).maxOfOrNull { ExplorerStatus.presentation(ExplorerBadges.status(it)).severity } ?: 0

    /** The toggle's persisted state over a boolean key-value [read]/[write]; off until the user turns it on. */
    class Preference(private val read: (String, Boolean) -> Boolean, private val write: (String, Boolean) -> Unit) {
        var enabled: Boolean
            get() = read(KEY, false)
            set(value) = write(KEY, value)
    }
}
