package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
        assertEquals(PerTestView.Unavailable("The dart_mutant adapter doesn't report which test killed a mutant"), ExplorerPerTest.of(m, "dart_mutant"))
    }

    @Test
    fun `an incomplete test list leaves the killed-nothing group out`() {
        val m = TestMatrix.of(MutationReport.read("""{"schemaVersion":"2","thresholds":{"high":80,"low":60},"testFilesIncomplete":true,
            "testFiles":{"t.dart":{"tests":[{"id":"a","name":"ta"}]}},
            "files":{"lib/a.dart":{"language":"dart","source":"x","mutants":[${mutant("1", "Killed", "\"a\"", "\"a\"")}]}}}"""))
        assertEquals(listOf("ta: kills 1"), (ExplorerPerTest.of(m, "dart") as PerTestView.Entries).items.map { it.text })
    }

    @Test
    fun `a report without coverage says so once, as a non-selectable line`() {
        val m = TestMatrix.of(MutationReport.read("""{"schemaVersion":"2","thresholds":{"high":80,"low":60},
            "testFiles":{"t.dart":{"tests":[{"id":"a","name":"ta"},{"id":"b","name":"tb"}]}},
            "files":{"lib/a.dart":{"language":"dart","source":"x","mutants":[{"id":"1","mutatorName":"M","status":"Killed","location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}},"killedBy":["a"]}]}}}"""))
        val items = (ExplorerPerTest.of(m, "dart") as PerTestView.Entries).items
        val caveat = items.single { it.text.contains("coverage not reported") }
        assertNull(caveat.file)
        assertEquals("tb", items.last().text)
    }

    @Test
    fun `test files are workspace paths through the report root`() {
        val m = matrix(ab, listOf(mutant("1", "Killed", "\"a\"", "\"a\"")))
        val items = (ExplorerPerTest.of(m, "dart") { "pkg/$it" } as PerTestView.Entries).items
        assertEquals("pkg/test/x_test.dart", items[0].file)
    }

    @Test
    fun `the popup title is the target file name only`() {
        assertEquals("Per-Test View: a.dart", ExplorerPerTest.title("lib/src/a.dart"))
    }
}
