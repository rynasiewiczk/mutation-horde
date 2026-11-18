package pl.rynasiewicz.mutationtesting.discovery

/** Which of several nested workspace roots a file or folder belongs to. */
object Ownership {
    /**
     * Of [enclosing] (every workspace whose root holds the path), the deepest one that [claims] it;
     * when none claims it, the deepest. A folder is claimed by every workspace, so it goes to the
     * deepest root, and a C# file under a nested Dart root stays with the enclosing C# workspace.
     */
    fun <T> owner(enclosing: List<T>, depth: (T) -> Int, claims: (T) -> Boolean): T? {
        val deepestFirst = enclosing.sortedByDescending(depth)
        return deepestFirst.firstOrNull(claims) ?: deepestFirst.firstOrNull()
    }
}
