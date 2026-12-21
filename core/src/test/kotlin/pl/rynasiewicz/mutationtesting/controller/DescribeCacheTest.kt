package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Workspace
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.writeText

class DescribeCacheTest {
    @TempDir
    lateinit var root: Path

    private val tool: Path by lazy { root.resolve("bin/tool").also { Files.createDirectories(it.parent); it.writeText("v1") } }

    private val sdk: Path by lazy { root.resolve("sdk/bin/dart").also { Files.createDirectories(it.parent); it.writeText("sdk 3.9.0") } }

    private fun slash(path: Path) = path.toString().replace("\\", "/")

    private fun json(version: String = "0.5.1", mutators: String = """["b","a"]""", inputs: List<Path> = listOf(tool)) =
        """{"adapter":{"id":"dart_mutant","version":"1.0.0"},"tool":{"name":"dart_mutant","version":"$version"},"sdk":{"name":"dart","version":"3.9.0"},"mutators":$mutators,"inputs":[${inputs.joinToString(",") { "\"${slash(it)}\"" }}]}"""

    private fun workspace(describe: List<String>? = listOf("describe"), run: List<String> = listOf("run"), manifests: List<String>? = null) =
        Workspace(name = "app", adapter = Adapter(run = run, describe = describe), tests = manifests?.let { TestFiles(manifests = it) })

    private inner class Counting(var output: () -> CaptureOutcome? = { CaptureOutcome.Printed(json()) }) {
        var calls = 0
        private val cache = DescribeCache()
        fun cache() = this
        fun get(workspace: Workspace, root: Path) = cache.get(workspace, root) { ws -> calls++; if (ws.adapter!!.describe == null) null else output() }
        fun invalidate() = cache.invalidate()
        fun peek(workspace: Workspace, root: Path) = cache.peek(workspace, root)
    }

    private fun touch(path: Path, content: String) {
        val before = Files.getLastModifiedTime(path).toMillis()
        path.writeText(content)
        Files.setLastModifiedTime(path, FileTime.fromMillis(before + 5_000))
    }

    @Test
    fun `a valid description becomes fingerprint keys, mutators sorted`() {
        val result = Counting().cache().get(workspace(), root)
        assertEquals(
            mapOf(
                "adapter.id" to "dart_mutant", "adapter.version" to "1.0.0", "tool.name" to "dart_mutant",
                "tool.version" to "0.5.1", "sdk.version" to "3.9.0", "mutators" to "a,b",
            ),
            result.keys,
        )
        assertNull(result.problem)
    }

    @Test
    fun `fingerprint entries become describe-prefixed keys`() {
        val description = AdapterDescription.parse("""{"adapter":{"id":"a","version":"1"},"fingerprint":{"targetFramework":"net8.0","testProjects":"A.Tests"}}""")
        assertEquals("net8.0", description.keys()["describe.targetFramework"])
        assertEquals("A.Tests", description.keys()["describe.testProjects"])
    }

    @Test
    fun `no fingerprint field adds no keys`() {
        val keys = AdapterDescription.parse("""{"adapter":{"id":"a","version":"1"}}""").keys()
        assertEquals(AdapterDescription.untrackedKeys().keys, keys.keys)
    }

    @Test
    fun `null mutators read as untracked`() {
        val result = Counting { CaptureOutcome.Printed(json(mutators = "null")) }.cache().get(workspace(), root)
        assertEquals(AdapterDescription.UNTRACKED, result.keys["mutators"])
    }

    @Test
    fun `schema-invalid output is rejected with a problem and every key untracked`() {
        val result = Counting { CaptureOutcome.Printed("""{"tool":{"name":"t","version":"1"}}""") }.cache().get(workspace(), root)
        assertEquals(AdapterDescription.untrackedKeys(), result.keys)
        assertTrue(result.problem!!.contains("describe"))
    }

    @Test
    fun `output that is not JSON is rejected with a problem`() {
        val result = Counting { CaptureOutcome.Printed("dart_mutant 0.5.1") }.cache().get(workspace(), root)
        assertEquals(AdapterDescription.untrackedKeys(), result.keys)
        assertTrue(result.problem != null)
    }

    @Test
    fun `a failing describe shows the failure and the stderr tail`() {
        val result = Counting { CaptureOutcome.Failed(3, stderrTail = listOf("pub get failed", "no such package")) }.cache().get(workspace(), root)
        assertEquals("describe exited with code 3\npub get failed\nno such package", result.problem)
    }

    @Test
    fun `a failing describe is a problem, not an unchanged fingerprint`() {
        val result = Counting { CaptureOutcome.Failed(3) }.cache().get(workspace(), root)
        assertEquals(AdapterDescription.untrackedKeys(), result.keys)
        assertTrue(result.problem!!.contains("3"))
    }

    @Test
    fun `an adapter without describe has every describe key untracked and no problem`() {
        val result = Counting().cache().get(workspace(describe = null), root)
        assertEquals(AdapterDescription.untrackedKeys(), result.keys)
        assertNull(result.problem)
        assertTrue(AdapterDescription.untrackedKeys().values.all { it == AdapterDescription.UNTRACKED })
    }

