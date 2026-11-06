package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.writeText

class HashCacheTest {
    @TempDir
    lateinit var root: Path

    private var reads = 0
    private var walks = 0
    private val cache = HashCache(
        read = { reads++; Files.readAllBytes(it) },
        walk = { dir -> walks++; Files.walk(dir).use { s -> s.filter(Files::isRegularFile).toList() } },
    )

    private fun write(rel: String, text: String) = root.resolve(rel).also { Files.createDirectories(it.parent); it.writeText(text) }

    @Test
    fun `an unchanged mtime and size skips the rehash`() {
        val a = write("lib/a.dart", "a")
        val first = cache.hash(a)
        val second = cache.hash(a)
        assertEquals(first, second)
        assertEquals(1, reads)
    }

    @Test
    fun `a path reported changed is rehashed even with the same mtime and size`() {
        val a = write("lib/a.dart", "a")
        val time = Files.getLastModifiedTime(a)
        cache.hash(a)
        a.writeText("b")
        Files.setLastModifiedTime(a, time)
        cache.invalidate(listOf(a))
        assertEquals(Watch.hash("b".toByteArray()), cache.hash(a))
        assertEquals(2, reads)
    }

    @Test
    fun `a changed mtime is rehashed without an event`() {
        val a = write("lib/a.dart", "a")
        cache.hash(a)
        a.writeText("bb")
        Files.setLastModifiedTime(a, FileTime.fromMillis(Files.getLastModifiedTime(a).toMillis() + 5000))
        assertNotEquals(Watch.hash("a".toByteArray()), cache.hash(a))
    }

    @Test
    fun `a content event does not walk the tree again`() {
        val a = write("lib/a.dart", "a")
        write("lib/b.dart", "b")
        Watch.fingerprint(root, listOf("lib/**"), cache)
        a.writeText("changed")
        cache.invalidate(listOf(a))
        val after = Watch.fingerprint(root, listOf("lib/**"), cache)
        assertEquals(1, walks)
        assertEquals(1 + 2, reads)
        assertEquals(Watch.hash("changed".toByteArray()), after["lib/a.dart"])
    }

    @Test
    fun `a created file walks again so it is listed`() {
        write("lib/a.dart", "a")
        Watch.fingerprint(root, listOf("lib/**"), cache)
        write("lib/c.dart", "c")
        cache.structureChanged()
        assertEquals(setOf("lib/a.dart", "lib/c.dart"), Watch.fingerprint(root, listOf("lib/**"), cache).keys)
        assertEquals(2, walks)
    }

    @Test
    fun `a missing file hashes to null`() {
        assertEquals(null, cache.hash(root.resolve("gone.dart")))
        assertEquals(emptyMap<String, String>(), Watch.hashFiles(root, setOf("gone.dart"), cache))
    }

    @Test
    fun `cached and uncached results agree`() {
        write("lib/a.dart", "a")
        write("test/a_test.dart", "t")
        assertEquals(Watch.fingerprint(root, listOf("lib/**", "test/**")), Watch.fingerprint(root, listOf("lib/**", "test/**"), cache))
        assertEquals(Watch.hashFiles(root, setOf("lib/a.dart")), Watch.hashFiles(root, setOf("lib/a.dart"), cache))
    }
}
