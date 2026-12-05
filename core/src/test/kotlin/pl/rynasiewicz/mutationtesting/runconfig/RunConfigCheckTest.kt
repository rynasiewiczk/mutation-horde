package pl.rynasiewicz.mutationtesting.runconfig

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.CaptureOutcome
import pl.rynasiewicz.mutationtesting.discovery.DiscoveredTarget
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import java.nio.file.Files
import java.nio.file.Path

class RunConfigCheckTest {
    @TempDir
    lateinit var root: Path

    private fun write(capabilities: String = "", extra: String = "", protocol: Int = 1, run: String = "\"x\"", defaults: String = "{}") = Files.writeString(
        root.resolve(ConfigFiles.COMMITTED),
        """{"configVersion":1,"protocolVersion":$protocol,"workspaces":[{"name":"app","root":".","defaults":$defaults,
           "adapter":{"run":[$run],"capabilities":[$capabilities]$extra}}]}""",
    )

    private fun check(settings: RunSettings, trusted: Boolean = true, busy: Boolean = false): List<String> =
        RunConfigCheck(isTrusted = { trusted }, isRunning = { busy }).check(settings, root)

    @Test
    fun `a valid configuration has no problems`() {
        write()
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app")))
    }

    @Test
    fun `a declared sample whose run never passes the sample variable is a problem`() {
        write(capabilities = "\"sample\"")
        assertTrue(check(RunSettings(workspace = "app")).any { it.contains("does not pass \${sample}") })
        write(capabilities = "\"sample\"", run = "\"x\",\"\${sample}\"")
        assertFalse(check(RunSettings(workspace = "app")).any { it.contains("does not pass") })
    }

    @Test
    fun `a vanished workspace is an error naming it`() {
        write()
        assertTrue(check(RunSettings(workspace = "gone")).single().contains("gone"))
    }

    @Test
    fun `the workspace picker lists the names from the merged config`() {
        write()
        assertEquals(listOf("app"), RunConfigCheck.workspaceNames(ConfigLoader.load(root, emptyList())))
    }

    @Test
    fun `a per-mutant timeout without mutantTimeout is an error`() {
        write()
        assertTrue(check(RunSettings(workspace = "app", timeout = 5)).single().contains("mutantTimeout"))
        write("\"mutantTimeout\"")
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app", timeout = 5)))
    }

    @Test
    fun `sample, nested and tests each need their capability`() {
        write()
        assertTrue(check(RunSettings(workspace = "app", sample = 3)).single().contains("sample"))
        assertTrue(check(RunSettings(workspace = "app", nested = true)).single().contains("nested"))
        assertTrue(check(RunSettings(workspace = "app", tests = "t")).single().contains("testSelection"))
        write("\"sample\",\"nested\",\"testSelection\"", run = "\"x\",\"\${sample}\"")
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app", sample = 3, nested = true, tests = "t")))
    }

    @Test
    fun `a declared sample whose run command never passes it is a config error`() {
        write("\"sample\"")
        assertTrue(check(RunSettings(workspace = "app")).single().contains("\${sample}"))
        // Every run command must pass it, OS overrides included.
        write("\"sample\"", run = "\"x\",\"\${sample}\"", extra = ",\"windows\":{\"run\":[\"x\"]}")
        assertTrue(check(RunSettings(workspace = "app")).single().contains("\${sample}"))
        write("\"sample\"", run = "\"x\",\"\${sample}\"")
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app")))
    }

    @Test
    fun `a file target needs fileTarget`() {
        write()
        Files.writeString(root.resolve("a.kt"), "")
        assertTrue(check(RunSettings(workspace = "app", target = "a.kt")).single().contains("fileTarget"))
        write("\"fileTarget\"")
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app", target = "a.kt")))
    }

    @Test
    fun `each file of a comma-separated rerun target needs fileTarget`() {
        write()
        Files.writeString(root.resolve("a.kt"), "")
        Files.writeString(root.resolve("b.kt"), "")
        assertEquals(2, check(RunSettings(workspace = "app", target = "a.kt,b.kt")).count { it.contains("fileTarget") })
        write("\"fileTarget\"")
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app", target = "a.kt,b.kt")))
    }

    @Test
    fun `mutants in argv without mutantTarget is a config error`() {
        write(run = "\"x\",\"\${mutants}\"")
        assertTrue(check(RunSettings(workspace = "app")).single().contains("mutantTarget"))
        write("\"mutantTarget\"", run = "\"x\",\"\${mutants}\"")
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app")))
    }

    @Test
    fun `gates show each control only with its capability`() {
        val none = Gates.of(Workspace(adapter = Adapter(capabilities = emptyList())))
        assertEquals(Gates(timeout = false, sample = false, nested = false, tests = false, jobs = false, inPlaceNotice = false), none)
        val all = Gates.of(
            Workspace(
                adapter = Adapter(
                    capabilities = listOf(Capability.MUTANT_TIMEOUT, Capability.SAMPLE, Capability.NESTED, Capability.TEST_SELECTION, Capability.PARALLEL_JOBS),
                    mutatesInPlace = true,
                ),
            ),
        )
        assertEquals(Gates(timeout = true, sample = true, nested = true, tests = true, jobs = true, inPlaceNotice = true), all)
    }

