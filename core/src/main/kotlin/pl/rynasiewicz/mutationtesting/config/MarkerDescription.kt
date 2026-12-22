package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.JsonNode

/** Where the token a marker names comes from. */
enum class MarkerFilterSource {
    /** The `original→replacement` diff of the mutant's edit. */
    @JsonProperty("diff") DIFF,

    /** The mutator id the report gives. */
    @JsonProperty("mutatorId") MUTATOR_ID,

    /** The `ignoreMarkerFilter` the adapter puts on each mutant of its report. */
    @JsonProperty("adapter") ADAPTER,
}

/** Whether a filter may contain whitespace. */
enum class MarkerWhitespace {
    /** Spaces inside are fine; leading or trailing whitespace is not. */
    @JsonProperty("inner") INNER,

    /** No whitespace at all. */
    @JsonProperty("none") NONE,
}

/**
 * How an inline ignore marker is written and which filters it can name: the one description an adapter's
 * marker needs, so no tool's comment syntax is a branch in core (ADR 0001). The four
 * [IgnoreMarkerDialect] names stand for built-in descriptions ([of]); a descriptor or config may give a
 * description in full instead (`configVersion` 2, ADR 0006). Every parameter has a default so Jackson can
 * build it without a Kotlin module; the schema, not the defaults, says which fields are required.
 */
data class MarkerDescription(
    /** The comment up to where the filter goes, e.g. `// Stryker disable once`. */
    val commentPrefix: String = "",
    /** Between the filter (or the prefix) and the reason, e.g. ` : `. */
    val reasonSeparator: String = "",
    val filterSource: MarkerFilterSource = MarkerFilterSource.DIFF,
    /** True: a mutant without a usable filter gets no marker; false: the marker is written without a filter. */
    val filterRequired: Boolean = false,
    /** Characters a filter may not contain. */
    val forbiddenChars: String = "",
    val whitespace: MarkerWhitespace = MarkerWhitespace.NONE,
) {
    /** Whether [text] can stand as the filter. */
    fun allows(text: String): Boolean = text.isNotBlank() && allowsSide(text)

    /** Whether [text], possibly empty, holds nothing the description forbids; one side of a diff filter. */
    fun allowsSide(text: String): Boolean = text.none { it in forbiddenChars } && when (whitespace) {
        MarkerWhitespace.NONE -> text.none(Char::isWhitespace)
        MarkerWhitespace.INNER -> text == text.trim()
    }

    /** Why this description cannot be used, one text per problem; empty when it can. */
    fun problems(): List<String> = buildList {
        if (commentPrefix.isBlank() || commentPrefix.any { it == '\n' || it == '\r' }) add("commentPrefix must be one non-blank line")
        if (reasonSeparator.isEmpty() || reasonSeparator.isBlank() || reasonSeparator.any { it == '\n' || it == '\r' }) {
            add("reasonSeparator must be one line holding a non-space character")
        }
        val whitespaceBlocked = whitespace == MarkerWhitespace.NONE
        for (c in reasonSeparator.trim().toSet()) {
            if (c !in forbiddenChars && !(whitespaceBlocked && c.isWhitespace())) add("forbiddenChars must contain '$c', or a filter could end the filter early")
        }
        if (filterSource == MarkerFilterSource.DIFF) {
            for (c in listOf('→', '*')) if (c !in forbiddenChars) add("forbiddenChars must contain '$c' for a diff filter, which joins its two sides with → and writes * for a side it cannot hold")
        }
        for ((c, name) in listOf('\n' to "line break", '\r' to "line break")) {
            if (c !in forbiddenChars && !whitespaceBlocked) add("forbiddenChars must contain a $name, or whitespace must be none")
        }
    }.distinct()

    companion object {
        private const val ARROW = "→"
        private val REQUIRED = listOf("commentPrefix", "reasonSeparator", "filterSource")

        /** The description a dialect name stands for; the four bundled adapters' markers, byte for byte. */
        fun of(dialect: IgnoreMarkerDialect): MarkerDescription = when (dialect) {
            IgnoreMarkerDialect.MUTATION_IGNORE -> MarkerDescription(
                "// mutation-ignore next-line", " : ", MarkerFilterSource.DIFF,
                forbiddenChars = ",:*?\n\r$ARROW", whitespace = MarkerWhitespace.INNER,
            )
            IgnoreMarkerDialect.PIT -> MarkerDescription(
                "// mutation-ignore next-line", " : ", MarkerFilterSource.MUTATOR_ID, forbiddenChars = ",:",
            )
            IgnoreMarkerDialect.STRYKER -> MarkerDescription(
                "// Stryker disable once", " : ", MarkerFilterSource.ADAPTER, filterRequired = true, forbiddenChars = ",:",
            )
            IgnoreMarkerDialect.STRYKER_JS -> MarkerDescription(
                "// Stryker disable next-line", ": ", MarkerFilterSource.MUTATOR_ID, filterRequired = true, forbiddenChars = ",:",
            )
        }

        /** Problems of the inline description at [node] (a config or descriptor `ignoreMarker`), as texts; empty when [node] is absent or not yet well-formed (the schema reports that). */
        fun problemsOf(node: JsonNode?): List<String> {
            if (node == null || !node.isObject || !REQUIRED.all(node::has)) return emptyList()
            val parsed = try {
                ConfigJson.mapper.treeToValue(node, MarkerDescription::class.java)
            } catch (e: com.fasterxml.jackson.core.JsonProcessingException) {
                return emptyList()
            }
            return parsed.problems()
        }
    }
}