    @Test
    fun `the cache is hit while the adapter config and inputs are unchanged`() {
        val counting = Counting()
        val cache = counting.cache()
        cache.get(workspace(), root)
        cache.get(workspace(), root)
        assertEquals(1, counting.calls)
    }

    @Test
    fun `a changed adapter config describes again`() {
        val counting = Counting()
        val cache = counting.cache()
        cache.get(workspace(), root)
        cache.get(workspace(run = listOf("run", "--other")), root)
        assertEquals(2, counting.calls)
    }

    @Test
    fun `a tool executable whose mtime changed describes again`() {
        val counting = Counting()
        val cache = counting.cache()
        cache.get(workspace(), root)
        Files.setLastModifiedTime(tool, FileTime.fromMillis(Files.getLastModifiedTime(tool).toMillis() + 5_000))
        counting.output = { CaptureOutcome.Printed(json(version = "0.6.0")) }
        assertEquals("0.6.0", cache.get(workspace(), root).keys["tool.version"])
        assertEquals(2, counting.calls)
    }

    @Test
    fun `a deleted input describes again`() {
        val counting = Counting()
        val cache = counting.cache()
        cache.get(workspace(), root)
        Files.delete(tool)
        cache.get(workspace(), root)
        assertEquals(2, counting.calls)
    }

    @Test
    fun `a completed run refreshes the description`() {
        val counting = Counting()
        val cache = counting.cache()
        cache.get(workspace(), root)
        cache.invalidate()
        cache.get(workspace(), root)
        assertEquals(2, counting.calls)
    }

    @Test
    fun `a failed describe is not cached`() {
        val counting = Counting { CaptureOutcome.Failed(1) }
        val cache = counting.cache()
        cache.get(workspace(), root)
        cache.get(workspace(), root)
        assertEquals(2, counting.calls)
    }

    @Test
    fun `an SDK executable listed in inputs that changed describes again`() {
        val counting = Counting { CaptureOutcome.Printed(json(inputs = listOf(sdk))) }
        val cache = counting.cache()
        cache.get(workspace(), root)
        touch(sdk, "sdk 3.10.0 upgraded")
        cache.get(workspace(), root)
        assertEquals(2, counting.calls)
    }

    @Test
    fun `a describe executable not listed in inputs that changed describes again`() {
        val counting = Counting { CaptureOutcome.Printed(json(inputs = emptyList())) }
        val cache = counting.cache()
        val ws = workspace(describe = listOf("bin/tool", "describe"))
        tool
        cache.get(ws, root)
        touch(tool, "v2 longer")
        cache.get(ws, root)
        assertEquals(2, counting.calls)
    }

    @Test
    fun `a changed lockfile describes again`() {
        val lock = root.resolve("pubspec.lock").also { it.writeText("a: 1") }
        val counting = Counting()
        val cache = counting.cache()
        val ws = workspace(manifests = listOf("pubspec.lock"))
        cache.get(ws, root)
        lock.writeText("a: 2")
        cache.get(ws, root)
        assertEquals(2, counting.calls)
    }

    @Test
    fun `an unchanged lockfile and executables are described once across runs`() {
        root.resolve("pubspec.lock").writeText("a: 1")
        val counting = Counting { CaptureOutcome.Printed(json(inputs = listOf(tool, sdk))) }
        val cache = counting.cache()
        val ws = workspace(describe = listOf("bin/tool", "describe"), manifests = listOf("pubspec.lock"))
        cache.get(ws, root)
        cache.get(ws, root)
        assertEquals(1, counting.calls)
    }

    @Test
    fun `peek returns a valid cached description and never runs describe`() {
        val cache = Counting()
        assertEquals(null, cache.peek(workspace(), root))
        val described = cache.get(workspace(), root)
        assertEquals(described, cache.peek(workspace(), root))
        cache.invalidate()
        assertEquals(null, cache.peek(workspace(), root))
        assertEquals(1, cache.calls)
    }

    private fun globbed(fingerprint: () -> String) = Counting {
        CaptureOutcome.Printed("""{"adapter":{"id":"stryker-net","version":"1.0.0"},"tool":{"name":"t","version":"1"},"sdk":{"name":"s","version":"1"},"mutators":[],"inputGlobs":["{*.csproj,**/*.csproj}"],"fingerprint":{"testProjects:src/Core/Core.csproj":"${fingerprint()}"}}""")
    }

    private fun project(rel: String) = root.resolve(rel).also { Files.createDirectories(it.parent); it.writeText("<Project />") }

