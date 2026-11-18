package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Os
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.writeText

class PrerequisiteCheckTest {
    @TempDir
    lateinit var root: Path

    private val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }
    private val pit = AdapterDescriptors.bundled().single { it.id == "pit-gradle" }

    private val calls = mutableListOf<List<String>>()

    private fun probe(vararg outputs: Pair<String, VersionProbe.Output>) = VersionProbe { argv, _, _ ->
        calls += argv
        outputs.toMap()[argv.first()] ?: VersionProbe.Output.NotStarted
    }

    private fun ok(stdout: String, stderr: String = "", exit: Int = 0) = VersionProbe.Output.Exited(exit, stdout, stderr)

    private fun check(descriptor: AdapterDescriptor, probe: VersionProbe, os: Os = Os.LINUX) =
        PrerequisiteCheck.check(descriptor, root, os, probe).associateBy { it.prerequisite.id }

    private val dartTools = arrayOf("dart_mutant" to ok("dart_mutant 1.2.3\n"), "flutter" to ok("Flutter 3.38.1 channel stable\n"))

    @Test
    fun `a tool on PATH with a matching version is ok and reports it`() {
        val r = check(dart, probe(*dartTools))

        assertEquals(PrerequisiteCheck.Status.OK, r.getValue("flutter").status)
        assertEquals("3.38.1", r.getValue("flutter").found)
    }

    @Test
    fun `a missing tool carries the exact hint command`() {
        val r = check(dart, probe("flutter" to ok("Flutter 3.38.1")))

        assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("dartMutant").status)
        assertEquals("dart pub global activate dart_mutant", r.getValue("dartMutant").hint)
    }

    @Test
    fun `a version below the minimum is flagged with the hint`() {
        val r = check(pit, probe("java" to ok("", "openjdk version \"17.0.2\" 2022-01-18\n")))

        assertEquals(PrerequisiteCheck.Status.TOO_OLD, r.getValue("java").status)
        assertEquals("17.0.2", r.getValue("java").found)
        assertTrue("JDK 21" in r.getValue("java").hint)
    }

    @Test
    fun `only a version below the minimum is flagged`() {
        for (version in listOf("21", "21.0.1", "25.0.1")) {
            val r = check(pit, probe("java" to ok("", "openjdk version \"$version\"\n")))
            assertEquals(PrerequisiteCheck.Status.OK, r.getValue("java").status, version)
        }
        val old = check(pit, probe("java" to ok("", "java version \"1.8.0_351\"\n")))
        assertEquals(PrerequisiteCheck.Status.TOO_OLD, old.getValue("java").status)
    }

    @Test
    fun `the version is read from stderr when stdout is empty`() {
        val r = check(pit, probe("java" to ok("", "openjdk version \"21.0.4\"\n")))

        assertEquals("21.0.4", r.getValue("java").found)
    }

    @Test
    fun `empty or garbled version output counts as missing`() {
        for (garbled in listOf("", "command not recognised\n", "\u0000\u0001")) {
            val r = check(dart, probe("dart_mutant" to ok(garbled), "flutter" to ok("Flutter 3.38.1")))
            assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("dartMutant").status, garbled)
        }
    }

    @Test
    fun `a version command that times out counts as missing`() {
        val r = check(dart, probe("dart_mutant" to VersionProbe.Output.TimedOut, "flutter" to ok("Flutter 3.38.1")))

        assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("dartMutant").status)
        assertTrue("timed out" in r.getValue("dartMutant").detail!!)
    }

    @Test
    fun `a non-zero exit with valid-looking stdout counts as missing`() {
        val r = check(dart, probe("dart_mutant" to ok("dart_mutant 1.2.3", exit = 1), "flutter" to ok("Flutter 3.38.1")))

        assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("dartMutant").status)
    }

    @Test
    fun `only the descriptor's version commands run, never an install`() {
        check(dart, probe(*dartTools))
        check(pit, probe())

        assertEquals(listOf(listOf("dart_mutant", "--version"), listOf("flutter", "--version"), listOf("java", "-version")), calls)
    }

    @Test
    fun `the Windows executable replaces argv0 on Windows`() {
        check(dart, probe("dart_mutant.bat" to ok("dart_mutant 1.2.3"), "flutter.bat" to ok("Flutter 3.38.1")), Os.WINDOWS)

        assertEquals(listOf("dart_mutant.bat", "flutter.bat"), calls.map { it.first() })
    }

    @Test
    fun `on Windows a tool installed as an exe is found when its bat cannot start`() {
        val r = check(dart, probe("dart_mutant" to ok("dart_mutant 1.2.3"), "flutter.bat" to ok("Flutter 3.38.1")), Os.WINDOWS)

        assertEquals(PrerequisiteCheck.Status.OK, r.getValue("dartMutant").status)
        assertEquals(listOf("dart_mutant.bat", "dart_mutant", "flutter.bat"), calls.map { it.first() })
    }

    @Test
    fun `on Windows a tool neither as bat nor as exe is missing, naming the bat`() {
        val r = check(dart, probe("flutter.bat" to ok("Flutter 3.38.1")), Os.WINDOWS)

        assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("dartMutant").status)
        assertEquals("dart_mutant.bat --version could not be started", r.getValue("dartMutant").detail)
    }

    @Test
    fun `a file prerequisite resolves variables in its path and hint`() {
        val missing = check(dart, probe(*dartTools)).getValue("adapterPubGet")
        assertEquals(PrerequisiteCheck.Status.MISSING, missing.status)
        assertEquals("cd ${root.resolve(".mutation/adapters/dart_mutant")} && dart pub get", missing.hint)

        val config = root.resolve(".mutation/adapters/dart_mutant/.dart_tool/package_config.json")
        Files.createDirectories(config.parent)
        config.writeText("{}")
        assertEquals(PrerequisiteCheck.Status.OK, check(dart, probe(*dartTools)).getValue("adapterPubGet").status)
    }

    @Test
    fun `a build-file prerequisite checks the first existing candidate`() {
        root.resolve("build.gradle.kts").writeText("plugins { java }\n")
        assertEquals(PrerequisiteCheck.Status.MISSING, check(pit, probe()).getValue("listener").status)

        root.resolve("build.gradle.kts").writeText("dependencies { pitest(\"pl.rynasiewicz.mutationtesting:pit-listener:1.0.0\") }\n")
        assertEquals(PrerequisiteCheck.Status.OK, check(pit, probe()).getValue("listener").status)
    }

    @Test
    fun `the process probe kills a hung command and reports a timeout`() {
        val hang = if (Os.current() == Os.WINDOWS) listOf("ping", "-n", "60", "127.0.0.1") else listOf("sleep", "60")
        val started = System.nanoTime()

        val out = VersionProbe.process().run(hang, Duration.ofMillis(500), null)

        assertEquals(VersionProbe.Output.TimedOut, out)
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(20))
    }

    @Test
    fun `the process probe reports an unknown executable as not started`() {
        assertEquals(VersionProbe.Output.NotStarted, VersionProbe.process().run(listOf("no-such-tool-xyz-123"), Duration.ofSeconds(5), null))
    }

    @Test
    fun `a tool's own timeout overrides the default, and flutter gets a longer one for a cold start`() {
        val timeouts = mutableMapOf<String, java.time.Duration>()
        val recording = VersionProbe { argv, timeout, _ -> timeouts[argv.first()] = timeout; dartTools.toMap().getValue(argv.first()) }

        PrerequisiteCheck.check(dart, root, Os.LINUX, recording)

        assertEquals(PrerequisiteCheck.DEFAULT_TIMEOUT, timeouts["dart_mutant"])
        assertTrue(timeouts.getValue("flutter") > PrerequisiteCheck.DEFAULT_TIMEOUT, timeouts.toString())
    }

    @Test
    fun `output printed before a leftover child keeps the pipe open is still read`() {
        // The shell prints the version and exits; its background child holds stdout open past the grace.
        val argv = if (Os.current() == Os.WINDOWS) {
            listOf("cmd", "/c", "echo Flutter 3.38.1& start /b ping -n 8 127.0.0.1 >nul")
        } else {
            listOf("sh", "-c", "echo Flutter 3.38.1; sleep 8 &")
        }

        val out = VersionProbe.process().run(argv, java.time.Duration.ofSeconds(5), null)

        val exited = out as VersionProbe.Output.Exited
        assertTrue("Flutter 3.38.1" in exited.stdout, exited.stdout)
    }

    @Test
    fun `an escaped reference in a hint stays a literal snippet, an unescaped one expands`() {
        val pom = AdapterDescriptors.bundled().single { it.id == "pit-maven" }

        val hint = check(pom, probe()).getValue("listener").hint

        assertTrue("<workspaceRoot>\${workspaceRoot}</workspaceRoot>" in hint, hint)
        assertTrue(root.toString() !in hint, hint)
        assertEquals("a ${'$'}{x} " + root, PrerequisiteCheck.expand("a ${'$'}${'$'}{x} \${workspaceRoot}", mapOf("workspaceRoot" to root.toString())))
    }

    private fun setupFile(satisfiedBy: SatisfiedBy?) = dart.copy(
        prerequisites = listOf(Prerequisite.File("made", "made by setup", "run setup", "\${workspaceRoot}/made.txt", satisfiedBy = satisfiedBy)),
    )

    private fun statusOf(descriptor: AdapterDescriptor, beforeSetup: Boolean) =
        PrerequisiteCheck.check(descriptor, root, Os.LINUX, probe(), beforeSetup = beforeSetup).single().status

    @Test
    fun `a missing prerequisite that setup creates will run in setup when probed before setup`() {
        assertEquals(PrerequisiteCheck.Status.WILL_RUN_IN_SETUP, statusOf(setupFile(SatisfiedBy.SETUP), beforeSetup = true))
    }

    @Test
    fun `a present prerequisite that setup creates is ok before setup`() {
        root.resolve("made.txt").writeText("x")

        assertEquals(PrerequisiteCheck.Status.OK, statusOf(setupFile(SatisfiedBy.SETUP), beforeSetup = true))
    }

    @Test
    fun `a missing prerequisite that setup creates is missing once setup has run`() {
        assertEquals(PrerequisiteCheck.Status.MISSING, statusOf(setupFile(SatisfiedBy.SETUP), beforeSetup = false))
    }

    @Test
    fun `a missing prerequisite without satisfiedBy stays missing before setup`() {
        assertEquals(PrerequisiteCheck.Status.MISSING, statusOf(setupFile(null), beforeSetup = true))
        val r = PrerequisiteCheck.check(dart, root, Os.LINUX, probe(*dartTools), beforeSetup = true)
        assertTrue(r.none { it.prerequisite.satisfiedBy == null && it.status == PrerequisiteCheck.Status.WILL_RUN_IN_SETUP })
    }
}
