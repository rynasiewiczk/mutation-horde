package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Timeouts
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.AdapterProcess
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.EditorLock
import pl.rynasiewicz.mutationtesting.controller.FakeNode
import pl.rynasiewicz.mutationtesting.controller.ProcNode
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.writeText

class WizardVerificationTest {
    @TempDir
    lateinit var root: Path

    private var now = 0L

    /** One command's behaviour; null [exit] hangs until its tree is killed. */
    private class Script(val stdout: String = "", val stderr: String = "", val exit: Int? = 0, val tree: FakeNode = FakeNode("proc"))

    private inner class Launcher(val scripts: Map<String, Script>) : ProcessLauncher {
        val started = mutableListOf<String>()

        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            started += argv.first()
            val script = scripts.getValue(argv.first())
            return object : AdapterProcess {
                override val stdout: InputStream = ByteArrayInputStream(script.stdout.toByteArray())
                override val stderr: InputStream = ByteArrayInputStream(script.stderr.toByteArray())
                override val tree: ProcNode = script.tree
                override fun waitFor(timeout: Duration): Boolean {
                    if (script.exit != null || !script.tree.alive) return true
                    now += timeout.toNanos().coerceAtLeast(1)
                    return false
                }
                override fun exitCode() = if (script.tree.alive) script.exit!! else -1
            }
        }
    }

    private val noLock = object : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private val describeJson = """{"protocolVersion":1,"adapter":{"id":"fake","version":"1.0.0"}}"""
    private val targetsJson = """[{"target":"lib/a.dart","tests":["test/a_test.dart"]},{"target":"lib/b.dart","tests":[]}]"""

    private fun workspace(listTargets: Boolean = true) = Workspace(
        name = "app",
        root = ".",
        sources = SourceFiles(include = listOf("lib/**/*.dart")),
        tests = TestFiles(include = listOf("test/**/*_test.dart"), preset = "dart-flat"),
        adapter = Adapter(
            describe = listOf("describe"),
            listTargets = if (listTargets) listOf("list") else null,
            run = listOf("run", "\${target}"),
        ),
        timeouts = Timeouts(listTargets = 7),
    )

    private fun verify(launcher: Launcher, workspace: Workspace = workspace(), trusted: () -> Boolean = { true }) =
        WizardVerification(CommandRunner(launcher, RunSlots(), noLock, Os.LINUX) { now }, trusted).verify(workspace, root)

    private fun steps(r: WizardVerification.Result) = assertInstanceOf(WizardVerification.Result.Checked::class.java, r).steps.associateBy { it.name }

    private fun ok(stdout: String) = Script(stdout = stdout)

    @Test
    fun `an untrusted project is skipped with a reason and runs nothing`() {
        val launcher = Launcher(emptyMap())

        val r = assertInstanceOf(WizardVerification.Result.Skipped::class.java, verify(launcher, trusted = { false }))

        assertTrue("trust" in r.reason)
        assertEquals(emptyList<String>(), launcher.started)
    }

    @Test
    fun `trust is re-checked right before each command`() {
        val answers = ArrayDeque(listOf(true, false))
        val launcher = Launcher(mapOf("describe" to ok(describeJson), "list" to ok(targetsJson)))

        val r = assertInstanceOf(WizardVerification.Result.Skipped::class.java, verify(launcher) { answers.removeFirstOrNull() ?: false })

        assertEquals(listOf("describe"), launcher.started)
        assertTrue("trust" in r.reason)
    }

    @Test
    fun `a passing workspace reports describe, target count and a naming-only sample`() {
        Files.createDirectories(root.resolve("lib"))
        Files.createDirectories(root.resolve("test"))
        root.resolve("lib/a.dart").writeText("")
        root.resolve("test/a_test.dart").writeText("")
        val s = steps(verify(Launcher(mapOf("describe" to ok(describeJson), "list" to ok(targetsJson)))))

        assertTrue(s.values.all { it.ok }, s.toString())
        assertTrue("fake 1.0.0" in s.getValue(WizardVerification.DESCRIBE).message)
        assertTrue("2 targets" in s.getValue(WizardVerification.TARGETS).message)
        val sample = s.getValue(WizardVerification.SAMPLE).message
        assertTrue("lib/a.dart" in sample && "1 related test" in sample && "naming only" in sample, sample)
    }

    @Test
    fun `a describe failure reports argv, exit code and stderr`() {
        val launcher = Launcher(mapOf("describe" to Script(stderr = "boom: no sdk\n", exit = 3), "list" to ok(targetsJson)))

        val d = steps(verify(launcher)).getValue(WizardVerification.DESCRIBE)

        assertFalse(d.ok)
        assertTrue("describe" in d.message && "3" in d.message && "boom: no sdk" in d.message, d.message)
    }

    @Test
    fun `empty or garbled describe stdout fails and shows the raw output`() {
        for (raw in listOf("", "not json at all", "{\"adapter\":1}")) {
            val d = steps(verify(Launcher(mapOf("describe" to ok(raw), "list" to ok(targetsJson))))).getValue(WizardVerification.DESCRIBE)
            assertFalse(d.ok, raw)
            assertTrue(d.message.contains(if (raw.isEmpty()) "(empty)" else raw), d.message)
        }
    }

    @Test
    fun `a listTargets timeout honours timeouts listTargets, kills the tree, and is not zero targets`() {
        val tree = FakeNode("list", listOf(FakeNode("child")))
        val launcher = Launcher(mapOf("describe" to ok(describeJson), "list" to Script(exit = null, tree = tree)))

        val t = steps(verify(launcher)).getValue(WizardVerification.TARGETS)

        assertFalse(t.ok)
        assertTrue("timed out after 7 s" in t.message, t.message)
        assertFalse("0 targets" in t.message)
        assertFalse(tree.alive)
        assertEquals(Duration.ofSeconds(7).toNanos(), now)
    }

    @Test
    fun `zero targets fail naming the source globs`() {
        val s = steps(verify(Launcher(mapOf("describe" to ok(describeJson))), workspace(listTargets = false)))

        val t = s.getValue(WizardVerification.TARGETS)
        assertFalse(t.ok)
        assertTrue("lib/**/*.dart" in t.message, t.message)
    }
}
