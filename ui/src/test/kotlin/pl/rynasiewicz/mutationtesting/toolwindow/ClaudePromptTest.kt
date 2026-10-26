package pl.rynasiewicz.mutationtesting.toolwindow

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.model.FolderNode
import pl.rynasiewicz.mutationtesting.model.LastRun
import pl.rynasiewicz.mutationtesting.model.Survivor
import java.time.Instant
import java.time.ZoneOffset

class ClaudePromptTest {
    private fun folder(lastRun: LastRun?) = FolderNode("lib/a", listOf("test/a_test.dart"), listOf("test/a_test.dart"), lastRun, emptyList())

    private val run = LastRun(
        date = Instant.parse("2026-10-26T10:15:00Z"), nested = true, commit = "abc", dirty = false, tests = 1,
        mutants = 2, killed = 1, survived = 1, timeout = 0, errors = 0, score = 50, sampled = false, failed = false,
        outcome = "ok", survivors = listOf(Survivor("lib/a/x.dart", 12, 5, "relational", ">=", "> became >=")),
    )

    @Test
    fun `lists the folder, last run, tests and each survivor at its location`() {
        val prompt = claudePrompt(folder(run), listOf("test/a_test.dart"), ZoneOffset.UTC)
        assertTrue("`lib/a`" in prompt)
        assertTrue("2026-10-26 10:15 · 50% · 1 killed / 1 survived" in prompt)
        assertTrue("- test/a_test.dart" in prompt)
        assertTrue("- lib/a/x.dart:12:5 relational: > became >= (replaced with `>=`)" in prompt)
    }

    @Test
    fun `without survivors there is no survivor section or instruction`() {
        val prompt = claudePrompt(folder(null), emptyList(), ZoneOffset.UTC)
        assertTrue("not run yet" in prompt)
        assertTrue("(none ticked)" in prompt)
        assertFalse("Surviving" in prompt)
    }
}
