package pl.rynasiewicz.mutationtesting.decoration

import pl.rynasiewicz.mutationtesting.controller.Location

/**
 * The original-vs-mutated view of one mutant: the source lines the mutant spans, and the same lines
 * with its replacement spliced in. Plain text only, so the popup and tests share one rule.
 */
sealed interface MutantDiff {
    /** [before] and [after] are whole source lines; [after] is empty when the replacement removed every line. */
    data class Changed(val before: List<String>, val after: List<String>) : MutantDiff {
        /** A unified-style rendering: removed lines prefixed `- `, added lines `+ `. */
        fun text(): String = (before.map { "- $it" } + after.map { "+ $it" }).joinToString("\n")
    }

    /** The source no longer holds what the run mutated, so a diff would mislead. */
    data object SourceChanged : MutantDiff {
        const val TEXT = "Source changed since the run: run the file again to see this mutant's diff."
    }

    companion object {
        /**
         * [source] is the current document text; [recordedOriginal] the mutated code as the run
         * recorded it, compared ignoring line breaks and indentation. A null [replacement] is a
         * statement removal.
         */
        fun of(source: CharSequence, location: Location, replacement: String?, recordedOriginal: String): MutantDiff {
            val text = source.toString().replace("\r\n", "\n")
            val lines = text.split('\n')
            val first = location.start.line
            val last = location.end.line
            if (first < 1 || last < first || last > lines.size) return SourceChanged
            val range = DocumentRanges.range(text, location)
            val current = text.substring(range.first, range.last + 1)
            if (oneLine(current) != oneLine(recordedOriginal)) return SourceChanged
            val before = lines.subList(first - 1, last)
            val lineStart = text.split('\n').take(first - 1).sumOf { it.length + 1 }
            val prefix = text.substring(lineStart, range.first)
            val lastLineEnd = lineStart + before.sumOf { it.length + 1 } - 1
            val suffix = text.substring(range.last + 1, lastLineEnd)
            val mutated = prefix + replacement.orEmpty() + suffix
            val after = if (replacement.isNullOrEmpty() && mutated.isBlank()) emptyList() else mutated.split('\n')
            return Changed(before, after)
        }

        private fun oneLine(text: String) = text.lines().joinToString(" ") { it.trim() }.trim()
    }
}
