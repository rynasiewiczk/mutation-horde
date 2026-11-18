package pl.rynasiewicz.mutationtesting.controller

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

    private inner class Launcher : ProcessLauncher {
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            started = true
            this@DiffRunTest.argv = argv
            this@DiffRunTest.env = env
            env[CommandRunner.CHANGED_LINES_ENV]?.let { envFileBody = Path.of(it).readText() }
            Files.createDirectories(root.resolve("out"))
            root.resolve("out/report.json").writeText(ProtocolFixtures.report().toString())
            val out = "$prefix${ProtocolFixtures.runFinished("out/report.json")}\n"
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

    private fun run(ws: Workspace, lines: ChangedLines = changed, observer: RecordingObserver = RecordingObserver()) =
        MutationRunController(CommandRunner(Launcher(), RunSlots(), NoLock)).run(ws, "lib", context, observer, history, changed = lines)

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
        assertEquals(1, observer.warnings.size)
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
    fun `an ordinary run has no skipped reason and no changed lines variable`() {
        val result = MutationRunController(CommandRunner(Launcher(), RunSlots(), NoLock)).run(workspace(Capability.CHANGED_LINES), "lib", context, RecordingObserver(), history)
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
            "merge-base" to GitResult(0, "abc123\n"),
            "diff" to GitResult(0, "diff --git a/lib/a.dart b/lib/a.dart\n+++ b/lib/a.dart\n@@ -1,0 +5,2 @@\n"),
            "ls-files" to GitResult(0, "lib/new.dart\n"),
        ))
        val lines = GitChangedLines.compute(root, "origin/main", git)
        assertEquals(listOf(5..6), lines.files["lib/a.dart"])
        assertEquals(listOf(1..2), lines.files["lib/new.dart"])
        val diff = git.calls.single { "diff" in it }
        assertTrue(diff.containsAll(listOf("--find-renames", "--no-ext-diff", "--no-color", "abc123")) && "core.quotePath=false" in diff)
    }

    @Test
    fun `a missing base ref is a typed error, not an empty diff`() {
        val git = FakeGit(mapOf("--show-toplevel" to GitResult(0, "$root\n"), "--verify" to GitResult(1, "")))
        assertThrows(DiffBaseException::class.java) { GitChangedLines.compute(root, "origin/main", git) }
    }

    @Test
    fun `a shallow clone without a merge-base is a typed error`() {
        val git = FakeGit(mapOf("--show-toplevel" to GitResult(0, "$root\n"), "merge-base" to GitResult(1, "")))
        assertThrows(DiffBaseException::class.java) { GitChangedLines.compute(root, "origin/main", git) }
    }

    @Test
    fun `outside a git work tree is a typed error`() {
        assertThrows(DiffBaseException::class.java) { GitChangedLines.compute(root, "main", FakeGit(mapOf("--show-toplevel" to GitResult(128, "")))) }
    }
}
