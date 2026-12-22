package pl.rynasiewicz.mutationtesting.adapters

import pl.rynasiewicz.mutationtesting.contract.ContractGate
import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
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
 * Runs real StrykerJS through the adapter on a copy of the adapter's fixture project; slow, so it runs as
 * `./gradlew adapterContractTest`. Skipped when `node` is not on the PATH or the fixture has no
 * `@stryker-mutator/core` installed.
 */
@Tag("adapter")
class StrykerJsAdapterContractTest {
    @TempDir
    lateinit var scratch: Path

    private val adapterDir: Path = Path.of("../adapters/strykerjs").toAbsolutePath().normalize()
    private val fixture: Path = adapterDir.resolve("test/fixture")
    private lateinit var workspace: Path
    private val target = "src/math.js"

    @BeforeEach
    fun setUp() {
        ContractGate.assumeSelected("strykerjs")
        assumeTrue(nodeAvailable(), "node is not installed")
        assumeTrue(Files.isDirectory(fixture.resolve("node_modules/@stryker-mutator/core")), "fixture has no @stryker-mutator/core: run npm ci in $fixture")
        workspace = scratch.resolve("ws dir")
        copyTree(fixture, workspace, setOf("reports", ".stryker-tmp"))
        copyTree(adapterDir.resolve("src"), scratch.resolve("adapter/src"), emptySet())
        copyTree(adapterDir.resolve("package.json").parent, scratch.resolve("adapter"), setOf("node_modules", "test", "src"))
        writeConfig()
    }

    @Test
    fun `the adapter passes the contract suite on the fixture project`() {
        Files.createDirectories(scratch.resolve("run"))
        val driver = ConfigDriver(workspace, target, scratch.resolve("run"), mapOf("jobs" to "2"))
        assertFalse(driver.mutatesInPlace)
        assertEquals(setOf(Capability.FILE_TARGET, Capability.LIVE_EVENTS), driver.capabilities)

        val result = ContractSuite().check(driver)
        assertTrue(result.passed) { "${result.findings}\n${driver.output.joinToString("\n")}" }

        val report = ConfigJson.read(Files.readString(scratch.resolve("run/report.json")))
        assertEquals(listOf(target), report["files"].properties().map { it.key }, report.toString())
        val statuses = mutants(report).map { it["status"].asText() }.toSet()
        assertTrue("Killed" in statuses, statuses.toString())
        val events = Files.readAllLines(scratch.resolve("run/events.ndjson")).map(ConfigJson::read)
        assertTrue(events.any { it["type"]?.asText() == "mutantTested" }, events.toString())
    }

    private fun mutants(report: JsonNode) = report["files"].properties().flatMap { it.value["mutants"].toList() }

    private fun writeConfig() {
        fun argv(vararg tail: String) = (listOf("node", "\${workspaceRoot}/../adapter/src/cli.mjs") + tail).joinToString(", ") { ConfigJson.mapper.writeValueAsString(it) }
        Files.writeString(
            workspace.resolve(ConfigFiles.COMMITTED),
            """
            {
              "configVersion": 1,
              "protocolVersion": 1,
              "workspaces": [{
                "name": "fixture",
                "root": ".",
                "sources": { "include": ["src/**/*.js", "src/**/*.ts"] },
                "tests": { "include": ["test/**/*.test.*"] },
                "adapter": {
                  "describe": [${argv("describe", "--workspace", "\${workspaceRoot}")}],
                  "run": [${argv("run", "--workspace", "\${workspaceRoot}", "--target", "\${target}", "--jobs", "\${jobs}", "--events-file", "\${eventsFile}", "--report-path", "\${reportPath}")}],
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

    private fun copyTree(from: Path, to: Path, skipped: Set<String>) {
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

    private fun nodeAvailable(): Boolean = try {
        val p = ProcessBuilder("node", "--version").redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readText()
        p.waitFor(1, TimeUnit.MINUTES) && p.exitValue() == 0
    } catch (_: java.io.IOException) {
        false
    }
}
