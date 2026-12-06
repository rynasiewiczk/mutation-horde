package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.DynamicTest
import pl.rynasiewicz.mutationtesting.config.Capability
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
            val target = IgnoreMarker.target(source, location, c["replacement"].asText())
            val result = IgnoreMarker.insertion(source, target.line, source.lines()[target.line - 1], target.diffFilter(IgnoreMarker.DEFAULT), c["reason"].asText())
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
        val source = "x ? a : b;\n"
        // "?" -> ":": neither side fits the marker grammar
        assertEquals(null, IgnoreMarker.target(source, Location(Position(1, 3), Position(1, 4)), ":").diffFilter(IgnoreMarker.DEFAULT))
    }

    @Test
    fun `the action is offered on Survived rows of an adapter declaring ignores`() {
        val row = SurvivorRow("lib/a.dart", "lib/a.dart", "1", 1, 1, "m", "a", "b", noCoverage = false, reason = null)
        val ignores = setOf(Capability.IGNORES)
        assertTrue(IgnoreMarker.offered(row, ignores))
        assertFalse(IgnoreMarker.offered(row.copy(noCoverage = true), ignores))
        assertFalse(IgnoreMarker.offered(null, ignores))
    }

    @Test
    fun `an adapter without ignores is never offered the action, for a Survived or a NoCoverage row`() {
        val row = SurvivorRow("lib/a.dart", "lib/a.dart", "1", 1, 1, "m", "a", "b", noCoverage = false, reason = null)
        val others = setOf(Capability.FILE_TARGET, Capability.AUDIT, Capability.MUTANT_TARGET)
        listOf(row, row.copy(noCoverage = true)).forEach { assertFalse(IgnoreMarker.offered(it, others)) }
        assertFalse(IgnoreMarker.offered(row, emptySet()))
    }

    private class FakeDocument(override var text: String, override val writable: Boolean = true) : IgnoreMarker.MarkerDocument {
        var inserts = 0
        override fun insert(offset: Int, text: String) {
            inserts++
            this.text = this.text.substring(0, offset) + text + this.text.substring(offset)
        }
    }

    @Test
    fun `apply on a line that no longer matches inserts nothing and says the file changed`() {
        val doc = FakeDocument("void f() {\n  h();\n}\n")
        val result = IgnoreMarker.apply(doc, 2, "  g();", null, "r")
        assertTrue(result is IgnoreMarker.Applied.Refused && "changed" in result.message, result.toString())
        assertEquals(0, doc.inserts)
    }

    @Test
    fun `apply on a read-only document inserts nothing and says it is read-only`() {
        val doc = FakeDocument("void f() {\n  g();\n}\n", writable = false)
        val result = IgnoreMarker.apply(doc, 2, "  g();", null, "r")
        assertTrue(result is IgnoreMarker.Applied.Refused && "read-only" in result.message, result.toString())
        assertEquals(0, doc.inserts)
    }

    @Test
    fun `apply on a matching line inserts the indented marker once and points at its line start`() {
        val doc = FakeDocument("void f() {\n  g();\n}\n")
        val result = IgnoreMarker.apply(doc, 2, "  g();", null, "why") as IgnoreMarker.Applied.Inserted
        assertEquals("void f() {\n  // mutation-ignore next-line : why\n  g();\n}\n", doc.text)
        assertEquals(1, doc.inserts)
        assertEquals(11, result.offset)
    }

    @Test
    fun `apply reads the document when it runs, so an edit after the dialog opened makes it stale`() {
        val doc = FakeDocument("void f() {\n  g();\n}\n")
        val seenWhenDialogOpened = doc.text
        doc.text = "void f() {\n  g(1);\n}\n"
        assertTrue(IgnoreMarker.insertion(seenWhenDialogOpened, 2, "  g();", null, "r") is IgnoreMarker.Insertion.Ok)
        assertTrue(IgnoreMarker.apply(doc, 2, "  g();", null, "r") is IgnoreMarker.Applied.Refused)
        assertEquals(0, doc.inserts)
    }
}
