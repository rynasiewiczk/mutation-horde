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
import java.nio.file.Files
import java.nio.file.Path

class IgnoreMarkerDialectTest {
    /** Shared with the PIT listener and the Stryker.NET adapter, which read back what each marker writes. */
    private val cases: List<JsonNode> =
        ConfigJson.read(Files.readString(Path.of("../adapters/ignore_marker_dialect_cases.json"))).toList()

    private fun dialect(name: String) = when (name) {
        "pit" -> IgnoreMarkerDialect.PIT
        "stryker" -> IgnoreMarkerDialect.STRYKER
        "stryker-js" -> IgnoreMarkerDialect.STRYKER_JS
        else -> IgnoreMarkerDialect.MUTATION_IGNORE
    }

    @TestFactory
    fun `each dialect writes its comment above the mutant's line`() = cases.map { c ->
        DynamicTest.dynamicTest(c["name"].asText()) {
            val source = c["source"].asText()
            val line = c["line"].asInt()
            val d = dialect(c["dialect"].asText())
            val filter = IgnoreMarker.filterFor(d, c["mutator"].asText(), null)
            val result = IgnoreMarker.insertion(source, line, source.lines()[line - 1], filter, c["reason"].asText(), d) as IgnoreMarker.Insertion.Ok
            assertEquals(c["expected"].asText(), source.substring(0, result.offset) + result.text + source.substring(result.offset))
        }
    }

    @Test
    fun `the default dialect is the mutation-ignore marker, unchanged`() {
        val source = "void f() {\n  g();\n}\n"
        val result = IgnoreMarker.insertion(source, 2, "  g();", "a→b", "why") as IgnoreMarker.Insertion.Ok
        assertEquals("  // mutation-ignore next-line a→b : why\n", result.text)
        assertEquals("a→b", IgnoreMarker.filterFor(IgnoreMarkerDialect.MUTATION_IGNORE, "ArithmeticOperator", "a→b"))
    }

    @Test
    fun `a Stryker mutator without a type token is not offered and cannot be written`() {
        val row = SurvivorRow("src/A.cs", "src/A.cs", "1", 1, 1, "Mystery mutation", "a", "b", noCoverage = false, reason = null)
        val ignores = setOf(Capability.IGNORES)
        assertFalse(IgnoreMarker.offered(row, ignores, IgnoreMarkerDialect.STRYKER))
        assertTrue(IgnoreMarker.offered(row, ignores, IgnoreMarkerDialect.PIT))
        assertTrue(IgnoreMarker.offered(row.copy(mutator = "Equality mutation"), ignores, IgnoreMarkerDialect.STRYKER))
        assertNull(IgnoreMarker.filterFor(IgnoreMarkerDialect.STRYKER, "Mystery mutation", null))
        assertTrue(IgnoreMarker.insertion("x\n", 1, "x", null, "why", IgnoreMarkerDialect.STRYKER) is IgnoreMarker.Insertion.Refused)
    }

    @Test
    fun `a StrykerJS mutator name is written as is, and a blank or spaced one is neither offered nor written`() {
        val row = SurvivorRow("src/a.ts", "src/a.ts", "1", 1, 1, "EqualityOperator", "a", "b", noCoverage = false, reason = null)
        val ignores = setOf(Capability.IGNORES)
        assertTrue(IgnoreMarker.offered(row, ignores, IgnoreMarkerDialect.STRYKER_JS))
        assertFalse(IgnoreMarker.offered(row.copy(mutator = "two words"), ignores, IgnoreMarkerDialect.STRYKER_JS))
        assertEquals("EqualityOperator", IgnoreMarker.filterFor(IgnoreMarkerDialect.STRYKER_JS, "EqualityOperator", null))
        assertNull(IgnoreMarker.filterFor(IgnoreMarkerDialect.STRYKER_JS, "", null))
        assertEquals("// Stryker disable next-line EqualityOperator: why", IgnoreMarker.preview("EqualityOperator", "why", IgnoreMarkerDialect.STRYKER_JS))
        assertTrue(IgnoreMarker.insertion("x\n", 1, "x", null, "why", IgnoreMarkerDialect.STRYKER_JS) is IgnoreMarker.Insertion.Refused)
    }

    @TestFactory
    fun `every Stryker display name maps to the type in the shared cases`() =
        ConfigJson.read(Files.readString(Path.of("../adapters/stryker_net/mutator_type_cases.json"))).toList().map { c ->
            DynamicTest.dynamicTest(c["name"].asText().ifEmpty { "(blank)" }) {
                assertEquals(c["type"].takeUnless { it.isNull }?.asText(), StrykerMutatorTypes.token(c["name"].asText()))
            }
        }

    @Test
    fun `PIT writes no filter for a blank or spaced mutator name`() {
        assertNull(IgnoreMarker.filterFor(IgnoreMarkerDialect.PIT, "", null))
        assertNull(IgnoreMarker.filterFor(IgnoreMarkerDialect.PIT, "two words", null))
    }

    @Test
    fun `display names map to Stryker types, exact names and the known aliases`() {
        assertEquals("Arithmetic", StrykerMutatorTypes.token("Arithmetic mutation"))
        assertEquals("Equality", StrykerMutatorTypes.token("Equality mutation"))
        assertEquals("Linq", StrykerMutatorTypes.token("Linq method mutation"))
        assertEquals("NullCoalescing", StrykerMutatorTypes.token("Null coalescing mutation"))
        assertEquals("Conditional", StrykerMutatorTypes.token("Conditional (true) mutation"))
        assertEquals("Conditional", StrykerMutatorTypes.token("Conditional (false) mutation"))
        assertEquals("Assignment", StrykerMutatorTypes.token("AddAssignmentExpression to SubtractAssignmentExpression mutation"))
        assertNull(StrykerMutatorTypes.token("Something else"))
    }

    @Test
    fun `an unwritable StrykerJS mutator name is visible but disabled with the reason`() {
        val row = SurvivorRow("src/a.ts", "src/a.ts", "1", 1, 1, "EqualityOperator", "a", "b", noCoverage = false, reason = null)
        assertNull(IgnoreMarker.unavailableReason(row, IgnoreMarkerDialect.STRYKER_JS))
        listOf("", "a b", "a,b", "a:b").forEach { name ->
            val bad = row.copy(mutator = name)
            val reason = IgnoreMarker.unavailableReason(bad, IgnoreMarkerDialect.STRYKER_JS)
            assertEquals(IgnoreMarker.noMutatorName(name), reason)
            assertTrue(reason!!.contains("\"${name.ifEmpty { "<blank>" }}\""))
            assertTrue(IgnoreMarker.visible(bad, setOf(Capability.IGNORES)))
        }
        assertFalse(IgnoreMarker.visible(row.copy(noCoverage = true), setOf(Capability.IGNORES)))
        assertFalse(IgnoreMarker.visible(row, emptySet()))
    }
}
