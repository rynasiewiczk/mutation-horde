package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.writeText

class StalenessTest {
    @TempDir
    lateinit var root: Path

    private val globs = listOf("lib/**", "test/**")

    private fun write(rel: String, text: String) = root.resolve(rel).also { Files.createDirectories(it.parent); it.writeText(text) }

    private fun lastRun() = HistoryEntry(runId = "1", target = "lib", watched = Watch.fingerprint(root, globs))

    @Test
    fun `a target never run shows no run`() {
        assertEquals(Freshness.NO_RUN, freshness(null, Watch.fingerprint(root, globs), running = false))
    }

    @Test
    fun `unchanged watched files keep the target fresh`() {
        write("lib/a.dart", "a")
        val last = lastRun()
        assertEquals(Freshness.FRESH, freshness(last, Watch.fingerprint(root, globs), running = false))
    }

    @Test
    fun `a changed watched file makes the target stale`() {
        val a = write("lib/a.dart", "a")
        val last = lastRun()
        a.writeText("b")
        assertEquals(Freshness.STALE, freshness(last, Watch.fingerprint(root, globs), running = false))
    }

    @Test
    fun `an added watched file makes the target stale`() {
        write("lib/a.dart", "a")
        val last = lastRun()
        write("test/a_test.dart", "t")
        assertEquals(Freshness.STALE, freshness(last, Watch.fingerprint(root, globs), running = false))
    }

    @Test
    fun `a touched file with the same content is not stale`() {
        val a = write("lib/a.dart", "a")
        val last = lastRun()
        Files.setLastModifiedTime(a, FileTime.fromMillis(Files.getLastModifiedTime(a).toMillis() + 60_000))
        assertEquals(Freshness.FRESH, freshness(last, Watch.fingerprint(root, globs), running = false))
    }

    @Test
    fun `a file outside the globs does not make it stale`() {
        write("lib/a.dart", "a")
        val last = lastRun()
        write("docs/notes.md", "n")
        assertEquals(Freshness.FRESH, freshness(last, Watch.fingerprint(root, globs), running = false))
    }

    @Test
    fun `a run in progress does not mark its own target stale`() {
        val a = write("lib/a.dart", "a")
        val last = lastRun()
        a.writeText("mutated in place")
        assertEquals(Freshness.FRESH, freshness(last, Watch.fingerprint(root, globs), running = true))
    }

    @Test
    fun `hashFiles hashes the named files and skips one that is gone`(@TempDir dir: Path) {
        Files.createDirectories(dir.resolve("lib"))
        dir.resolve("lib/a.dart").writeText("a")
        assertEquals(mapOf("lib/a.dart" to Watch.hash("a".toByteArray())), Watch.hashFiles(dir, setOf("lib/a.dart", "lib/gone.dart")))
    }

    @Test
    fun `with no watch globs an edited reported source makes the target stale`() {
        val a = write("lib/a.dart", "a")
        val last = HistoryEntry(runId = "1", target = "lib", sources = Watch.hashFiles(root, setOf("lib/a.dart")))
        val current = { paths: Set<String> -> Watch.hashFiles(root, paths) }
        assertEquals(Freshness.FRESH, freshness(last, emptyMap(), running = false, current))
        a.writeText("edited")
        assertEquals(Freshness.STALE, freshness(last, emptyMap(), running = false, current))
    }
}
