package pl.rynasiewicz.mutationtesting.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.controller.AdapterProcess
import pl.rynasiewicz.mutationtesting.controller.CancelToken
import pl.rynasiewicz.mutationtesting.controller.ChangedLines
import pl.rynasiewicz.mutationtesting.controller.GitChangedLines
import pl.rynasiewicz.mutationtesting.controller.GitResult
import pl.rynasiewicz.mutationtesting.controller.GitRunner
import pl.rynasiewicz.mutationtesting.controller.ProcNode
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PrintStream
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.concurrent.thread
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class HeadlessRunTest {
    @TempDir
    lateinit var root: Path

    private val prefix = "@@ "
    private val out = ByteArrayOutputStream()
    private val err = ByteArrayOutputStream()
    private val steps = mutableListOf<String>()
    private val argvs = mutableListOf<List<String>>()
    private val changedLinesBodies = mutableListOf<String>()
    private val rerunBodies = mutableListOf<com.fasterxml.jackson.databind.JsonNode>()

    private class Node : ProcNode {
        @Volatile var alive = true
        @Volatile var destroyed = false
        override fun descendants(): List<ProcNode> = emptyList()
        override fun isAlive() = alive
        override fun destroy() {
            destroyed = true
            alive = false
        }
        override fun destroyForcibly() = destroy()
    }

    private class Script(val stdout: String = "", val exit: Int? = 0, val node: Node = Node(), val onStart: () -> Unit = {})

    /** [again] holds, per command, the scripts for its second and later starts; the last one repeats. */
    private inner class FakeLauncher(val scripts: Map<String, Script>, val again: Map<String, List<Script>> = emptyMap()) : ProcessLauncher {
        private val starts = mutableMapOf<String, Int>()

        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            val n = starts.merge(argv.first(), 1, Int::plus)!!
            val later = again[argv.first()]?.takeIf { n > 1 }
            val script = later?.let { it[minOf(n - 2, it.size - 1)] } ?: scripts.getValue(argv.first())
            steps += argv.first()
            argvs += argv
            env[CommandRunner.CHANGED_LINES_ENV]?.let { changedLinesBodies += Files.readString(Path.of(it)) }
            env[CommandRunner.RERUN_ENV]?.let { rerunBodies.add(com.fasterxml.jackson.databind.ObjectMapper().readTree(Files.readString(Path.of(it)))) }
            script.onStart()
            return object : AdapterProcess {
                override val stdout: InputStream = ByteArrayInputStream(script.stdout.toByteArray())
                override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
                override val tree: ProcNode = script.node
                override fun waitFor(timeout: Duration): Boolean {
                    if (script.exit != null) return true
                    Thread.sleep(minOf(timeout.toMillis(), POLL_MILLIS))
                    return !script.node.alive
                }
                override fun exitCode() = script.exit ?: -1
            }
        }
    }

    private fun mutant(id: String, line: Int, status: String) =
        """{"id":"$id","mutatorName":"ArithmeticOperator","replacement":"x","status":"$status","location":{"start":{"line":$line,"column":1},"end":{"line":$line,"column":4}}}"""

    private fun reportOf(vararg mutants: String) =
        """{"schemaVersion":"2","thresholds":{"high":80,"low":60},"files":{"lib/a.dart":{"language":"dart","source":"int a() => 1 + 2;\nint b() => 3;\n","mutants":[${mutants.joinToString(",")}]}}}"""

    private val report = reportOf(mutant("1", 1, "Killed"), mutant("2", 2, "Survived"))

    private fun finishingRun(report: String = this.report) = Script(
        stdout = """$prefix{"type":"mutantTested","file":"lib/a.dart","mutant":${mutant("1", 1, "Killed")}}""" + "\n$prefix{\"type\":\"runFinished\",\"report\":\"out/report.json\"}\n",
        onStart = { root.resolve("out").also(Files::createDirectories).resolve("report.json").writeText(report) },
    )

    private fun writeConfig(name: String = "app", extra: String = "", capabilities: String = "", always: String = "") {
        root.resolve(".mutation-controller.json").writeText(
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"$name","root":".",
                "sources":{"include":["lib/**/*.dart"]},"tests":{"include":["test/**/*_test.dart"],"preset":"dart"$always},
                "adapter":{"run":["run"],"events":"stdout","eventPrefix":"$prefix"$capabilities},
                "storage":{"reports":"runs","reportName":"{runId}.json"}$extra}]}""",
        )
        Files.createDirectories(root.resolve("lib"))
        Files.createDirectories(root.resolve("test"))
        root.resolve("lib/a.dart").writeText("int a() => 1 + 2;\n")
        root.resolve("test/a_test.dart").writeText("void main() {}\n")
    }

    private fun run(vararg args: String, scripts: Map<String, Script> = mapOf("run" to finishingRun()), cancel: CancelToken = CancelToken(), again: Map<String, List<Script>> = emptyMap()): Int =
        HeadlessRun(root, PrintStream(out), PrintStream(err), FakeLauncher(scripts, again), { null }).run(HeadlessOptions.parse(args.toList()), cancel)

    private fun history() = HistoryStore(root.resolve("runs"), "app", Storage(reportName = "{runId}.json"))

    @Test
    fun `a finished run is stored as the IDE would store it and exits 0 at or above break`() {
        writeConfig()
        val code = run("--workspace", "app", "--target", "lib", "--break", "50")
        assertEquals(0, code, err.toString())
        val entry = history().load().entries.single()
        assertEquals("lib", entry.target)
        assertEquals(50.0, entry.mutationScore)
        assertEquals(2, history().report(entry).mutants.size)
    }

    @Test
    fun `a score below break exits 2`() {
        writeConfig()
        assertEquals(2, run("--workspace", "app", "--target", "lib", "--break", "51"))
        assertEquals(1, history().load().entries.size)
    }

    @Test
    fun `report-out is the stored report byte for byte`() {
        writeConfig()
        val copy = root.resolve("ci/report.json")
        assertEquals(0, run("--workspace", "app", "--target", "lib", "--report-out", copy.toString()))
        val store = history()
        assertTrue(copy.readBytes().contentEquals(store.reportPath(store.load().entries.single()).readBytes()))
        assertEquals(2, MutationReport.read(Files.readString(copy)).mutants.size)
    }

    @Test
    fun `an unknown workspace exits 64 and names the ones that exist`() {
        writeConfig()
        assertEquals(64, run("--workspace", "nope", "--target", "lib"))
        assertTrue(err.toString().contains("unknown workspace 'nope'") && err.toString().contains("app"))
        assertTrue(history().load().entries.isEmpty())
    }

    @Test
    fun `a missing config exits 64`() {
        assertEquals(64, run("--workspace", "app", "--target", "lib"))
    }

    @Test
    fun `an adapter that exits non-zero without runFinished exits 1 and stores nothing`() {
        writeConfig()
        val code = run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to Script(stdout = "", exit = 3)))
        assertEquals(1, code, err.toString())
        assertTrue(history().load().entries.isEmpty())
    }

    @Test
    fun `an adapter that exits 0 without runFinished is incomplete and exits 4`() {
        writeConfig()
        val code = run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to Script(stdout = "", exit = 0)))
        assertEquals(4, code, err.toString())
        assertTrue(history().load().entries.isEmpty())
    }

    @Test
    fun `a run that outlasts the run timeout exits 4`() {
        writeConfig(extra = ""","timeouts":{"run":1}""")
        val code = run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to Script(exit = null)))
        assertEquals(4, code, err.toString())
        assertTrue(err.toString().contains("timed out"))
    }

    @Test
    fun `bad arguments are rejected with a message`() {
        listOf(
            listOf("--target", "lib"), listOf("--workspace", "app"), listOf("--workspace", "app", "--target", "lib", "--break", "101"),
            listOf("--workspace", "app", "--target", "lib", "--bogus"), listOf("--workspace", "app", "--target"),
        ).forEach { args ->
            val error = runCatching { HeadlessOptions.parse(args) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException, "no rejection for $args")
        }
    }

    @Test
    fun `the covered-score flag reaches the gate`() {
        writeConfig()
        val scripts = mapOf("run" to finishingRun(reportOf(mutant("1", 1, "Killed"), mutant("2", 2, "Survived"), mutant("3", 1, "NoCoverage"), mutant("4", 2, "NoCoverage"))))
        val options = HeadlessOptions.parse(listOf("--workspace", "app", "--target", "lib", "--covered-score", "--break", "40"))
        assertEquals(true, options.coveredScore)
        assertEquals(40, options.breakAt)
        assertEquals(2, run("--workspace", "app", "--target", "lib", "--break", "60", scripts = scripts))
        assertEquals(0, run("--workspace", "app", "--target", "lib", "--covered-score", "--break", "40", scripts = scripts))
    }

    @Test
    fun `covered-score can be switched off from the command line`() {
        assertEquals(false, HeadlessOptions.parse(listOf("--workspace", "a", "--target", "t", "--covered-score=false")).coveredScore)
        assertEquals(true, HeadlessOptions.parse(listOf("--workspace", "a", "--target", "t", "--covered-score=true")).coveredScore)
        assertEquals(null, HeadlessOptions.parse(listOf("--workspace", "a", "--target", "t")).coveredScore)
    }

    @Test
    fun `without a break there is no gate and the reason says so`() {
        writeConfig()
        assertEquals(0, run("--workspace", "app", "--target", "lib"))
        assertTrue(out.toString().contains("(no break threshold)"), out.toString())
        assertFalse(out.toString().contains("break 0"))
    }

    @Test
    fun `a break from the config is used when no flag is given`() {
        writeConfig(extra = ""","results":{"thresholds":{"break":51}}""")
        assertEquals(2, run("--workspace", "app", "--target", "lib"))
        assertTrue(err.toString().contains("break 51"), err.toString())
        assertEquals(0, run("--workspace", "app", "--target", "lib", "--break", "50"))
    }

    @Test
    fun `a break above the built-in low is warned about on stderr`() {
        writeConfig(extra = ""","results":{"thresholds":{"break":70}}""")
        run("--workspace", "app", "--target", "lib")
        assertTrue(err.toString().contains("warning: ") && err.toString().contains("thresholds.break (70) is above thresholds.low (60)"), err.toString())
    }

    @Test
    fun `a sampled run is stored as sampled with its size and the gate says so`() {
        writeConfig(extra = ""","defaults":{"sample":5}""", capabilities = ""","capabilities":["sample"]""")
        assertEquals(0, run("--workspace", "app", "--target", "lib", "--break", "50"), err.toString())
        val entry = history().load().entries.single()
        assertTrue(entry.sampled)
        assertEquals(5, entry.sampleSize)
        assertTrue(out.toString().trim().endsWith("(sampled)"), out.toString())
    }

    @Test
    fun `a run narrowed by discovery is stored as tests-restricted`() {
        writeConfig()
        assertEquals(0, run("--workspace", "app", "--target", "lib"), err.toString())
        assertTrue(history().load().entries.single().testsRestricted)
    }

    @Test
    fun `a target with no related tests exits 64 with nothing to run`() {
        writeConfig()
        Files.delete(root.resolve("test/a_test.dart"))
        assertEquals(64, run("--workspace", "app", "--target", "lib"))
        assertTrue(err.toString().contains("No related tests for lib: nothing to run"), err.toString())
        assertTrue(steps.isEmpty())
    }

    @Test
    fun `an exception before the run is an error line and exit 1`() {
        root.resolve(".mutation-controller.json").writeBytes(byteArrayOf(0x7b, 0xC3.toByte(), 0x28, 0x7d))
        val code = run("--workspace", "app", "--target", "lib")
        assertEquals(1, code)
        assertTrue(err.toString().startsWith("error: "), err.toString())
    }

    @Test
    fun `cancelling kills the adapter's process tree and exits 130 without a history entry`() {
        writeConfig()
        val node = Node()
        val cancel = CancelToken()
        val scripts = mapOf("run" to Script(exit = null, node = node))
        val canceller = thread {
            val giveUp = System.nanoTime() + Duration.ofSeconds(10).toNanos()
            while (steps.isEmpty() && System.nanoTime() < giveUp) Thread.sleep(10)
            cancel.cancel()
        }
        val code = run("--workspace", "app", "--target", "lib", scripts = scripts, cancel = cancel)
        canceller.join()
        assertEquals(130, code)
        assertTrue(node.destroyed)
        assertFalse(history().load().entries.isNotEmpty())
    }

    private fun finishedWith(finish: String, exit: Int = 0, report: String = this.report, extraEvents: String = "") = Script(
        stdout = extraEvents + "$prefix$finish\n",
        exit = exit,
        onStart = { root.resolve("out").also(Files::createDirectories).resolve("report.json").writeText(report) },
    )

    private val finishPlain = """{"type":"runFinished","report":"out/report.json"}"""
    private val finishPartial = """{"type":"runFinished","report":"out/report.json","partial":true,"partialReason":"one file failed"}"""

    @Test
    fun `runFinished with a non-zero exit is incomplete and exits 4`() {
        writeConfig()
        assertEquals(4, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to finishedWith(finishPlain, exit = 1))), err.toString())
    }

    @Test
    fun `a partial runFinished with exit 0 exits 4 and names the reason`() {
        writeConfig()
        assertEquals(4, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to finishedWith(finishPartial))), err.toString())
        assertTrue(err.toString().contains("one file failed"), err.toString())
    }

    @Test
    fun `a partial diff run with an empty files report exits 4, not 0`() {
        writeConfig()
        val empty = mapOf("run" to finishedWith(finishPartial, report = """{"schemaVersion":"2","thresholds":{"high":80,"low":60},"files":{}}"""))
        assertEquals(4, runSince(*sinceArgs, "--max-survivors", "0", git = FakeGit(root, diff = changeToA), scripts = empty), err.toString())
    }

    @Test
    fun `a full run with one failed file is not a gate pass`() {
        writeConfig()
        assertEquals(4, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to finishedWith(finishPartial))), err.toString())
    }

    @Test
    fun `partial wins over a score below break`() {
        writeConfig()
        assertEquals(4, run("--workspace", "app", "--target", "lib", "--break", "99", scripts = mapOf("run" to finishedWith(finishPartial))), err.toString())
    }

    @Test
    fun `adapter warnings appear on stderr in order`() {
        writeConfig()
        val warnings = """$prefix{"type":"warning","message":"first problem"}""" + "\n" + """$prefix{"type":"warning","message":"second problem"}""" + "\n"
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to finishedWith(finishPlain, extraEvents = warnings))), err.toString())
        val text = err.toString()
        assertEquals(listOf("warning: first problem", "warning: second problem"), text.lines().filter { it.startsWith("warning: ") }.map { it.trimEnd() }, text)
    }

    @Test
    fun `a clean run keeps exit 0 and 2`() {
        writeConfig()
        val scripts = mapOf("run" to finishedWith(finishPlain))
        assertEquals(0, run("--workspace", "app", "--target", "lib", "--break", "50", scripts = scripts), err.toString())
        assertEquals(2, run("--workspace", "app", "--target", "lib", "--break", "51", scripts = scripts), err.toString())
    }

    companion object {
        private const val POLL_MILLIS = 20L
    }

    /** Answers like git, but a diff asked without every protective flag fails, so dropping one breaks the tests. */
    private class FakeGit(val top: Path, val baseExists: Boolean = true, val diff: String = "", val prefix: String = "", val prefixInHead: Boolean = true) : GitRunner {
        override fun run(dir: Path, args: List<String>): GitResult = when {
            "--show-prefix" in args -> GitResult(0, "$prefix\n")
            "--verify" in args -> GitResult(if (baseExists) 0 else 1, if (baseExists) "def456\n" else "")
            "merge-base" in args -> GitResult(0, "abc123\n")
            "cat-file" in args -> GitResult(if (prefixInHead) 0 else 128, "")
            "--cached" in args -> GitResult(0, "app/lib/a.dart\u0000")
            "--name-only" in args -> GitResult(0, diff.lines().filter { it.startsWith("+++ ") }.joinToString("") { it.removePrefix("+++ ") + "\u0000" })
            "diff" in args ->
                if (GitChangedLines.DIFF_FLAGS.all { it in args } && "core.quotePath=false" in args && "abc123" in args) GitResult(0, diff)
                else GitResult(129, "", "diff run without every protective flag: $args")
            else -> GitResult(0, "")
        }
    }

    private val changeToA = "diff --git lib/a.dart lib/a.dart\n--- lib/a.dart\n+++ lib/a.dart\n@@ -1,2 +1,2 @@\n-x\n+int a() => 1 + 2;\n"

    private fun runSince(vararg args: String, git: GitRunner, scripts: Map<String, Script> = mapOf("run" to finishingRun()), again: Map<String, List<Script>> = emptyMap()): Int =
        HeadlessRun(root, PrintStream(out), PrintStream(err), FakeLauncher(scripts, again), { null }, git).run(HeadlessOptions.parse(args.toList()))

    private val sinceArgs = arrayOf("--workspace", "app", "--target", "lib", "--since", "origin/main")

    @Test
    fun `since with no changes exits 0 saying nothing changed and starts no adapter`() {
        writeConfig()
        assertEquals(0, runSince(*sinceArgs, git = FakeGit(root)))
        assertTrue(out.toString().contains("No changed lines in lib since origin/main; nothing to mutate."), out.toString())
        assertTrue(steps.isEmpty())
    }

    @Test
    fun `since with changes only outside the target exits 0 nothing changed`() {
        writeConfig()
        val diff = "diff --git docs/x.md docs/x.md\n+++ docs/x.md\n@@ -1 +1 @@\n+x\n"
        assertEquals(0, runSince(*sinceArgs, git = FakeGit(root, diff = diff)))
        assertTrue(out.toString().contains("No changed lines in lib since origin/main; nothing to mutate."), out.toString())
    }

    @Test
    fun `since with changes only outside the workspace exits 0 naming how many files changed outside`() {
        writeConfig()
        val diff = "diff --git docs/x.md docs/x.md\n+++ docs/x.md\n@@ -1 +1 @@\n+x\n"
        assertEquals(0, runSince(*sinceArgs, git = FakeGit(root, diff = diff, prefix = "mobile/app/")), err.toString())
        assertTrue(out.toString().contains("nothing to mutate. (1 file changed outside this workspace)"), out.toString())
        assertTrue(steps.isEmpty())
    }

    @Test
    fun `since with a workspace prefix missing from HEAD while git tracks files there still exits 64`() {
        writeConfig()
        assertEquals(64, runSince(*sinceArgs, git = FakeGit(root, prefix = "Mobile/app/", prefixInHead = false)))
        assertFalse(out.toString().contains(ChangedLines.NOTHING_CHANGED), out.toString())
        assertTrue(steps.isEmpty())
    }

    private val changeToTest = "diff --git test/a_test.dart test/a_test.dart\n--- test/a_test.dart\n+++ test/a_test.dart\n@@ -1 +1 @@\n+void main() {}\n"
    private val listing = Script(stdout = """[{"target":"lib/a.dart","tests":["test/a_test.dart"]}]""")
    private val withListing = ""","listTargets":["lt"]"""

    @Test
    fun `since with a test that no naming or learned link maps exits 3`() {
        writeConfig()
        val diff = changeToTest.replace("a_test", "zzz_test")
        assertEquals(3, runSince(*sinceArgs, "--max-survivors", "0", git = FakeGit(root, diff = diff)), err.toString())
        assertTrue(out.toString().contains("cannot map tests to sources"), out.toString())
        assertFalse("run" in steps)
    }

    @Test
    fun `since without listTargets maps a test by naming and says mapping from history`() {
        writeConfig()
        assertEquals(0, runSince(*sinceArgs, "--max-survivors", "1", git = FakeGit(root, diff = changeToTest), scripts = mapOf("run" to finishingRun())), err.toString())
        assertTrue(argvs.any { it.first() == "run" }, argvs.toString())
        assertTrue(out.toString().contains("mapping from history"), out.toString())
    }

    private val withLines = ""","capabilities":["changedLines"],"listTargets":["lt"]"""

    @Test
    fun `since with a test that imports a source runs that source in full`() {
        writeConfig(capabilities = withLines)
        val scripts = mapOf("run" to finishingRun(), "lt" to listing)
        assertEquals(0, runSince(*sinceArgs, "--max-survivors", "1", git = FakeGit(root, diff = changeToTest), scripts = scripts), err.toString())
        assertTrue(argvs.any { it.first() == "run" }, argvs.toString())
        assertEquals(listOf("""{"lib/a.dart":[[1,1]]}"""), changedLinesBodies)
    }

    @Test
    fun `since with a test related to a source only through always exits 3`() {
        writeConfig(capabilities = withLines, always = ""","always":["test/always_test.dart"]""")
        root.resolve("test/always_test.dart").writeText("void main() {}\n")
        val diff = changeToTest.replace("a_test", "always_test")
        assertEquals(3, runSince(*sinceArgs, git = FakeGit(root, diff = diff), scripts = mapOf("run" to finishingRun(), "lt" to listing)), err.toString())
        assertTrue(out.toString().contains("only tests changed, no source file found"), out.toString())
        assertFalse("run" in steps)
    }

    @Test
    fun `since with a listTargets that fails when asked to map the tests cannot map them and exits 3`() {
        writeConfig(capabilities = withLines)
        val scripts = mapOf("run" to finishingRun(), "lt" to listing)
        assertEquals(3, runSince(*sinceArgs, git = FakeGit(root, diff = changeToTest), scripts = scripts, again = mapOf("lt" to listOf(Script(exit = 1)))), err.toString())
        assertTrue(out.toString().contains("cannot map tests to sources"), out.toString())
        assertFalse("run" in steps)
    }

    @Test
    fun `since with a rejected listTargets output cannot map the tests and exits 3`() {
        writeConfig(capabilities = withLines)
        val scripts = mapOf("run" to finishingRun(), "lt" to Script(stdout = "not json"))
        assertEquals(3, runSince(*sinceArgs, git = FakeGit(root, diff = changeToTest), scripts = scripts), err.toString())
        assertTrue(out.toString().contains("cannot map tests to sources"), out.toString())
    }

    @Test
    fun `since with a test edit that only deletes lines runs the imported source in full`() {
        writeConfig(capabilities = withLines)
        val diff = "diff --git test/a_test.dart test/a_test.dart\n--- test/a_test.dart\n+++ test/a_test.dart\n@@ -1 +0,0 @@\n-void main() {}\n"
        val scripts = mapOf("run" to finishingRun(), "lt" to listing)
        assertEquals(0, runSince(*sinceArgs, "--max-survivors", "1", git = FakeGit(root, diff = diff), scripts = scripts), err.toString())
        assertEquals(listOf("""{"lib/a.dart":[[1,1]]}"""), changedLinesBodies)
    }

    @Test
    fun `since with a deleted test file exits 3, never a pass`() {
        writeConfig(capabilities = withLines)
        val diff = "diff --git test/a_test.dart test/a_test.dart\n--- test/a_test.dart\n+++ /dev/null\n@@ -1 +0,0 @@\n-void main() {}\n"
        val scripts = mapOf("run" to finishingRun(), "lt" to listing)
        assertEquals(3, runSince(*sinceArgs, git = FakeGit(root, diff = diff), scripts = scripts), err.toString())
        assertFalse("run" in steps)
    }

    @Test
    fun `since with a changed shared test helper exits 3, never a pass`() {
        writeConfig(capabilities = withLines)
        val diff = "diff --git test/helpers/fake.dart test/helpers/fake.dart\n--- test/helpers/fake.dart\n+++ test/helpers/fake.dart\n@@ -1 +1 @@\n+x\n"
        assertEquals(3, runSince(*sinceArgs, git = FakeGit(root, diff = diff), scripts = mapOf("run" to finishingRun(), "lt" to listing)), err.toString())
        assertFalse("run" in steps)
    }

    @Test
    fun `since with a test that imports nothing in scope exits 3 with no source found`() {
        writeConfig(capabilities = withListing)
        root.resolve("test/other_test.dart").writeText("void main() {}\n")
        val diff = changeToTest.replace("a_test", "other_test")
        assertEquals(3, runSince(*sinceArgs, git = FakeGit(root, diff = diff), scripts = mapOf("run" to finishingRun(), "lt" to listing)), err.toString())
        assertTrue(out.toString().contains("only tests changed, no source file found"), out.toString())
        assertFalse("run" in steps)
    }

    @Test
    fun `since with an unknown base exits 64 and says so`() {
        writeConfig()
        assertEquals(64, runSince(*sinceArgs, git = FakeGit(root, baseExists = false)))
        assertTrue(err.toString().contains("origin/main"), err.toString())
        assertTrue(steps.isEmpty())
    }

    @Test
    fun `since outside a git work tree exits 64`() {
        writeConfig()
        val noGit = GitRunner { _, _ -> GitResult(128, "") }
        assertEquals(64, runSince(*sinceArgs, git = noGit))
    }

    @Test
    fun `a diff run with a survivor on the changed lines fails under max survivors 0 and lists it`() {
        writeConfig()
        assertEquals(2, runSince(*sinceArgs, "--max-survivors", "0", git = FakeGit(root, diff = changeToA)), err.toString())
        val entry = history().load().entries.single()
        assertTrue(entry.subset)
        assertTrue(out.toString().contains("lib/a.dart:2 \u00B7 ArithmeticOperator \u00B7 x"), out.toString())
        assertTrue(err.toString().contains("1 undetected on changed lines > max 0"), err.toString())
    }

    @Test
    fun `the config's covered score does not narrow a diff run, only the flag does`() {
        writeConfig(extra = ""","results":{"thresholds":{"coveredScore":true}}""")
        val uncovered = mapOf("run" to finishingRun(reportOf(mutant("1", 1, "Killed"), mutant("2", 2, "NoCoverage"))))
        assertEquals(2, runSince(*sinceArgs, "--max-survivors", "0", git = FakeGit(root, diff = changeToA), scripts = uncovered), err.toString())
        assertTrue(err.toString().contains("1 undetected on changed lines > max 0"), err.toString())
        assertEquals(0, runSince(*sinceArgs, "--max-survivors", "0", "--covered-score", git = FakeGit(root, diff = changeToA), scripts = uncovered), err.toString())
    }

    @Test
    fun `a diff run is never sampled even when the workspace samples`() {
        writeConfig(extra = ""","defaults":{"sample":5}""", capabilities = ""","capabilities":["sample"]""")
        assertEquals(0, runSince(*sinceArgs, "--max-survivors", "1", git = FakeGit(root, diff = changeToA)), err.toString())
        val entry = history().load().entries.single()
        assertTrue(entry.subset)
        assertFalse(entry.sampled)
    }

    @Test
    fun `a diff run under the maximum passes`() {
        writeConfig()
        assertEquals(0, runSince(*sinceArgs, "--max-survivors", "1", git = FakeGit(root, diff = changeToA)), err.toString())
    }

    @Test
    fun `a break from the config does not gate a diff run`() {
        writeConfig(extra = ""","results":{"thresholds":{"break":99}}""")
        assertEquals(0, runSince(*sinceArgs, git = FakeGit(root, diff = changeToA)), err.toString())
    }

    @Test
    fun `since with a cancelled git step exits 130, not the usage error`() {
        writeConfig()
        val cancelled = GitRunner { _, _ -> GitResult(130, "", "git was cancelled") }
        assertEquals(130, runSince(*sinceArgs, git = cancelled))
        assertTrue(steps.isEmpty())
    }

    @Test
    fun `reuse with since is a usage error with a one-line reason`() {
        val error = runCatching { HeadlessOptions.parse(listOf("--workspace", "a", "--target", "t", "--since", "main", "--reuse")) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException, "no rejection")
        assertTrue(error!!.message!!.contains("--reuse") && !error.message!!.contains("\n"), error.message)
    }

    @Test
    fun `since with break is a usage error`() {
        val error = runCatching { HeadlessOptions.parse(listOf("--workspace", "a", "--target", "t", "--since", "main", "--break", "50")) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException, "no rejection")
    }

    @Test
    fun `max survivors needs since and a non-negative whole number`() {
        val base = listOf("--workspace", "a", "--target", "t")
        listOf(base + listOf("--max-survivors", "1"), base + listOf("--since", "m", "--max-survivors", "-1"), base + listOf("--since", "m", "--max-survivors", "x")).forEach {
            assertTrue(runCatching { HeadlessOptions.parse(it) }.exceptionOrNull() is IllegalArgumentException, "no rejection for $it")
        }
        assertEquals(0, HeadlessOptions.parse(base + listOf("--since", "m", "--max-survivors", "0")).maxSurvivors)
        assertTrue(USAGE.contains("--max-survivors"))
    }

    @Test
    fun `a diff run without a gate flag reports only and says so`() {
        writeConfig()
        assertEquals(0, runSince(*sinceArgs, git = FakeGit(root, diff = changeToA)), err.toString())
        assertTrue(out.toString().contains("diff run not gated: 1 undetected on changed lines"), out.toString())
    }

    @Test
    fun `a diff run with every mutant detected passes`() {
        writeConfig()
        val killed = mapOf("run" to finishingRun(reportOf(mutant("1", 1, "Killed"), mutant("2", 2, "Killed"))))
        assertEquals(0, runSince(*sinceArgs, "--max-survivors", "0", git = FakeGit(root, diff = changeToA), scripts = killed), err.toString())
        assertTrue(out.toString().contains("0 undetected on changed lines <= max 0"), out.toString())
    }

    @Test
    fun `a diff run that yields no mutants reports no coverage and exits 0`() {
        writeConfig()
        val none = mapOf("run" to finishingRun(reportOf()))
        assertEquals(0, runSince(*sinceArgs, "--max-survivors", "0", git = FakeGit(root, diff = changeToA), scripts = none), err.toString())
        assertTrue(out.toString().contains("no coverage"), out.toString())
    }

    @Test
    fun `since needs a base ref`() {
        listOf(listOf("--since"), listOf("--since", "--max-survivors")).forEach { tail ->
            val error = runCatching { HeadlessOptions.parse(listOf("--workspace", "a", "--target", "t") + tail) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException, "no rejection for $tail")
        }
    }

    @Test
    fun `reuse is an option and the usage line lists it`() {
        val base = listOf("--workspace", "a", "--target", "t")
        assertFalse(HeadlessOptions.parse(base).reuse)
        assertTrue(HeadlessOptions.parse(base + "--reuse").reuse)
        assertTrue(USAGE.contains("--reuse"))
    }

    private fun versionConfig(minimum: String) = writeConfig(capabilities = ""","minAdapterVersion":"$minimum","describe":["describe"]""")

    private fun versionScripts(reported: String) = mapOf(
        "run" to finishingRun(),
        "describe" to Script(stdout = """{"adapter":{"id":"fake","version":"$reported"},"tool":{"name":"fake","version":"1"},"mutators":["a"],"inputs":[]}"""),
    )

    @Test
    fun `an adapter older than minAdapterVersion starts no run and says both versions`() {
        versionConfig("2.0.0")
        val code = run("--workspace", "app", "--target", "lib", scripts = versionScripts("1.5.0"))
        assertEquals(1, code, err.toString())
        assertFalse("run" in steps, steps.toString())
        assertTrue(err.toString().contains("1.5.0") && err.toString().contains("2.0.0"), err.toString())
    }

    @Test
    fun `an adapter at or above minAdapterVersion runs`() {
        versionConfig("1.5.0")
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = versionScripts("1.10.0")), err.toString())
        assertTrue("run" in steps)
    }

    @Test
    fun `a diff run still checks minAdapterVersion`() {
        versionConfig("2.0.0")
        val code = runSince(*sinceArgs, git = FakeGit(root, diff = changeToA), scripts = versionScripts("1.5.0"))
        assertEquals(1, code, err.toString())
        assertTrue("describe" in steps && "run" !in steps, steps.toString())
    }

    private fun reuseConfig() = writeConfig(capabilities = ""","capabilities":["fileTarget","testSelection"],"describe":["describe"],"listImports":["imports"]""")

    private fun reuseScripts() = mapOf(
        "run" to finishingRun(),
        "describe" to Script(stdout = """{"adapter":{"id":"fake","version":"1"},"tool":{"name":"fake","version":"1"},"sdk":{"name":"dart","version":"3"},"mutators":["a"],"inputs":[]}"""),
        "imports" to Script(stdout = """{"lib/a.dart":[],"test/a_test.dart":["lib/a.dart"]}"""),
    )

    @Test
    fun `a diff run calls describe once without minAdapterVersion and is stored with its fingerprint`() {
        reuseConfig()
        runSince(*sinceArgs, git = FakeGit(root, diff = changeToA), scripts = reuseScripts())
        assertEquals(1, steps.count { it == "describe" }, steps.toString())
        val entry = history().load().entries.single()
        assertTrue(entry.subset)
        assertEquals(null, entry.closureDigests)
        assertEquals("1", entry.fingerprint!!.keys["adapter.version"])
        assertEquals(null, history().lastFullFor("lib"))
    }

    @Test
    fun `a target that names no file on a fileTarget adapter is a bad target, said before any test lookup`() {
        reuseConfig()
        assertEquals(64, run("--workspace", "app", "--target", "lib/missing.dart", scripts = reuseScripts()))
        assertTrue(err.toString().contains("not a file or directory"), err.toString())
        assertFalse(err.toString().contains("No related tests"), err.toString())
        assertFalse("run" in steps)
    }

    @Test
    fun `a run stores closures with or without reuse and only reuses when asked`() {
        reuseConfig()
        val args = arrayOf("--workspace", "app", "--target", "lib")
        assertEquals(0, run(*args, scripts = reuseScripts()), err.toString())
        val first = history().load().entries.single()
        assertEquals(setOf("lib/a.dart"), first.closureDigests!!.keys)

        steps.clear()
        assertEquals(0, run(*args, scripts = reuseScripts()), err.toString())
        assertTrue("run" in steps, "without --reuse the adapter runs again")
        assertEquals(null, history().load().entries.first().reused)

        steps.clear()
        assertEquals(0, run(*args, "--reuse", scripts = reuseScripts()), err.toString())
        assertFalse("run" in steps, "with --reuse an unchanged file is not tested again")
        assertEquals(setOf("lib/a.dart"), history().load().entries.first().reused!!.keys)
    }

    @Test
    fun `reuse without a listImports command is off with one line and tests every file`() {
        writeConfig(capabilities = ""","capabilities":["fileTarget"],"describe":["describe"]""")
        val args = arrayOf("--workspace", "app", "--target", "lib", "--reuse")
        assertEquals(0, run(*args, scripts = reuseScripts()), err.toString())
        steps.clear()
        out.reset()
        assertEquals(0, run(*args, scripts = reuseScripts()), err.toString())
        val note = "Reuse is off: the adapter has no List imports command, so every file is tested again"
        assertEquals(1, out.toString().lines().count { it.contains(note) }, out.toString())
        assertTrue("run" in steps, "every file is tested again")
        assertFalse(out.toString().contains("Reused"), out.toString())
    }

    @Test
    fun `a plain run says nothing about reuse when listImports prints no graph, and a reuse run says so once`() {
        reuseConfig()
        val args = arrayOf("--workspace", "app", "--target", "lib")
        val empty = reuseScripts() + ("imports" to Script(stdout = "{}"))
        assertEquals(0, run(*args, scripts = empty), err.toString())
        assertFalse(out.toString().contains("Reuse is off"), out.toString())
        out.reset()
        assertEquals(0, run(*args, "--reuse", scripts = empty), err.toString())
        val note = "Reuse is off: List imports ran but printed no import graph, so every file is tested again"
        assertEquals(1, out.toString().lines().count { it.contains(note) }, out.toString())
    }

    private fun covered(id: String, line: Int, status: String) = mutant(id, line, status).removeSuffix("}") + ""","coveredBy":["t1"]}"""

    private fun withTests(report: String) = report.removeSuffix("}") + ""","testFiles":{"test/a_test.dart":{"tests":[{"id":"t1","name":"a"}]}}}"""

    private fun ratchetReport(second: String) = withTests(reportOf(covered("1", 1, "Killed"), covered("2", 2, second)))

    private fun ratchetRun(second: String): Script = finishedWith(finishPlain, report = ratchetReport(second))

    private val finishRerun = """{"type":"runFinished","report":"out/rerun.json"}"""

    /** A re-run that tested [tested] (nothing when null) and wrote its own final report holding just that mutant. */
    private fun rerunScript(tested: String?) = Script(
        stdout = tested?.let { """$prefix{"type":"mutantTested","file":"lib/a.dart","mutant":$it}""" + "\n" }.orEmpty() + "$prefix$finishRerun\n",
        onStart = { root.resolve("out").also(Files::createDirectories).resolve("rerun.json").writeText(reportOf(*listOfNotNull(tested).toTypedArray())) },
    )

    private fun rerunOf(status: String) = rerunScript(covered("2", 2, status))

    /** Stores a baseline with every mutant Killed, then runs the ratchet against it; the re-run scripts are [again]. */
    private fun ratchetAgainstKilledBaseline(vararg again: Script, extra: Array<String> = emptyArray()): Int {
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to ratchetRun("Killed"))), err.toString())
        val baseline = history().load().entries.single().runId
        steps.clear()
        argvs.clear()
        out.reset()
        err.reset()
        return run("--workspace", "app", "--target", "lib", "--ratchet", baseline, *extra, scripts = mapOf("run" to ratchetRun("Survived")), again = mapOf("run" to again.toList()))
    }

    private val rerunnable = ""","capabilities":["mutantTarget"]"""

    @Test
    fun `a newly survived mutant that survives again on the re-run exits 5`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(5, ratchetAgainstKilledBaseline(rerunOf("Survived")), err.toString())
        assertEquals(2, steps.count { it == "run" }, "the full run, then one re-run")
        assertEquals("2", rerunBodies.single()["id"].asText())
        assertEquals("int", rerunBodies.single()["original"].asText())
        assertEquals(emptyList<String>(), argvs.flatten().filter { it in listOf("--mutant", "--original", "--flaky") })
        assertTrue(err.toString().contains("newly survived:"), err.toString())
    }

    @Test
    fun `a newly survived mutant killed on the re-run exits 0 with a did not reproduce warning`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(0, ratchetAgainstKilledBaseline(rerunOf("Killed")), err.toString())
        assertTrue(err.toString().contains("did not reproduce"), err.toString())
        assertFalse(err.toString().contains("newly survived:"), err.toString())
    }

    @Test
    fun `an adapter without mutantTarget is not re-run, exits 5 and says why`() {
        writeConfig()
        assertEquals(5, ratchetAgainstKilledBaseline(), err.toString())
        assertEquals(1, steps.count { it == "run" })
        assertTrue(err.toString().contains("mutantTarget"), err.toString())
    }

    @Test
    fun `a re-run that times out stays a regression and warns`() {
        writeConfig(extra = ""","timeouts":{"run":1}""", capabilities = rerunnable)
        assertEquals(5, ratchetAgainstKilledBaseline(Script(exit = null)), err.toString())
        assertTrue(err.toString().contains("timed out"), err.toString())
        assertTrue(err.toString().contains("newly survived:"), err.toString())
    }

    @Test
    fun `a re-run that crashes stays a regression and warns`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(5, ratchetAgainstKilledBaseline(Script(stdout = "", exit = 3)), err.toString())
        assertTrue(err.toString().contains("crashed"), err.toString())
    }

    @Test
    fun `a re-run that produced no result for the mutant stays a regression`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(5, ratchetAgainstKilledBaseline(rerunScript(null)), err.toString())
        assertTrue(err.toString().contains("no result"), err.toString())
    }

    @Test
    fun `a re-run that ends without a verdict stays a regression`() {
        for (status in listOf("NoCoverage", "RuntimeError", "CompileError", "Ignored")) {
            writeConfig(capabilities = rerunnable)
            root.resolve("runs").toFile().deleteRecursively()
            assertEquals(5, ratchetAgainstKilledBaseline(rerunOf(status)), "$status: $err")
            assertTrue(err.toString().contains(if (status == "NoCoverage") "no selected test reached it" else "ended $status"), err.toString())
        }
    }

    @Test
    fun `a re-run where the mutant times out counts as detected`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(0, ratchetAgainstKilledBaseline(rerunOf("Timeout")), err.toString())
        assertTrue(err.toString().contains("counts as detected"), err.toString())
    }

    private fun killedBy(id: String, line: Int, vararg tests: String) =
        mutant(id, line, "Killed").removeSuffix("}") + ""","killedBy":[${tests.joinToString(",") { "\"$it\"" }}]}"""

    @Test
    fun `a re-run kill by a flaky test alone stays a regression and a kill by a stable test clears it`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to ratchetRun("Killed"))), err.toString())
        val baseline = history().load().entries.single().runId
        val flakyWarning = """$prefix{"type":"warning","message":"flaky test: test/a_test.dart: a"}""" + "\n"
        val full = finishedWith(finishPlain, report = ratchetReport("Survived"), extraEvents = flakyWarning)
        fun killer(vararg ids: String) = rerunScript(killedBy("2", 2, *ids))
        assertEquals(5, run("--workspace", "app", "--target", "lib", "--ratchet", baseline, scripts = mapOf("run" to full), again = mapOf("run" to listOf(killer("t1")))), err.toString())
        assertTrue(err.toString().contains("killed only by flaky"), err.toString())
        err.reset()
        assertEquals(0, run("--workspace", "app", "--target", "lib", "--ratchet", baseline, scripts = mapOf("run" to full), again = mapOf("run" to listOf(killer("t1", "t2")))), err.toString())
    }

    @Test
    fun `a re-run kill by a test named in a flakyTests event alone stays a regression`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to ratchetRun("Killed"))), err.toString())
        val baseline = history().load().entries.single().runId
        val flakyEvent = """$prefix{"type":"flakyTests","names":["test/a_test.dart: a"]}""" + "\n"
        val full = finishedWith(finishPlain, report = ratchetReport("Survived"), extraEvents = flakyEvent)
        fun killer(vararg ids: String) = rerunScript(killedBy("2", 2, *ids))
        assertEquals(5, run("--workspace", "app", "--target", "lib", "--ratchet", baseline, scripts = mapOf("run" to full), again = mapOf("run" to listOf(killer("t1")))), err.toString())
        assertTrue(err.toString().contains("killed only by flaky"), err.toString())
    }

    @Test
    fun `the CLI prints a flaky test once whether it came as an event, a warning or both`() {
        writeConfig(capabilities = rerunnable)
        val events = """$prefix{"type":"flakyTests","names":["t: a"]}""" + "\n" + """$prefix{"type":"warning","message":"flaky test: t: a"}""" + "\n"
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to finishedWith(finishPlain, report = ratchetReport("Killed"), extraEvents = events))), err.toString())
        assertEquals(1, Regex("flaky test: t: a").findAll(err.toString()).count(), err.toString())
    }

    @Test
    fun `a flaky test named by its bare testFiles name, not the killedBy id, still keeps the re-run a regression`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to ratchetRun("Killed"))), err.toString())
        val baseline = history().load().entries.single().runId
        val flakyEvent = """$prefix{"type":"flakyTests","names":["a"]}""" + "\n"
        val full = finishedWith(finishPlain, report = dartReport("Survived"), extraEvents = flakyEvent)
        fun killer(vararg ids: String) = rerunScript(killedBy("2", 2, *ids))
        assertEquals(5, run("--workspace", "app", "--target", "lib", "--ratchet", baseline, scripts = mapOf("run" to full), again = mapOf("run" to listOf(killer("t1")))), err.toString())
        assertTrue(err.toString().contains("killed only by flaky"), err.toString())
    }

    private fun dartReport(second: String) = reportOf(mutant("1", 1, "Killed"), mutant("2", 2, second))
        .removeSuffix("}") + ""","testFiles":{"test/a_test.dart":{"tests":[{"id":"t1","name":"a"}]}}}"""

    @Test
    fun `a survivor with no coveredBy is re-run against the tests the run used`() {
        writeConfig(capabilities = rerunnable)
        val config = root.resolve(".mutation-controller.json")
        config.writeText(Files.readString(config).replace(""""run":["run"]""", """"run":["run","--tests","${'$'}{tests}"]"""))
        val dartRun = { second: String -> finishedWith(finishPlain, report = dartReport(second)) }
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to dartRun("Killed"))), err.toString())
        val baseline = history().load().entries.single().runId
        argvs.clear()
        val rerun = Script(stdout = """$prefix{"type":"mutantTested","file":"lib/a.dart","mutant":${mutant("2", 2, "Survived")}}""" + "\n$prefix$finishPlain\n")
        assertEquals(5, run("--workspace", "app", "--target", "lib", "--ratchet", baseline, scripts = mapOf("run" to dartRun("Survived")), again = mapOf("run" to listOf(rerun))), err.toString())
        val argv = argvs.last()
        assertEquals("test/a_test.dart", argv[argv.indexOf("--tests") + 1])
        assertFalse(err.toString().contains("not re-run"), err.toString())
    }

    @Test
    fun `a baseline killer the re-run does not run is warned about`() {
        writeConfig(capabilities = rerunnable)
        val killedBaseline = reportOf(mutant("1", 1, "Killed"), killedBy("2", 2, "t9")).removeSuffix("}") +
            ""","testFiles":{"test/b_test.dart":{"tests":[{"id":"t9","name":"b"}]},"test/a_test.dart":{"tests":[{"id":"t1","name":"a"}]}}}"""
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to finishedWith(finishPlain, report = killedBaseline))), err.toString())
        val baseline = history().load().entries.single().runId
        val rerun = Script(stdout = """$prefix{"type":"mutantTested","file":"lib/a.dart","mutant":${mutant("2", 2, "Survived")}}""" + "\n$prefix$finishPlain\n")
        assertEquals(5, run("--workspace", "app", "--target", "lib", "--ratchet", baseline, scripts = mapOf("run" to finishedWith(finishPlain, report = dartReport("Survived"))), again = mapOf("run" to listOf(rerun))), err.toString())
        assertTrue(err.toString().contains("baseline killer test/b_test.dart was not run"), err.toString())
    }

    @Test
    fun `a gate that already failed re-runs nothing`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(2, ratchetAgainstKilledBaseline(rerunOf("Killed"), extra = arrayOf("--break", "100")), err.toString())
        assertEquals(1, steps.count { it == "run" })
    }

    @Test
    fun `a ratchet that cannot compare does not claim zero new survivors`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to ratchetRun("Killed"))), err.toString())
        val baseline = history().load().entries.single().runId
        out.reset()
        err.reset()
        val more = withTests(reportOf(covered("1", 1, "Killed"), covered("2", 2, "Killed"), covered("3", 1, "Killed").replace("ArithmeticOperator", "Other"), covered("4", 2, "Killed").replace("ArithmeticOperator", "Other")))
        assertEquals(6, run("--workspace", "app", "--target", "lib", "--ratchet", baseline, "--min-overlap", "0.9", scripts = mapOf("run" to finishedWith(finishPlain, report = more))), err.toString())
        assertFalse(out.toString().contains("new mutants survived"), out.toString())
    }

    @Test
    fun `max-drop with since is a usage error`() {
        val e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            HeadlessOptions.parse(listOf("--workspace", "app", "--target", "lib", "--since", "main", "--ratchet", "latest-full", "--max-drop", "1"))
        }
        assertTrue(e.message!!.contains("--max-drop") && e.message!!.contains("--since"), e.message)
    }

    @Test
    fun `no mutant is re-run when none newly survived`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to ratchetRun("Killed"))), err.toString())
        val baseline = history().load().entries.single().runId
        steps.clear()
        assertEquals(0, run("--workspace", "app", "--target", "lib", "--ratchet", baseline, scripts = mapOf("run" to ratchetRun("Killed"))), err.toString())
        assertEquals(1, steps.count { it == "run" })
    }

    @Test
    fun `a ratchet without min-overlap defaults to 0_5 and parses as such`() {
        val options = HeadlessOptions.parse(listOf("--workspace", "app", "--target", "lib", "--ratchet", "latest-full"))
        assertEquals(0.5, options.minOverlap)
        assertEquals(0.2, HeadlessOptions.parse(listOf("--workspace", "app", "--target", "lib", "--ratchet", "x", "--min-overlap", "0.2")).minOverlap)
        assertEquals(null, HeadlessOptions.parse(listOf("--workspace", "app", "--target", "lib")).minOverlap)
    }

    @Test
    fun `the re-run is given the flaky tests the full run reported`() {
        writeConfig(capabilities = rerunnable)
        assertEquals(0, run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to ratchetRun("Killed"))), err.toString())
        val baseline = history().load().entries.single().runId
        argvs.clear()
        val flakyWarning = """$prefix{"type":"warning","message":"flaky test: t/a_test.dart: adds"}""" + "\n"
        val full = finishedWith(finishPlain, report = ratchetReport("Survived"), extraEvents = flakyWarning)
        val rerun = Script(stdout = rerunOf("Killed").stdout)
        run("--workspace", "app", "--target", "lib", "--ratchet", baseline, scripts = mapOf("run" to full), again = mapOf("run" to listOf(rerun)))
        assertEquals(listOf("t/a_test.dart: adds"), rerunBodies.single()["flaky"].map { it.asText() })
    }
}
