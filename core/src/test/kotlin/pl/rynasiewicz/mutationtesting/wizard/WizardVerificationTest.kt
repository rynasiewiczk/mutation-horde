package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy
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

    private fun verify(
        launcher: Launcher,
        workspace: Workspace = workspace(),
        setup: List<List<String>> = emptyList(),
        trusted: () -> Boolean = { true },
    ) = WizardVerification(CommandRunner(launcher, RunSlots(), noLock, Os.LINUX) { now }, trusted, setupTimeoutSeconds = 9)
        .verify(workspace, root, setup)

    private fun preparing() = workspace().let { it.copy(adapter = it.adapter!!.copy(prepare = listOf("prepare", "\${workspaceRoot}"))) }

    private fun steps(r: WizardVerification.Result) = assertInstanceOf(WizardVerification.Result.Checked::class.java, r).steps.associateBy { it.name }

    private fun ok(stdout: String) = Script(stdout = stdout)

    private fun assertRefused(result: WizardVerification.Result) {
        val skipped = assertInstanceOf(WizardVerification.Result.Skipped::class.java, result)
        assertEquals(ExecutionPolicy.refusal(ExecutionPolicy.Reason.SETUP_COMMAND), skipped.reason)
    }

    @Test
    fun `an untrusted project is skipped with a reason and runs nothing`() {
        val launcher = Launcher(emptyMap())

        val r = assertInstanceOf(WizardVerification.Result.Skipped::class.java, verify(launcher, trusted = { false }))

        assertEquals(ExecutionPolicy.refusal(ExecutionPolicy.Reason.SETUP_COMMAND), r.reason)
        assertEquals(emptyList<String>(), launcher.started)
    }

    @Test
    fun `trust is re-checked right before each command`() {
        val answers = ArrayDeque(listOf(true, false))
        val launcher = Launcher(mapOf("describe" to ok(describeJson), "list" to ok(targetsJson)))

        val r = assertInstanceOf(WizardVerification.Result.Skipped::class.java, verify(launcher) { answers.removeFirstOrNull() ?: false })

        assertEquals(listOf("describe"), launcher.started)
        assertEquals(ExecutionPolicy.refusal(ExecutionPolicy.Reason.SETUP_COMMAND), r.reason)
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
        assertTrue("1/1 source files in scope have a related test (naming only)" in sample, sample)
        assertEquals(WizardVerification.StepOutcome.Ok("fake 1.0.0"), s.getValue(WizardVerification.DESCRIBE).outcome)
        assertEquals(WizardVerification.StepOutcome.Targets(2), s.getValue(WizardVerification.TARGETS).outcome)
        assertEquals(WizardVerification.StepOutcome.Pairing(1, 1, emptyList()), s.getValue(WizardVerification.SAMPLE).outcome)
    }

    private fun files(vararg paths: String) = paths.forEach {
        Files.createDirectories(root.resolve(it).parent)
        root.resolve(it).writeText("")
    }

    @Test
    fun `the sample reports naming coverage across all targets and lists the unpaired ones`() {
        files("lib/a.dart", "lib/b.dart", "lib/c.dart", "test/a_test.dart")

        val sample = steps(verify(Launcher(mapOf("describe" to ok(describeJson))), workspace(listTargets = false))).getValue(WizardVerification.SAMPLE)

        assertTrue(sample.ok)
        assertTrue("1/3 source files in scope have a related test (naming only)" in sample.message, sample.message)
        assertTrue("lib/b.dart" in sample.message && "lib/c.dart" in sample.message, sample.message)
    }

    @Test
    fun `an excluded source file is not counted in the sample denominator`() {
        files("lib/a.dart", "lib/a.g.dart", "test/a_test.dart")
        val excluding = workspace(listTargets = false).let { it.copy(sources = it.sources!!.copy(exclude = listOf("**/*.g.dart"))) }

        val sample = steps(verify(Launcher(mapOf("describe" to ok(describeJson))), excluding)).getValue(WizardVerification.SAMPLE)

        assertTrue("1/1 source files in scope have a related test (naming only)" in sample.message, sample.message)
    }

    @Test
    fun `no paired target fails the sample and names the naming preset`() {
        files("lib/a.dart", "lib/b.dart", "test/other_test.dart")

        val sample = steps(verify(Launcher(mapOf("describe" to ok(describeJson))), workspace(listTargets = false))).getValue(WizardVerification.SAMPLE)

        assertFalse(sample.ok)
        assertTrue("0/2" in sample.message && "dart-flat" in sample.message, sample.message)
        assertEquals(WizardVerification.StepOutcome.Pairing(0, 2, listOf("lib/a.dart", "lib/b.dart")), sample.outcome)
    }

    @Test
    fun `a describe failure reports argv, exit code and stderr`() {
        val launcher = Launcher(mapOf("describe" to Script(stderr = "boom: no sdk\n", exit = 3), "list" to ok(targetsJson)))

        val d = steps(verify(launcher)).getValue(WizardVerification.DESCRIBE)

        assertFalse(d.ok)
        assertTrue("describe" in d.message && "3" in d.message && "boom: no sdk" in d.message, d.message)
    }

    @Test
    fun `a listTargets failure reports argv, exit code and the last stderr lines`() {
        val noise = (1..30).joinToString("\n") { "line $it" }
        val launcher = Launcher(mapOf("describe" to ok(describeJson), "list" to Script(stderr = "$noise\nfatal: no pubspec\n", exit = 4)))

        val t = steps(verify(launcher)).getValue(WizardVerification.TARGETS)

        assertFalse(t.ok)
        assertTrue("list exited with 4" in t.message, t.message)
        assertTrue("fatal: no pubspec" in t.message && "line 30" in t.message, t.message)
        assertFalse("line 1\n" in t.message, t.message)
        assertTrue("earlier lines" in t.message, t.message)
    }

    @Test
    fun `a failed describe stops verification and marks later steps not run`() {
        val launcher = Launcher(mapOf("describe" to Script(exit = 1), "list" to ok(targetsJson)))

        val s = steps(verify(launcher))

        assertEquals(listOf("describe"), launcher.started)
        assertFalse(s.getValue(WizardVerification.TARGETS).ok)
        assertTrue("not run" in s.getValue(WizardVerification.TARGETS).message)
        assertTrue("not run" in s.getValue(WizardVerification.SAMPLE).message)
    }

    @Test
    fun `a describe failure shows the expanded argv`() {
        val ws = workspace().let { it.copy(adapter = it.adapter!!.copy(describe = listOf("describe", "\${workspaceRoot}/adapter/bin/describe.dart"))) }
        val launcher = Launcher(mapOf("describe" to Script(exit = 2), "list" to ok(targetsJson)))

        val d = steps(verify(launcher, ws)).getValue(WizardVerification.DESCRIBE)

        assertTrue("$root/adapter/bin/describe.dart" in d.message, d.message)
        assertFalse("\${" in d.message, d.message)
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

    @Test
    fun `an adapter that cannot be started is reported with its argv, not thrown`() {
        val launcher = object : ProcessLauncher {
            override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess =
                throw java.io.IOException("Cannot run program \"${argv.first()}\": error=2, No such file or directory")
        }

        val s = (WizardVerification(CommandRunner(launcher, RunSlots(), noLock, Os.LINUX) { now }, { true }).verify(workspace(), root)
            as WizardVerification.Result.Checked).steps.associateBy { it.name }

        val d = s.getValue(WizardVerification.DESCRIBE)
        assertFalse(d.ok)
        assertTrue("could not start describe" in d.message && "No such file" in d.message, d.message)
        assertTrue("not run" in s.getValue(WizardVerification.TARGETS).message)
    }

    @Test
    fun `an empty describe argv is refused before anything is launched`() {
        val ws = workspace().let { it.copy(adapter = it.adapter!!.copy(describe = emptyList())) }
        val launcher = Launcher(emptyMap())

        val d = steps(verify(launcher, ws)).getValue(WizardVerification.DESCRIBE)

        assertFalse(d.ok)
        assertTrue("fill" in d.message && "describe" in d.message, d.message)
        assertEquals(emptyList<String>(), launcher.started)
    }

    @Test
    fun `setup and prepare run before describe, each reported as a step`() {
        val launcher = Launcher(mapOf("pubget" to ok(""), "prepare" to ok("noise"), "describe" to ok(describeJson), "list" to ok(targetsJson)))

        val s = steps(verify(launcher, preparing(), setup = listOf(listOf("pubget", "x"))))

        assertEquals(listOf("pubget", "prepare", "describe", "list"), launcher.started)
        assertTrue(s.getValue(WizardVerification.SETUP).ok)
        assertTrue(s.getValue(WizardVerification.PREPARE).ok)
    }

    @Test
    fun `a failed prepare is a named outcome and stops before describe`() {
        val launcher = Launcher(mapOf("prepare" to Script(stderr = "listener not published", exit = 1), "describe" to ok(describeJson)))

        val s = steps(verify(launcher, preparing()))

        assertEquals(listOf("prepare"), launcher.started)
        val p = s.getValue(WizardVerification.PREPARE)
        assertFalse(p.ok)
        assertTrue("exited with 1" in p.message && "listener not published" in p.message, p.message)
        assertEquals("not run: prepare failed", s.getValue(WizardVerification.DESCRIBE).message)
        assertEquals(WizardVerification.StepOutcome.NotRun(WizardVerification.PREPARE), s.getValue(WizardVerification.DESCRIBE).outcome)
        assertEquals("not run: prepare failed", s.getValue(WizardVerification.TARGETS).message)
    }

    @Test
    fun `a failed setup command stops before prepare`() {
        val launcher = Launcher(mapOf("pubget" to Script(exit = 69), "prepare" to ok("")))

        val s = steps(verify(launcher, preparing(), setup = listOf(listOf("pubget"))))

        assertEquals(listOf("pubget"), launcher.started)
        assertTrue("pubget exited with 69" in s.getValue(WizardVerification.SETUP).message)
        assertEquals("not run: setup failed", s.getValue(WizardVerification.PREPARE).message)
    }

    @Test
    fun `a hanging prepare is stopped after the setup timeout`() {
        val tree = FakeNode("prepare")
        val launcher = Launcher(mapOf("prepare" to Script(exit = null, tree = tree)))

        val p = steps(verify(launcher, preparing())).getValue(WizardVerification.PREPARE)

        assertFalse(p.ok)
        assertTrue("timed out after 9 s" in p.message, p.message)
        assertFalse(tree.alive)
    }

    /** Trusted for the first [n] asks, then revoked; counts every ask. */
    private class RevokedAfter(private val n: Int) : () -> Boolean {
        var asked = 0
        override fun invoke() = asked++ < n
    }

    private fun allOk() = Launcher(
        mapOf("one" to ok(""), "two" to ok(""), "prepare" to ok(""), "describe" to ok(describeJson), "list" to ok(targetsJson)),
    )

    private val twoSetup = listOf(listOf("one"), listOf("two"))

    @Test
    fun `trust revoked before the second setup command stops there`() {
        val launcher = allOk()

        assertRefused(verify(launcher, preparing(), twoSetup, RevokedAfter(1)))
        assertEquals(listOf("one"), launcher.started)
    }

    @Test
    fun `trust revoked before prepare stops after setup`() {
        val launcher = allOk()

        assertRefused(verify(launcher, preparing(), listOf(listOf("one")), RevokedAfter(1)))
        assertEquals(listOf("one"), launcher.started)
    }

    @Test
    fun `trust revoked before describe stops after prepare`() {
        val launcher = allOk()

        assertRefused(verify(launcher, preparing(), trusted = RevokedAfter(1)))
        assertEquals(listOf("prepare"), launcher.started)
    }

    @Test
    fun `a trusted run asks trust exactly once per command`() {
        val launcher = allOk()
        val trust = RevokedAfter(Int.MAX_VALUE)

        steps(verify(launcher, preparing(), twoSetup, trust))

        assertEquals(listOf("one", "two", "prepare", "describe", "list"), launcher.started)
        assertEquals(launcher.started.size, trust.asked)
    }

    @Test
    fun `a failed second setup command names the one already run`() {
        val launcher = Launcher(mapOf("one" to ok(""), "two" to Script(exit = 5), "prepare" to ok("")))

        val s = steps(verify(launcher, preparing(), twoSetup)).getValue(WizardVerification.SETUP)

        assertEquals(listOf("one", "two"), launcher.started)
        assertFalse(s.ok)
        assertTrue("two exited with 5" in s.message && "already ran: one" in s.message, s.message)
    }

    @Test
    fun `an untrusted project runs neither setup nor prepare`() {
        val launcher = Launcher(emptyMap())

        assertInstanceOf(WizardVerification.Result.Skipped::class.java, verify(launcher, preparing(), listOf(listOf("pubget"))) { false })
        assertEquals(emptyList<String>(), launcher.started)
    }
}
