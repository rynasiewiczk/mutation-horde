package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.IgnoreMarkerDialect
import pl.rynasiewicz.mutationtesting.config.MarkerDescription

class IgnoreReasonTest {
    @Test
    fun `an empty or whitespace-only reason is refused`() {
        assertEquals(IgnoreMarker.NEEDS_REASON, IgnoreMarker.validateReason(""))
        assertEquals(IgnoreMarker.NEEDS_REASON, IgnoreMarker.validateReason(" \t\n "))
    }

    @Test
    fun `a reason at the limit is accepted and one over is refused`() {
        assertNull(IgnoreMarker.validateReason("a".repeat(IgnoreMarker.MAX_REASON)))
        assertEquals(IgnoreMarker.tooLong(), IgnoreMarker.validateReason("a".repeat(IgnoreMarker.MAX_REASON + 1)))
    }

    @Test
    fun `the limit counts the one-line text that is written, not the typed whitespace`() {
        assertNull(IgnoreMarker.validateReason("a" + " ".repeat(500) + "b"))
    }

    @Test
    fun `insertion refuses an over-long reason`() {
        val r = IgnoreMarker.insertion("x\n", 1, "x", null, "a".repeat(IgnoreMarker.MAX_REASON + 1))
        assertEquals(IgnoreMarker.tooLong(), (r as IgnoreMarker.Insertion.Refused).message)
    }

    @Test
    fun `precheck passes when the line still reads as the run saw it`() {
        assertNull(IgnoreMarker.precheck("a\n  b\n", 2, "  b", "x→y"))
    }

    @Test
    fun `precheck refuses a changed or missing line before any reason is typed`() {
        assertEquals(IgnoreMarker.FILE_CHANGED, IgnoreMarker.precheck("a\nc\n", 2, "b", null))
        assertEquals(IgnoreMarker.FILE_CHANGED, IgnoreMarker.precheck("a\n", 5, "a", null))
    }

    @Test
    fun `precheck refuses a Stryker mutant with no known type`() {
        assertEquals(
            IgnoreMarker.NO_FILTER,
            IgnoreMarker.precheck("a\n", 1, "a", null, MarkerDescription.of(IgnoreMarkerDialect.STRYKER)),
        )
    }

    @Test
    fun `preview is the exact comment that will be written, without indentation`() {
        assertEquals("// mutation-ignore next-line a→b : why", IgnoreMarker.preview("a→b", "  why ", MarkerDescription.of(IgnoreMarkerDialect.MUTATION_IGNORE)))
        assertEquals("// mutation-ignore next-line : why", IgnoreMarker.preview(null, "why", MarkerDescription.of(IgnoreMarkerDialect.MUTATION_IGNORE)))
        assertEquals("// Stryker disable once Arithmetic : why", IgnoreMarker.preview("Arithmetic", "why", MarkerDescription.of(IgnoreMarkerDialect.STRYKER)))
    }

    @Test
    fun `preview of a blank reason shows a placeholder, not a marker`() {
        assertEquals("// mutation-ignore next-line a→b : <reason>", IgnoreMarker.preview("a→b", " ", MarkerDescription.of(IgnoreMarkerDialect.MUTATION_IGNORE)))
    }
}
