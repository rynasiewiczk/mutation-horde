package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import java.time.Instant
import java.time.ZoneOffset

class AuditRunTextTest {
    private val entry = HistoryEntry(
        runId = "r9", target = "lib", sampled = false, sampleSize = null, subset = false,
        finishedAtMillis = Instant.parse("2026-11-05T10:30:00Z").toEpochMilli(),
    )
    private val now = Instant.parse("2026-11-15T00:00:00Z")

    private fun text(vararg lines: String) = AuditRun.text(AuditRun.Results(entry, lines.toList()), ZoneOffset.UTC, now)

    @Test
    fun `no audit run gives no text`() {
        assertNull(AuditRun.text(AuditRun.Results(null, emptyList()), ZoneOffset.UTC, now))
    }

    @Test
    fun `none, one and several ignores use the right wording`() {
        assertEquals(listOf("Last audit: 5 Nov 10:30 \u00b7 every ignore is still needed"), text())
        assertEquals(listOf("Last audit: 5 Nov 10:30 \u00b7 1 ignore is no longer needed", "a.dart:1 x"), text("a.dart:1 x"))
        assertEquals("Last audit: 5 Nov 10:30 \u00b7 2 ignores are no longer needed", text("a", "b")!!.first())
    }

    @Test
    fun `the run id is in the tooltip`() {
        assertEquals("Run r9", AuditRun.tooltip(entry))
    }
}
