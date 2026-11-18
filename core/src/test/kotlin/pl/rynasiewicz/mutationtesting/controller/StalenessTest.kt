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
    private val config = mapOf(Fingerprint.RUN_ARGV to "[\"run\"]", Fingerprint.TIMEOUT to "30", "tool.version" to "1.0")

    private fun write(rel: String, text: String) = root.resolve(rel).also { Files.createDirectories(it.parent); it.writeText(text) }

    private fun hashes(vararg paths: String) = Watch.hashFiles(root, paths.toSet())

    /** A complete entry as a run writes it now: watched files, fingerprint, the tests it used and manifests. */
    private fun lastRun(
        tests: Map<String, UsedTest> = emptyMap(),
        manifests: Map<String, String> = emptyMap(),
        fingerprint: Map<String, String> = config,
    ) = HistoryEntry(
        runId = "1",
        target = "lib",
        watched = Watch.fingerprint(root, globs),
        fingerprint = RunFingerprint(fingerprint),
        tests = tests,
        manifests = manifests,
    )

    private fun used(vararg paths: String, provenance: String = "import") =
        hashes(*paths).mapValues { UsedTest(it.value, listOf(provenance)) }

    private fun now(
        fingerprint: Map<String, String> = config,
        manifests: Map<String, String> = emptyMap(),
        allTests: List<String> = emptyList(),
    ) = CurrentInputs(
        watched = Watch.fingerprint(root, globs),
        fingerprint = fingerprint,
        manifests = manifests,
        allTests = allTests,
        hashFiles = { Watch.hashFiles(root, it) },
    )

    private fun reason(last: HistoryEntry?, current: CurrentInputs = now(), running: Boolean = false) = staleness(last, current, running).reason

    @Test
    fun `a target never run shows no run`() {
        assertEquals(StaleReason.NO_RUN, reason(null))
    }

    @Test
    fun `unchanged inputs keep the target fresh`() {
        write("lib/a.dart", "a")
        assertEquals(Staleness(StaleReason.FRESH), staleness(lastRun(), now(), running = false))
    }

    @Test
    fun `a changed watched file is SOURCE_CHANGED and names the file`() {
        val a = write("lib/a.dart", "a")
        val last = lastRun()
        a.writeText("b")
        assertEquals(Staleness(StaleReason.SOURCE_CHANGED, listOf("lib/a.dart")), staleness(last, now(), running = false))
    }

    @Test
    fun `a format-only edit is SOURCE_CHANGED`() {
        val a = write("lib/a.dart", "int f() => 1;")
        val last = lastRun()
        a.writeText("int f() =>   1;\n")
        assertEquals(StaleReason.SOURCE_CHANGED, reason(last))
    }

    @Test
    fun `a touched file with the same content is not stale`() {
        val a = write("lib/a.dart", "a")
        val last = lastRun()
        Files.setLastModifiedTime(a, FileTime.fromMillis(Files.getLastModifiedTime(a).toMillis() + 60_000))
        assertEquals(StaleReason.FRESH, reason(last))
    }

    @Test
    fun `a file outside the globs does not make it stale`() {
        write("lib/a.dart", "a")
        val last = lastRun()
        write("docs/notes.md", "n")
        assertEquals(StaleReason.FRESH, reason(last))
    }

    @Test
    fun `a run in progress does not mark its own target stale`() {
        val a = write("lib/a.dart", "a")
        val last = lastRun()
        a.writeText("mutated in place")
        assertEquals(StaleReason.FRESH, reason(last, running = true))
    }

    @Test
    fun `with no watch globs an edited reported source is SOURCE_CHANGED`() {
        val a = write("lib/a.dart", "a")
        val last = lastRun().copy(watched = emptyMap(), sources = hashes("lib/a.dart"))
        val current = now().copy(watched = emptyMap())
        assertEquals(StaleReason.FRESH, reason(last, current))
        a.writeText("edited")
        assertEquals(Staleness(StaleReason.SOURCE_CHANGED, listOf("lib/a.dart")), staleness(last, current, running = false))
    }

    @Test
    fun `an edited used test is TESTS_CHANGED and names it`() {
        write("lib/a.dart", "a")
        val t = write("spec/a_test.dart", "t")
        val last = lastRun(tests = used("spec/a_test.dart"))
        t.writeText("t2")
        assertEquals(Staleness(StaleReason.TESTS_CHANGED, listOf("spec/a_test.dart")), staleness(last, now(), running = false))
    }

    @Test
    fun `a deleted used test is TESTS_CHANGED`() {
        val t = write("spec/a_test.dart", "t")
        val last = lastRun(tests = used("spec/a_test.dart"))
        Files.delete(t)
        assertEquals(Staleness(StaleReason.TESTS_CHANGED, listOf("spec/a_test.dart")), staleness(last, now(), running = false))
    }

    @Test
    fun `an unrestricted run is TESTS_CHANGED when a test is added to the discovered set`() {
        write("spec/a_test.dart", "t")
        val last = lastRun(tests = used("spec/a_test.dart", provenance = UsedTests.ALL))
        assertEquals(StaleReason.FRESH, reason(last, now(allTests = listOf("spec/a_test.dart"))))
        val current = now(allTests = listOf("spec/a_test.dart", "spec/b_test.dart"))
        assertEquals(Staleness(StaleReason.TESTS_CHANGED, listOf("spec/b_test.dart")), staleness(last, current, running = false))
    }

    @Test
    fun `a restricted run ignores tests added outside its selection`() {
        write("spec/a_test.dart", "t")
        val last = lastRun(tests = used("spec/a_test.dart"))
        assertEquals(StaleReason.FRESH, reason(last, now(allTests = listOf("spec/a_test.dart", "spec/b_test.dart"))))
    }

    @Test
    fun `a changed or newly appearing manifest is TESTS_CHANGED`() {
        val last = lastRun(manifests = mapOf("pubspec.lock" to "h1"))
        assertEquals(Staleness(StaleReason.TESTS_CHANGED, listOf("pubspec.lock")), staleness(last, now(manifests = mapOf("pubspec.lock" to "h2")), running = false))
        val appeared = now(manifests = mapOf("pubspec.lock" to "h1", "analysis_options.yaml" to "h3"))
        assertEquals(Staleness(StaleReason.TESTS_CHANGED, listOf("analysis_options.yaml")), staleness(last, appeared, running = false))
    }

    @Test
    fun `a changed describe fingerprint entry is CONFIG_CHANGED naming the key`() {
        val last = lastRun(fingerprint = config + ("describe.testProjects" to "A.Tests"))
        val changed = now(fingerprint = config + ("describe.testProjects" to "A.Tests,B.Tests"))
        assertEquals(
            Staleness(StaleReason.CONFIG_CHANGED, listOf("describe.testProjects: A.Tests -> A.Tests,B.Tests")),
            staleness(last, changed, running = false),
        )
    }

    @Test
    fun `an argv or timeout change is CONFIG_CHANGED with old and new values`() {
        val last = lastRun()
        val changed = config + (Fingerprint.TIMEOUT to "60")
        assertEquals(Staleness(StaleReason.CONFIG_CHANGED, listOf("timeout: 30 -> 60")), staleness(last, now(fingerprint = changed), running = false))
        assertEquals(StaleReason.CONFIG_CHANGED, reason(last, now(fingerprint = config + (Fingerprint.RUN_ARGV to "[\"run\",\"-v\"]"))))
    }

    @Test
    fun `a manifest glob change is CONFIG_CHANGED`() {
        val last = lastRun(fingerprint = config + (Fingerprint.MANIFEST_GLOBS to "[\"pubspec.lock\"]"))
        assertEquals(StaleReason.CONFIG_CHANGED, reason(last, now(fingerprint = config + (Fingerprint.MANIFEST_GLOBS to "[\"*.lock\"]"))))
    }

    @Test
    fun `an untracked key on either side is CONFIG_CHANGED, never equal`() {
        val untracked = config + ("tool.version" to AdapterDescription.UNTRACKED)
        assertEquals(StaleReason.CONFIG_CHANGED, reason(lastRun(fingerprint = untracked), now(fingerprint = untracked)))
        assertEquals(StaleReason.CONFIG_CHANGED, reason(lastRun(), now(fingerprint = untracked)))
        assertEquals(StaleReason.CONFIG_CHANGED, reason(lastRun(fingerprint = untracked), now(fingerprint = config - "tool.version")))
    }

    @Test
    fun `a key not known now is not compared`() {
        assertEquals(StaleReason.FRESH, reason(lastRun(), now(fingerprint = config - "tool.version")))
    }

    @Test
    fun `a legacy entry with any recorded field missing is CONFIG_CHANGED`() {
        val full = lastRun()
        listOf(full.copy(fingerprint = null), full.copy(tests = null), full.copy(manifests = null)).forEach {
            assertEquals(StaleReason.CONFIG_CHANGED, reason(it))
        }
    }

    @Test
    fun `the highest-priority reason wins when several apply`() {
        val a = write("lib/a.dart", "a")
        val last = lastRun(manifests = mapOf("pubspec.lock" to "h1"))
        a.writeText("b")
        val all = now(fingerprint = config + (Fingerprint.TIMEOUT to "60"), manifests = mapOf("pubspec.lock" to "h2"))
        assertEquals(StaleReason.SOURCE_CHANGED, reason(last, all))
        assertEquals(StaleReason.CONFIG_CHANGED, reason(last.copy(watched = Watch.fingerprint(root, globs)), all))
        assertEquals(StaleReason.TESTS_CHANGED, reason(last.copy(watched = Watch.fingerprint(root, globs)), all.copy(fingerprint = config)))
    }

    @Test
    fun `hashFiles hashes the named files and skips one that is gone`(@TempDir dir: Path) {
        Files.createDirectories(dir.resolve("lib"))
        dir.resolve("lib/a.dart").writeText("a")
        assertEquals(mapOf("lib/a.dart" to Watch.hash("a".toByteArray())), Watch.hashFiles(dir, setOf("lib/a.dart", "lib/gone.dart")))
    }

    @Test
    fun `a sampled run after an edit is PARTIAL_ONLY, a full run after it is FRESH`() {
        val a = write("lib/a.dart", "a")
        val full = lastRun().copy(finishedAtMillis = 1)
        a.writeText("b")
        val sampled = lastRun().copy(runId = "2", finishedAtMillis = 2, sampled = true)
        assertEquals(Staleness(StaleReason.PARTIAL_ONLY, listOf("lib/a.dart")), staleness(full, now(), running = false, lastPartialRun = sampled))
        val newFull = lastRun().copy(runId = "3", finishedAtMillis = 3)
        assertEquals(StaleReason.FRESH, staleness(newFull, now(), running = false, lastPartialRun = sampled).reason)
    }

    @Test
    fun `restricted and subset runs after an edit are PARTIAL_ONLY too`() {
        val a = write("lib/a.dart", "a")
        val full = lastRun().copy(finishedAtMillis = 1)
        a.writeText("b")
        listOf(lastRun().copy(testsRestricted = true), lastRun().copy(subset = true)).forEach {
            assertEquals(StaleReason.PARTIAL_ONLY, staleness(full, now(), running = false, lastPartialRun = it.copy(finishedAtMillis = 2)).reason)
        }
    }

    @Test
    fun `a partial run that is itself out of date leaves the full run's reason`() {
        val a = write("lib/a.dart", "a")
        val full = lastRun().copy(finishedAtMillis = 1)
        a.writeText("b")
        val sampled = lastRun().copy(finishedAtMillis = 2, sampled = true)
        a.writeText("c")
        assertEquals(StaleReason.SOURCE_CHANGED, staleness(full, now(), running = false, lastPartialRun = sampled).reason)
    }

    @Test
    fun `a partial run older than the full run is ignored`() {
        val a = write("lib/a.dart", "a")
        val sampled = lastRun().copy(finishedAtMillis = 1, sampled = true)
        val full = lastRun().copy(finishedAtMillis = 2)
        a.writeText("b")
        assertEquals(StaleReason.SOURCE_CHANGED, staleness(full, now(), running = false, lastPartialRun = sampled).reason)
    }

    @Test
    fun `only partial runs and no full run is PARTIAL_ONLY`() {
        write("lib/a.dart", "a")
        assertEquals(StaleReason.PARTIAL_ONLY, staleness(null, now(), running = false, lastPartialRun = lastRun().copy(sampled = true)).reason)
    }

    /** A run of lib/x.dart and lib/y.dart, each with its own test, plus [shared] used by both. */
    private fun multiRun(shared: String = "import", target: String = "lib/x.dart,lib/y.dart"): HistoryEntry {
        write("lib/x.dart", "x"); write("lib/y.dart", "y"); write("pubspec.yaml", "p")
        write("test/x_test.dart", "tx"); write("test/y_test.dart", "ty"); write("test/all_test.dart", "ta")
        val tests = used("test/x_test.dart", "test/y_test.dart") + used("test/all_test.dart", provenance = shared)
        return HistoryEntry(
            runId = "1", target = target,
            watched = Watch.fingerprint(root, multiGlobs),
            fingerprint = RunFingerprint(config), tests = tests, manifests = emptyMap(),
        )
    }

    private val multiGlobs = listOf("lib/**", "pubspec.yaml")

    private fun nowWithPubspec() = now().copy(watched = Watch.fingerprint(root, multiGlobs))

    private fun scoped(entry: HistoryEntry, path: String) =
        staleness(entry, nowWithPubspec(), running = false, scope = StaleScope(path, setOf("test/${path.substringAfterLast('/').removeSuffix(".dart")}_test.dart"))).reason

    @Test
    fun `a source edit in one file of a multi-file run leaves the other file FRESH`() {
        val run = multiRun()
        write("lib/y.dart", "y2")
        assertEquals(StaleReason.FRESH, scoped(run, "lib/x.dart"))
        assertEquals(StaleReason.SOURCE_CHANGED, scoped(run, "lib/y.dart"))
    }

    @Test
    fun `an edit of one file's own test leaves the other file FRESH`() {
        val run = multiRun()
        write("test/y_test.dart", "ty2")
        assertEquals(StaleReason.FRESH, scoped(run, "lib/x.dart"))
        assertEquals(StaleReason.TESTS_CHANGED, scoped(run, "lib/y.dart"))
    }

    @Test
    fun `an ALL-provenance test or a watched file outside every listed target makes both stale`() {
        val all = multiRun(shared = UsedTests.ALL)
        write("test/all_test.dart", "ta2")
        assertEquals(StaleReason.TESTS_CHANGED, scoped(all, "lib/x.dart"))
        val run = multiRun()
        write("pubspec.yaml", "p2")
        assertEquals(StaleReason.SOURCE_CHANGED, scoped(run, "lib/x.dart"))
        assertEquals(StaleReason.SOURCE_CHANGED, scoped(run, "lib/y.dart"))
    }

    @Test
    fun `a test discovery newly relates to the file makes a selected run TESTS_CHANGED`() {
        write("lib/a.dart", "a"); write("test/a_test.dart", "t")
        val run = lastRun(tests = used("test/a_test.dart")).copy(target = "lib/a.dart")
        val scope = StaleScope("lib/a.dart", setOf("test/a_test.dart", "test/a_extra_test.dart"))
        assertEquals(Staleness(StaleReason.TESTS_CHANGED, listOf("test/a_extra_test.dart")), staleness(run, now(), running = false, scope = scope))
    }

    @Test
    fun `a test the user unticked is not an added test`() {
        write("lib/a.dart", "a"); write("test/a_test.dart", "t")
        val narrowed = lastRun(tests = used("test/a_test.dart")).copy(target = "lib/a.dart", testsRestricted = true, narrowed = true, finishedAtMillis = 2)
        val scope = StaleScope("lib/a.dart", setOf("test/a_test.dart", "test/b_test.dart"))
        assertEquals(StaleReason.PARTIAL_ONLY, staleness(null, now(), running = false, lastPartialRun = narrowed, scope = scope).reason)
    }

    @Test
    fun `a source edit in one file of a folder run leaves the other file FRESH`() {
        val run = multiRun(target = "lib")
        write("lib/y.dart", "y2")
        assertEquals(StaleReason.FRESH, scoped(run, "lib/x.dart"))
        assertEquals(StaleReason.SOURCE_CHANGED, scoped(run, "lib/y.dart"))
    }

    @Test
    fun `an edit of one file's own test leaves the other file of a folder run FRESH`() {
        val run = multiRun(target = "lib")
        write("test/y_test.dart", "ty2")
        assertEquals(StaleReason.FRESH, scoped(run, "lib/x.dart"))
        assertEquals(StaleReason.TESTS_CHANGED, scoped(run, "lib/y.dart"))
    }

    @Test
    fun `a watched file outside the folder makes every file of a folder run stale`() {
        val run = multiRun(target = "lib")
        write("pubspec.yaml", "p2")
        assertEquals(StaleReason.SOURCE_CHANGED, scoped(run, "lib/x.dart"))
        assertEquals(StaleReason.SOURCE_CHANGED, scoped(run, "lib/y.dart"))
    }

    @Test
    fun `a run judged for its own target sees every change under it`() {
        val run = multiRun(target = "lib/x.dart")
        write("lib/x.dart", "x2")
        assertEquals(StaleReason.SOURCE_CHANGED, scoped(run, "lib/x.dart"))
    }

    /** lib/a.dart imports lib/b.dart, which imports lib/c.dart; [changed] files count as modified after the run. */
    private fun deps(depth: Int, vararg changed: String) = DepsCheck(
        roots = setOf("lib/a.dart"),
        depth = depth,
        imports = { mapOf("lib/a.dart" to listOf("lib/b.dart"), "lib/b.dart" to listOf("lib/c.dart", "lib/a.dart"))[it].orEmpty() },
        modifiedAfter = { path, _ -> path in changed },
    )

    /** lib/a.dart imports lib/b.dart, last modified at [modifiedAt]. */
    private fun depsModifiedAt(modifiedAt: Long) = DepsCheck(setOf("lib/a.dart"), 1, { if (it == "lib/a.dart") listOf("lib/b.dart") else emptyList() }) { _, since -> modifiedAt > since }

    @Test
    fun `an import modified while the run was in progress is DEPS_MAYBE`() {
        val run = lastRun().copy(startedAtMillis = 10, finishedAtMillis = 20)
        assertEquals(StaleReason.DEPS_MAYBE, staleness(run, now(), running = false, deps = depsModifiedAt(15)).reason)
        assertEquals(StaleReason.FRESH, staleness(run, now(), running = false, deps = depsModifiedAt(5)).reason)
    }

    @Test
    fun `an entry without a start time compares with its finish time`() {
        val run = lastRun().copy(startedAtMillis = null, finishedAtMillis = 20)
        assertEquals(StaleReason.FRESH, staleness(run, now(), running = false, deps = depsModifiedAt(15)).reason)
    }

    @Test
    fun `transitive imports are off by default`() {
        assertEquals(StaleReason.FRESH, reason(lastRun()))
    }

    @Test
    fun `a changed import within the depth is DEPS_MAYBE and names it`() {
        assertEquals(Staleness(StaleReason.DEPS_MAYBE, listOf("lib/b.dart")), staleness(lastRun(), now(), running = false, deps = deps(1, "lib/b.dart")))
        assertEquals(Staleness(StaleReason.DEPS_MAYBE, listOf("lib/c.dart")), staleness(lastRun(), now(), running = false, deps = deps(2, "lib/c.dart")))
    }

    @Test
    fun `a changed import beyond the depth leaves the target FRESH`() {
        assertEquals(StaleReason.FRESH, staleness(lastRun(), now(), running = false, deps = deps(1, "lib/c.dart")).reason)
    }

    @Test
    fun `the target's own files and an import cycle never count as dependencies`() {
        assertEquals(StaleReason.FRESH, staleness(lastRun(), now(), running = false, deps = deps(5, "lib/a.dart")).reason)
    }

    @Test
    fun `DEPS_MAYBE never outranks a stronger reason`() {
        val a = write("lib/a.dart", "a")
        val last = lastRun()
        a.writeText("b")
        assertEquals(StaleReason.SOURCE_CHANGED, staleness(last, now(), running = false, deps = deps(1, "lib/b.dart")).reason)
    }

    @Test
    fun `listImports output parses to a graph, and bad output to none`() {
        assertEquals(mapOf("lib/a.dart" to listOf("lib/b.dart")), ImportGraph.parse("""{"lib/a.dart":["lib/b.dart"]}"""))
        assertEquals(emptyMap<String, List<String>>(), ImportGraph.parse("not json"))
        assertEquals(emptyMap<String, List<String>>(), ImportGraph.parse("""{"lib/a.dart":"lib/b.dart"}"""))
    }
}
