package pl.rynasiewicz.mutationtesting.report

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TestMatrixTest {
    private fun mutant(id: String, status: String, covered: List<String>, killed: List<String>?): String {
        val killedBy = killed?.let { """, "killedBy": [${it.joinToString { t -> "\"$t\"" }}]""" } ?: ""
        return """{"id":"$id","mutatorName":"M","status":"$status","location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}},
            "coveredBy":[${covered.joinToString { "\"$it\"" }}]$killedBy}"""
    }

    private fun report(mutants: List<String>, tests: List<String> = listOf("a", "b", "c", "d")): MutationReport {
        val testNodes = tests.joinToString { """{"id":"$it","name":"test $it"}""" }
        return MutationReport.read(
            """{"schemaVersion":"2","thresholds":{"high":80,"low":60},
              "testFiles":{"test/x_test.dart":{"tests":[$testNodes]}},
              "files":{"lib/a.dart":{"language":"dart","source":"x","mutants":[${mutants.joinToString()}]}}}""",
        )
    }

    @Test
    fun `a report that marks its test list incomplete says the matrix does not list all tests`() {
        val text = """{"schemaVersion":"2","thresholds":{"high":80,"low":60},"testFilesIncomplete":true,
            "testFiles":{"t.dart":{"tests":[{"id":"a","name":"ta"}]}},
            "files":{"lib/a.dart":{"language":"dart","source":"x","mutants":[${mutant("1", "Killed", listOf("a"), listOf("a"))}]}}}"""
        assertFalse(TestMatrix.of(MutationReport.read(text)).listsAllTests)
        assertTrue(TestMatrix.of(report(listOf(mutant("1", "Killed", listOf("a"), listOf("a"))))).listsAllTests)
    }

    private fun byId(m: TestMatrix) = m.rows.associateBy { it.id }

    @Test
    fun `a test killing three mutants shows three kills`() {
        val m = TestMatrix.of(report((1..3).map { mutant("$it", "Killed", listOf("a"), listOf("a")) }))
        assertEquals(3, byId(m)["a"]!!.kills)
        assertTrue(m.reportsKillers)
    }

    @Test
    fun `a test covering two mutants without killing is counted as covered but never kills`() {
        val m = TestMatrix.of(report(listOf(mutant("1", "Survived", listOf("b"), listOf()), mutant("2", "Survived", listOf("b"), listOf()))))
        val row = byId(m)["b"]!!
        assertEquals(2, row.coveredNotKilled)
        assertEquals(0, row.kills)
        assertTrue(row in m.neverKill)
    }

    @Test
    fun `a test in testFiles covering nothing never kills`() {
        val m = TestMatrix.of(report(listOf(mutant("1", "Killed", listOf("a"), listOf("a")))))
        val row = byId(m)["d"]!!
        assertEquals(0, row.covered)
        assertTrue(row in m.neverKill)
        assertFalse(byId(m)["a"]!! in m.neverKill)
    }

    @Test
    fun `an adapter without killedBy is flagged as not reporting killers`() {
        val m = TestMatrix.of(report(listOf(mutant("1", "Killed", listOf("a"), null))))
        assertFalse(m.reportsKillers)
    }

    private fun withoutCoverage(id: String, status: String, killed: List<String>) =
        """{"id":"$id","mutatorName":"M","status":"$status","location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}},
            "killedBy":[${killed.joinToString { "\"$it\"" }}]}"""

    @Test
    fun `a report without coveredBy counts kills and says coverage is not reported`() {
        val m = TestMatrix.of(report(listOf(withoutCoverage("1", "Killed", listOf("a")), withoutCoverage("2", "Killed", listOf("a")), withoutCoverage("3", "Survived", listOf()))))
        assertEquals(2, byId(m)["a"]!!.kills)
        assertTrue(m.reportsKillers)
        assertFalse(m.reportsCoverage)
    }

    @Test
    fun `a report with coveredBy reports coverage`() {
        assertTrue(TestMatrix.of(report(listOf(mutant("1", "Killed", listOf("a"), listOf("a"))))).reportsCoverage)
    }

    @Test
    fun `Ignored mutants are excluded`() {
        val m = TestMatrix.of(report(listOf(mutant("1", "Ignored", listOf("a"), listOf("a")))))
        assertEquals(0, byId(m)["a"]!!.kills)
        assertEquals(0, byId(m)["a"]!!.covered)
    }

    @Test
    fun `rows list most kills first`() {
        val m = TestMatrix.of(report(listOf(mutant("1", "Killed", listOf("b"), listOf("b")), mutant("2", "Killed", listOf("b", "a"), listOf("b")))))
        assertEquals("b", m.rows.first().id)
    }
}
