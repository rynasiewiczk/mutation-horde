package pl.rynasiewicz.mutationtesting.run

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull

class MutantProgressTest {
    @Test
    fun `parses current and total`() {
        assertEquals(MutantProgress(4, 30), parseMutantProgress("mutant 4/30 running\n"))
    }

    @Test
    fun `unknown total is null`() {
        assertEquals(MutantProgress(1, null), parseMutantProgress("mutant 1/? running"))
    }

    @Test
    fun `other lines are not progress`() {
        assertNull(parseMutantProgress("=== lib/a -> 3 test file(s)"))
    }
}
