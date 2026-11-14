package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.DynamicTest
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.controller.Location
import pl.rynasiewicz.mutationtesting.controller.Position
import java.nio.file.Files
import java.nio.file.Path

class IgnoreMarkerTest {
    /** Shared with the adapter's `ignore_marker_cases_test.dart`, which checks each marker matches its mutant. */
    private val cases: List<JsonNode> =
        ConfigJson.read(Files.readString(Path.of("../adapters/dart_mutant/test/support/ignore_marker_cases.json"))).toList()

    private fun pos(n: JsonNode) = Position(n["line"].asInt(), n["column"].asInt())

    private fun apply(document: String, result: IgnoreMarker.Insertion): String {
        val ok = result as IgnoreMarker.Insertion.Ok
        return document.substring(0, ok.offset) + ok.text + document.substring(ok.offset)
    }

    @TestFactory
    fun `the marker is inserted above the mutant's line with its indentation`() = cases.map { c ->
        DynamicTest.dynamicTest(c["name"].asText()) {
            val source = c["source"].asText()
            val location = Location(pos(c["location"]["start"]), pos(c["location"]["end"]))
            val filter = IgnoreMarker.filter(source, location, c["replacement"].asText())
            val line = location.start.line
            val result = IgnoreMarker.insertion(source, line, source.lines()[line - 1], filter, c["reason"].asText())
            assertEquals(c["expected"].asText(), apply(source, result))
        }
    }

    @Test
    fun `an empty or blank reason blocks the insertion`() {
        val source = "void f() {\n  g();\n}\n"
        listOf("", "   ").forEach {
            assertTrue(IgnoreMarker.insertion(source, 2, "  g();", null, it) is IgnoreMarker.Insertion.Refused)
        }
    }

    @Test
    fun `a reason spanning lines is written on one line`() {
        val source = "void f() {\n  g();\n}\n"
        val result = IgnoreMarker.insertion(source, 2, "  g();", null, "no\n  effect ")
        assertEquals("void f() {\n  // mutation-ignore next-line : no effect\n  g();\n}\n", apply(source, result))
    }

    @Test
    fun `a line that changed since the run is refused`() {
        val source = "void f() {\n  h();\n}\n"
        assertTrue(IgnoreMarker.insertion(source, 2, "  g();", null, "r") is IgnoreMarker.Insertion.Refused)
        assertTrue(IgnoreMarker.insertion(source, 9, "  g();", null, "r") is IgnoreMarker.Insertion.Refused)
    }

    @Test
    fun `both sides unwritable gives no filter`() {
        val source = "f(a, b, c);\n"
        // ", b" -> ", c": both sides hold a comma
        assertEquals(null, IgnoreMarker.filter(source, Location(Position(1, 4), Position(1, 7)), ", c"))
    }

    @Test
    fun `the action is offered on Survived rows only`() {
        val row = SurvivorRow("lib/a.dart", "lib/a.dart", "1", 1, 1, "m", "a", "b", noCoverage = false, reason = null)
        assertTrue(IgnoreMarker.offered(row))
        assertFalse(IgnoreMarker.offered(row.copy(noCoverage = true)))
        assertFalse(IgnoreMarker.offered(null))
    }
}