    @Test
    fun `a new file matching inputGlobs describes again and its fingerprint change reads as CONFIG_CHANGED`() {
        project("src/Core/Core.csproj")
        project("tests/Core.Tests/Core.Tests.csproj")
        var tests = "tests/Core.Tests/Core.Tests.csproj"
        val counting = globbed { tests }
        val before = counting.get(workspace(), root).keys
        project("tests/Integration.Tests/Integration.Tests.csproj")
        tests += ";tests/Integration.Tests/Integration.Tests.csproj"
        val after = counting.get(workspace(), root).keys
        assertEquals(2, counting.calls)
        val staleness = configStaleness(before, after)!!
        assertEquals(StaleReason.CONFIG_CHANGED, staleness.reason)
        assertEquals(1, staleness.changedPaths.size)
        assertTrue(staleness.changedPaths.single().startsWith("describe.testProjects:src/Core/Core.csproj: "))
    }

    @Test
    fun `an edited file matching inputGlobs describes again`() {
        val core = project("src/Core/Core.csproj")
        val counting = globbed { "x" }
        counting.get(workspace(), root)
        touch(core, "<Project Sdk=\"Microsoft.NET.Sdk\" />")
        counting.get(workspace(), root)
        assertEquals(2, counting.calls)
    }

    @Test
    fun `unchanged files matching inputGlobs keep the description cached and fresh`() {
        project("src/Core/Core.csproj")
        val counting = globbed { "tests/Core.Tests/Core.Tests.csproj" }
        val before = counting.get(workspace(), root).keys
        root.resolve("src/Core/Notes.md").writeText("not a project")
        val after = counting.get(workspace(), root).keys
        assertEquals(1, counting.calls)
        assertNull(configStaleness(before, after))
    }

    @Test
    fun `a changed target framework answer is CONFIG_CHANGED`() {
        val keys = { tfm: String -> AdapterDescription.parse("""{"adapter":{"id":"a","version":"1"},"tool":{"name":"t","version":"1"},"sdk":{"name":"s","version":"1"},"mutators":[],"fingerprint":{"targetFramework":"$tfm"}}""").keys() }
        assertEquals(listOf("describe.targetFramework: net8.0 -> net10.0"), configStaleness(keys("net8.0"), keys("net10.0"))!!.changedPaths)
    }
}

class DescribeCacheSetupProblemTest {
    private val ws = Workspace(name = "app", adapter = Adapter(run = listOf("run"), describe = listOf("describe")))
    private val broken = CaptureOutcome.Failed(1, stderrTail = listOf("BROKEN_INSTALL: StrykerJS is installed but incomplete (missing semver). d. Fix: npm ci"))

    @Test
    fun `a failed describe keeps its setup problem until a re-check succeeds`(@TempDir root: Path) {
        val cache = DescribeCache()
        assertEquals("semver", cache.get(ws, root) { broken }.setup?.missing)
        assertEquals("semver", cache.setupProblem(ws)?.missing)
        val ok = """{"adapter":{"id":"a","version":"1"},"inputs":[]}"""
        assertNull(cache.recheck(ws, root) { CaptureOutcome.Printed(ok) })
        assertNull(cache.setupProblem(ws))
    }

    @Test
    fun `another failure is no setup problem`(@TempDir root: Path) {
        val cache = DescribeCache()
        assertNull(cache.get(ws, root) { CaptureOutcome.Failed(2, stderrTail = listOf("boom")) }.setup)
        assertNull(cache.setupProblem(ws))
    }

    @Test
    fun `a run's setup problem stands until it is cleared`() {
        val cache = DescribeCache()
        val problem = SetupProblem.parse(listOf("BROKEN_INSTALL: S is incomplete (missing semver). d. Fix: npm ci"))!!
        cache.noteSetupProblem(ws, problem)
        assertEquals(mapOf("app" to problem), cache.setupProblems())
        cache.invalidate()
        assertEquals(1, cache.setupProblems().size)
        cache.clearSetupProblem(ws)
        assertTrue(cache.setupProblems().isEmpty())
    }

    @Test
    fun `reading the problems never waits for a running describe`(@TempDir root: Path) {
        val cache = DescribeCache()
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val worker = Thread { cache.get(ws, root) { started.countDown(); release.await(); null } }.also { it.start() }
        started.await()
        val reader = java.util.concurrent.Executors.newSingleThreadExecutor().submit<Map<String, SetupProblem>> { cache.setupProblems() }
        assertTrue(reader.get(5, java.util.concurrent.TimeUnit.SECONDS).isEmpty())
        release.countDown()
        worker.join()
    }

    @Test
    fun `a noted problem survives a later describe and clears on a passing re-check`(@TempDir root: Path) {
        val cache = DescribeCache()
        val problem = SetupProblem.parse(listOf("BROKEN_INSTALL: S is incomplete (missing semver). d. Fix: npm ci"))!!
        cache.noteSetupProblem(ws, problem)
        cache.get(ws, root) { CaptureOutcome.Failed(2, stderrTail = listOf("boom")) }
        assertEquals(problem, cache.setupProblem(ws))
        val ok = "{\"adapter\":{\"id\":\"a\",\"version\":\"1\"},\"inputs\":[]}"
        assertNull(cache.recheck(ws, root) { CaptureOutcome.Printed(ok) })
    }
}
