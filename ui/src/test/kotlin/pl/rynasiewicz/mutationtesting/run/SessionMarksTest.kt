package pl.rynasiewicz.mutationtesting.run

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.model.LastRun
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

class SessionMarksTest {
    private val started = Instant.parse("2026-10-26T10:15:42Z")

    private fun lastRun(date: String = "2026-10-26T10:15:00Z", survived: Int = 0, failed: Boolean = false) = LastRun(
        date = Instant.parse(date), nested = true, commit = "abc", dirty = false, tests = 1, mutants = 3,
        killed = 3 - survived, survived = survived, timeout = 0, errors = 0, score = 100, sampled = false,
        failed = failed, outcome = "ok", survivors = emptyList(),
    )

    @Test
    fun `a clean run with no survivors recorded this minute passes`() {
        assertTrue(runPassed(lastRun(), started, 0))
    }

    @Test
    fun `survivors, a failed run, a non-zero exit or an older history entry do not pass`() {
        assertFalse(runPassed(lastRun(survived = 1), started, 0))
        assertFalse(runPassed(lastRun(failed = true), started, 0))
        assertFalse(runPassed(lastRun(), started, 1))
        assertFalse(runPassed(lastRun(date = "2026-10-26T10:14:00Z"), started, 0))
        assertFalse(runPassed(null, started, 0))
    }

    @Test
    fun `a changed snapshot marks the run modified whatever its result`() {
        val run = SessionRun("lib/a", true, listOf("test/a_test.dart"), passed = true, snapshot = mapOf("lib/a/x.dart" to "1"))
        assertEquals(RunMark.PASSED, runMark(run, mapOf("lib/a/x.dart" to "1")))
        assertEquals(RunMark.FAILED, runMark(run.copy(passed = false), mapOf("lib/a/x.dart" to "1")))
        assertEquals(RunMark.MODIFIED, runMark(run.copy(passed = false), mapOf("lib/a/x.dart" to "2")))
        assertEquals(RunMark.MODIFIED, runMark(run, emptyMap()))
    }

    @Test
    fun `a folder takes the worst mark of its entries`() {
        assertEquals(RunMark.FAILED, aggregateMark(listOf(RunMark.PASSED, null, RunMark.MODIFIED, RunMark.FAILED)))
        assertEquals(RunMark.MODIFIED, aggregateMark(listOf(RunMark.PASSED, RunMark.MODIFIED)))
        assertNull(aggregateMark(listOf(null)))
    }

    @Test
    fun `the snapshot covers the folder's Dart files, nested or not, and the tests`(@TempDir root: Path) {
        Files.createDirectories(root.resolve("lib/a/b"))
        Files.createDirectories(root.resolve("test"))
        Files.writeString(root.resolve("lib/a/x.dart"), "x")
        Files.writeString(root.resolve("lib/a/notes.md"), "n")
        Files.writeString(root.resolve("lib/a/b/y.dart"), "y")
        Files.writeString(root.resolve("test/a_test.dart"), "t")
        val tests = listOf("test/a_test.dart", "test/missing_test.dart")

        assertEquals(setOf("lib/a/x.dart", "lib/a/b/y.dart", "test/a_test.dart"), snapshotFiles(root, "lib/a", true, tests).keys)
        val own = snapshotFiles(root, "lib/a", false, tests)
        assertEquals(setOf("lib/a/x.dart", "test/a_test.dart"), own.keys)

        Files.writeString(root.resolve("test/a_test.dart"), "changed")
        assertNotEquals(own, snapshotFiles(root, "lib/a", false, tests))
    }

    @Test
    fun `the snapshot of a single file covers only it and the tests`(@TempDir root: Path) {
        Files.createDirectories(root.resolve("lib/a"))
        Files.createDirectories(root.resolve("test"))
        Files.writeString(root.resolve("lib/a/x.dart"), "x")
        Files.writeString(root.resolve("lib/a/y.dart"), "y")
        Files.writeString(root.resolve("test/a_test.dart"), "t")

        assertEquals(setOf("lib/a/x.dart", "test/a_test.dart"), snapshotFiles(root, "lib/a/x.dart", false, listOf("test/a_test.dart")).keys)
    }
}
