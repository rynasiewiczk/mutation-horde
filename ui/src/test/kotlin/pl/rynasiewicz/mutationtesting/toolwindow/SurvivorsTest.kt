package pl.rynasiewicz.mutationtesting.toolwindow

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.model.Survivor
import java.nio.file.Path

class SurvivorsTest {
    private fun s(file: String, line: Int, column: Int = 1) = Survivor(file, line, column, "M", "r", "d")

    @Test
    fun `grouped by file, files and lines in order`() {
        val groups = groupSurvivors(
            listOf(s("lib/b.dart", 9), s("lib/a.dart", 30), s("lib/b.dart", 2), s("lib/a.dart", 4, 7), s("lib/a.dart", 4, 2)),
        )
        assertEquals(listOf("lib/a.dart", "lib/b.dart"), groups.map { it.file })
        assertEquals(listOf(4 to 2, 4 to 7, 30 to 1), groups[0].survivors.map { it.line to it.column })
        assertEquals(listOf(2, 9), groups[1].survivors.map { it.line })
    }

    @Test
    fun `no survivors, no groups`() {
        assertEquals(emptyList<SurvivorGroup>(), groupSurvivors(emptyList()))
    }

    @Test
    fun `file resolved against the app root`() {
        assertEquals(Path.of("C:/repo/mobile/app/lib/x/y.dart"), survivorPath(Path.of("C:/repo/mobile/app"), "lib/x/y.dart"))
    }

    @Test
    fun `editor position is zero based`() {
        assertEquals(11 to 2, editorPosition(s("lib/a.dart", 12, 3)))
        assertEquals(0 to 0, editorPosition(s("lib/a.dart", 0, 0)))
    }

    @Test
    fun `survivor label`() {
        assertEquals("12:3  ArithmeticOperator -> -", survivorLabel(Survivor("lib/a.dart", 12, 3, "ArithmeticOperator", "-", "d")))
    }

    @Test
    fun `details carry the full multi-line description`() {
        val d = survivorDetails(Survivor("lib/a.dart", 3, 5, "Op", "a - b", "line one\nline two"))
        assertEquals("lib/a.dart:3:5\n\nMutator:     Op\nReplacement: a - b\n\nline one\nline two", d)
    }

    @Test
    fun `group details list every survivor`() {
        val d = groupDetails(SurvivorGroup("lib/a.dart", listOf(s("lib/a.dart", 1), s("lib/a.dart", 2))))
        assert(d.startsWith("lib/a.dart: 2 survivor(s)") && d.contains("lib/a.dart:1:1") && d.contains("lib/a.dart:2:1"))
    }
}

class SurvivorActionsTest {
    private val s = Survivor("lib/x/foo.dart", 12, 3, "BinaryOp", "a - b", "changed + to -")

    @Test
    fun `tests named after the file are picked`() {
        assertEquals(
            listOf("test/x/foo_test.dart"),
            survivorTests(s, listOf("test/x/bar_test.dart", "test/x/foo_test.dart", "test/x/foo_bar_test.dart")),
        )
    }

    @Test
    fun `no name match falls back to every related test`() {
        assertEquals(listOf("test/a_test.dart", "test/b_test.dart"), survivorTests(s, listOf("test/a_test.dart", "test/b_test.dart")))
    }

    @Test
    fun `prompt carries location, mutation, source and tests`() {
        val p = survivorPrompt(s, listOf("test/x/foo_test.dart"), "  return a + b;  ")
        listOf("lib/x/foo.dart:12:3", "Source line: return a + b;", "BinaryOp", "a - b", "changed + to -", "- test/x/foo_test.dart")
            .forEach { assert(it in p) { "missing '$it' in:\n$p" } }
    }

    @Test
    fun `prompt without tests or source says so`() {
        val p = survivorPrompt(s, emptyList(), null)
        assert("(none found)" in p)
        assert("Source line" !in p)
    }

    private val testFile = """
        import 'package:app/a.dart';

        void main() {
          test('formats a date', () {
            expect(formatDate(d), '1 Jan');
          });

          testWidgets('ranks by distance', (tester) async {
            expect(rankByDistance(points, origin).first, near);
          });
        }
    """.trimIndent().lines()

    @Test
    fun `opens the test that uses the most names from the mutated line`() {
        assertEquals(7, testLineFor("  return rankByDistance(points, origin);", testFile))
        assertEquals(3, testLineFor("final s = formatDate(date);", testFile))
    }

    @Test
    fun `falls back to the first test, then to the top`() {
        assertEquals(3, testLineFor("unrelated();", testFile))
        assertEquals(3, testLineFor(null, testFile))
        assertEquals(0, testLineFor("x", listOf("void main() {}")))
    }
}
