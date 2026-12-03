package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.Concurrency
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.writeText

/** What `RunPreparation.prepare` decides for the IDE and the CLI alike, with a fake process launcher and a fake git. */
class RunPreparationTest {
    @TempDir
    lateinit var root: Path

    private val prefix = "@@ "
    private val launched = mutableListOf<String>()
    private val testPath = "test/a_test.dart"
    private var runScript: () -> Unit = {}
    private var runExit = 0
    private var report = """{"schemaVersion":"2","thresholds":{"high":80,"low":60},"files":{"lib/a.dart":{"language":"dart","source":"a","mutants":[{"id":"0","mutatorName":"Arithmetic","replacement":"x","status":"Killed","location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}},"killedBy":["0"]}]}},"testFiles":{"$testPath":{"tests":[{"id":"0","name":"t"}]}}}"""

    private inner class FakeLauncher : ProcessLauncher {
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            val head = argv.first()
            launched += head
            if (head == "run") {
                runScript()
                if (runExit == 0) root.resolve("out").also(Files::createDirectories).resolve("report.json").writeText(report)
            }
            val stdout = when (head) {
                "run" -> if (runExit == 0) "$prefix{\"type\":\"runFinished\",\"report\":\"out/report.json\"}\n" else ""
                "imports" -> """{"lib/a.dart":[],"lib/b.dart":[],"$testPath":[]}"""
                "describe" -> """{"adapter":{"id":"fake","version":"1.0.0"}}"""
                else -> ""
            }
            return object : AdapterProcess {
                override val stdout: InputStream = ByteArrayInputStream(stdout.toByteArray())
                override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
                override val tree: ProcNode = FakeNode(head)
                override fun waitFor(timeout: Duration) = true
                override fun exitCode() = if (head == "run") runExit else 0
            }
        }
    }

    private object NoLock : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private class FakeGit(val answers: Map<String, GitResult>) : GitRunner {
        override fun run(dir: Path, args: List<String>): GitResult =
            answers.entries.firstOrNull { args.contains(it.key) }?.value ?: GitResult(0, "")
    }

    private fun changedBy(diff: String) = FakeGit(mapOf("--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n"), "diff" to GitResult(0, diff)))

    private fun workspace(caps: List<Capability> = listOf(Capability.FILE_TARGET, Capability.TEST_SELECTION), inPlace: Boolean? = null) = Workspace(
        name = "app",
        adapter = Adapter(
            prepare = listOf("prepare"), run = listOf("run", "\${target}"), cleanup = listOf("cleanup"), describe = listOf("describe"),
            listImports = listOf("imports"), events = EventChannel.STDOUT, eventPrefix = prefix, capabilities = caps, mutatesInPlace = inPlace,
        ),
        sources = SourceFiles(include = listOf("lib/**/*.dart")),
        concurrency = Concurrency(parallelRuns = 1),
    )

    private val commands by lazy { CommandRunner(FakeLauncher(), RunSlots(), NoLock) }
    private val observer = RecordingObserver()
    private val cache = DescribeCache()
    private val discoveries = mutableListOf<Int>()
    private val history by lazy { HistoryStore(root.resolve("history"), "app", Storage(reportName = "{runId}.json")) }

    private fun preparation(git: GitRunner? = null) = RunPreparation(commands, cache, { discoveries += 1; Discovery(emptyList(), emptyList()) }, git)

    private fun sources() {
        listOf("lib/a.dart", "lib/b.dart", testPath).forEach { path -> root.resolve(path).also { Files.createDirectories(it.parent) }.writeText("x") }
    }

    private fun intent(
        target: String? = "lib",
        workspace: Workspace = workspace(),
        audit: Boolean = false,
        sample: Int? = null,
        subset: Boolean = false,
        narrowed: Boolean = false,
        since: String? = null,
        reuse: Boolean = true,
        rerun: RerunTarget? = null,
        restricted: Boolean = true,
    ) = RunIntent(
        workspace, root, target, RunContext(root, mapOf("target" to target.orEmpty()), { null }, journal = root.resolve("reports/app.journal"), audit = audit, rerun = rerun),
        sampleSize = sample, subset = subset, testsRestricted = restricted, testProvenance = mapOf(testPath to listOf("x")), narrowed = narrowed, since = since, reuse = reuse,
    )

    private fun ready(prepared: Prepared) = (prepared as Prepared.Ready).spec

    private fun full(spec: RunSpec) = spec.mode as RunMode.Full

    @Test
    fun `a subset run calls neither listImports nor a forced describe`() {
        sources()
        cache.get(workspace(), root) { commands.describe(it, RunContext(root, emptyMap(), { null }), observer) }
        launched.clear()
        val spec = ready(preparation().prepare(intent(subset = true), observer))
        assertEquals(RunMode.Subset(null), spec.mode)
        assertFalse("imports" in launched)
        assertFalse("describe" in launched)
        launched.clear()
        preparation().prepare(intent(), observer)
        assertEquals(listOf("describe", "imports"), launched.filter { it == "describe" || it == "imports" })
    }

    @Test
    fun `an adapter without listImports turns reuse off with one line and gets no forced describe`() {
        sources()
        val without = workspace().let { it.copy(adapter = it.adapter!!.copy(listImports = null)) }
        cache.get(without, root) { commands.describe(it, RunContext(root, emptyMap(), { null }), observer) }
        launched.clear()
        val spec = ready(preparation().prepare(intent(workspace = without), observer))
        assertEquals(listOf(ReuseInputs.NO_IMPORTS_NOTE), observer.output)
        assertNull(full(spec).closures)
        assertFalse("describe" in launched, "the cached answer stands")
    }

    @Test
    fun `a run that did not ask for reuse is told nothing about reuse being off`() {
        sources()
        val without = workspace().let { it.copy(adapter = it.adapter!!.copy(listImports = null)) }
        preparation().prepare(intent(workspace = without, reuse = false), observer)
        assertEquals(emptyList<String>(), observer.output.filter { it.startsWith("Reuse is off") })
    }

    @Test
    fun `an audit run's fingerprint carries audit and an ordinary one does not`() {
        sources()
        assertEquals("true", ready(preparation().prepare(intent(audit = true), observer)).fingerprint!!.keys[Fingerprint.AUDIT])
        assertNull(ready(preparation().prepare(intent(), observer)).fingerprint!!.keys[Fingerprint.AUDIT])
    }

    @Test
    fun `a diff run calls describe once and still records the adapter version`() {
        sources()
        val git = changedBy("diff --git lib/a.dart lib/a.dart\n+++ lib/a.dart\n@@ -1,0 +5,2 @@\n")
        val spec = ready(preparation(git).prepare(intent(target = "lib", since = "origin/main", reuse = false), observer))
        assertTrue(spec.mode is RunMode.Diff)
        assertEquals(1, launched.count { it == "describe" })
        assertEquals("1.0.0", spec.adapterVersion)
        assertNotNull(spec.fingerprint)
    }

    @Test
    fun `a run without reuse stores closures and does not use stored results, a run with reuse does`() {
        sources()
        val stored = full(ready(preparation().prepare(intent(reuse = false), observer)))
        assertNull(stored.reuse)
        assertEquals(setOf("lib/a.dart", "lib/b.dart"), stored.closures!!.keys)
        assertTrue(observer.output.none { it.startsWith("Reuse is off") })
        val used = full(ready(preparation().prepare(intent(reuse = true), observer)))
        assertNotNull(used.reuse)
        assertEquals(stored.closures, used.closures)
    }

    @Test
    fun `a sampled, audit, narrowed, rerun or subset run stores no closures and asks for no imports`() {
        sources()
        val runs = listOf(
            intent(sample = 5), intent(audit = true), intent(narrowed = true), intent(rerun = RerunTarget("0", "x")), intent(subset = true),
        )
        runs.forEach { run ->
            launched.clear()
            val mode = ready(preparation().prepare(run, observer)).mode
            assertNull((mode as? RunMode.Full)?.closures)
            assertNull((mode as? RunMode.Full)?.reuse)
            assertFalse("imports" in launched)
        }
    }

    @Test
    fun `the prepared context says whether the tests were narrowed by hand`() {
        sources()
        assertTrue(ready(preparation().prepare(intent(), observer)).context.testsNarrowed)
        assertFalse(ready(preparation().prepare(intent(restricted = false), observer)).context.testsNarrowed)
    }

    @Test
    fun `an id target protects every source file on an adapter that takes ids and has no reuse inputs`() {
        sources()
        val ids = workspace(caps = listOf(Capability.TEST_SELECTION))
        val spec = ready(preparation().prepare(intent(target = "package:app/a", workspace = ids), observer))
        assertEquals(setOf(root.resolve("lib/a.dart"), root.resolve("lib/b.dart")), spec.context.targetFiles.toSet())
        assertNull(full(spec).closures)
        assertNull(full(spec).reuse)
    }

    @Test
    fun `an id target asks for no imports, and a well-formed missing path is a bad target`() {
        sources()
        val ids = workspace(caps = listOf(Capability.TEST_SELECTION))
        launched.clear()
        preparation().prepare(intent(target = "package:app/a", workspace = ids), observer)
        assertFalse("imports" in launched)
        assertTrue(preparation().prepare(intent(target = "lib/missing.dart"), observer) is Prepared.BadTarget)
    }

    @Test
    fun `a run that stores closures forces describe even when it does not use reuse`() {
        sources()
        cache.get(workspace(), root) { commands.describe(it, RunContext(root, emptyMap(), { null }), observer) }
        launched.clear()
        preparation().prepare(intent(reuse = false), observer)
        assertEquals(1, launched.count { it == "describe" })
    }

    @Test
    fun `no target, a blank target and a dot all protect the sources by path`() {
        sources()
        listOf(null, "", " ", ".").forEach { target ->
            val spec = ready(preparation().prepare(intent(target = target), observer))
            assertEquals(setOf(root.resolve("lib/a.dart"), root.resolve("lib/b.dart")), spec.context.targetFiles.toSet(), "target=$target")
        }
    }

    @Test
    fun `an id target on an in-place adapter is restored after a crash`() {
        sources()
        val original = Files.readString(root.resolve("lib/a.dart"))
        val ids = workspace(caps = listOf(Capability.TEST_SELECTION), inPlace = true)
        runScript = { root.resolve("lib/a.dart").writeText("MUTATED") }
        runExit = 1
        val spec = ready(preparation().prepare(intent(target = "package:app/a", workspace = ids), observer))
        MutationRunController(commands).run(spec, observer, history)
        assertEquals(original, Files.readString(root.resolve("lib/a.dart")))
    }

    @Test
    fun `a non-path target on an adapter that takes only paths is a bad target`() {
        sources()
        val bad = preparation().prepare(intent(target = "package:app/a"), observer)
        assertTrue(bad is Prepared.BadTarget)
        assertTrue("package:app/a" in (bad as Prepared.BadTarget).message)
        assertTrue(preparation().prepare(intent(target = "lib/a.dart"), observer) is Prepared.Ready)
    }

    @Test
    fun `an in-place adapter with nothing to protect is a bad target`() {
        val empty = workspace(inPlace = true)
        Files.createDirectories(root.resolve("lib"))
        assertEquals(Prepared.BadTarget(RunPreparation.NOTHING_TO_PROTECT), preparation().prepare(intent(target = "lib", workspace = empty), observer))
    }

    @Test
    fun `a diff run is stored with its fingerprint, marked diff, without closures, and is never a reuse source`() {
        sources()
        val git = changedBy("diff --git lib/a.dart lib/a.dart\n+++ lib/a.dart\n@@ -1,0 +1,1 @@\n")
        val spec = ready(preparation(git).prepare(intent(target = "lib", since = "origin/main", reuse = false), observer))
        val entry = (MutationRunController(commands).run(spec, observer, history).record as RecordResult.Stored).entry
        assertNotNull(entry.fingerprint)
        assertTrue(entry.subset)
        assertNull(entry.closureDigests)
        assertNull(history.lastFullFor("lib"))
    }

    @Test
    fun `an empty diff is nothing changed with the count of files outside the workspace`() {
        sources()
        assertEquals(Prepared.NothingChanged(0), preparation(changedBy("")).prepare(intent(since = "origin/main"), observer))
        val outside = FakeGit(mapOf(
            "--show-prefix" to GitResult(0, "sub/\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n"),
            "diff" to GitResult(0, "diff --git other/x.dart other/x.dart\n+++ other/x.dart\n@@ -1,0 +1,1 @@\n"),
        ))
        assertEquals(Prepared.NothingChanged(1), preparation(outside).prepare(intent(since = "origin/main"), observer))
    }

    @Test
    fun `a bad base is the diff failure's own message`() {
        sources()
        val git = FakeGit(mapOf("--verify" to GitResult(1, "")))
        val prepared = preparation(git).prepare(intent(since = "origin/main"), observer) as Prepared.BadBase
        assertTrue(prepared.message.startsWith("base ref 'origin/main' does not exist here"), prepared.message)
    }

    @Test
    fun `a cancelled git ends the preparation as cancelled`() {
        sources()
        val git = FakeGit(mapOf("--show-prefix" to GitResult(ProcessGitRunner.CANCELLED, "")))
        assertEquals(Prepared.Cancelled, preparation(git).prepare(intent(since = "origin/main"), observer))
    }
}
