package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.IgnoreMarkerDialect
import pl.rynasiewicz.mutationtesting.config.MarkerDescription
import pl.rynasiewicz.mutationtesting.config.MarkerFilterSource
import java.nio.file.Files
import java.nio.file.Path

class IgnoreMarkerDialectTest {
    /** Shared with the PIT listener and the Stryker.NET adapter, which read back what each marker writes. */
    private val cases: List<JsonNode> =
        ConfigJson.read(Files.readString(Path.of("../adapters/ignore_marker_dialect_cases.json"))).toList()

    private fun marker(name: String) = MarkerDescription.of(
        when (name) {
            "pit" -> IgnoreMarkerDialect.PIT
            "stryker" -> IgnoreMarkerDialect.STRYKER
            "stryker-js" -> IgnoreMarkerDialect.STRYKER_JS
            else -> IgnoreMarkerDialect.MUTATION_IGNORE
        },
    )

    private val stryker = MarkerDescription.of(IgnoreMarkerDialect.STRYKER)
    private val strykerJs = MarkerDescription.of(IgnoreMarkerDialect.STRYKER_JS)
    private val pit = MarkerDescription.of(IgnoreMarkerDialect.PIT)
    private val ignores = setOf(Capability.IGNORES)
    private fun row(mutator: String, filter: String? = null, reported: Boolean = false) =
        SurvivorRow("src/a", "src/a", "1", 1, 1, mutator, "a", "b", noCoverage = false, reason = null, ignoreMarkerFilter = filter, markerFiltersReported = reported)

    @TestFactory
    fun `each description writes its comment above the mutant's line`() = cases.map { c ->
        DynamicTest.dynamicTest(c["name"].asText()) {
            val source = c["source"].asText()
            val line = c["line"].asInt()
            val d = marker(c["dialect"].asText())
            val filter = IgnoreMarker.filterFor(d, c["mutator"].asText(), null, c["markerFilter"]?.asText())
            val result = IgnoreMarker.insertion(source, line, source.lines()[line - 1], filter, c["reason"].asText(), d) as IgnoreMarker.Insertion.Ok
            assertEquals(c["expected"].asText(), source.substring(0, result.offset) + result.text + source.substring(result.offset))
        }
    }

    @Test
    fun `the default is the mutation-ignore marker, unchanged`() {
        val source = "void f() {\n  g();\n}\n"
        val result = IgnoreMarker.insertion(source, 2, "  g();", "a→b", "why") as IgnoreMarker.Insertion.Ok
        assertEquals("  // mutation-ignore next-line a→b : why\n", result.text)
        assertEquals("a→b", IgnoreMarker.filterFor(IgnoreMarker.DEFAULT, "ArithmeticOperator", "a→b", null))
    }

    @Test
    fun `a made-up fifth description writes and refuses by its own rules`() {
        val fifth = MarkerDescription("# lint-ignore", " -- ", MarkerFilterSource.ADAPTER, filterRequired = true, forbiddenChars = "-,;")
        val source = "x = 1\n"
        val ok = IgnoreMarker.insertion(source, 1, "x = 1", IgnoreMarker.filterFor(fifth, "M", null, "RULE_7"), "why", fifth) as IgnoreMarker.Insertion.Ok
        assertEquals("# lint-ignore RULE_7 -- why\n", ok.text)
        assertNull(IgnoreMarker.filterFor(fifth, "M", null, "A-B"))
        assertNull(IgnoreMarker.filterFor(fifth, "M", null, "A B"))
        assertEquals(IgnoreMarker.forbidden("A-B"), IgnoreMarker.unavailableReason(row("M", "A-B", true), fifth))
        assertEquals("# other RULE_7: why", IgnoreMarker.preview("RULE_7", "why", fifth.copy(commentPrefix = "# other", reasonSeparator = ": ")))
    }

    @Test
    fun `a description that takes the adapter filter with a non-Stryker prefix and source id works`() {
        val d = MarkerDescription("-- noqa", " # ", MarkerFilterSource.MUTATOR_ID, forbiddenChars = "#", whitespace = pl.rynasiewicz.mutationtesting.config.MarkerWhitespace.NONE)
        assertEquals("-- noqa EQ # why", IgnoreMarker.preview(IgnoreMarker.filterFor(d, "EQ", null, null), "why", d))
    }

