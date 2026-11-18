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
    fun `executable replaces only the first element of every command it does not override`() {
        val base = Adapter(describe = listOf("dart", "run", "d.dart"), run = listOf("dart", "run", "a.dart", "--x"))
        val resolved = base.copy(windows = OsOverride(executable = "dart.bat")).forOs(Os.WINDOWS)
        assertEquals(listOf("dart.bat", "run", "d.dart"), resolved.describe)
        assertEquals(listOf("dart.bat", "run", "a.dart", "--x"), resolved.run)
        assertNull(resolved.cleanup)
    }

    @Test
    fun `executable leaves a command that runs a different tool unchanged`() {
        val base = Adapter(run = listOf("dart", "run", "a.dart"), cleanup = listOf("git", "checkout", "--", "."))
        val resolved = base.copy(windows = OsOverride(executable = "dart.bat")).forOs(Os.WINDOWS)
        assertEquals(listOf("dart.bat", "run", "a.dart"), resolved.run)
        assertEquals(listOf("git", "checkout", "--", "."), resolved.cleanup)
    }

    @Test
    fun `executable matches the base tool by file name without directory or extension`() {
        val base = Adapter(run = listOf("/usr/bin/dart", "run"), describe = listOf("""C:\sdk\dart.exe""", "d"), prepare = listOf("dartfmt"))
        val resolved = base.copy(windows = OsOverride(executable = "dart.bat")).forOs(Os.WINDOWS)
        assertEquals(listOf("dart.bat", "run"), resolved.run)
        assertEquals(listOf("dart.bat", "d"), resolved.describe)
        assertEquals(listOf("dartfmt"), resolved.prepare)
    }

    @Test
    fun `a full command override wins over executable`() {
        val base = Adapter(run = listOf("dart", "run", "a.dart"), describe = listOf("dart", "d.dart"))
        val resolved = base.copy(windows = OsOverride(executable = "dart.bat", run = listOf("own.exe", "go"))).forOs(Os.WINDOWS)
        assertEquals(listOf("own.exe", "go"), resolved.run)
        assertEquals(listOf("dart.bat", "d.dart"), resolved.describe)
    }

    @Test
    fun `absent executable leaves argv unchanged`() {
        val base = Adapter(run = listOf("dart", "run"), windows = OsOverride(env = mapOf("A" to "1")))
        assertEquals(listOf("dart", "run"), base.forOs(Os.WINDOWS).run)
        assertEquals(listOf("dart", "run"), base.copy(windows = OsOverride(executable = "dart.bat")).forOs(Os.LINUX).run)
    }

    @Test
    fun `variables in executable are resolved like any argv element`() {
        val resolved = Adapter(run = listOf("dart", "run"), unix = OsOverride(executable = "\${env:DART_HOME}/bin/dart")).forOs(Os.LINUX)
        val expanded = Variables(emptyMap()) { if (it == "DART_HOME") "/opt/dart" else null }.expandArgv(resolved.run!!)
        assertEquals(listOf("/opt/dart/bin/dart", "run"), expanded)
    }

    @Test
    fun `os is detected from the os name`() {
        assertEquals(Os.WINDOWS, Os.fromName("Windows 11"))
        assertEquals(Os.MAC, Os.fromName("Mac OS X"))
        assertEquals(Os.LINUX, Os.fromName("Linux"))
    }
}
