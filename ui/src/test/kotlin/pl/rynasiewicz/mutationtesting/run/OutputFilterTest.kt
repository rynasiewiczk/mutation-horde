package pl.rynasiewicz.mutationtesting.run

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OutputFilterTest {
    @Test
    fun `drops every line of flutter's update banner`() {
        listOf(
            "  ┌─────────────────────────────────────────────────────────┐\n",
            "  │ A new version of Flutter is available!                  │\n",
            "  │ To update to the latest version, run \"flutter upgrade\". │\n",
            "  └─────────────────────────────────────────────────────────┘\n",
            "╔════╗\n", "║ Welcome to Flutter! ║\n", "╚════╝\n",
        ).forEach { assertTrue(isToolNoise(it), it) }
    }

    @Test
    fun `keeps test and mutation output`() {
        listOf(
            "00:03 +12: All tests passed!\n",
            "Mutant 3/40 survived: lib/a.dart:12\n",
            "$ flutter test 'test/a_test.dart'\n",
            "\n",
        ).forEach { assertFalse(isToolNoise(it), it) }
    }
}
