package pl.rynasiewicz.mutationtesting.adapters

import pl.rynasiewicz.mutationtesting.contract.ContractGate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.wizard.BundledAdapters
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * The PIT Gradle route with nothing installed on the machine: a fixture build with no listener line,
 * the bundled init script and jar from the plugin's own bundle, and an empty GRADLE_USER_HOME.
 * Needs network access (Gradle distribution, plugins, PIT); runs as `./gradlew adapterContractTest`.
 */
@Tag("adapter")
class PitGradleInitScriptTest {
    // Under build/, emptied before each test and left behind after it: on Windows Gradle's caches stay locked for a moment
    // after the build exits, so a @TempDir cleanup fails the test.
    private val scratch: Path = Path.of("build/pit-gradle-init-scratch").toAbsolutePath()

    @BeforeEach
    fun emptyScratch() {
        ContractGate.assumeSelected("pit")
        scratch.toFile().deleteRecursively()
        Files.createDirectories(scratch)
    }

    private val fixture = Path.of("../core/src/test/resources/wizard-fixtures/pit-gradle/configured/project").toAbsolutePath().normalize()
    private val wrapper = Path.of("../adapters/pit/presets/gradle").toAbsolutePath().normalize()

    private fun copy(from: Path, to: Path) {
        Files.walk(from).use { paths ->
            paths.forEach { source ->
                val target = to.resolve(from.relativize(source).toString())
                if (Files.isDirectory(source)) Files.createDirectories(target) else Files.copy(source, target)
            }
        }
    }

    private fun project(): Path {
        val project = scratch.resolve("project with spaces")
        copy(fixture, project)
        for (name in listOf("gradlew", "gradlew.bat")) Files.copy(wrapper.resolve(name), project.resolve(name))
        copy(wrapper.resolve("gradle/wrapper"), project.resolve("gradle/wrapper"))
        project.resolve("gradlew").toFile().setExecutable(true)
        // What extraction puts under .mutation/adapters/pit, taken from the bundle the plugin ships.
        val bundle = BundledAdapters.contents("pit")
        for ((name, bytes) in bundle.filterKeys { it == "listener.init.gradle" || it.startsWith("lib/pit-listener-") }) {
            val target = project.resolve(".mutation/adapters/pit/$name")
            Files.createDirectories(target.parent)
            Files.write(target, bytes)
        }
        return project
    }

    private fun gradle(project: Path, vararg args: String): Pair<Int, String> {
        val script = if (System.getProperty("os.name").startsWith("Windows")) "gradlew.bat" else "gradlew"
        val argv = listOf(project.resolve(script).toString(), "-I", project.resolve(".mutation/adapters/pit/listener.init.gradle").toString(), "-q",
            // No daemon of either kind: one left running holds files in the temp folder open on Windows.
            "--no-daemon", "-Pkotlin.compiler.execution.strategy=in-process") + args
        val process = ProcessBuilder(argv).directory(project.toFile()).redirectErrorStream(true)
            .also { it.environment()["GRADLE_USER_HOME"] = scratch.resolve("gradle-home").toString() }
            .start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(15, TimeUnit.MINUTES)) { "gradle timed out" }
        return process.exitValue() to output
    }

    private fun pitest(project: Path, vararg extra: String): Pair<Int, String> = gradle(
        project, *extra, "pitest",
        "-PeventsFile=${scratch.resolve("events.jsonl")}", "-PreportPath=${scratch.resolve("report.json")}",
        "-PworkspaceRoot=$project", "-Ptarget=", "-Ptests=",
    )

    @Test
    fun `a run with no listener line in the build writes the events and the report`() {
        val project = project()
        assertTrue("pit-listener" !in Files.readString(project.resolve("build.gradle.kts")))
        val (code, output) = pitest(project)
        assertEquals(0, code, output)
        val events = Files.readString(scratch.resolve("events.jsonl"))
        assertTrue("planReady" in events && "mutantTested" in events && "runFinished" in events, events)
        assertTrue(Files.isRegularFile(scratch.resolve("report.json")))
    }

    @Test
    fun `describe comes from the init script and reports the bundled listener version`() {
        val (code, output) = gradle(project(), "describe")
        assertEquals(0, code, output)
        assertTrue("\"adapter\"" in output && Regex("pit-listener-([0-9.]+)\\.jar").find(
            BundledAdapters.contents("pit").keys.single { it.startsWith("lib/pit-listener-") },
        )!!.groupValues[1].let { "\"version\":\"$it" in output.replace(" ", "") }, output)
    }

    @Test
    fun `the init script under the configuration cache is recorded`() {
        val project = project()
        val (code, output) = pitest(project, "--configuration-cache")
        // Recorded in adapters/pit/README.md: this test only states what is true today.
        assertEquals(0, code, output)
    }

    @Test
    fun `a lib folder with no jar fails with the re-extract message, not a collection error`() {
        val project = project()
        Files.list(project.resolve(".mutation/adapters/pit/lib")).use { it.forEach(Files::delete) }
        val (code, output) = gradle(project, "describe")
        assertTrue(code != 0)
        assertTrue("re-extract the adapter" in output && "NoSuchElement" !in output, output)
    }

    @Test
    fun `a build still declaring its own pit-listener dependency has it replaced by the bundled jar`() {
        val project = project()
        project.resolve("build.gradle.kts").let {
            Files.writeString(it, Files.readString(it) + System.lineSeparator() +
                "dependencies { pitest(\"pl.rynasiewicz.mutationtesting:pit-listener:0.0.1\") }")
        }
        // The old coordinates exist nowhere: the run only works when the script drops that line before resolution.
        val (code, output) = gradle(project, "describe")
        // -q hides the script's warning, so the exit code is the evidence.
        assertEquals(0, code, output)
    }
}