    @Test
    fun `a run configuration jobs value needs parallelJobs`() {
        write()
        assertEquals(listOf(JOBS_WARNING), check(RunSettings(workspace = "app", jobs = 2)))
        write("\"parallelJobs\"")
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app", jobs = 2)))
    }

    @Test
    fun `a configured default jobs value needs parallelJobs`() {
        write(defaults = "{\"jobs\":2}")
        assertEquals(listOf(JOBS_WARNING), check(RunSettings(workspace = "app")))
        write("\"parallelJobs\"", defaults = "{\"jobs\":2}")
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app")))
    }

    @Test
    fun `configured default timeout and sample need their capabilities`() {
        write(defaults = "{\"timeout\":5,\"sample\":2}")
        val problems = check(RunSettings(workspace = "app"))
        assertTrue(problems.any { it.contains("mutantTimeout") }, problems.toString())
        assertTrue(problems.any { it.contains("sample") }, problems.toString())
        write("\"mutantTimeout\",\"sample\"", run = "\"x\",\"\${sample}\"", defaults = "{\"timeout\":5,\"sample\":2}")
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app")))
    }

    @Test
    fun `an env value using jobs needs parallelJobs`() {
        write(extra = ",\"env\":{\"J\":\"\${jobs}\"}")
        assertTrue(check(RunSettings(workspace = "app")).any { it.contains("env") && it.contains("parallelJobs") })
        write("\"parallelJobs\"", extra = ",\"env\":{\"J\":\"\${jobs}\"}")
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app")))
    }

    @Test
    fun `no jobs value gives no jobs warning`() {
        write()
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app")))
    }

    private companion object {
        const val JOBS_WARNING = "jobs is set, but the adapter does not declare parallel jobs"
    }

    @Test
    fun `an in-place adapter blocks a second run on the same workspace`() {
        write(extra = ",\"mutatesInPlace\":true")
        assertTrue(check(RunSettings(workspace = "app"), busy = true).single().contains("already"))
        write()
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app"), busy = true))
    }

    @Test
    fun `an invalid merged config is reported with its errors`() {
        Files.writeString(root.resolve(ConfigFiles.COMMITTED), """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app"}]}""")
        assertTrue(check(RunSettings(workspace = "app")).any { it.contains("root") || it.contains("adapter") })
    }

    @Test
    fun `a protocolVersion mismatch names both versions`() {
        write(protocol = 3)
        val problem = check(RunSettings(workspace = "app")).single()
        assertTrue(problem.contains("3") && problem.contains("supports 1 to 2"), problem)
    }

    @Test
    fun `an untrusted project is reported and launches nothing`() {
        write("\"fileTarget\"", extra = ",\"listTargets\":[\"list\"]")
        var launches = 0
        val problems = check(RunSettings(workspace = "app"), trusted = false)
        val choices = TargetChoices.of(
            ConfigLoader.load(root, emptyList()).config!!.workspaces!!.single(),
            isTrusted = { false },
            listTargets = { launches++; CaptureOutcome.Printed("[]") },
            discover = { Discovery(emptyList(), emptyList()) },
        )
        assertEquals(ExecutionPolicy.refusal(ExecutionPolicy.Reason.RUN), problems.single())
        assertEquals(0, launches)
        assertEquals(ExecutionPolicy.refusal(ExecutionPolicy.Reason.DISCOVERY), choices.error)
    }

    @Test
    fun `target choices come from listTargets when declared, else from discovery`() {
        val listed = Workspace(adapter = Adapter(listTargets = listOf("list")))
        val plain = Workspace(adapter = Adapter())
        val discovered = Discovery(listOf(DiscoveredTarget("lib/b", emptyList())), emptyList())
        assertEquals(
            listOf("lib/a"),
            TargetChoices.of(listed, { true }, { CaptureOutcome.Printed("""[{"target":"lib/a","tests":[]}]""") }, { discovered }).targets,
        )
        assertEquals(listOf("lib/b"), TargetChoices.of(plain, { true }, { error("not called") }, { discovered }).targets)
    }

    @Test
    fun `a listTargets failure or timeout shows the error and still accepts a typed target`() {
        write(extra = ",\"listTargets\":[\"list\"]")
        val workspace = Workspace(adapter = Adapter(listTargets = listOf("list")))
        for (outcome in listOf(CaptureOutcome.Failed(3), CaptureOutcome.TimedOut(), CaptureOutcome.Printed("""{"path":"lib"}"""))) {
            val choices = TargetChoices.of(workspace, { true }, { outcome }, { error("not called") })
            assertEquals(emptyList<String>(), choices.targets)
            assertFalse(choices.error.isNullOrEmpty())
        }
        assertEquals(emptyList<String>(), check(RunSettings(workspace = "app", target = "typed/by/hand")))
    }
}
