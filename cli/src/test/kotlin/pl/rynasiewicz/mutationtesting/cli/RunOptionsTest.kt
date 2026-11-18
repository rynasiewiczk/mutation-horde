package pl.rynasiewicz.mutationtesting.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RunOptionsTest {
    @Test
    fun `without --reuse the run does not reuse`() {
        assertFalse(RunOptions.parse(emptyList()).reuse)
    }

    @Test
    fun `--reuse opts in`() {
        assertTrue(RunOptions.parse(listOf("--reuse")).reuse)
    }

    @Test
    fun `an unknown option is rejected by name`() {
        val error = assertThrows(IllegalArgumentException::class.java) { RunOptions.parse(listOf("--reus")) }
        assertEquals("unknown option: --reus", error.message)
    }
}
