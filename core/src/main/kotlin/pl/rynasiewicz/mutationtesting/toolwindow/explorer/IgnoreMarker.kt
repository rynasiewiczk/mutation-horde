package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.IgnoreMarkerDialect
import pl.rynasiewicz.mutationtesting.controller.Location
import pl.rynasiewicz.mutationtesting.decoration.DocumentRanges

/**
 * The "Ignore..." action's text: a `// mutation-ignore next-line <filter> : <reason>` marker above a
 * survivor's line. The filter is written the way the dart_mutant adapter reads a mutant's diff
 * (`ignore_match.dart` `tokenDiffParts`), so the marker matches the mutant it was written for;
 * `test/support/ignore_marker_cases.json` holds cases both sides check.
 */
object IgnoreMarker {
    private const val ARROW = "→"

    sealed interface Insertion {
        /** Insert [text] at [offset] of the document. */
        data class Ok(val offset: Int, val text: String) : Insertion
        data class Refused(val message: String) : Insertion
    }

    /**
     * Whether "Ignore..." is shown for [row] at all: only an adapter declaring `ignores` reads a marker, and a
     * row no test reached (NoCoverage) has no run to ignore. The list holds Survived and NoCoverage rows only.
     */
    fun visible(row: SurvivorRow?, capabilities: Set<Capability>): Boolean =
        row != null && Capability.IGNORES in capabilities && !row.noCoverage

    /** Why a visible "Ignore..." is disabled for [row] under [dialect], or null when a marker can be written. */
    fun unavailableReason(row: SurvivorRow, dialect: IgnoreMarkerDialect): String? = when {
        filterFor(dialect, row.mutator, null, row.ignoreMarkerFilter) != null -> null
        dialect == IgnoreMarkerDialect.STRYKER -> NO_STRYKER_TYPE
        dialect == IgnoreMarkerDialect.STRYKER_JS -> noMutatorName(row.mutator)
        else -> null
    }

    /** Whether "Ignore..." is both shown and enabled for [row]. */
    fun offered(row: SurvivorRow?, capabilities: Set<Capability>, dialect: IgnoreMarkerDialect = IgnoreMarkerDialect.MUTATION_IGNORE): Boolean =
        row != null && visible(row, capabilities) && unavailableReason(row, dialect) == null

    /**
     * What goes after the keyword for [row]: the diff filter for mutation-ignore ([diffFilter], from [target]),
     * the mutator id for PIT (a PIT report mutant has no replacement to diff), the adapter-supplied
     * [markerFilter] (`ignoreMarkerFilter` on the report's mutant) for Stryker.NET.
     */
    fun filterFor(dialect: IgnoreMarkerDialect, mutator: String, diffFilter: String?, markerFilter: String? = null): String? = when (dialect) {
        IgnoreMarkerDialect.MUTATION_IGNORE -> diffFilter
        IgnoreMarkerDialect.PIT -> mutator.takeIf { it.isNotBlank() && it.none(Char::isWhitespace) }
        IgnoreMarkerDialect.STRYKER -> markerFilter?.takeIf { it.isNotBlank() }
        IgnoreMarkerDialect.STRYKER_JS -> mutator.takeIf { it.isNotBlank() && it.none { c -> c.isWhitespace() || c == ',' || c == ':' } }
    }

    /** Where a marker for a mutant goes ([line], 1-based) and the mutator [filter] it carries. */
    data class Target(val line: Int, val filter: String?)

    /**
     * The marker target for the mutant replacing [location] of [source] with [replacement]. Like
     * the adapter (`diff.dart` `minimalEdit`), the edit is first trimmed to its minimal span over the
     * whole file, so a report location wider than the change still gives the adapter's line and diff.
     * The filter is `original→replacement` widened to whole tokens; a side the marker syntax cannot
     * hold (a comma, colon, glob character, line break, arrow or edge whitespace) becomes `*`, and
     * with neither side writable there is no filter.
     */
    fun target(source: String, location: Location, replacement: String): Target {
        val range = DocumentRanges.range(source, location)
        val after = source.substring(0, range.first) + replacement + source.substring(range.last + 1)
        var prefix = 0
        while (prefix < source.length && prefix < after.length && source[prefix] == after[prefix]) prefix++
        var suffix = 0
        while (suffix < source.length - prefix && suffix < after.length - prefix &&
            source[source.length - 1 - suffix] == after[after.length - 1 - suffix]
        ) suffix++
        val start = prefix
        val end = source.length - suffix
        val minimal = after.substring(prefix, after.length - suffix)
        val (original, widened) = tokenDiff(source, start, end, minimal)
        val left = original.takeIf(::writable)
        val right = widened.takeIf(::writable)
        val filter = if (left == null && right == null) null else "${left ?: "*"}$ARROW${right ?: "*"}"
        return Target(source.substring(0, start).count { it == '\n' } + 1, filter)
    }

    const val MAX_REASON = 120
    const val NEEDS_REASON = "Enter a reason"
    const val NO_STRYKER_TYPE = "Can't add an ignore marker: this mutator has no Stryker mutator type to name in the comment"

    fun noMutatorName(mutator: String): String {
        val shown = mutator.ifEmpty { "<blank>" }
        return "Can't add an ignore marker: Stryker can't match the mutator name \"$shown\" in a comment (it is blank or contains a space, comma or colon)"
    }
    const val FILE_CHANGED = "The file changed since the run; run it again before ignoring this mutant"

    fun tooLong() = "Use $MAX_REASON characters or fewer"

    private fun oneLine(reason: String) = reason.split(' ', '\n', '\r', '\t').filter { it.isNotEmpty() }.joinToString(" ")

