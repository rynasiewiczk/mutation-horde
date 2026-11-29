package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RerunTestsTest {
    private fun used(vararg tests: Pair<String, List<String>>) = tests.associate { (path, provenance) -> path to UsedTest("h", provenance) }

    @Test
    fun `covering tests win when the report names them`() {
        assertEquals(listOf("t/c_test.dart"), RerunTests.forMutant("lib/a.dart", listOf("t/c_test.dart"), used("t/a_test.dart" to listOf("lib/a.dart"))))
    }

    @Test
    fun `without coverage the run's tests related to the file are used`() {
        val tests = used("t/a_test.dart" to listOf("lib/a.dart"), "t/b_test.dart" to listOf("lib/b.dart"), "t/c_test.dart" to listOf("lib"))
        assertEquals(listOf("t/a_test.dart", "t/c_test.dart"), RerunTests.forMutant("lib/a.dart", emptyList(), tests))
    }

    @Test
    fun `an unrestricted run's tests are all used`() {
        val tests = used("t/a_test.dart" to listOf("all"), "t/b_test.dart" to listOf("all"))
        assertEquals(listOf("t/a_test.dart", "t/b_test.dart"), RerunTests.forMutant("lib/a.dart", emptyList(), tests))
    }

    @Test
    fun `when provenance matches nothing every test the run used is run, and none recorded gives none`() {
        assertEquals(listOf("t/a_test.dart"), RerunTests.forMutant("lib/x.dart", emptyList(), used("t/a_test.dart" to listOf("lib/a.dart"))))
        assertEquals(emptyList<String>(), RerunTests.forMutant("lib/x.dart", emptyList(), null))
    }

    @Test
    fun `the re-run file holds id, original and flaky, round-tripping awkward original text`() {
        val original = "a \"b\" \\ c \u017c\u00f3\u0142w  "
        val json = ObjectMapper().readTree(RerunTests.signalJson(RerunTarget("m1", original, listOf("c:\\d", "say \"x\""))))
        assertEquals("m1", json["id"].asText())
        assertEquals(original, json["original"].asText())
        assertEquals(listOf("c:\\d", "say \"x\""), json["flaky"].map { it.asText() })
    }

    @Test
    fun `no flaky tests is an empty array`() {
        assertEquals("[]", ObjectMapper().readTree(RerunTests.signalJson(RerunTarget("m1", "+")))["flaky"].toString())
    }

    @Test
    fun `a baseline killer that was not run is reported once`() {
        assertEquals(listOf("t/b_test.dart"), RerunTests.missingKillers(listOf("t/a_test.dart", "t/b_test.dart", "t/b_test.dart"), listOf("t/a_test.dart")))
    }

    private fun testFiles(json: String) = ObjectMapper().readTree(json)

    @Test
    fun `covering files are the files of the covering ids when every id is listed`() {
        val files = testFiles("""{"t/a.java":{"tests":[{"id":"A1","name":"a"}]},"t/b.java":{"tests":[{"id":"B1","name":"b"}]}}""")
        assertEquals(listOf("t/a.java", "t/b.java"), RerunTests.coveringFiles(setOf("A1", "B1"), files))
    }

    @Test
    fun `an unlisted covering id gives no covering files so the re-run falls back to the file's own tests`() {
        val files = testFiles("""{"t/a.java":{"tests":[{"id":"A1","name":"a"}]}}""")
        assertEquals(emptyList<String>(), RerunTests.coveringFiles(setOf("A1", "Gone"), files))
        assertEquals(emptyList<String>(), RerunTests.coveringFiles(setOf("A1"), null))
        assertEquals(emptyList<String>(), RerunTests.coveringFiles(emptySet(), files))
    }
}
