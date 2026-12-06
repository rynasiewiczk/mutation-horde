package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.IgnoreMarkerDialect
import pl.rynasiewicz.mutationtesting.config.MarkerDescription
import pl.rynasiewicz.mutationtesting.config.MarkerFilterSource
import pl.rynasiewicz.mutationtesting.controller.Location
import pl.rynasiewicz.mutationtesting.decoration.DocumentRanges

/**
 * The "Ignore..." action's text: a marker above a survivor's line, shaped by the adapter's
 * [MarkerDescription] (prefix, reason separator, where the filter comes from, which characters it may not
 * hold); no tool's syntax is a branch here (ADR 0027). A diff filter is written the way the dart_mutant
 * adapter reads a mutant's diff (`ignore_match.dart` `tokenDiffParts`), so the marker matches the mutant it
 * was written for; `test/support/ignore_marker_cases.json` holds cases both sides check.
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

    /** The marker when none is described: the mutation-ignore one. */
    val DEFAULT: MarkerDescription = MarkerDescription.of(IgnoreMarkerDialect.MUTATION_IGNORE)

    /** Why a visible "Ignore..." is disabled for [row] under [marker], or null when a marker can be written. */
    fun unavailableReason(row: SurvivorRow, marker: MarkerDescription): String? {
        if (!marker.filterRequired) return null
        return when (marker.filterSource) {
            MarkerFilterSource.DIFF -> if (row.ignoreTarget.diffFilter(marker) != null) null else NO_FILTER
            MarkerFilterSource.MUTATOR_ID -> when {
                row.mutator.isBlank() -> blankMutator()
                !marker.allows(row.mutator) -> forbidden(row.mutator, marker)
                else -> null
            }
            MarkerFilterSource.ADAPTER -> when {
                row.ignoreMarkerFilter == null || row.ignoreMarkerFilter.isBlank() ->
                    if (row.markerFiltersReported) unknownMutator(row.mutator) else olderReport()
                !marker.allows(row.ignoreMarkerFilter) -> forbidden(row.ignoreMarkerFilter, marker)
                else -> null
            }
        }
    }

    /** Whether "Ignore..." is both shown and enabled for [row]. */
    fun offered(row: SurvivorRow?, capabilities: Set<Capability>, marker: MarkerDescription = DEFAULT): Boolean =
        row != null && visible(row, capabilities) && unavailableReason(row, marker) == null

    /**
     * What goes after the prefix for [row] under [marker]: the diff filter ([diffFilter], from [Target.diffFilter]),
     * the mutator id, or the adapter-supplied [markerFilter] (`ignoreMarkerFilter` on the report's mutant). Null
     * when the source gives none the description allows.
     */
    fun filterFor(marker: MarkerDescription, mutator: String, diffFilter: String?, markerFilter: String?): String? = when (marker.filterSource) {
        MarkerFilterSource.DIFF -> diffFilter
        MarkerFilterSource.MUTATOR_ID -> mutator.takeIf(marker::allows)
        MarkerFilterSource.ADAPTER -> markerFilter?.takeIf(marker::allows)
    }

    /** [filterFor] for a survivor row. */
    fun filterFor(marker: MarkerDescription, row: SurvivorRow): String? =
        filterFor(marker, row.mutator, row.ignoreTarget.diffFilter(marker), row.ignoreMarkerFilter)

    /**
     * Where a marker for a mutant goes ([line], 1-based) and the two sides of its diff, each widened to whole
     * tokens (null for none); which of them can be written is up to the description ([diffFilter]).
     */
    data class Target(val line: Int, val original: String?, val widened: String?) {
        /** `original→replacement` for [marker]; a side its forbidden characters rule out becomes `*`, and with neither side writable there is no filter. */
        fun diffFilter(marker: MarkerDescription): String? {
            val left = original?.takeIf(marker::allowsSide)
            val right = widened?.takeIf(marker::allowsSide)
            return if (left == null && right == null) null else "${left ?: "*"}$ARROW${right ?: "*"}"
        }
    }

    /**
     * The marker target for the mutant replacing [location] of [source] with [replacement]. Like
     * the adapter (`diff.dart` `minimalEdit`), the edit is first trimmed to its minimal span over the
     * whole file, so a report location wider than the change still gives the adapter's line and diff.
     * The two sides are `original` and `replacement` widened to whole tokens; [Target.diffFilter] joins
     * them for a description.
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
        return Target(source.substring(0, start).count { it == '\n' } + 1, original, widened)
    }

    const val MAX_REASON = 120
    const val NEEDS_REASON = "Enter a reason"
    const val NO_FILTER = "Can't add an ignore marker: no filter could be written for this mutant"
    private const val CANT = "Can't add an ignore marker"

    /** Cause (a): the report has no `ignoreMarkerFilter` on any mutant, as from an adapter that predates the field. */
    fun olderReport() = "$CANT: this report has no marker filters (an older adapter wrote it); run the target again to turn Ignore on"

    /** Cause (b): the adapter sent filters for other mutants but none for this one. */
    fun unknownMutator(mutator: String) = "$CANT: the adapter has no marker filter for the mutator \"${mutator.ifEmpty { "<blank>" }}\""

    /** Cause (c): the filter holds a character the marker cannot carry. */
    fun forbidden(filter: String, marker: MarkerDescription): String {
        val chars = marker.forbiddenChars.map { if (it == '\n' || it == '\r') "a line break" else "'$it'" }.distinct()
        val what = (chars + listOfNotNull("whitespace".takeIf { marker.whitespace == pl.rynasiewicz.mutationtesting.config.MarkerWhitespace.NONE })).joinToString(", ")
        return "$CANT: \"$filter\" cannot be written in the comment (it may not contain $what)"
    }

    /** Cause (d): the mutator name is blank. */
    fun blankMutator() = "$CANT: the mutator name is blank"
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
        marker: MarkerDescription = DEFAULT,
        refusal: String? = null,
    ): String? = (insertion(document, line, expectedLine, filter, "x", marker, refusal) as? Insertion.Refused)?.message

    /** The comment [insertion] would write (without indentation), with a placeholder while [reason] is blank. */
    fun preview(filter: String?, reason: String, marker: MarkerDescription = DEFAULT): String =
        comment(marker, filter, oneLine(reason).ifEmpty { "<reason>" })

    private fun comment(marker: MarkerDescription, filter: String?, text: String): String =
        marker.commentPrefix + filter?.let { " $it" }.orEmpty() + marker.reasonSeparator + text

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
        marker: MarkerDescription = DEFAULT,
        refusal: String? = null,
    ): Insertion {
        validateReason(reason)?.let { return Insertion.Refused(it) }
        val oneLine = oneLine(reason)
        val lines = document.split('\n')
        if (line < 1 || line > lines.size || lines[line - 1].removeSuffix("\r") != expectedLine.removeSuffix("\r")) {
            return Insertion.Refused(FILE_CHANGED)
        }
        val offset = lines.take(line - 1).sumOf { it.length + 1 }
        val indent = lines[line - 1].takeWhile { it == ' ' || it == '\t' }
        if (filter == null && marker.filterRequired) return Insertion.Refused(refusal ?: NO_FILTER)
        val comment = comment(marker, filter, oneLine)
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
        marker: MarkerDescription = DEFAULT,
        refusal: String? = null,
    ): Applied {
        if (!document.writable) return Applied.Refused(READ_ONLY)
        return when (val result = insertion(document.text, line, expectedLine, filter, reason, marker, refusal)) {
            is Insertion.Refused -> Applied.Refused(result.message)
            is Insertion.Ok -> {
                document.insert(result.offset, result.text)
                Applied.Inserted(result.offset)
            }
        }
    }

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
