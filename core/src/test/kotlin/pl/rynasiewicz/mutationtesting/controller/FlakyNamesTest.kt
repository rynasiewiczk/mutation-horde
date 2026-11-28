package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals

class FlakyNamesTest {
    private fun warn(message: String, source: String? = null) = AdapterEvent.Warning(message, source)

    @Test
    fun `no flaky event and no flaky warning gives no names`() {
        assertEquals(emptyList<String>(), FlakyNames.of(emptyList()))
        assertEquals(emptyList<String>(), FlakyNames.of(listOf(warn("run exited with code 1"), AdapterEvent.FlakyTests(emptyList()))))
    }

    @Test
    fun `duplicate names count once and the result is sorted`() {
        assertEquals(listOf("a", "b"), FlakyNames.of(listOf(AdapterEvent.FlakyTests(listOf("b", "a", "b")))))
    }

    @Test
    fun `several events in one run are unioned`() {
        assertEquals(listOf("a", "b", "c"), FlakyNames.of(listOf(AdapterEvent.FlakyTests(listOf("c", "a")), AdapterEvent.FlakyTests(listOf("b", "a")))))
    }

    @Test
    fun `an event and the legacy warning for the same test are merged, not double-counted`() {
        val events = listOf(AdapterEvent.FlakyTests(listOf("t/a_test.dart: x")), warn("flaky test: t/a_test.dart: x"), warn("flaky test: t/b_test.dart: y"))
        assertEquals(listOf("t/a_test.dart: x", "t/b_test.dart: y"), FlakyNames.of(events))
    }

    @Test
    fun `the legacy warning alone still names its test, with any shard prefix dropped`() {
        assertEquals(listOf("a_test"), FlakyNames.of(listOf(warn("flaky test: a_test"), warn("flaky test: a_test", "shard 0"))))
        assertEquals(listOf("a_test"), FlakyNames.of(listOf(warn("shard 0 warning: flaky test: a_test"))))
    }

    @Test
    fun `event names are trimmed and blanks dropped, so a padded name is the bare one`() {
        assertEquals(listOf("a"), FlakyNames.of(listOf(AdapterEvent.FlakyTests(listOf(" a ", "a", "  ")), AdapterEvent.Warning("flaky test: a", null))))
        assertEquals(listOf("a", "b"), FlakyNames.clean(listOf("b ", " a", "", "a")))
    }

    @Test
    fun `names parse from warning lines of a stored run too`() {
        assertEquals(listOf("a"), FlakyNames.fromWarningLines(listOf("flaky test: a", "other")))
    }
}
