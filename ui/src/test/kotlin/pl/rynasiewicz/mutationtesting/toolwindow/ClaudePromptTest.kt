package pl.rynasiewicz.mutationtesting.toolwindow

import org.junit.jupiter.api.Assertions.assertEquals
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

    private val template = "{target} in {workspaceRoot}\n{lastRun}\n{tests}\n{survivors}"

    @Test
    fun `fills the template with the folder, last run, tests and each survivor at its location`() {
        val prompt = claudePrompt(template, folder(run), listOf("test/a_test.dart"), ZoneOffset.UTC, "/w")
        assertTrue(prompt.startsWith("lib/a in /w\n"))
        assertTrue("2026-10-26 10:15 · 50% · 1 killed / 1 survived" in prompt)
        assertTrue("- test/a_test.dart" in prompt)
        assertTrue("- lib/a/x.dart:12:5 relational: > became >= -> >=" in prompt)
    }

    @Test
    fun `without a run or tests the lists are empty`() {
        assertEquals("lib/a in /w\nnot run yet\n\n", claudePrompt(template, folder(null), emptyList(), ZoneOffset.UTC, "/w"))
    }
}
