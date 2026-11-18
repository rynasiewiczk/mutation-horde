package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.readText
import kotlin.io.path.writeText

class InPlaceGuardTest {
    @TempDir
    lateinit var dir: Path

    private val journal get() = dir.resolve("state/journal.json")

    private fun file(name: String, text: String) = dir.resolve(name).also { it.writeText(text) }

    @Test
    fun `the snapshot is on disk before run starts`() {
        val a = file("a.dart", "original")
        InPlaceGuard(journal).snapshot(listOf(a))
        assertTrue(Files.exists(journal))
        assertTrue(journal.readText().contains(a.toAbsolutePath().toString().replace("\\", "\\\\")))
    }

    @Test
    fun `only changed files are restored and an unchanged file keeps its mtime`() {
        val changed = file("a.dart", "original")
        val unchanged = file("b.dart", "same")
        val old = FileTime.fromMillis(1_000_000)
        Files.setLastModifiedTime(unchanged, old)
        val guard = InPlaceGuard(journal)
        guard.snapshot(listOf(changed, unchanged))
        changed.writeText("mutated")
        val result = guard.restore()
        assertEquals(Recovery.Restored(listOf(changed.toAbsolutePath())), result)
        assertEquals("original", changed.readText())
        assertEquals(old, Files.getLastModifiedTime(unchanged))
    }

    @Test
    fun `restore is idempotent and deletes the journal only after a full restore`() {
        val a = file("a.dart", "A")
        val b = file("b.dart", "B")
        val guard = InPlaceGuard(journal)
        guard.snapshot(listOf(a, b))
        a.writeText("mutated a")
        b.writeText("mutated b")
        // A crash mid-restore: one file done, the journal still there.
        a.writeText("A")
        assertTrue(Files.exists(journal))
        guard.restore()
        assertEquals(Recovery.NoJournal, guard.restore())
        assertEquals("A", a.readText())
        assertEquals("B", b.readText())
        assertFalse(Files.exists(journal))
    }

    @Test
    fun `a journal left by an unfinished run is restored at project open`() {
        val a = file("a.dart", "original")
        InPlaceGuard(journal).snapshot(listOf(a))
        a.writeText("mutated")
        assertEquals(Recovery.Restored(listOf(a.toAbsolutePath())), InPlaceGuard.recover(journal))
        assertEquals("original", a.readText())
    }

    @Test
    fun `a corrupt or partial journal is reported and left on disk, never half applied`() {
        val a = file("a.dart", "original")
        val b = file("b.dart", "other")
        InPlaceGuard(journal).snapshot(listOf(a, b))
        a.writeText("mutated a")
        b.writeText("mutated b")
        val text = journal.readText()
        listOf(text.take(text.length / 2), text.replace("\"complete\":true", "\"complete\":false"), text.replaceFirst("\"content\":\"", "\"content\":\"AAAA")).forEach { broken ->
            journal.writeText(broken)
            assertTrue(InPlaceGuard.recover(journal) is Recovery.Corrupt, broken)
            assertTrue(Files.exists(journal))
            assertEquals("mutated a", a.readText())
            assertEquals("mutated b", b.readText())
        }
    }

    @Test
    fun `a user save is kept as a backup and a second save does not clobber the first`() {
        val a = file("a.dart", "original")
        val guard = InPlaceGuard(journal)
        guard.snapshot(listOf(a))
        val first = guard.captureUserSave(a, "user edit 1".toByteArray())
        val second = guard.captureUserSave(a, "user edit 2".toByteArray())
        guard.restore()
        assertTrue(guard.invalid)
        assertEquals(a.parent, first.parent)
        assertEquals("user edit 1", first.readText())
        assertEquals("user edit 2", second.readText())
        assertEquals("original", a.readText())
    }
}
