package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Display
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.ReportStatus
import pl.rynasiewicz.mutationtesting.config.Results
import pl.rynasiewicz.mutationtesting.config.RunDefaults
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Variables
import pl.rynasiewicz.mutationtesting.config.Workspace
import java.nio.file.Path

class FingerprintTest {
    private val described = AdapterDescription("dart_mutant", "1.2.0", "dart_mutant", "0.4.0", "3.5.0", listOf("b", "a"), emptyList()).keys()

    private fun workspace(rootText: String, jobs: Int = 4, env: Map<String, String> = mapOf("TOKEN" to "s3cret")) = Workspace(
        name = "app",
        adapter = Adapter(
            prepare = listOf("$rootText/tool/prepare", "\${target}"),
            run = listOf("$rootText/tool/run", "--jobs", "\${jobs}", "--timeout", "\${timeout}", "\${target}", "\${tests}", "\${eventsFile}"),
            env = env,
        ),
        defaults = RunDefaults(timeout = 30, jobs = jobs),
        sources = SourceFiles(exclude = listOf("lib/gen/**")),
    )

    private fun of(ws: Workspace, root: Path, os: Os = Os.WINDOWS) = Fingerprint.of(ws, root, described, protocolVersion = 1, os = os)

    @Test
    fun `the same project at two absolute paths has an equal fingerprint`() {
        val a = of(workspace("C:\\work\\one"), Path.of("C:\\work\\one"))
        val b = of(workspace("C:\\elsewhere\\two"), Path.of("C:\\elsewhere\\two"))
        assertEquals(a.keys, b.keys)
        assertTrue(a.keys.getValue(Fingerprint.RUN_ARGV).contains("tool/run"))
    }

    @Test
    fun `a jobs-only change leaves the fingerprint equal`() {
        val root = Path.of("/p")
        assertEquals(of(workspace("/p", jobs = 4), root).keys, of(workspace("/p", jobs = 16), root).keys)
        assertFalse(of(workspace("/p"), root).keys.getValue(Fingerprint.RUN_ARGV).contains("jobs"))
    }

    @Test
    fun `placeholders stay in the argv`() {
        val argv = of(workspace("/p"), Path.of("/p")).keys.getValue(Fingerprint.RUN_ARGV)
        listOf("\${target}", "\${tests}", "\${eventsFile}", "\${timeout}").forEach { assertTrue(argv.contains(it), argv) }
    }

    @Test
    fun `the OS is recorded but not part of the compared map`() {
        val win = of(workspace("/p"), Path.of("/p"), Os.WINDOWS)
        val linux = of(workspace("/p"), Path.of("/p"), Os.LINUX)
        assertEquals("windows", win.os)
        assertEquals(win.keys, linux.keys)
    }

    @Test
    fun `adapter env values are hashed, not stored`() {
        val keys = of(workspace("/p"), Path.of("/p")).keys
        val env = keys.getValue(Fingerprint.ADAPTER_ENV)
        assertTrue(env.startsWith("TOKEN="))
        assertFalse(keys.values.any { it.contains("s3cret") })
        assertNotEquals(env, of(workspace("/p", env = mapOf("TOKEN" to "other")), Path.of("/p")).keys.getValue(Fingerprint.ADAPTER_ENV))
    }

    @Test
    fun `statusMap is not part of the fingerprint`() {
        val plain = workspace("/p")
        val mapped = plain.copy(results = Results(statusMap = mapOf(ReportStatus.Survived to Display.IGNORED)))
        assertEquals(of(plain, Path.of("/p")).keys, of(mapped, Path.of("/p")).keys)
    }

    @Test
    fun `description keys, timeout, protocol and excludes are in the map, sorted`() {
        val keys = of(workspace("/p"), Path.of("/p")).keys
        assertEquals("a,b", keys[AdapterDescription.MUTATORS])
        assertEquals("30", keys[Fingerprint.TIMEOUT])
        assertEquals("1", keys[Fingerprint.PROTOCOL_VERSION])
        assertTrue(keys.containsKey(Fingerprint.EXCLUDES))
        assertEquals(keys.keys.sorted(), keys.keys.toList())
    }

