package pl.rynasiewicz.mutationtesting.toolwindow

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.model.LastRun
import java.time.Instant
import java.time.ZoneId

class TreeLabelsTest {
    private val run = LastRun(
        date = Instant.parse("2026-10-20T14:05:00Z"), nested = true, commit = "abc1234", dirty = false,
        tests = 3, mutants = 10, killed = 7, survived = 2, timeout = 1, errors = 0, score = 80,
        sampled = false, failed = false, outcome = "ok", survivors = emptyList(),
    )
    private val utc = ZoneId.of("UTC")

    @Test
    fun `full run`() {
        assertEquals("2026-10-20 14:05 · 80% · 7 killed / 2 survived", lastRunLabel(run, utc))
    }

    @Test
    fun `date shown in the given zone`() {
        assertEquals("2026-10-20 16:05", lastRunLabel(run, ZoneId.of("Europe/Warsaw")).substringBefore(" · "))
    }

    @Test
    fun `sampled run`() {
        assertEquals("2026-10-20 14:05 · 80% · 7 killed / 2 survived · sampled", lastRunLabel(run.copy(sampled = true), utc))
    }

    @Test
    fun `unscored run`() {
        assertEquals("2026-10-20 14:05 · no score · 0 killed / 0 survived", lastRunLabel(run.copy(score = null, killed = 0, survived = 0), utc))
    }

    @Test
    fun `failed run`() {
        assertEquals("2026-10-20 14:05 · failed: boom", lastRunLabel(run.copy(failed = true, outcome = "failed: boom"), utc))
    }

    @Test
    fun `never run`() {
        assertEquals("not run yet", lastRunLabel(null, utc))
    }

    @Test
    fun `folder and test names`() {
        assertEquals("comparison", folderName("lib/comparison"))
        assertEquals("lib", folderName("lib"))
        assertEquals("a_test.dart", testName("test/x/a_test.dart"))
    }
}
