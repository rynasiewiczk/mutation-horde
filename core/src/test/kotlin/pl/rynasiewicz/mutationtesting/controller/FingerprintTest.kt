package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Concurrency
import pl.rynasiewicz.mutationtesting.config.Display
import pl.rynasiewicz.mutationtesting.config.MutatorSelection
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.OsOverride
import pl.rynasiewicz.mutationtesting.config.ReportStatus
import pl.rynasiewicz.mutationtesting.config.Results
import pl.rynasiewicz.mutationtesting.config.RunDefaults
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Variables
import pl.rynasiewicz.mutationtesting.config.Workspace
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

class FingerprintTest {
    private val described = AdapterDescription("dart_mutant", "1.2.0", "dart_mutant", "0.4.0", "3.5.0", listOf("b", "a"), emptyList()).keys()

    private fun workspace(rootText: String, jobs: Int = 4, env: Map<String, String> = mapOf("TOKEN" to "s3cret")) = Workspace(
        name = "app",
        adapter = Adapter(
            prepare = listOf("$rootText/tool/prepare", "\${target}"),
            run = listOf("$rootText/tool/run", "--jobs", "\${jobs}", "--timeout", "\${timeout}", "\${target}", "\${tests}", "\${eventsFile}"),
            env = env,
            capabilities = listOf(pl.rynasiewicz.mutationtesting.config.Capability.MUTANT_TIMEOUT),
        ),
        defaults = RunDefaults(timeout = 30, jobs = jobs),
        sources = SourceFiles(exclude = listOf("lib/gen/**")),
    )

    @Test
    fun `timeout is part of the key only for an adapter that enforces it`() {
        val enforcing = workspace("/p")
        val plain = enforcing.copy(adapter = enforcing.adapter!!.copy(capabilities = emptyList()))
        assertEquals("none", of(plain, Path.of("/p")).keys[Fingerprint.TIMEOUT])
        assertEquals("30", of(enforcing, Path.of("/p")).keys[Fingerprint.TIMEOUT])
    }

    private fun withBaselineRuns(ws: pl.rynasiewicz.mutationtesting.config.Workspace) =
        ws.copy(adapter = ws.adapter!!.copy(capabilities = ws.adapter!!.capabilities.orEmpty() + pl.rynasiewicz.mutationtesting.config.Capability.BASELINE_RUNS))

    @Test
    fun `baselineRuns of an adapter that does not declare it never reaches the fingerprint`() {
        val base = workspace("/p")
        val none = of(base, Path.of("/p")).keys
        assertEquals(none, of(base.copy(baselineRuns = 3), Path.of("/p")).keys)
        assertEquals(null, configStaleness(none, of(base.copy(baselineRuns = 3), Path.of("/p")).keys))
    }

    @Test
    fun `baselineRuns changes the fingerprint and makes targets outdated, absent leaves it alone`() {
        val base = withBaselineRuns(workspace("/p"))
        val none = of(base, Path.of("/p")).keys
        val one = of(base.copy(baselineRuns = 1), Path.of("/p")).keys
        val three = of(base.copy(baselineRuns = 3), Path.of("/p")).keys
        assertFalse(Fingerprint.BASELINE_RUNS in none)
        assertEquals(StaleReason.CONFIG_CHANGED, configStaleness(none, one)?.reason)
        assertEquals(StaleReason.CONFIG_CHANGED, configStaleness(one, three)?.reason)
    }

    @Test
    fun `a mutator selection changes the fingerprint and makes targets outdated, absent leaves it alone`() {
        val base = workspace("/p").let { it.copy(adapter = it.adapter!!.copy(capabilities = it.adapter!!.capabilities.orEmpty() + pl.rynasiewicz.mutationtesting.config.Capability.MUTATOR_SELECTION)) }
        val none = of(base, Path.of("/p")).keys
        val excluding = of(base.copy(mutators = MutatorSelection(exclude = listOf("Void*"))), Path.of("/p")).keys
        val other = of(base.copy(mutators = MutatorSelection(exclude = listOf("Math*"))), Path.of("/p")).keys
        assertFalse(Fingerprint.MUTATORS in none)
        assertTrue(Fingerprint.MUTATORS in excluding)
        assertEquals(StaleReason.CONFIG_CHANGED, configStaleness(none, excluding)?.reason)
        assertEquals(StaleReason.CONFIG_CHANGED, configStaleness(excluding, other)?.reason)
        val incapable = base.copy(adapter = base.adapter!!.copy(capabilities = emptyList()), mutators = MutatorSelection(exclude = listOf("Void*")))
        assertFalse(Fingerprint.MUTATORS in of(incapable, Path.of("/p")).keys)
    }