    @Test
    fun `a sibling directory sharing the root as a prefix is not rebased`() {
        assertEquals("C:/p/app2/x", Fingerprint.rebase("C:/p/app2/x", "C:/p/app", Os.WINDOWS))
        assertEquals("--out=C:/p/app2", Fingerprint.rebase("--out=C:/p/app2", "C:/p/app", Os.WINDOWS))
        assertEquals("--out=x", Fingerprint.rebase("--out=C:/p/app/x", "C:/p/app", Os.WINDOWS))
        assertEquals(".", Fingerprint.rebase("C:/p/app", "C:/p/app", Os.WINDOWS))
    }

    @Test
    fun `drive letter case does not matter on Windows`() {
        assertEquals("x", Fingerprint.rebase("c:/p/app/x", "C:/p/app", Os.WINDOWS))
        assertEquals("x", Fingerprint.rebase("""C:\P\App\x""","c:/p/app", Os.WINDOWS))
    }

    @Test
    fun `path case matters on Linux`() {
        assertEquals("/Home/app/x", Fingerprint.rebase("/Home/app/x", "/home/app", Os.LINUX))
        assertEquals("x", Fingerprint.rebase("/home/app/x", "/home/app", Os.LINUX))
    }

    @Test
    fun `manifest globs are a fingerprint key`() {
        val a = of(workspace("/p").copy(tests = TestFiles(manifests = listOf("pubspec.lock"))), Path.of("/p")).keys
        val b = of(workspace("/p").copy(tests = TestFiles(manifests = listOf("*.lock"))), Path.of("/p")).keys
        assertNotEquals(a[Fingerprint.MANIFEST_GLOBS], b[Fingerprint.MANIFEST_GLOBS])
    }

    @Test
    fun `config-time variables are expanded and rebased, env keeps its name`() {
        val ws = workspace("/p").copy(adapter = Adapter(run = listOf("\${projectRoot}/tool/run", "\${configDir}/c", "\${workspaceRoot}/w", "\${env:HOME}")))
        val argv = Fingerprint.of(ws, Path.of("/p"), described, 1, Os.LINUX, workspaceRoot = Path.of("/p/app")).keys.getValue(Fingerprint.RUN_ARGV)
        assertEquals("[\"tool/run\",\"c\",\"app/w\",\"\${env:HOME}\"]", argv)
    }

    @Test
    fun `an escaped placeholder is not expanded`() {
        val ws = workspace("/p").copy(adapter = Adapter(run = listOf("\$\${projectRoot}")))
        assertEquals("[\"\$\${projectRoot}\"]", of(ws, Path.of("/p")).keys.getValue(Fingerprint.RUN_ARGV))
    }

    /** Guards the fingerprint against a placeholder whose value differs per run or per machine. */
    @Test
    fun `no placeholder outside the allowlist survives in fingerprinted argv`() {
        val every = Variables.KNOWN.map { "\${$it}" } + "\${env:SECRET}"
        val ws = workspace("/p").copy(adapter = Adapter(run = every, prepare = every))
        val keys = Fingerprint.of(ws, Path.of("/p"), described, 1, Os.LINUX, workspaceRoot = Path.of("/p"))
        listOf(Fingerprint.RUN_ARGV, Fingerprint.PREPARE_ARGV).forEach { key ->
            val left = Regex("""\$\{([^}]*)}""").findAll(keys.keys.getValue(key)).map { it.groupValues[1] }.toSet()
            val unexpected = left.filterNot { it in Fingerprint.ALLOWED_PLACEHOLDERS || it.startsWith("env:") }
            assertTrue(unexpected.isEmpty(), "unexpected placeholders in $key: $unexpected")
        }
    }
}
