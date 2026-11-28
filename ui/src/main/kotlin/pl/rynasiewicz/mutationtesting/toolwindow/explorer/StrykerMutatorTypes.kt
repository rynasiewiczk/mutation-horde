package pl.rynasiewicz.mutationtesting.toolwindow.explorer

/**
 * The Stryker.NET mutator type a report's mutator display name stands for, the token its
 * `// Stryker disable once <Type>` comment takes. The types are the legal `ignore-mutations` values of
 * dotnet-stryker 5.0.0 (adapters/stryker_net MutatorSelection.KnownTypes).
 */
object StrykerMutatorTypes {
    private val TYPES = listOf(
        "Statement", "Arithmetic", "Block", "Equality", "Boolean", "Logical", "Assignment", "Unary", "Update", "Checked",
        "Linq", "String", "Bitwise", "Initializer", "Regex", "NullCoalescing", "Math", "StringMethod", "Conditional",
        "CollectionExpression",
    )

    /** Display names that do not read as their type. */
    private val DISPLAY = mapOf(
        "assignment statement mutation" to "Assignment",
        "checked statement mutation" to "Checked",
        "linq method mutation" to "Linq",
        "array initializer mutation" to "Initializer",
        "null coalescing mutation" to "NullCoalescing",
        "math method mutation" to "Math",
        "string method mutation" to "StringMethod",
        "block removal mutation" to "Block",
        "collection expression mutation" to "CollectionExpression",
        "conditional (true) mutation" to "Conditional",
        "conditional (false) mutation" to "Conditional",
    )

    /** `AddAssignmentExpression to SubtractAssignmentExpression mutation`, one per compound operator. */
    private val ASSIGNMENT = Regex("""^\w*assignmentexpression to \w*assignmentexpression mutation$""")

    /** The type token for [displayName], or null when none is known, so no marker is offered. */
    fun token(displayName: String): String? {
        val name = displayName.trim().lowercase()
        DISPLAY[name]?.let { return it }
        if (ASSIGNMENT.matches(name)) return "Assignment"
        val bare = name.removeSuffix(" mutation").trim()
        return TYPES.firstOrNull { it.lowercase() == bare }
    }
}
