package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.Concurrency
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.readText
import kotlin.io.path.writeText

class DiffRunTest {
    @TempDir
    lateinit var root: Path

    private val prefix = "@@ "
    private var env: Map<String, String>? = null
    private var argv: List<String>? = null
    private var envFileBody: String? = null
    private var started = false
    private var reportMutants = arrayOf(ProtocolFixtures.mutant("1", 3, "Killed"), ProtocolFixtures.mutant("2", 4, "Survived"))
    private var liveEvents = emptyList<ObjectNode>()

    /** What the parent process would hand every child; an adapter that honours a leaked `MUTATION_CHANGED_LINES` reports only the first mutant. */
    private var inherited = emptyMap<String, String>()

    private inner class Launcher : ProcessLauncher {
        override fun start(argv: List<String>, env: Map<String, String>, remove: Set<String>, workingDir: Path): AdapterProcess =
            start(argv, inherited - remove + env, workingDir)

        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            started = true
            this@DiffRunTest.argv = argv
            this@DiffRunTest.env = env
            env[CommandRunner.CHANGED_LINES_ENV]?.let { envFileBody = Path.of(it).readText() }
            Files.createDirectories(root.resolve("out"))
            val reported = if (CommandRunner.CHANGED_LINES_ENV in env && inherited.isNotEmpty()) reportMutants.take(1) else reportMutants.toList()
            root.resolve("out/report.json").writeText(ProtocolFixtures.report("2", *reported.toTypedArray()).toString())
            val out = (liveEvents + listOf(ProtocolFixtures.runFinished("out/report.json"))).joinToString("") { "$prefix$it\n" }
            val node = FakeNode("run")
            return object : AdapterProcess {
                override val stdout: InputStream = ByteArrayInputStream(out.toByteArray())
                override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
                override val tree: ProcNode = node
                override fun waitFor(timeout: Duration) = true
                override fun exitCode() = 0
            }
        }
    }

    private object NoLock : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private fun workspace(vararg caps: Capability) = Workspace(
        name = "app",
        adapter = Adapter(run = listOf("run", "\${target}"), events = EventChannel.STDOUT, eventPrefix = prefix, capabilities = listOf(Capability.FILE_TARGET) + caps),
        concurrency = Concurrency(parallelRuns = 1),
    )

    private val history by lazy { HistoryStore(root.resolve("history"), "app", Storage(reportName = "{runId}.json")) }
    private val context by lazy { RunContext(root, mapOf("target" to "lib"), { null }) }
    private val changed = ChangedLines(mapOf("lib/a.dart" to listOf(3..4), "lib/b.dart" to listOf(1..1), "other/c.dart" to listOf(1..2)))

    private fun run(ws: Workspace, lines: ChangedLines = changed, observer: RecordingObserver = RecordingObserver(), related: RelatedSources? = null) =
        MutationRunController(CommandRunner(Launcher(), RunSlots(), NoLock)).run(RunSpec(ws, "lib", context, RunMode.Diff(lines, related)), observer, history)

    @Test
    fun `a capable adapter receives MUTATION_CHANGED_LINES with the changed files only`() {
        run(workspace(Capability.CHANGED_LINES))
        assertEquals("""{"lib/a.dart":[[3,4]],"lib/b.dart":[[1,1]]}""", envFileBody)
        assertEquals(listOf("run", "lib/a.dart,lib/b.dart"), argv)
    }

    @Test
    fun `the changed lines file is removed after the run`() {
        run(workspace(Capability.CHANGED_LINES))
        assertFalse(Files.exists(Path.of(env!!.getValue(CommandRunner.CHANGED_LINES_ENV))))
    }

    @Test
    fun `an incapable adapter gets the changed files and a warning but no variable`() {
        val observer = RecordingObserver()
        run(workspace(), observer = observer)
        assertFalse(CommandRunner.CHANGED_LINES_ENV in env!!)
        assertEquals(listOf("run", "lib/a.dart,lib/b.dart"), argv)
        assertEquals(1, observer.warnings.size, observer.warnings.toString())
        assertTrue("changedLines" in observer.warnings.single())
    }

    @Test
    fun `a diff run is stored as a subset that is never scored and never a reuse source`() {
        val stored = (run(workspace(Capability.CHANGED_LINES)).record as RecordResult.Stored).entry
        assertTrue(stored.subset)
        assertTrue(stored.partial)
        assertFalse(stored.scored)
        assertNull(history.lastFullFor("lib"))
    }

    @Test
    fun `nothing changed in the target skips the run without starting the adapter`() {
        val result = run(workspace(Capability.CHANGED_LINES), ChangedLines(mapOf("other/c.dart" to listOf(1..2))))
        assertFalse(started)
        assertEquals(ChangedLines.NOTHING_CHANGED, result.skipped)
        assertTrue(result.record is RecordResult.Skipped)
    }

    @Test
    fun `a full run stores every mutant even when the parent environment holds a stale changed-lines file`() {
        inherited = mapOf(CommandRunner.CHANGED_LINES_ENV to "/stale/lines.json")
        val result = MutationRunController(CommandRunner(Launcher(), RunSlots(), NoLock)).run(RunSpec(workspace(Capability.CHANGED_LINES), "lib", context), RecordingObserver(), history)
        val stored = (result.record as RecordResult.Stored).entry
        assertFalse(stored.subset)
        assertFalse(stored.partial)
        assertTrue(stored.scored)
        assertFalse(CommandRunner.CHANGED_LINES_ENV in env!!)
        assertEquals(2, history.report(stored).mutants.size)
    }

    @Test
    fun `an ordinary run has no skipped reason and no changed lines variable`() {
        val result = MutationRunController(CommandRunner(Launcher(), RunSlots(), NoLock)).run(RunSpec(workspace(Capability.CHANGED_LINES), "lib", context), RecordingObserver(), history)
        assertNull(result.skipped)
        assertFalse(CommandRunner.CHANGED_LINES_ENV in env!!)
    }

    private class FakeGit(val answers: Map<String, GitResult>) : GitRunner {
        val calls = mutableListOf<List<String>>()
        override fun run(dir: Path, args: List<String>): GitResult {
            calls += args
            return answers.entries.firstOrNull { args.contains(it.key) }?.value ?: GitResult(0, "")
        }
    }

    @Test
    fun `git is asked for the merge-base diff with fixed options and untracked files count whole`() {
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/new.dart").writeText("a\r\nb\r\n")
        val git = FakeGit(mapOf(
            "--show-toplevel" to GitResult(0, "$root\n"),
            "--verify" to GitResult(0, "def456\n"),
            "merge-base" to GitResult(0, "abc123\n"),
            "diff" to GitResult(0, "diff --git lib/a.dart lib/a.dart\n+++ lib/a.dart\n@@ -1,0 +5,2 @@\n"),
            "ls-files" to GitResult(0, "lib/new.dart\u0000"),
        ))
        val lines = GitChangedLines.compute(root, "origin/main", git)
        assertEquals(listOf(5..6), lines.files["lib/a.dart"])
        assertEquals(listOf(1..2), lines.files["lib/new.dart"])
        val diff = git.calls.single { "diff" in it && "--unified=0" in it && "--name-only" !in it }
        listOf(
            "--find-renames", "--no-ext-diff", "--no-textconv", "--no-color", "--no-prefix", "--no-relative", "--submodule=short", "--unified=0",
            "core.quotePath=false", "abc123",
        ).forEach { assertTrue(it in diff, "diff lacks $it: $diff") }
        val merge = git.calls.single { "merge-base" in it }
        assertEquals("def456", merge[merge.indexOf("merge-base") + 1])
        val ls = git.calls.single { "ls-files" in it }
        assertTrue("-z" in ls && "--others" in ls && "--exclude-standard" in ls, "ls-files: $ls")
    }

    @Test
    fun `the base ref is resolved after end-of-options and a ref that looks like an option is refused`() {
        val git = FakeGit(mapOf("--show-toplevel" to GitResult(0, "$root\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n")))
        GitChangedLines.compute(root, "origin/main", git)
        val verify = git.calls.single { "--verify" in it }
        assertTrue(verify.indexOf("--end-of-options") in 0 until verify.indexOf("origin/main^{commit}"), "$verify")
        listOf("--upload-pack=x", "-x", " ").forEach { bad ->
            assertThrows(DiffBaseException::class.java) { GitChangedLines.compute(root, bad, FakeGit(emptyMap())) }
        }
    }

    @Test
    fun `a failing ls-files is a typed error carrying git's own message, not an empty list`() {
        val git = FakeGit(mapOf(
            "--show-toplevel" to GitResult(0, "$root\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n"),
            "ls-files" to GitResult(128, "", "fatal: index file corrupt"),
        ))
        val error = assertThrows(DiffBaseException::class.java) { GitChangedLines.compute(root, "origin/main", git) }
        assertTrue("index file corrupt" in error.message.orEmpty(), error.message)
    }

    @Test
    fun `untracked file names are split on NUL so a name with a quote is not mangled`() {
        Files.createDirectories(root.resolve("lib"))
        val odd = "lib/we\"ird name.dart"
        if (runCatching { root.resolve(odd).writeText("a\n") }.isFailure) return
        val git = FakeGit(mapOf(
            "--show-toplevel" to GitResult(0, "$root\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n"),
            "ls-files" to GitResult(0, "$odd\u0000"),
        ))
        assertEquals(listOf(1..1), GitChangedLines.compute(root, "origin/main", git).files[odd])
    }

    @Test
    fun `a mutant off the changed lines that the adapter left in the report is dropped with a warning`() {
        reportMutants = arrayOf(ProtocolFixtures.mutant("1", 3, "Killed"), ProtocolFixtures.mutant("2", 4, "Survived"), ProtocolFixtures.mutant("9", 40, "Killed"))
        liveEvents = listOf(ProtocolFixtures.planReady(*reportMutants))
        val observer = RecordingObserver()
        val result = run(workspace(Capability.CHANGED_LINES), observer = observer)
        assertEquals(listOf("1", "2"), result.reconciled!!.mutants.map { it.mutant.mutant.id })
        assertEquals(0, result.reconciled!!.lost)
        assertTrue(observer.warnings.any { it.startsWith("1 mutant(s) outside the changed lines") }, observer.warnings.toString())
        val stored = history.report((result.record as RecordResult.Stored).entry)
        assertEquals(listOf("1", "2"), stored.mutants.map { it.mutant.id })
    }

    @Test
    fun `a report inside the changed lines is kept whole and raises no warning`() {
        val observer = RecordingObserver()
        val result = run(workspace(Capability.CHANGED_LINES), observer = observer)
        assertEquals(2, result.reconciled!!.mutants.size)
        assertTrue(observer.warnings.isEmpty())
    }

    @Test
    fun `a diff run whose only changes are tests says so instead of nothing changed`() {
        val ws = workspace(Capability.CHANGED_LINES).copy(tests = TestFiles(include = listOf("test/**")))
        val result = run(ws, ChangedLines(mapOf("test/a_test.dart" to listOf(1..2))))
        assertFalse(started)
        assertEquals(ChangedLines.ONLY_TESTS_CHANGED, result.skipped)
        assertTrue("no coverage claimed" in result.skipped!!)
    }

    private fun testsWorkspace() = workspace(Capability.CHANGED_LINES).copy(tests = TestFiles(include = listOf("test/**")))

    private fun strictTestsWorkspace() = workspace(Capability.CHANGED_LINES).copy(tests = TestFiles(include = listOf("test/**/*_test.dart")))

    private fun writeLib(vararg names: String) {
        Files.createDirectories(root.resolve("lib"))
        names.forEach { root.resolve("lib/$it").writeText("a\nb\nc\nd\ne\n") }
    }

    @Test
    fun `a changed test maps to the source it imports and that source runs in full`() {
        writeLib("a.dart")
        val seen = mutableListOf<List<String>>()
        run(testsWorkspace(), ChangedLines(mapOf("test/a_test.dart" to listOf(1..2))), related = RelatedSources { seen += it; listOf("lib/a.dart") })
        assertEquals(listOf(listOf("test/a_test.dart")), seen)
        assertEquals("""{"lib/a.dart":[[1,5]]}""", envFileBody)
        assertEquals(listOf("run", "lib/a.dart"), argv)
    }

    @Test
    fun `two changed tests map to the union of their sources without duplicates`() {
        writeLib("a.dart", "b.dart")
        val lines = ChangedLines(mapOf("test/a_test.dart" to listOf(1..2), "test/b_test.dart" to listOf(1..1)))
        run(testsWorkspace(), lines, related = RelatedSources { listOf("lib/b.dart", "lib/a.dart", "lib/a.dart") })
        assertEquals(listOf("run", "lib/a.dart,lib/b.dart"), argv)
        assertEquals("""{"lib/a.dart":[[1,5]],"lib/b.dart":[[1,5]]}""", envFileBody)
    }

    @Test
    fun `a changed test that maps to nothing in scope skips the run with no source found`() {
        val result = run(testsWorkspace(), ChangedLines(mapOf("test/a_test.dart" to listOf(1..2))), related = RelatedSources { listOf("other/x.dart") })
        assertFalse(started)
        assertEquals(ChangedLines.NO_SOURCE_FOUND, result.skipped)
        assertTrue("only tests changed, no source file found" in result.skipped!!)
    }

    @Test
    fun `source and test both changed run the source by its lines and the mapped file in full`() {
        writeLib("a.dart", "b.dart")
        val lines = ChangedLines(mapOf("lib/a.dart" to listOf(3..4), "test/b_test.dart" to listOf(1..2)))
        run(testsWorkspace(), lines, related = RelatedSources { listOf("lib/b.dart") })
        assertEquals("""{"lib/a.dart":[[3,4]],"lib/b.dart":[[1,5]]}""", envFileBody)
        assertEquals(listOf("run", "lib/a.dart,lib/b.dart"), argv)
    }

    @Test
    fun `a mapped file that also changed runs in full, not by its lines`() {
        writeLib("a.dart")
        val lines = ChangedLines(mapOf("lib/a.dart" to listOf(3..4), "test/a_test.dart" to listOf(1..2)))
        run(testsWorkspace(), lines, related = RelatedSources { listOf("lib/a.dart") })
        assertEquals("""{"lib/a.dart":[[1,5]]}""", envFileBody)
    }

    @Test
    fun `an adapter that cannot map tests skips an only-tests run saying so`() {
        val result = run(testsWorkspace(), ChangedLines(mapOf("test/a_test.dart" to listOf(1..2))), related = RelatedSources { null })
        assertFalse(started)
        assertEquals(ChangedLines.CANNOT_MAP, result.skipped)
        assertTrue("cannot map tests to sources" in result.skipped!!)
    }

    @Test
    fun `an adapter that cannot map tests still runs the changed sources and warns`() {
        val observer = RecordingObserver()
        run(testsWorkspace(), ChangedLines(mapOf("lib/a.dart" to listOf(3..4), "test/a_test.dart" to listOf(1..2))), observer, related = RelatedSources { null })
        assertEquals("""{"lib/a.dart":[[3,4]]}""", envFileBody)
        assertTrue(observer.warnings.any { "cannot map tests to sources" in it }, observer.warnings.toString())
    }

    @Test
    fun `a deletion-only edit of a test maps to its source like any other test change`() {
        writeLib("a.dart")
        run(testsWorkspace(), ChangedLines(emptyMap(), 0, setOf("test/a_test.dart")), related = RelatedSources { listOf("lib/a.dart") })
        assertEquals(listOf("run", "lib/a.dart"), argv)
        assertEquals("""{"lib/a.dart":[[1,5]]}""", envFileBody)
    }

    @Test
    fun `a deleted test cannot be mapped so the run ends with no score, never nothing changed`() {
        val lines = ChangedLines(emptyMap(), 0, setOf("test/a_test.dart"), setOf("test/a_test.dart"))
        val result = run(testsWorkspace(), lines, related = RelatedSources { listOf("lib/a.dart") })
        assertFalse(started)
        assertEquals(ChangedLines.CANNOT_MAP, result.skipped)
    }

    @Test
    fun `a changed shared test helper that is no test itself cannot be mapped and never passes`() {
        val result = run(strictTestsWorkspace(), ChangedLines(mapOf("test/helpers/fake_backend.dart" to listOf(1..2))), related = RelatedSources { listOf("lib/a.dart") })
        assertFalse(started)
        assertEquals(ChangedLines.CANNOT_MAP, result.skipped)
    }

    @Test
    fun `a changed helper next to a mapped test still runs the mapped source and warns about the helper`() {
        writeLib("a.dart")
        val observer = RecordingObserver()
        val lines = ChangedLines(mapOf("test/a_test.dart" to listOf(1..2), "test/helpers/fake_backend.dart" to listOf(1..2)))
        run(strictTestsWorkspace(), lines, observer, related = RelatedSources { listOf("lib/a.dart") })
        assertEquals(listOf("run", "lib/a.dart"), argv)
        assertTrue(observer.warnings.any { "test/helpers/fake_backend.dart" in it }, observer.warnings.toString())
    }

    private fun fromHistory(map: (List<String>) -> List<String>?) = object : RelatedSources {
        override val fromHistory = true
        override fun of(tests: List<String>) = map(tests)
    }

    @Test
    fun `a history mapping mutates the mapped source in full and labels the run`() {
        writeLib("a.dart")
        val observer = RecordingObserver()
        run(testsWorkspace(), ChangedLines(mapOf("test/a_test.dart" to listOf(1..2))), observer, related = fromHistory { listOf("lib/a.dart") })
        assertEquals("""{"lib/a.dart":[[1,5]]}""", envFileBody)
        assertTrue(observer.output.any { "mapping from history" in it }, observer.output.toString())
    }

    @Test
    fun `a listTargets mapping carries no history label`() {
        writeLib("a.dart")
        val observer = RecordingObserver()
        run(testsWorkspace(), ChangedLines(mapOf("test/a_test.dart" to listOf(1..2))), observer, related = RelatedSources { listOf("lib/a.dart") })
        assertTrue(observer.output.none { "mapping from history" in it }, observer.output.toString())
    }

    @Test
    fun `a history mapping that finds nothing skips with cannot map`() {
        val result = run(testsWorkspace(), ChangedLines(mapOf("test/a_test.dart" to listOf(1..2))), related = fromHistory { emptyList() })
        assertFalse(started)
        assertEquals(ChangedLines.CANNOT_MAP, result.skipped)
    }

    @Test
    fun `a history mapping warns naming each changed test that maps to no source`() {
        writeLib("a.dart")
        val observer = RecordingObserver()
        val lines = ChangedLines(mapOf("test/a_test.dart" to listOf(1..2), "test/b_test.dart" to listOf(1..2)))
        run(testsWorkspace(), lines, observer, related = fromHistory { tests -> if (tests == listOf("test/a_test.dart")) listOf("lib/a.dart") else if (tests.size > 1) listOf("lib/a.dart") else emptyList() })
        assertEquals(listOf("run", "lib/a.dart"), argv)
        assertTrue(observer.warnings.any { "test/b_test.dart" in it && "test/a_test.dart" !in it }, observer.warnings.toString())
    }

    @Test
    fun `a deleted test is not mapped through history either, as no link outlives its file`() {
        val lines = ChangedLines(emptyMap(), 0, setOf("test/a_test.dart"), setOf("test/a_test.dart"))
        val result = run(testsWorkspace(), lines, related = fromHistory { listOf("lib/a.dart") })
        assertFalse(started)
        assertEquals(ChangedLines.CANNOT_MAP, result.skipped)
    }

    @Test
    fun `a deletion-only edit of a source is still nothing to mutate`() {
        val result = run(testsWorkspace(), ChangedLines(emptyMap(), 0, setOf("lib/a.dart")), related = RelatedSources { listOf("lib/a.dart") })
        assertEquals(ChangedLines.NOTHING_CHANGED, result.skipped)
    }

    @Test
    fun `a skipped diff run keeps its reason through copy`() {
        val result = run(workspace(Capability.CHANGED_LINES), ChangedLines(emptyMap()))
        assertEquals(ChangedLines.NOTHING_CHANGED, result.copy(reuse = null).skipped)
    }

    @Test
    fun `a missing base ref is a typed error, not an empty diff`() {
        val git = FakeGit(mapOf("--show-toplevel" to GitResult(0, "$root\n"), "--verify" to GitResult(1, "")))
        assertThrows(DiffBaseException::class.java) { GitChangedLines.compute(root, "origin/main", git) }
    }

    @Test
    fun `a shallow clone without a merge-base is a typed error`() {
        val git = FakeGit(mapOf("--show-toplevel" to GitResult(0, "$root\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(1, "")))
        assertThrows(DiffBaseException::class.java) { GitChangedLines.compute(root, "origin/main", git) }
    }

    @Test
    fun `outside a git work tree is a typed error`() {
        assertThrows(DiffBaseException::class.java) { GitChangedLines.compute(root, "main", FakeGit(mapOf("--show-prefix" to GitResult(128, "")))) }
    }

    @Test
    fun `the workspace is located by git's own prefix, so a top-level spelled differently cannot drop every file`() {
        val git = FakeGit(mapOf(
            "--show-toplevel" to GitResult(0, "Z:/junction/other/spelling\n"),
            "--show-prefix" to GitResult(0, "mobile/app/\n"),
            "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n"),
            "diff" to GitResult(0, "diff --git mobile/app/lib/a.dart mobile/app/lib/a.dart\n+++ mobile/app/lib/a.dart\n@@ -1 +1,2 @@\n+x\n"),
            "ls-files" to GitResult(0, "mobile/app/lib/new.dart\u0000docs/x.md\u0000"),
        ))
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/new.dart").writeText("a\nb\nc\n")
        val lines = GitChangedLines.compute(root, "origin/main", git)
        assertEquals(listOf(1..2), lines.files["lib/a.dart"])
        assertEquals(listOf(1..3), lines.files["lib/new.dart"])
        assertEquals(setOf("lib/a.dart", "lib/new.dart"), lines.files.keys)
    }

    @Test
    fun `a diff with nothing inside the workspace is nothing changed and counts the files outside`() {
        val git = FakeGit(mapOf(
            "--show-prefix" to GitResult(0, "mobile/app/\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n"),
            "diff" to GitResult(0, "diff --git docs/x.md docs/x.md\n+++ docs/x.md\n@@ -1 +1 @@\n+x\n"),
        ))
        val lines = GitChangedLines.compute(root, "origin/main", git)
        assertTrue(lines.isEmpty)
        assertEquals(1, lines.outside)
    }

    @Test
    fun `files changed outside the workspace count even when deleted, binary or renamed`() {
        val git = FakeGit(mapOf(
            "--show-prefix" to GitResult(0, "mobile/app/\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n"),
            "--name-only" to GitResult(0, "docs/gone.md\u0000assets/logo.png\u0000mobile/app/lib/removed.dart\u0000"),
        ))
        val lines = GitChangedLines.compute(root, "origin/main", git)
        assertTrue(lines.isEmpty)
        assertEquals(2, lines.outside)
        val names = git.calls.single { "--name-only" in it }
        assertTrue("-z" in names && "--no-renames" in names && names.takeLast(2) == listOf("abc123", "--"), "name-only: $names")
    }

    @Test
    fun `the files outside the workspace are counted when changed lines remain inside it`() {
        val git = FakeGit(mapOf(
            "--show-prefix" to GitResult(0, "mobile/app/\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n"),
            "--name-only" to GitResult(0, "docs/x.md\u0000mobile/app/lib/a.dart\u0000"),
            "diff" to GitResult(0, "diff --git mobile/app/lib/a.dart mobile/app/lib/a.dart\n+++ mobile/app/lib/a.dart\n@@ -1 +1 @@\n+x\n"),
        ))
        val lines = GitChangedLines.compute(root, "origin/main", git)
        assertEquals(setOf("lib/a.dart"), lines.files.keys)
        assertEquals(1, lines.outside)
    }

    @Test
    fun `a diff run carries the outside count into its result`() {
        val result = run(workspace(Capability.CHANGED_LINES), ChangedLines(mapOf("other/c.dart" to listOf(1..2)), outside = 4))
        assertEquals(4, result.outside)
    }

    @Test
    fun `the workspace diff is limited to the workspace by a pathspec`() {
        val git = FakeGit(mapOf("--show-prefix" to GitResult(0, "mobile/app/\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n")))
        GitChangedLines.compute(root, "origin/main", git)
        val diff = git.calls.first { "diff" in it }
        assertEquals(listOf("--", "."), diff.takeLast(2))
        assertTrue("--no-relative" in diff)
    }

    @Test
    fun `an empty prefix never checks HEAD for the workspace directory`() {
        val git = FakeGit(mapOf("--show-prefix" to GitResult(0, "\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n")))
        GitChangedLines.compute(root, "origin/main", git)
        assertTrue(git.calls.none { "cat-file" in it })
    }

    @Test
    fun `a prefix missing from HEAD while git tracks files in the workspace is an error`() {
        val git = FakeGit(mapOf(
            "--show-prefix" to GitResult(0, "Mobile/app/\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n"),
            "cat-file" to GitResult(128, ""), "--cached" to GitResult(0, "lib/a.dart\u0000"),
        ))
        assertThrows(DiffBaseException::class.java) { GitChangedLines.compute(root, "origin/main", git) }
    }

    @Test
    fun `a prefix missing from HEAD with no tracked files is a new workspace, not an error`() {
        val git = FakeGit(mapOf(
            "--show-prefix" to GitResult(0, "new/app/\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n"),
            "cat-file" to GitResult(128, ""),
        ))
        assertTrue(GitChangedLines.compute(root, "origin/main", git).isEmpty)
    }

    @Test
    fun `an empty diff is still an empty result`() {
        val git = FakeGit(mapOf("--show-prefix" to GitResult(0, "mobile/app/\n"), "--verify" to GitResult(0, "def456\n"), "merge-base" to GitResult(0, "abc123\n")))
        assertTrue(GitChangedLines.compute(root, "origin/main", git).isEmpty)
    }

    @Test
    fun `the real git runner kills a git that is running when Stop is pressed`() {
        val sleeper = root.resolve("Sleep.java")
        sleeper.writeText("public class Sleep { public static void main(String[] a) throws Exception { Thread.sleep(60000); } }")
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val cancel = CancelToken()
        val runner = ProcessGitRunner({ cancel.cancelled }, listOf(java, sleeper.toString()))
        Thread { Thread.sleep(300); cancel.cancel() }.start()
        val started = System.nanoTime()
        val result = runner.run(root, emptyList())
        assertEquals(ProcessGitRunner.CANCELLED, result.exitCode)
        assertTrue(System.nanoTime() - started < 20_000_000_000L, "Stop must not wait for git")
    }

    @Test
    fun `a cancelled git has exited when the runner returns, so its working directory can be deleted`() {
        // On Windows a killed process that has not exited yet still holds its working directory open, so a caller that
        // deletes it right after Stop fails. This process, like a slow host's, stays alive after the kill until waited on.
        val killedButRunning = object : Process() {
            var killed = false
            var exited = false
            override fun getOutputStream() = java.io.OutputStream.nullOutputStream()
            override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
            override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
            override fun waitFor(): Int { if (killed) exited = true; return exitValue() }
            override fun waitFor(timeout: Long, unit: java.util.concurrent.TimeUnit): Boolean { if (killed) exited = true; return exited }
            override fun exitValue(): Int = if (exited) 1 else throw IllegalThreadStateException()
            override fun isAlive() = !exited
            override fun destroy() { killed = true }
            override fun destroyForcibly(): Process = also { killed = true }
        }
        val result = ProcessGitRunner(isCancelled = { true }, start = { _, _ -> killedButRunning }).run(root, emptyList())
        assertEquals(ProcessGitRunner.CANCELLED, result.exitCode)
        assertTrue(killedButRunning.killed)
        assertFalse(killedButRunning.isAlive, "the runner returned before the killed git exited")
    }

    @Test
    fun `a git runner that is already cancelled returns CANCELLED without waiting for git`() {
        val sleeper = root.resolve("Sleep2.java")
        sleeper.writeText("public class Sleep2 { public static void main(String[] a) throws Exception { Thread.sleep(60000); } }")
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val started = System.nanoTime()
        val result = ProcessGitRunner(isCancelled = { true }, executable = listOf(java, sleeper.toString())).run(root, emptyList())
        assertEquals(ProcessGitRunner.CANCELLED, result.exitCode)
        assertTrue(System.nanoTime() - started < 20_000_000_000L)
    }

    @Test
    fun `a cancel during a git step is a cancel, not a missing work tree`() {
        val git = GitRunner { _, _ -> GitResult(ProcessGitRunner.CANCELLED, "", "git was cancelled") }
        assertThrows(GitCancelledException::class.java) { GitChangedLines.compute(root, "origin/main", git) }
    }
}
