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

class ExplorerMatrixLinesTest {
    private fun matrix(vararg mutants: String, tests: String = """{"id":"a","name":"ta"},{"id":"b","name":"tb"},{"id":"c","name":"tc"}"""): pl.rynasiewicz.mutationtesting.report.TestMatrix {
        val m = mutants.joinToString()
        return pl.rynasiewicz.mutationtesting.report.TestMatrix.of(
            pl.rynasiewicz.mutationtesting.report.MutationReport.read(
                """{"schemaVersion":"2","thresholds":{"high":80,"low":60},"testFiles":{"t.dart":{"tests":[$tests]}},
                "files":{"lib/a.dart":{"language":"dart","source":"x","mutants":[$m]}}}""",
            ),
        )
    }

    private fun mutant(status: String, covered: String, killed: String?) =
        """{"id":"1","mutatorName":"M","status":"$status","location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}},"coveredBy":[$covered]${killed?.let { ""","killedBy":[$it]""" } ?: ""}}"""

    @org.junit.jupiter.api.Test
    fun `lists killers then never-kills with covering and idle tests`() {
        val lines = ExplorerTestLines.matrixLines(matrix(mutant("Killed", "\"a\",\"b\"", "\"a\"")))
        assertEquals(listOf("ta: kills 1", "Killed no mutants (2)", "tb: covers 1", "tc: covers nothing"), lines)
    }

    @org.junit.jupiter.api.Test
    fun `says so when the tool does not report killers`() {
        assertEquals(listOf(ExplorerTestLines.NO_KILLERS), ExplorerTestLines.matrixLines(matrix(mutant("Killed", "\"a\"", null))))
    }

    @org.junit.jupiter.api.Test
    fun `without coveredBy never-kills say coverage is not reported instead of covers nothing`() {
        val m = matrix("""{"id":"1","mutatorName":"M","status":"Killed","location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}},"killedBy":["a"]}""")
        assertEquals(
            listOf("ta: kills 1", "Killed no mutants (2)", "(coverage not reported by this tool)", "tb", "tc"),
            ExplorerTestLines.matrixLines(m),
        )
    }

    @org.junit.jupiter.api.Test
    fun `the never-kill group is left out when the adapter did not list every test`() {
        val report = pl.rynasiewicz.mutationtesting.report.MutationReport.read(
            """{"schemaVersion":"2","thresholds":{"high":80,"low":60},"testFilesIncomplete":true,
            "testFiles":{"t.dart":{"tests":[{"id":"a","name":"ta"}]}},
            "files":{"lib/a.dart":{"language":"dart","source":"x","mutants":[${mutant("Killed", "\"a\"", "\"a\"")}]}}}""",
        )
        assertEquals(listOf("ta: kills 1"), ExplorerTestLines.matrixLines(pl.rynasiewicz.mutationtesting.report.TestMatrix.of(report)))
    }
}
