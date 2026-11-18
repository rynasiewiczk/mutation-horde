package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.annotation.JsonValue
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import com.fasterxml.jackson.databind.deser.std.StdDeserializer

class NamingException(message: String) : IllegalArgumentException(message)

/**
 * A `tests.naming` entry: a string is a test-side pattern paired with any source by the placeholders
 * both share; an object pairs a source-side pattern with a test-side one.
 */
@JsonDeserialize(using = NamingEntry.Reader::class)
data class NamingEntry(val source: String? = null, val test: String) {
    /** Written back in the form it was read in. */
    @JsonValue
    fun json(): Any = source?.let { mapOf(SOURCE_KEY to it, TEST_KEY to test) } ?: test

    /** The entry as written, for provenance. */
    val label: String get() = listOfNotNull(source, test).joinToString(ARROW)

    class Reader : StdDeserializer<NamingEntry>(NamingEntry::class.java) {
        override fun deserialize(parser: JsonParser, context: DeserializationContext): NamingEntry {
            val node: JsonNode = parser.codec.readTree(parser)
            return if (node.isTextual) NamingEntry(test = node.asText()) else NamingEntry(node.path(SOURCE_KEY).textValue(), node.path(TEST_KEY).asText())
        }
    }

    private companion object {
        /** The object form's keys equal the property names. */
        val SOURCE_KEY = NamingEntry::source.name
        val TEST_KEY = NamingEntry::test.name
        const val ARROW = " -> "
    }
}

/**
 * A naming pattern: literal text with `{dir}` (any path, possibly empty; an empty one takes its `/`
 * with it), `{name}` (one path segment) and `{ext}` (one segment without a dot, so `{name}` keeps
 * the inner dots of a name like `a.b.c`). Matching is by hand, not by regex, so a pattern from config never
 * becomes regex syntax.
 */
class NamingPattern private constructor(val text: String, private val tokens: List<Token>) {
    private sealed interface Token {
        data class Literal(val text: String) : Token
        data class Hole(val name: String) : Token
    }

    val placeholders: Set<String> = tokens.filterIsInstance<Token.Hole>().map { it.name }.toSet()

    /** The placeholder values that make [subject] fit the pattern, or null if none do. */
    fun match(subject: String): Map<String, String>? = match(0, 0, subject, emptyMap())

    private fun match(ti: Int, si: Int, subject: String, bound: Map<String, String>): Map<String, String>? {
        if (ti == tokens.size) return bound.takeIf { si == subject.length }
        return when (val token = tokens[ti]) {
            is Token.Literal -> {
                val previous = tokens.getOrNull(ti - 1)
                val skipsSeparator = previous == Token.Hole(DIR) && bound[DIR]!!.isEmpty() && token.text.startsWith(SEPARATOR)
                val literal = if (skipsSeparator) token.text.substring(SEPARATOR.length) else token.text
                if (subject.startsWith(literal, si)) match(ti + 1, si + literal.length, subject, bound) else null
            }
            is Token.Hole -> (si..subject.length).asSequence()
                .map { subject.substring(si, it) }
                .takeWhile { token.name == DIR || SEPARATOR !in it }
                .filter { allowed(token.name, it) && bound[token.name].let { prior -> prior == null || prior == it } }
                .firstNotNullOfOrNull { match(ti + 1, si + it.length, subject, bound + (token.name to it)) }
        }
    }

    private fun allowed(name: String, value: String) = when (name) {
        DIR -> !value.endsWith(SEPARATOR)
        EXT -> value.isNotEmpty() && DOT !in value
        else -> value.isNotEmpty()
    }

    override fun toString() = text

    companion object {
        const val DIR = "dir"
        const val NAME = "name"
        const val EXT = "ext"
        val PLACEHOLDERS = setOf(DIR, NAME, EXT)
        private const val SEPARATOR = "/"
        private const val DOT = "."

        fun parse(text: String): NamingPattern {
            val tokens = mutableListOf<Token>()
            var i = 0
            while (i < text.length) {
                val open = text.indexOf('{', i)
                if (open < 0) {
                    tokens += Token.Literal(text.substring(i))
                    break
                }
                if (open > i) tokens += Token.Literal(text.substring(i, open))
                val close = text.indexOf('}', open)
                if (close < 0) throw NamingException("Unclosed placeholder in naming pattern $text")
                val name = text.substring(open + 1, close)
                if (name !in PLACEHOLDERS) throw NamingException("Unknown naming placeholder {$name} in $text; use {$DIR}, {$NAME} or {$EXT}")
                tokens += Token.Hole(name)
                i = close + 1
            }
            return NamingPattern(text, tokens)
        }
    }
}

/** Naming presets, shipped as data resources with the shape of a `tests` object. */
object NamingPresets {
    private const val INDEX = "/presets/naming.json"
    private const val DIRECTORY = "/presets/naming/"
    private const val EXTENSION = ".json"

    /** The shipped preset names, from the index resource next to the presets. */
    val NAMES: List<String> by lazy {
        ConfigJson.read(NamingPresets::class.java.getResource(INDEX)!!.readText()).map { it.asText() }
    }

    fun load(name: String): TestFiles? = name.takeIf { it in NAMES }
        ?.let { NamingPresets::class.java.getResource(DIRECTORY + it + EXTENSION) }
        ?.let { ConfigJson.mapper.readValue(it, TestFiles::class.java) }

    /** The naming entries in effect: an explicit `naming` replaces the preset's whole. */
    fun naming(tests: TestFiles?): List<NamingEntry> = tests?.naming
        ?: tests?.preset?.let { name -> load(name)?.naming ?: throw NamingException("Unknown naming preset \"$name\"; known: ${NAMES.joinToString()}") }
        ?: emptyList()
}
