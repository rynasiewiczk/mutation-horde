package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ErrorSummaryTest {
    @Test
    fun `zero errors are counted in the plural`() {
        assertEquals("Config file has 0 errors", ConfigOverviewView.errorSummary(0))
    }

    @Test
    fun `one error is singular`() {
        assertEquals("Config file has 1 error", ConfigOverviewView.errorSummary(1))
    }

    @Test
    fun `several errors are plural`() {
        assertEquals("Config file has 3 errors", ConfigOverviewView.errorSummary(3))
    }
}
