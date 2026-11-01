package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.console.TargetTest

class ExplorerTestLinesTest {
    private val text = """
        import 'package:app/other.dart';

        void main() {
          test('unrelated', () {});
          test('CompassMath bearing', () {});
          expect(compass_math, isNotNull);
        }
    """.trimIndent()

    @Test
    fun `the first line naming the target wins, in PascalCase too`() {
        assertEquals(5, ExplorerTestLines.line(text, "lib/navigation/compass_math.dart"))
    }

    @Test
    fun `the name as written matches`() {
        assertEquals(2, ExplorerTestLines.line("x\nimport 'package:app/map/map_screen.dart';", "lib/map/map_screen.dart"))
    }

    @Test
    fun `nothing matching gives line 1`() {
        assertEquals(1, ExplorerTestLines.line(text, "lib/zzz.dart"))
    }

    @Test
    fun `a folder target matches on its folder name`() {
        assertEquals(2, ExplorerTestLines.line("a\nimport 'package:app/navigation/x.dart';", "lib/navigation"))
    }

    @Test
    fun `report lines win, text fills gaps, missing files drop, killers first`() {
        val files = mapOf("test/a_test.dart" to "x", "test/b_test.dart" to "y\n test('compass_math', () {});", "test/c_test.dart" to "z")
        val tests = ExplorerTestLines.resolve(
            "lib/navigation/compass_math.dart",
            discovered = listOf("test/a_test.dart", "test/b_test.dart", "test/gone_test.dart"),
            report = listOf(TargetTest("test/c_test.dart", 7, kills = 2), TargetTest("test/a_test.dart", null, kills = 1)),
            read = files::get,
        )
        assertEquals(
            listOf(OpenableTest("test/c_test.dart", 7, 2), OpenableTest("test/a_test.dart", 1, 1), OpenableTest("test/b_test.dart", 2, 0)),
            tests,
        )
    }
}
