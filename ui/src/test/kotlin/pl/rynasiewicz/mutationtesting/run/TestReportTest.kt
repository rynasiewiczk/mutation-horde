package pl.rynasiewicz.mutationtesting.run

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.run.TestStatus.FAILED
import pl.rynasiewicz.mutationtesting.run.TestStatus.PASSED
import pl.rynasiewicz.mutationtesting.run.TestStatus.RUNNING

class TestReportTest {
    private fun suite(id: Int, path: String) = """{"suite":{"id":$id,"platform":"vm","path":"$path"},"type":"suite"}"""
    private fun start(test: Int, suite: Int) = """{"test":{"id":$test,"name":"t","suiteID":$suite},"type":"testStart"}"""
    private fun done(test: Int, result: String) = """{"testID":$test,"result":"$result","hidden":false,"type":"testDone"}"""

    @Test
    fun `a file passes when every test succeeds`() {
        val lines = listOf(suite(0, "test/a_test.dart"), start(1, 0), done(1, "success"))
        assertEquals(mapOf("test/a_test.dart" to PASSED), parseTestReport(lines, listOf("test/a_test.dart")))
    }

    @Test
    fun `a file fails when any test fails or errors`() {
        val lines = listOf(
            suite(0, "test/a_test.dart"), start(1, 0), done(1, "success"), start(2, 0), done(2, "failure"),
            suite(1, "test/b_test.dart"), start(3, 1), done(3, "error"),
        )
        assertEquals(
            mapOf("test/a_test.dart" to FAILED, "test/b_test.dart" to FAILED),
            parseTestReport(lines, listOf("test/a_test.dart", "test/b_test.dart")),
        )
    }

    @Test
    fun `absolute windows suite paths match the relative test path`() {
        val lines = listOf(suite(0, """C:\\repo\\test\\a_test.dart"""), start(1, 0), done(1, "success"))
        assertEquals(mapOf("test/a_test.dart" to PASSED), parseTestReport(lines, listOf("test/a_test.dart")))
    }

    @Test
    fun `a file with no result is left out, and junk lines are skipped`() {
        val lines = listOf("not json", suite(0, "test/a_test.dart"), start(1, 0))
        assertEquals(emptyMap<String, TestStatus>(), parseTestReport(lines, listOf("test/a_test.dart", "test/b_test.dart")))
    }

    @Test
    fun `a folder takes the worst status of its tests`() {
        assertEquals(RUNNING, aggregateStatus(listOf(PASSED, RUNNING, FAILED)))
        assertEquals(FAILED, aggregateStatus(listOf(PASSED, FAILED, null)))
        assertEquals(PASSED, aggregateStatus(listOf(PASSED, PASSED)))
        assertEquals(null, aggregateStatus(listOf(PASSED, null)))
        assertEquals(null, aggregateStatus(emptyList()))
    }
}
