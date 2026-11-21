package pl.rynasiewicz.mutationtesting.controller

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
    fun `flaky ids are written as a JSON list with quotes and backslashes escaped`() {
        assertEquals("[]", RerunTests.flakyJson(emptyList()))
        assertEquals("[\"t/a_test.dart: adds\",\"say \\\"x\\\"\"]", RerunTests.flakyJson(listOf("t/a_test.dart: adds", "say \"x\"")))
        assertEquals("[\"c:\\\\d\"]", RerunTests.flakyJson(listOf("c:\\d")))
    }

    @Test
    fun `a baseline killer that was not run is reported once`() {
        assertEquals(listOf("t/b_test.dart"), RerunTests.missingKillers(listOf("t/a_test.dart", "t/b_test.dart", "t/b_test.dart"), listOf("t/a_test.dart")))
    }
}
