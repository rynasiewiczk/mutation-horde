package pl.rynasiewicz.mutationtesting.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.controller.AdapterProcess
import pl.rynasiewicz.mutationtesting.controller.CancelToken
import pl.rynasiewicz.mutationtesting.controller.ProcNode
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.concurrent.thread
import kotlin.io.path.readBytes
import kotlin.io.path.writeText

class HeadlessRunTest {
    @TempDir
    lateinit var root: Path

    private val prefix = "@@ "
    private val out = ByteArrayOutputStream()
    private val err = ByteArrayOutputStream()
    private val steps = mutableListOf<String>()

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

    private inner class FakeLauncher(val scripts: Map<String, Script>) : ProcessLauncher {
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            val script = scripts.getValue(argv.first())
            steps += argv.first()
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

    private val report = """{"schemaVersion":"2","thresholds":{"high":80,"low":60},"files":{"lib/a.dart":{"language":"dart","source":"int a() => 1 + 2;\nint b() => 3;\n","mutants":[${mutant("1", 1, "Killed")},${mutant("2", 2, "Survived")}]}}}"""

    private fun finishingRun() = Script(
        stdout = """$prefix{"type":"mutantTested","file":"lib/a.dart","mutant":${mutant("1", 1, "Killed")}}""" + "\n$prefix{\"type\":\"runFinished\",\"report\":\"out/report.json\"}\n",
        onStart = { root.resolve("out").also(Files::createDirectories).resolve("report.json").writeText(report) },
    )

    private fun writeConfig(name: String = "app") {
        root.resolve(".mutation-controller.json").writeText(
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"$name","root":".",
                "sources":{"include":["lib/**/*.dart"]},"tests":{"include":["test/**/*_test.dart"]},
                "adapter":{"run":["run"],"events":"stdout","eventPrefix":"$prefix"},
                "storage":{"reports":"runs","reportName":"{runId}.json"}}]}""",
        )
        Files.createDirectories(root.resolve("lib"))
        root.resolve("lib/a.dart").writeText("int a() => 1 + 2;\n")
    }

    private fun run(vararg args: String, scripts: Map<String, Script> = mapOf("run" to finishingRun()), cancel: CancelToken = CancelToken()): Int =
        HeadlessRun(root, PrintStream(out), PrintStream(err), FakeLauncher(scripts), { null }).run(HeadlessOptions.parse(args.toList()), cancel)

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
    fun `an adapter that dies without runFinished exits 1 and stores nothing`() {
        writeConfig()
        val code = run("--workspace", "app", "--target", "lib", scripts = mapOf("run" to Script(stdout = "", exit = 3)))
        assertEquals(1, code, err.toString())
        assertTrue(history().load().entries.isEmpty())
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
        val options = HeadlessOptions.parse(listOf("--workspace", "app", "--target", "lib", "--covered-score", "--break", "60"))
        assertEquals(true, options.coveredScore)
        assertEquals(60, options.breakAt)
        assertEquals(2, run("--workspace", "app", "--target", "lib", "--covered-score", "--break", "60"))
    }

    @Test
    fun `cancelling kills the adapter's process tree and exits 130 without a history entry`() {
        writeConfig()
        val node = Node()
        val cancel = CancelToken()
        val scripts = mapOf("run" to Script(exit = null, node = node))
        val canceller = thread {
            while (steps.isEmpty()) Thread.sleep(10)
            cancel.cancel()
        }
        val code = run("--workspace", "app", "--target", "lib", scripts = scripts, cancel = cancel)
        canceller.join()
        assertEquals(130, code)
        assertTrue(node.destroyed)
        assertFalse(history().load().entries.isNotEmpty())
    }

    companion object {
        private const val POLL_MILLIS = 20L
    }
}
