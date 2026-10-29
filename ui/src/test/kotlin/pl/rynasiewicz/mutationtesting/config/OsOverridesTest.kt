package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class OsOverridesTest {
    private val adapter = Adapter(
        prepare = listOf("sh", "prepare.sh"),
        run = listOf("sh", "run.sh"),
        env = mapOf("A" to "base", "B" to "base"),
        windows = OsOverride(run = listOf("bash.exe", "run.sh"), env = mapOf("A" to "win")),
        unix = OsOverride(prepare = listOf("./prepare.sh"), env = mapOf("B" to "unix")),
    )

    @Test
    fun `windows override applies only on Windows`() {
        val resolved = adapter.forOs(Os.WINDOWS)
        assertEquals(listOf("bash.exe", "run.sh"), resolved.run)
        assertEquals(listOf("sh", "prepare.sh"), resolved.prepare)
        assertEquals(mapOf("A" to "win", "B" to "base"), resolved.env)
    }

    @Test
    fun `unix override applies on macOS and Linux`() {
        for (os in listOf(Os.MAC, Os.LINUX)) {
            val resolved = adapter.forOs(os)
            assertEquals(listOf("sh", "run.sh"), resolved.run, "$os")
            assertEquals(listOf("./prepare.sh"), resolved.prepare, "$os")
            assertEquals(mapOf("A" to "base", "B" to "unix"), resolved.env, "$os")
        }
    }

    @Test
    fun `the resolved adapter carries no overrides`() {
        val resolved = adapter.forOs(Os.WINDOWS)
        assertNull(resolved.windows)
        assertNull(resolved.unix)
    }

    @Test
    fun `no override leaves the adapter as it was`() {
        val plain = Adapter(run = listOf("x"), env = mapOf("A" to "1"))
        assertEquals(plain, plain.forOs(Os.WINDOWS))
    }

    @Test
    fun `os is detected from the os name`() {
        assertEquals(Os.WINDOWS, Os.fromName("Windows 11"))
        assertEquals(Os.MAC, Os.fromName("Mac OS X"))
        assertEquals(Os.LINUX, Os.fromName("Linux"))
    }
}
