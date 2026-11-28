package pl.rynasiewicz.mutationtesting.toolwindow.explorer

/**
 * The Stryker.NET mutator type a report's mutator display name stands for, the token its
 * `// Stryker disable once <Type>` comment takes. The types are the legal `ignore-mutations` values of
 * dotnet-stryker 5.0.0 (adapters/stryker_net MutatorSelection.KnownTypes). The adapter's MutatorTypes.cs holds the same
 * rules; both are tested against adapters/stryker_net/mutator_type_cases.json.
 */
object StrykerMutatorTypes {
    private val KNOWN = mapOf(
        "arithmetic mutation" to "Arithmetic",
        "equality mutation" to "Equality",
        "block removal mutation" to "Block",
        "statement mutation" to "Statement",
        "boolean mutation" to "Boolean",
        "negate expression" to "Boolean",
        "logical mutation" to "Logical",
        "string mutation" to "String",
        "linq method mutation" to "Linq",
        "math method mutation" to "Math",
        "string method mutation" to "StringMethod",
        "null coalescing mutation" to "NullCoalescing",
        "array initializer mutation" to "Initializer",
        "collection initializer mutation" to "Initializer",
        "object initializer mutation" to "Initializer",
        "initializer mutation" to "Initializer",
        "checked statement mutation" to "Checked",
        "remove checked expression" to "Checked",
        "bitwise mutation" to "Bitwise",
        "update operator mutation" to "Update",
        "unary mutation" to "Unary",
        "collection expression mutation" to "CollectionExpression",
        "assignment statement mutation" to "Assignment",
    )

    /** `AddAssignmentExpression to SubtractAssignmentExpression mutation`, one per compound operator. */
    private val ASSIGNMENT = Regex("""^\w*assignmentexpression to \w*assignmentexpression mutation$""")

    /** `{Kind} to {Kind} mutation` and `{Kind} to un-{Kind} mutation`: the type follows the first kind. */
    private val KIND = Regex("""^(\w+) to (?:un-)?\w+ mutation$""")

    /** The type token for [displayName], or null when none is known, so no marker is offered. */
    fun token(displayName: String): String? {
        val name = displayName.trim().lowercase()
        if (name.isEmpty()) return null
        if (name.startsWith("conditional (")) return "Conditional"
        if (name.startsWith("regex")) return "Regex"
        if (ASSIGNMENT.matches(name)) return "Assignment"
        KIND.matchEntire(name)?.let { return byKind(it.groupValues[1]) }
        val cut = name.indexOf(" (")
        return KNOWN[if (cut < 0) name else name.substring(0, cut)]
    }

    private fun byKind(kind: String): String? = when {
        "increment" in kind || "decrement" in kind -> "Update"
        "unaryminus" in kind || "unaryplus" in kind -> "Unary"
        "logicalnot" in kind -> "Boolean"
        "shift" in kind || kind.startsWith("bitwise") -> "Bitwise"
        else -> null
    }
}
