package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class ChangedLinesTest {
    private fun diff(vararg lines: String) = lines.joinToString("\n", postfix = "\n")

    @Test
    fun `an added hunk gives its new-side lines`() {
        val parsed = ChangedLines.parseDiff(diff("diff --git lib/a.dart lib/a.dart", "--- lib/a.dart", "+++ lib/a.dart", "@@ -4,0 +5,3 @@", "+x", "+y", "+z"))
        assertEquals(mapOf("lib/a.dart" to listOf(5..7)), parsed.files)
    }

    @Test
    fun `a modified hunk with an omitted count is one line`() {
        val parsed = ChangedLines.parseDiff(diff("diff --git a.dart a.dart", "--- a.dart", "+++ a.dart", "@@ -3 +3 @@", "-a", "+b", "@@ -10,2 +10,2 @@"))
        assertEquals(mapOf("a.dart" to listOf(3..3, 10..11)), parsed.files)
    }

    @Test
    fun `an added line that starts with two pluses is a line, not a file header`() {
        val parsed = ChangedLines.parseDiff(
            diff("diff --git a.dart a.dart", "--- a.dart", "+++ a.dart", "@@ -1,0 +1,2 @@", "+++ junk", "+x", "@@ -9 +10 @@", "-old", "+new"),
        )
        assertEquals(mapOf("a.dart" to listOf(1..2, 10..10)), parsed.files)
    }

    @Test
    fun `a mutant location covers a change when any of its lines is inside a range`() {
        val lines = ChangedLines(mapOf("a.dart" to listOf(5..7)))
        fun at(start: Int, end: Int) = Location(Position(start, 1), Position(end, 1))
        assertTrue(lines.covers("a.dart", at(7, 9)))
        assertTrue(lines.covers("a.dart", at(1, 5)))
        assertFalse(lines.covers("a.dart", at(8, 9)))
        assertFalse(lines.covers("b.dart", at(5, 5)))
    }

    @Test
    fun `a deleted-only hunk yields no lines but records the file as touched`() {
        val parsed = ChangedLines.parseDiff(diff("diff --git a.dart a.dart", "--- a.dart", "+++ a.dart", "@@ -4,2 +3,0 @@", "-x", "-y"))
        assertTrue(parsed.files.isEmpty())
        assertEquals(setOf("a.dart"), parsed.touchedOnly)
        assertEquals(setOf("a.dart"), parsed.touched)
        assertFalse(parsed.isEmpty)
        assertTrue(parsed.deleted.isEmpty())
    }

    @Test
    fun `a renamed file is keyed by its new path`() {
        val parsed = ChangedLines.parseDiff(
            diff("diff --git old.dart new.dart", "similarity index 90%", "rename from old.dart", "rename to new.dart", "--- old.dart", "+++ new.dart", "@@ -2 +2 @@"),
        )
        assertEquals(setOf("new.dart"), parsed.files.keys)
    }

    @Test
    fun `a binary file is skipped and does not leak into the next file`() {
        val parsed = ChangedLines.parseDiff(
            diff("diff --git i.png i.png", "Binary files i.png and i.png differ", "diff --git a.dart a.dart", "+++ a.dart", "@@ -1 +1 @@"),
        )
        assertEquals(setOf("a.dart"), parsed.files.keys)
    }

    @Test
    fun `a deleted file has no new side but is recorded under its old path`() {
        val parsed = ChangedLines.parseDiff(diff("diff --git a.dart a.dart", "--- a.dart", "+++ /dev/null", "@@ -1,3 +0,0 @@"))
        assertTrue(parsed.files.isEmpty())
        assertEquals(setOf("a.dart"), parsed.deleted)
        assertEquals(setOf("a.dart"), parsed.touchedOnly)
        assertFalse(parsed.isEmpty)
    }

    @Test
    fun `touched and deleted files survive prefix filtering and merging`() {
        val parsed = ChangedLines.parseDiff(diff("diff --git app/a app/a", "--- app/a", "+++ /dev/null", "@@ -1 +0,0 @@", "diff --git x/b x/b", "--- x/b", "+++ x/b", "@@ -1 +0,0 @@"))
        val within = parsed.withinPrefix("app")
        assertEquals(setOf("a"), within.deleted)
        assertEquals(setOf("a"), within.touchedOnly)
        val merged = within + ChangedLines(emptyMap(), 0, setOf("z"), setOf("z"))
        assertEquals(setOf("a", "z"), merged.deleted)
        assertEquals(setOf("a", "z"), merged.touchedOnly)
    }

    @Test
    fun `CRLF diff text parses the same`() {
        val parsed = ChangedLines.parseDiff("diff --git a.dart a.dart\r\n+++ a.dart\r\n@@ -1 +1,2 @@\r\n")
        assertEquals(mapOf("a.dart" to listOf(1..2)), parsed.files)
    }

    @Test
    fun `no changes is empty`() {
        assertTrue(ChangedLines.parseDiff("").isEmpty)
    }

    @Test
    fun `an untracked file counts every line, and CRLF or a missing final newline do not miscount`() {
        assertEquals(3, ChangedLines.countLines("a\r\nb\r\nc"))
        assertEquals(2, ChangedLines.countLines("a\nb\n"))
        assertEquals(0, ChangedLines.countLines(""))
        assertEquals(mapOf("n.dart" to listOf(1..3)), ChangedLines.untracked("n.dart", 3).files)
        assertTrue(ChangedLines.untracked("n.dart", 0).isEmpty)
    }

    @Test
    fun `staged and unstaged changes to one file merge, overlapping and adjacent ranges join`() {
        val staged = ChangedLines(mapOf("a.dart" to listOf(1..3)))
        val unstaged = ChangedLines(mapOf("a.dart" to listOf(4..5, 9..9), "b.dart" to listOf(2..2)))
        assertEquals(mapOf("a.dart" to listOf(1..5, 9..9), "b.dart" to listOf(2..2)), (staged + unstaged).files)
    }

    @Test
    fun `files outside the workspace are dropped and the rest are workspace-relative`() {
        val all = ChangedLines(mapOf("mobile/app/lib/a.dart" to listOf(1..1), "docs/x.md" to listOf(1..1), "mobile/app" to listOf(1..1)))
        val kept = all.withinPrefix("mobile/app/")
        assertEquals(mapOf("lib/a.dart" to listOf(1..1)), kept.files)
    }

    @Test
    fun `the json file lists ranges per file`() {
        val json = ChangedLines(mapOf("lib/a.dart" to listOf(1..2, 5..5), "b.dart" to emptyList())).toJson()
        assertEquals("""{"lib/a.dart":[[1,2],[5,5]]}""", json)
        assertFalse(json.contains("b.dart"))
    }

    @Test
    fun `the skip sentence names the target and base, or only the base when tests changed`() {
        assertEquals("No changed lines in lib since origin/main; nothing to mutate.", ChangedLines.skipSentence(ChangedLines.NOTHING_CHANGED, "lib", "origin/main"))
        assertEquals("Only tests changed since origin/main; no mutants on changed lines.", ChangedLines.skipSentence(ChangedLines.ONLY_TESTS_CHANGED, "lib", "origin/main"))
    }

    @Test
    fun `the only-tests sentence names the files changed outside the workspace too`() {
        assertEquals(
            "Only tests changed since main; no mutants on changed lines. (1 file changed outside this workspace)",
            ChangedLines.skipSentence(ChangedLines.ONLY_TESTS_CHANGED, "lib", "main", outside = 1),
        )
        assertEquals(
            "Only tests changed since main; no mutants on changed lines. (2 files changed outside this workspace)",
            ChangedLines.skipSentence(ChangedLines.ONLY_TESTS_CHANGED, "lib", "main", outside = 2),
        )
    }

    @Test
    fun `a blank target reads as the whole workspace`() {
        assertEquals("No changed lines in the workspace since main; nothing to mutate.", ChangedLines.skipSentence(ChangedLines.NOTHING_CHANGED, "", "main"))
    }
}