    /** The inline message for [reason] as typed, or null when it can be written. */
    fun validateReason(reason: String): String? {
        val text = oneLine(reason)
        return when {
            text.isEmpty() -> NEEDS_REASON
            text.length > MAX_REASON -> tooLong()
            else -> null
        }
    }

    /**
     * The refusal for a marker that could not be written whatever the reason is, or null. Asked before
     * the reason dialog opens so a typed reason is never lost to a refusal that was knowable up front.
     */
    fun precheck(
        document: String,
        line: Int,
        expectedLine: String,
        filter: String?,
        dialect: IgnoreMarkerDialect = IgnoreMarkerDialect.MUTATION_IGNORE,
    ): String? = (insertion(document, line, expectedLine, filter, "x", dialect) as? Insertion.Refused)?.message

    /** The comment [insertion] would write (without indentation), with a placeholder while [reason] is blank. */
    fun preview(filter: String?, reason: String, dialect: IgnoreMarkerDialect = IgnoreMarkerDialect.MUTATION_IGNORE): String {
        return comment(dialect, filter, oneLine(reason).ifEmpty { "<reason>" })
    }

    private fun comment(dialect: IgnoreMarkerDialect, filter: String?, text: String): String {
        val head = filter?.let { " $it" }.orEmpty()
        return when (dialect) {
            IgnoreMarkerDialect.STRYKER -> "// Stryker disable once$head : $text"
            IgnoreMarkerDialect.STRYKER_JS -> "// Stryker disable next-line$head: $text"
            else -> "// mutation-ignore next-line$head : $text"
        }
    }

    /**
     * The marker for [line] (1-based) of [document], indented like that line. Refused when [reason]
     * is blank, or when the line no longer reads [expectedLine] (the file changed since the run).
     */
    fun insertion(
        document: String,
        line: Int,
        expectedLine: String,
        filter: String?,
        reason: String,
        dialect: IgnoreMarkerDialect = IgnoreMarkerDialect.MUTATION_IGNORE,
    ): Insertion {
        validateReason(reason)?.let { return Insertion.Refused(it) }
        val oneLine = oneLine(reason)
        val lines = document.split('\n')
        if (line < 1 || line > lines.size || lines[line - 1].removeSuffix("\r") != expectedLine.removeSuffix("\r")) {
            return Insertion.Refused(FILE_CHANGED)
        }
        val offset = lines.take(line - 1).sumOf { it.length + 1 }
        val indent = lines[line - 1].takeWhile { it == ' ' || it == '\t' }
        if (filter == null && dialect == IgnoreMarkerDialect.STRYKER) return Insertion.Refused(NO_STRYKER_TYPE)
        if (filter == null && dialect == IgnoreMarkerDialect.STRYKER_JS) return Insertion.Refused(noMutatorName(""))
        val comment = comment(dialect, filter, oneLine)
        return Insertion.Ok(offset, "$indent$comment\n")
    }

    /** The slice of an editor document [apply] needs; the UI adapts the platform `Document` to it. */
    interface MarkerDocument {
        val text: String
        val writable: Boolean
        fun insert(offset: Int, text: String)
    }

    sealed interface Applied {
        /** The marker is in; [offset] is the start of its line, where the caret goes. */
        data class Inserted(val offset: Int) : Applied
        data class Refused(val message: String) : Applied
    }

    const val READ_ONLY = "The file is read-only; nothing was written"

    /**
     * [insertion] checked against [document]'s text as it is now, then inserted, in one step: a caller
     * running this inside one write command cannot see the file change between the check and the insert.
     * A read-only document is refused before anything is written.
     */
    fun apply(
        document: MarkerDocument,
        line: Int,
        expectedLine: String,
        filter: String?,
        reason: String,
        dialect: IgnoreMarkerDialect = IgnoreMarkerDialect.MUTATION_IGNORE,
    ): Applied {
        if (!document.writable) return Applied.Refused(READ_ONLY)
        return when (val result = insertion(document.text, line, expectedLine, filter, reason, dialect)) {
            is Insertion.Refused -> Applied.Refused(result.message)
            is Insertion.Ok -> {
                document.insert(result.offset, result.text)
                Applied.Inserted(result.offset)
            }
        }
    }

    private fun writable(side: String): Boolean =
        side == side.trim() && side.none { it in ",:*?\n\r" } && ARROW !in side

    private fun tokenDiff(source: String, editStart: Int, editEnd: Int, replacement: String): Pair<String, String> {
        val original = source.substring(editStart, editEnd)
        fun classAt(i: Int) = if (i < 0 || i >= source.length) null else charClass(source[i])
        val lead = listOfNotNull(original.firstOrNull(), replacement.firstOrNull())
        val leftClass = if (lead.isEmpty()) classAt(editStart) else charClass(lead.first())
        var start = editStart
        while (leftClass != null && classAt(start - 1) == leftClass) start--
        val tail = listOfNotNull(original.lastOrNull(), replacement.lastOrNull())
        val rightClass = if (tail.isEmpty()) classAt(editEnd - 1) else charClass(tail.first())
        var end = editEnd
        while (rightClass != null && classAt(end) == rightClass) end++
        val before = source.substring(start, editStart)
        val after = source.substring(editEnd, end)
        return "$before$original$after" to "$before$replacement$after"
    }

    /** Word or operator characters; null for anything that never joins a token. */
    private fun charClass(c: Char): TokenClass? = when {
        c in 'A'..'Z' || c in 'a'..'z' || c in DIGITS || c == '_' || c == '$' -> TokenClass.WORD
        c in OPERATORS -> TokenClass.OPERATOR
        else -> null
    }

    private enum class TokenClass { WORD, OPERATOR }
    private const val DIGITS = "0123456789"
    private const val OPERATORS = "<>=!&|+-*/%^~?"
}