    @Test
    fun `the diff filter's forbidden characters come from the description`() {
        val target = IgnoreMarker.Target(1, "a;b", "c")
        assertEquals("a;b→c", target.diffFilter(IgnoreMarker.DEFAULT))
        val strict = IgnoreMarker.DEFAULT.copy(forbiddenChars = IgnoreMarker.DEFAULT.forbiddenChars + ";")
        assertEquals("*→c", target.diffFilter(strict))
    }

    @Test
    fun `every cause has its own text, identical from unavailableReason and insertion`() {
        val causes = mapOf(
            "a older report" to Triple(stryker, row("Mystery mutation"), IgnoreMarker.olderReport()),
            "b unknown mutator" to Triple(stryker, row("Mystery mutation", reported = true), IgnoreMarker.unknownMutator("Mystery mutation")),
            "c forbidden char" to Triple(stryker, row("Equality mutation", "Equal,ity", true), IgnoreMarker.forbidden("Equal,ity")),
            "d blank mutator" to Triple(strykerJs, row(""), IgnoreMarker.blankMutator()),
            "c js forbidden" to Triple(strykerJs, row("two words"), IgnoreMarker.forbidden("two words")),
        )
        assertEquals(causes.size, causes.values.map { it.third }.toSet().size)
        for ((name, c) in causes) {
            val (d, r, text) = c
            val reason = IgnoreMarker.unavailableReason(r, d)
            assertEquals(text, reason, name)
            val filter = IgnoreMarker.filterFor(d, r)
            val refused = IgnoreMarker.insertion("x\n", 1, "x", filter, "why", d, reason) as IgnoreMarker.Insertion.Refused
            assertEquals(reason, refused.message, name)
            assertFalse(IgnoreMarker.offered(r, ignores, d), name)
            assertTrue(IgnoreMarker.visible(r, ignores), name)
        }
        assertTrue(IgnoreMarker.olderReport().contains("older version"))
    }

    @Test
    fun `an optional filter the description forbids is refused, never widened to the whole line`() {
        for (id in listOf("A,B", "A:B", "A B")) {
            val r = row(id)
            val reason = IgnoreMarker.unavailableReason(r, pit)
            assertEquals(IgnoreMarker.forbidden(id), reason, id)
            val refused = IgnoreMarker.insertion("x\n", 1, "x", IgnoreMarker.filterFor(pit, r), "why", pit, reason)
            assertTrue(refused is IgnoreMarker.Insertion.Refused, id)
        }
        assertNull(IgnoreMarker.unavailableReason(row(""), pit))
        val blank = IgnoreMarker.insertion("x\n", 1, "x", null, "why", pit, null) as IgnoreMarker.Insertion.Ok
        assertEquals("// mutation-ignore next-line : why\n", blank.text)
        val valid = IgnoreMarker.insertion("x\n", 1, "x", IgnoreMarker.filterFor(pit, row("NEGATE_CONDITIONALS")), "why", pit) as IgnoreMarker.Insertion.Ok
        assertEquals("// mutation-ignore next-line NEGATE_CONDITIONALS : why\n", valid.text)
    }

    @Test
    fun `a usable filter is offered, and PIT never refuses`() {
        assertTrue(IgnoreMarker.offered(row("Mystery", "Equality", true), ignores, stryker))
        assertTrue(IgnoreMarker.offered(row("EqualityOperator"), ignores, strykerJs))
        assertTrue(IgnoreMarker.offered(row(""), ignores, pit))
        assertNull(IgnoreMarker.filterFor(pit, "", null, null))
        assertNull(IgnoreMarker.filterFor(pit, "two words", null, null))
        assertEquals("// Stryker disable next-line EqualityOperator: why", IgnoreMarker.preview("EqualityOperator", "why", strykerJs))
        assertNull(IgnoreMarker.filterFor(stryker, "Equality mutation", null, "  "))
    }
}
