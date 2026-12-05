package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Os
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

class PrerequisiteGuideTest {
    @TempDir
    lateinit var root: Path

    private val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }
    private val pit = AdapterDescriptors.bundled().single { it.id == "pit-gradle" }

    private fun ok(stdout: String, stderr: String = "") = VersionProbe.Output.Exited(0, stdout, stderr)

    private fun probe(vararg outputs: Pair<String, VersionProbe.Output>) = VersionProbe { argv, _, _ ->
        outputs.toMap()[argv.first()] ?: VersionProbe.Output.NotStarted
    }

    private val allDart = probe("dart_mutant" to ok("dart_mutant 0.5.1"), "flutter" to ok("Flutter 3.38.1"))

    private fun guide(
        vararg ws: PrerequisiteGuide.Workspace,
        probe: VersionProbe = allDart,
        os: Os = Os.LINUX,
        trusted: Boolean = true,
        runner: InstallRunner = FakeRunner(),
    ) = PrerequisiteGuide(ws.toList(), os, probe, { trusted }, runner)

    private class FakeRunner(var onRun: (List<String>) -> InstallRunner.Outcome = { InstallRunner.Outcome.Exited(0, emptyList()) }) : InstallRunner {
        val calls = mutableListOf<Triple<List<String>, Path, Duration>>()
        override fun run(argv: List<String>, cwd: Path, timeout: Duration): InstallRunner.Outcome {
            calls += Triple(argv, cwd, timeout)
            return onRun(argv)
        }
    }

    private fun packageConfig(ws: String = "app") =
        root.resolve(ws).resolve(DescriptorWorkspace.adapterDir(dart.adapter)).resolve(".dart_tool/package_config.json")

    private fun ws(name: String = "app", descriptor: AdapterDescriptor = dart, dir: String = name) =
        PrerequisiteGuide.Workspace(name, root.resolve(dir), descriptor)

    private fun PrerequisiteGuide.row(id: String, workspace: String = "app") =
        rows.single { it.result.prerequisite.id == id && it.workspace.name == workspace }

    @Test
    fun `one row per prerequisite per checked workspace`() {
        val g = guide(ws("a"), ws("b", pit), probe = probe())

        assertEquals(dart.prerequisites.size + pit.prerequisites.size, g.rows.size)
        assertEquals(dart.prerequisites.map { it.id }, g.rows.filter { it.workspace.name == "a" }.map { it.result.prerequisite.id })
    }

    @Test
    fun `no rows and no warning when no workspace has a descriptor`() {
        val g = guide()

        assertTrue(g.rows.isEmpty())
        assertNull(g.warning)
    }

    @Test
    fun `open docs only when docs is set`() {
        val g = guide(ws())

        assertEquals("https://github.com/Nimblesite/dart_mutant/releases/tag/v0.5.1", g.row("dartMutant").docs)
        assertNull(g.row("adapterPubGet").docs)
    }

    @Test
    fun `copy gives the expanded argv for the current os`() {
        val linux = guide(ws(), os = Os.LINUX)
        val windows = guide(ws(), os = Os.WINDOWS)
        val adapterDir = root.resolve("app").resolve(DescriptorWorkspace.adapterDir(dart.adapter)).toString()

        assertEquals(listOf("dart", "pub", "get", "--directory", adapterDir), linux.row("adapterPubGet").command)
        assertEquals("dart.bat pub get --directory $adapterDir", windows.row("adapterPubGet").copyText)
        assertNull(linux.row("flutter").copyText)
    }

    @Test
    fun `run is offered only for runBy wizard and enabled when trusted`() {
        val g = guide(ws())

        assertNull(g.row("dartMutant").run)
        assertNull(g.row("flutter").run)
        assertEquals(PrerequisiteGuide.RunAction(true, null), g.row("adapterPubGet").run)
    }

    @Test
    fun `untrusted shows run disabled with a reason`() {
        val run = guide(ws(), trusted = false).row("adapterPubGet").run

        assertNotNull(run)
        assertFalse(run!!.enabled)
        assertEquals(ExecutionPolicy.refusal(ExecutionPolicy.Reason.SETUP_COMMAND), run.disabledReason)
    }

    @Test
    fun `missing warns and names the prerequisite`() {
        val g = guide(ws(), probe = probe("flutter" to ok("Flutter 3.38.1")))

        assertEquals(PrerequisiteCheck.Status.MISSING, g.row("dartMutant").status)
        assertTrue(g.warning!!.contains(dart.prerequisites.single { it.id == "dartMutant" }.description))
    }

    @Test
    fun `too old warns`() {
        val g = guide(ws("j", pit), probe = probe("java" to ok("", "openjdk version \"17.0.2\"")))

        assertEquals(PrerequisiteCheck.Status.TOO_OLD, g.row("java", "j").status)
        assertNotNull(g.warning)
    }

    @Test
    fun `will run in setup does not warn`() {
        val g = guide(ws())

        assertEquals(PrerequisiteCheck.Status.WILL_RUN_IN_SETUP, g.row("adapterPubGet").status)
        assertNull(g.warning)
    }

    @Test
    fun `same prerequisite in two workspaces gives two rows with distinct argv`() {
        val g = guide(ws("a"), ws("b"))

        assertNotEquals(g.row("adapterPubGet", "a").command, g.row("adapterPubGet", "b").command)
    }

    @Test
    fun `run passes exact argv, workspace root as cwd and the setup timeout`() {
        val runner = FakeRunner()
        val g = guide(ws(), runner = runner)
        val row = g.row("adapterPubGet")

        g.run(row)

        assertEquals(listOf(Triple(row.command, root.resolve("app"), Duration.ofSeconds(WizardVerification.SETUP_TIMEOUT_SECONDS.toLong()))), runner.calls)
    }

    @Test
    fun `exit 0 then a re-probe that passes turns the row ok`() {
        val runner = FakeRunner {
            Files.createDirectories(packageConfig().parent)
            Files.writeString(packageConfig(), "{}")
            InstallRunner.Outcome.Exited(0, emptyList())
        }
        val g = guide(ws(), runner = runner)

        g.run(g.row("adapterPubGet"))

        assertEquals(PrerequisiteCheck.Status.OK, g.row("adapterPubGet").status)
        assertNull(g.row("adapterPubGet").runMessage)
    }

    @Test
    fun `non-zero exit keeps the status and shows exit code and stderr tail`() {
        val stderr = (1..30).map { "line $it" }
        val g = guide(ws(), runner = FakeRunner { InstallRunner.Outcome.Exited(3, stderr) })

        g.run(g.row("adapterPubGet"))

        val row = g.row("adapterPubGet")
        assertEquals(PrerequisiteCheck.Status.WILL_RUN_IN_SETUP, row.status)
        assertTrue(row.runMessage!!.contains("exited with 3"))
        assertTrue(row.runMessage!!.contains("line 30"))
        assertFalse(row.runMessage!!.lines().contains("line 1"))
    }

    @Test
    fun `timeout says timed out after the setup timeout`() {
        val g = guide(ws(), runner = FakeRunner { InstallRunner.Outcome.TimedOut })

        g.run(g.row("adapterPubGet"))

        assertTrue(g.row("adapterPubGet").runMessage!!.contains("timed out after ${WizardVerification.SETUP_TIMEOUT_SECONDS} s"))
    }

    @Test
    fun `process runner kills the process tree on timeout`() {
        val killed = mutableListOf<Process>()
        val runner = InstallRunner.process(kill = { killed += it })
        val argv = if (Os.current() == Os.WINDOWS) listOf("ping", "-n", "30", "127.0.0.1") else listOf("sleep", "30")

        val outcome = runner.run(argv, root, Duration.ofMillis(200))

        assertEquals(InstallRunner.Outcome.TimedOut, outcome)
        assertEquals(1, killed.size)
        killed.single().destroyForcibly()
    }

    @Test
    fun `trust revoked between offer and run does not run`() {
        var trusted = true
        val runner = FakeRunner()
        val g = PrerequisiteGuide(listOf(ws()), Os.LINUX, allDart, { trusted }, runner)
        val row = g.row("adapterPubGet")
        trusted = false

        g.run(row)

        assertTrue(runner.calls.isEmpty())
        assertEquals(ExecutionPolicy.refusal(ExecutionPolicy.Reason.SETUP_COMMAND), g.row("adapterPubGet").runMessage)
    }

    @Test
    fun `recheck re-probes every row`() {
        var flutter = false
        val p = VersionProbe { argv, _, _ ->
            when {
                argv.first() == "flutter" && flutter -> ok("Flutter 3.38.1")
                argv.first() == "dart_mutant" && flutter -> ok("dart_mutant 0.5.1")
                else -> VersionProbe.Output.NotStarted
            }
        }
        val g = guide(ws(), probe = p)
        assertEquals(PrerequisiteCheck.Status.MISSING, g.row("flutter").status)
        flutter = true

        g.recheck()

        assertEquals(PrerequisiteCheck.Status.OK, g.row("flutter").status)
        assertEquals(PrerequisiteCheck.Status.OK, g.row("dartMutant").status)
        assertNull(g.warning)
    }

    @Test
    fun `runner throwing gives one error message and no crash`() {
        val g = guide(ws(), runner = FakeRunner { throw IllegalStateException("boom") })

        g.run(g.row("adapterPubGet"))

        assertTrue(g.row("adapterPubGet").runMessage!!.contains("boom"))
    }

    @Test
    fun `run uses dart bat on windows`() {
        val runner = FakeRunner()
        val g = guide(ws(), os = Os.WINDOWS, runner = runner)

        g.run(g.row("adapterPubGet"))

        assertEquals("dart.bat", runner.calls.single().first.first())
    }

    @Test
    fun `a second run while one is in flight is refused`() {
        lateinit var g: PrerequisiteGuide
        val runner = FakeRunner()
        runner.onRun = {
            runner.onRun = { InstallRunner.Outcome.Exited(0, emptyList()) }
            assertFalse(g.run(g.row("adapterPubGet", "b")))
            InstallRunner.Outcome.Exited(0, emptyList())
        }
        g = guide(ws("app"), ws("b"), runner = runner)

        assertTrue(g.run(g.row("adapterPubGet")))
        assertEquals(1, runner.calls.size)
    }

    @Test
    fun `run refuses a row that offers no Run and never calls the runner`() {
        val runner = FakeRunner()
        val g = guide(ws(), runner = runner)

        assertFalse(g.run(g.row("dartMutant")))
        assertFalse(g.run(g.row("flutter")))
        assertTrue(runner.calls.isEmpty())
    }

    @Test
    fun `copy quotes an argument containing whitespace`() {
        val g = guide(ws("app", dir = "First Last"))
        val adapterDir = root.resolve("First Last").resolve(DescriptorWorkspace.adapterDir(dart.adapter)).toString()

        assertEquals("dart pub get --directory \"$adapterDir\"", g.row("adapterPubGet").copyText)
    }

    @Test
    fun `exit 0 while the re-probe still fails explains the row`() {
        val g = guide(ws(), runner = FakeRunner())

        g.run(g.row("adapterPubGet"))

        val row = g.row("adapterPubGet")
        assertNotEquals(PrerequisiteCheck.Status.OK, row.status)
        val message = row.runMessage
        assertNotNull(message)
        assertTrue("exited 0" in message!! && row.result.prerequisite.description in message, message)
    }

    @Test
    fun `status labels read as plain words`() {
        val s = PrerequisiteCheck.Status.OK
        assertEquals("Installed 8.0.1", PrerequisiteGuide.statusLabel(s, "8.0.1", null))
        assertEquals("Not found", PrerequisiteGuide.statusLabel(PrerequisiteCheck.Status.MISSING, null, "17"))
        assertEquals("Too old (need ≥ 17)", PrerequisiteGuide.statusLabel(PrerequisiteCheck.Status.TOO_OLD, "11", "17"))
        assertEquals("Created during setup", PrerequisiteGuide.statusLabel(PrerequisiteCheck.Status.WILL_RUN_IN_SETUP, null, null))
    }

    @Test
    fun `no status label equals or contains an enum name`() {
        PrerequisiteCheck.Status.entries.forEach { status ->
            val label = PrerequisiteGuide.statusLabel(status, "1.0", "2.0")
            assertFalse(PrerequisiteCheck.Status.entries.any { it.name in label }, label)
        }
    }

    @Test
    fun `the table row status uses the readable label with the found version`() {
        val g = guide(ws("j", pit), probe = probe("java" to ok("", "openjdk version \"17.0.2\"")))
        val row = g.row("java", "j")

        assertTrue(PrerequisiteGuide.statusLabel(row.result).startsWith("Too old (need"))
    }

    @Test
    fun `summary says no prerequisites when there are no rows`() {
        assertEquals("No prerequisites to check", PrerequisiteGuide.summary(guide().rows))
    }

    @Test
    fun `summary says all found when every row is ok and nothing otherwise`() {
        val okRows = guide(ws()).rows.map { it.copy(result = it.result.copy(status = PrerequisiteCheck.Status.OK)) }

        assertEquals("All prerequisites found", PrerequisiteGuide.summary(okRows))
        assertNull(PrerequisiteGuide.summary(guide(ws()).rows))
    }

    @Test
    fun `details label the run message, the detail and the hint`() {
        val row = guide(ws()).row("adapterPubGet")

        assertEquals("Last run: boom", PrerequisiteGuide.details(row.copy(runMessage = "boom")))
        assertEquals("Details: x", PrerequisiteGuide.details(row.copy(result = row.result.copy(detail = "x"))))
        assertEquals("How to fix: y", PrerequisiteGuide.details(row.copy(result = row.result.copy(detail = null, hint = "y"))))
        assertEquals("", PrerequisiteGuide.details(row.copy(result = row.result.copy(detail = null, hint = ""))))
    }

    @Test
    fun `a version outside the supported range is labelled, listed in the warning and keeps the summary from saying all found`() {
        val outside = probe("dart_mutant" to ok("dart_mutant 0.6.0"), "flutter" to ok("Flutter 3.38.1"))
        val g = guide(ws(), probe = outside)
        val row = g.row("dartMutant")
        assertEquals(PrerequisiteCheck.Status.OK, row.status)
        assertEquals("Installed 0.6.0 (outside the supported range 0.5.1)", PrerequisiteGuide.statusLabel(row.result))
        assertNull(PrerequisiteGuide.summary(listOf(row)))
        assertTrue("0.6.0 is outside the supported range 0.5.1" in PrerequisiteGuide.details(row), PrerequisiteGuide.details(row))
        assertTrue(g.warning!!.contains("outside the supported range") && g.warning!!.contains("never blocks"), g.warning)
        assertNull(guide(ws(), probe = allDart).row("dartMutant").result.warning)
    }

    @Test
    fun `an unsupported version is listed as needing attention and never reads as all found`() {
        val strict = dart.copy(prerequisites = dart.prerequisites.map { p ->
            if (p is Prerequisite.Tool && p.id == "dartMutant") p.copy(supported = p.supported!!.copy(refuseOutsideMajor = true)) else p
        })
        val g = guide(ws(descriptor = strict), probe = probe("dart_mutant" to ok("dart_mutant 1.0.0"), "flutter" to ok("Flutter 3.38.1")))
        val row = g.row("dartMutant")
        assertEquals(PrerequisiteCheck.Status.UNSUPPORTED, row.status)
        assertNull(PrerequisiteGuide.summary(listOf(row)))
        assertTrue(g.warning!!.contains("dart_mutant") || g.warning!!.contains(row.result.prerequisite.description), g.warning)
        assertTrue("Unsupported" in PrerequisiteGuide.statusLabel(row.result))
    }
}
