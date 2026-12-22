package pl.rynasiewicz.mutationtesting.adapters

import pl.rynasiewicz.mutationtesting.contract.ContractGate
import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.protocol.ContractSuite
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

/**
 * Runs real Stryker.NET through the adapter on a copy of its test fixture solution (`adapters/stryker_net/tests/fixture`); slow, so it runs as
 * `./gradlew adapterContractTest`. Skipped when `dotnet` is not on the PATH.
 */
@Tag("adapter")
class StrykerNetAdapterContractTest {
    @TempDir
    lateinit var scratch: Path

    private val testsDir: Path = Path.of("../adapters/stryker_net/tests").toAbsolutePath().normalize()
    private val adapterProject: Path = Path.of("../adapters/stryker_net/src/StrykerNetAdapter/StrykerNetAdapter.csproj").toAbsolutePath().normalize()
    private lateinit var workspace: Path
    private val target = "src/Core/Calculator.cs"

    @BeforeEach
    fun setUp() {
        ContractGate.assumeSelected("stryker-net")
        ContractGate.requireTool(dotnetAvailable()) { "dotnet is not installed" }
        workspace = scratch.resolve("ws dir")
        copyTree(testsDir.resolve("fixture"), workspace)
        copyTree(adapterProject.parent, scratch.resolve("adapter-src"))
        // The adapter reads the Stryker.NET version from the local tool manifest at or above the Workspace.
        Files.copy(testsDir.resolve("dotnet-tools.json"), workspace.resolve("dotnet-tools.json"))
        // -PstrykerNetVersion: the release matrix tests 5.0.0 and the newest 5.x (spec 13) with the same fixture.
        System.getProperty("mutation.strykerNetVersion")?.takeIf { it.isNotBlank() }?.let { version ->
            val manifest = workspace.resolve("dotnet-tools.json")
            val pinned = Regex("""("dotnet-stryker":\s*\{\s*"version":\s*")[^"]+(")""")
            val text = Files.readString(manifest)
            check(pinned.containsMatchIn(text)) { "no dotnet-stryker version in $manifest" }
            Files.writeString(manifest, pinned.replace(text) { "${it.groupValues[1]}$version${it.groupValues[2]}" })
        }
        check(exec(listOf("dotnet", "tool", "restore"), workspace) == 0) { "dotnet tool restore failed" }
        // The adapter runs Stryker.NET behind a closed proxy (README, "Fail closed"), so a NuGet restore inside its
        // build fails on a cold cache. Restore here, as a user's IDE build would have, so the run never needs the network.
        check(exec(listOf("dotnet", "restore", "Fixture.sln"), workspace) == 0) { "dotnet restore of the fixture failed" }
        writeConfig()
    }

    @Test
    fun `the adapter passes the contract suite on the fixture solution`() {
        val driver = ConfigDriver(
            workspace,
            target,
            scratch.resolve("run"),
            mapOf("jobs" to "2"),
        )
        Files.createDirectories(scratch.resolve("run"))
        assertFalse(driver.mutatesInPlace)
        // Core is also referenced by an MTP test project, so test selection is not claimed.
        assertEquals(setOf(Capability.FILE_TARGET, Capability.LIVE_EVENTS), driver.capabilities)

        val result = ContractSuite().check(driver)
        assertTrue(result.passed) { "${result.findings}\n${driver.output.joinToString("\n")}" }

        val report = ConfigJson.read(Files.readString(scratch.resolve("run/report.json")))
        assertEquals(listOf(target), report["files"].properties().map { it.key }, report.toString())
        val statuses = mutants(report).map { it["status"].asText() }.toSet()
        assertTrue("Killed" in statuses && "Survived" in statuses, statuses.toString())
        // Live events come from Stryker.NET's real-time reporter, which never says when a mutant starts.
        val events = Files.readAllLines(scratch.resolve("run/events.ndjson")).map(ConfigJson::read)
        assertTrue(events.none { it["event"]?.asText() == "mutantStarted" }, events.toString())
        assertTrue(Files.notExists(workspace.resolve("StrykerOutput")), "a StrykerOutput/ appeared in the Workspace")
    }

    private fun mutants(report: JsonNode) = report["files"].properties().flatMap { it.value["mutants"].toList() }

    private fun writeConfig() {
        // The config loader rejects absolute paths, so the adapter's sources and build sit beside the Workspace.
        fun argv(vararg tail: String) = (listOf("dotnet", "\${workspaceRoot}/../adapter/stryker-net-adapter.dll") + tail).joinToString(", ") { ConfigJson.mapper.writeValueAsString(it) }
        val prepare = listOf("dotnet", "build", "\${workspaceRoot}/../adapter-src/StrykerNetAdapter.csproj", "-c", "Release", "-o", "\${workspaceRoot}/../adapter", "-nodeReuse:false")
            .joinToString(", ") { ConfigJson.mapper.writeValueAsString(it) }
        Files.writeString(
            workspace.resolve(ConfigFiles.COMMITTED),
            """
            {
              "configVersion": 1,
              "protocolVersion": 1,
              "workspaces": [{
                "name": "fixture",
                "root": ".",
                "sources": { "include": ["src/**/*.cs"] },
                "tests": { "include": ["tests/**/*Tests.cs"] },
                "adapter": {
                  "prepare": [$prepare],
                  "describe": [${argv("describe", "--workspace", "\${workspaceRoot}")}],
                  "run": [${argv("run", "--workspace", "\${workspaceRoot}", "--target", "\${target}", "--jobs", "\${jobs}", "--events", "\${eventsFile}", "--report", "\${reportPath}", "--live", "on")}],
                  "cleanup": [${argv("cleanup", "--workspace", "\${workspaceRoot}")}],
                  "events": "file",
                  "mutatesInPlace": false,
                  "capabilities": ["fileTarget", "liveEvents"]
                },
                "storage": { "reports": "mutation-reports" }
              }]
            }
            """.trimIndent(),
        )
    }

    /** A source tree without its build output or a stale StrykerOutput/. */
    private fun copyTree(from: Path, to: Path) {
        val skipped = setOf("bin", "obj", "StrykerOutput")
        Files.walk(from).use { stream ->
            stream.filter { it.isRegularFile() }
                .filter { file -> file.relativeTo(from).none { it.toString() in skipped } }
                .forEach { file ->
                    val dest = to.resolve(file.relativeTo(from).toString())
                    Files.createDirectories(dest.parent)
                    Files.copy(file, dest)
                }
        }
    }

    private fun exec(argv: List<String>, dir: Path): Int {
        val process = ProcessBuilder(argv).directory(dir.toFile()).redirectErrorStream(true).start()
        process.inputStream.bufferedReader().readText()
        check(process.waitFor(10, TimeUnit.MINUTES)) { "$argv did not finish" }
        return process.exitValue()
    }

    private fun dotnetAvailable(): Boolean = try {
        exec(listOf("dotnet", "--version"), scratch) == 0
    } catch (_: java.io.IOException) {
        false
    }
}
