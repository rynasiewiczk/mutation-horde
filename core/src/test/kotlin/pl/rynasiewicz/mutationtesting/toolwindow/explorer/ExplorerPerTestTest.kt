package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.TestMatrix

class ExplorerPerTestTest {
    private fun mutant(id: String, status: String, covered: String, killed: String?): String {
        val k = killed?.let { ""","killedBy":[$it]""" }.orEmpty()
        return """{"id":"$id","mutatorName":"M","status":"$status","location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}},"coveredBy":[$covered]$k}"""
    }

    private fun matrix(tests: String, mutants: List<String>): TestMatrix = TestMatrix.of(
        MutationReport.read(
            """{"schemaVersion":"2","thresholds":{"high":80,"low":60},
              "testFiles":{"test/x_test.dart":{"tests":[$tests]},"test/y_test.dart":{"tests":[{"id":"c","name":"tc"}]}},
              "files":{"lib/a.dart":{"language":"dart","source":"x","mutants":[${mutants.joinToString()}]}}}""",
        ),
    )

    private val ab = """{"id":"a","name":"ta"},{"id":"b","name":"tb"}"""

    @Test
    fun `killers open their test file, the group header and caveat are not selectable`() {
        val m = matrix(ab, listOf(mutant("1", "Killed", "\"a\",\"b\"", "\"a\"")))
        val result = ExplorerPerTest.of(m, "dart_mutant") as PerTestView.Entries
        assertEquals("ta: kills 1", result.items[0].text)
        assertEquals("test/x_test.dart", result.items[0].file)
        val header = result.items.first { it.text.startsWith("Killed no mutants") }
        assertEquals(null, header.file)
        assertTrue(result.items.filter { it.file != null }.all { it.file!!.endsWith("_test.dart") })
    }

    @Test
    fun `a test with no mutants says it covers nothing`() {
        val m = matrix(ab, listOf(mutant("1", "Killed", "\"a\"", "\"a\"")))
        val items = (ExplorerPerTest.of(m, "dart_mutant") as PerTestView.Entries).items
        assertTrue(items.any { it.text == "tb: covers nothing" && it.file == "test/x_test.dart" })
    }

    @Test
    fun `an empty matrix is unavailable, naming why`() {
        val m = TestMatrix.of(MutationReport.read("""{"schemaVersion":"2","thresholds":{"high":80,"low":60},"files":{}}"""))
        assertEquals(PerTestView.Unavailable(ExplorerPerTest.NO_TESTS), ExplorerPerTest.of(m, "dart_mutant"))
    }

    @Test
    fun `an adapter that reports no killers is named in the reason`() {
        val m = matrix(ab, listOf(mutant("1", "Killed", "\"a\"", null)))
        assertEquals(PerTestView.Unavailable("dart_mutant doesn't report which test killed a mutant"), ExplorerPerTest.of(m, "dart_mutant"))
    }

    @Test
    fun `the unavailable reasons for a missing and an unreadable report`() {
        assertEquals("No scored run yet for this target", ExplorerPerTest.NO_RUN)
        assertEquals("The last report could not be read", ExplorerPerTest.UNREADABLE)
    }

    @Test
    fun `the popup title is the target file name only`() {
        assertEquals("Per-Test View: a.dart", ExplorerPerTest.title("lib/src/a.dart"))
    }
}