    private fun of(ws: Workspace, root: Path, os: Os = Os.WINDOWS) = Fingerprint.of(ws, root, described, protocolVersion = 1, os = os)

    @Test
    fun `an audit run carries the audit key, an ordinary run does not`() {
        val ws = workspace("/p")
        val audit = Fingerprint.of(ws, Path.of("/p"), described, protocolVersion = 1, os = Os.LINUX, audit = true)
        assertEquals("true", audit.keys[Fingerprint.AUDIT])
        assertFalse(Fingerprint.AUDIT in of(ws, Path.of("/p"), Os.LINUX).keys)
    }

    @Test
    fun `the same project at two absolute paths has an equal fingerprint`() {
        // Roots are resolved on the host file system, so each host uses its own absolute form.
        val (one, two) = if (File.separatorChar == '\\') "C:\\work\\one" to "C:\\elsewhere\\two" else "/work/one" to "/elsewhere/two"
        val a = of(workspace(one), Path.of(one))
        val b = of(workspace(two), Path.of(two))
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
    fun `a parallelRuns-only change leaves the fingerprint equal`() {
        val root = Path.of("/p")
        val one = workspace("/p").copy(concurrency = Concurrency(parallelRuns = 1))
        val four = workspace("/p").copy(concurrency = Concurrency(parallelRuns = 4))
        assertEquals(of(one, root).keys, of(four, root).keys)
        assertEquals(of(workspace("/p"), root).keys, of(four, root).keys)
    }

    @Test
    fun `placeholders stay in the argv`() {
        assertTrue(Fingerprint.ALLOWED_PLACEHOLDERS.contains("historyDir"))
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

    private fun withOverrides(ws: Workspace, override: OsOverride) = ws.copy(adapter = ws.adapter!!.copy(windows = override, unix = override))

    @Test
    fun `argv is fingerprinted before the per-OS override, so both OSes agree`() {
        val ws = withOverrides(workspace("/p"), OsOverride(executable = "/p/tool/run.bat", prepare = listOf("own.exe")))
        val win = of(ws, Path.of("/p"), Os.WINDOWS).keys
        assertEquals(win, of(ws, Path.of("/p"), Os.LINUX).keys)
        assertEquals(of(workspace("/p"), Path.of("/p")).keys.getValue(Fingerprint.RUN_ARGV), win.getValue(Fingerprint.RUN_ARGV))
    }

    @Test
    fun `changing only the per-OS override leaves the fingerprint unchanged`() {
        val a = withOverrides(workspace("/p"), OsOverride(executable = "a.bat", run = listOf("x")))
        val b = withOverrides(workspace("/p"), OsOverride(executable = "b.bat", run = listOf("y")))
        assertEquals(of(a, Path.of("/p")).keys, of(b, Path.of("/p")).keys)
    }

    @Test
    fun `changing the base argv changes the fingerprint`() {
        val ws = workspace("/p")
        val changed = ws.copy(adapter = ws.adapter!!.copy(run = ws.adapter!!.run!! + "--extra"))
        assertNotEquals(of(ws, Path.of("/p")).keys.getValue(Fingerprint.RUN_ARGV), of(changed, Path.of("/p")).keys.getValue(Fingerprint.RUN_ARGV))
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

    private fun stamp(workspaceRoot: Path, version: String, hash: String) {
        val dir = Files.createDirectories(workspaceRoot.resolve(".mutation/adapters/dart_mutant"))
        Files.writeString(dir.resolve(AdapterStamp.FILE_NAME), "{\"version\": \"$version\", \"hash\": \"$hash\"}")
    }

    private fun stamped(workspaceRoot: Path) =
        Fingerprint.of(workspace("/p"), workspaceRoot, described, 1, Os.LINUX, workspaceRoot = workspaceRoot).keys

    @Test
    fun `the extracted files' recomputed hash is a fingerprint key`(@TempDir dir: Path) {
        val adapterDir = AdapterStamp.path(dir, "dart_mutant").parent
        Files.createDirectories(adapterDir)
        Files.writeString(adapterDir.resolve("run.dart"), "a")
        stamp(dir, "1.0.0", "h1")
        val before = stamped(dir)
        assertEquals(AdapterTreeHash.of(adapterDir, emptyList()), before[Fingerprint.ADAPTER_FILES])
        stamp(dir, "1.0.0", "h2")
        assertNull(configStaleness(before, stamped(dir)), "the stamp's own hash is not trusted")
        Files.writeString(adapterDir.resolve("run.dart"), "b")
        assertEquals(StaleReason.CONFIG_CHANGED, configStaleness(before, stamped(dir))?.reason)
    }

    @Test
    fun `no stamp leaves the key absent, not untracked`(@TempDir dir: Path) {
        val keys = stamped(dir)
        assertFalse(keys.containsKey(Fingerprint.ADAPTER_FILES))
        assertNull(configStaleness(keys, keys))
    }

    @Test
    fun `equal stamps at two absolute paths give equal fingerprints`(@TempDir a: Path, @TempDir b: Path) {
        stamp(a, "1.0.0", "h1")
        stamp(b, "1.0.0", "h1")
        assertEquals(stamped(a), stamped(b))
    }

    @Test
    fun `a history entry without the key against a stamped current one is CONFIG_CHANGED`(@TempDir dir: Path) {
        val before = stamped(dir)
        stamp(dir, "1.0.0", "h1")
        assertEquals(StaleReason.CONFIG_CHANGED, configStaleness(before, stamped(dir))?.reason)
    }

    @Test
    fun `a stamp recorded in history is not reported gone while the adapter is not described`(@TempDir dir: Path) {
        stamp(dir, "1.0.0", "h1")
        val before = stamped(dir)
        val undescribed = Fingerprint.of(workspace("/p"), dir, emptyMap(), 1, Os.LINUX, workspaceRoot = dir).keys
        assertFalse(undescribed.containsKey(Fingerprint.ADAPTER_FILES))
        assertNull(configStaleness(before, undescribed))
    }

    @Test
    fun `a stamp recorded in history and gone now is CONFIG_CHANGED`(@TempDir dir: Path) {
        stamp(dir, "1.0.0", "h1")
        val before = stamped(dir)
        Files.delete(dir.resolve(".mutation/adapters/dart_mutant/${AdapterStamp.FILE_NAME}"))
        assertEquals(StaleReason.CONFIG_CHANGED, configStaleness(before, stamped(dir))?.reason)
    }

    @Test
    fun `a changed stamp version with an equal hash stays fresh`(@TempDir dir: Path) {
        stamp(dir, "1.0.0", "h1")
        val before = stamped(dir)
        stamp(dir, "1.1.0", "h1")
        assertNull(configStaleness(before, stamped(dir)))
    }

    @Test
    fun `a malformed stamp is CONFIG_CHANGED against a valid one in either direction`(@TempDir dir: Path) {
        val stampFile = dir.resolve(".mutation/adapters/dart_mutant/${AdapterStamp.FILE_NAME}")
        for (malformed in listOf("not json", "{\"version\": \"1.0.0\", \"hash\": \"\"}")) {
            stamp(dir, "1.0.0", "h1")
            val valid = stamped(dir)
            Files.writeString(stampFile, malformed)
            val broken = stamped(dir)
            assertEquals(AdapterDescription.UNTRACKED, broken[Fingerprint.ADAPTER_FILES], malformed)
            assertEquals(StaleReason.CONFIG_CHANGED, configStaleness(valid, broken)?.reason, "valid -> $malformed")
            assertEquals(StaleReason.CONFIG_CHANGED, configStaleness(broken, valid)?.reason, "$malformed -> valid")
        }
    }

    @Test
    fun `a malformed stamp is untracked`(@TempDir dir: Path) {
        Files.createDirectories(dir.resolve(".mutation/adapters/dart_mutant"))
        Files.writeString(dir.resolve(".mutation/adapters/dart_mutant/${AdapterStamp.FILE_NAME}"), "not json")
        assertEquals(AdapterDescription.UNTRACKED, stamped(dir)[Fingerprint.ADAPTER_FILES])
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
