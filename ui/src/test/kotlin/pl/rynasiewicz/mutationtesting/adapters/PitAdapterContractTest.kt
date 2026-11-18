package pl.rynasiewicz.mutationtesting.adapters

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.protocol.ContractSuite
import java.nio.file.Files
import java.nio.file.Path

/** The preset tests run real PIT; they are slow, so they run as `./gradlew adapterContractTest`, not in `test`. */
class PitAdapterContractTest {
    @TempDir
    lateinit var scratch: Path

    private val pit: Path = Path.of("../adapters/pit").toAbsolutePath().normalize()

    private fun report(): JsonNode = ConfigJson.read(Files.readString(scratch.resolve("report.json")))

    private fun mutants(report: JsonNode) = report["files"].properties().flatMap { it.value["mutants"].toList() }

    @Test
    @Tag("adapter")
    fun `the Gradle preset passes the contract suite on the plugin's own Kotlin code`() {
        // One small file keeps the two runs the suite makes to check stableIds short.
        val driver = ConfigDriver(Path.of("").toAbsolutePath(), "src/main/kotlin/pl/rynasiewicz/mutationtesting/config/NamingPattern.kt", scratch)
        val result = ContractSuite().check(driver)
        assertTrue(result.passed) { "${result.findings}\n${driver.output.joinToString("\n")}" }
        val mutants = mutants(report())
        assertTrue(mutants.isNotEmpty())
        assertTrue(mutants.none { "kotlin/jvm/internal/Intrinsics" in it["description"].asText() })
        assertTrue(driver.output.any { "PIT mutation score: " in it }, driver.output.toString())
    }

    @Test
    @Tag("adapter")
    fun `the Maven preset passes the contract suite on its Java sample`() {
        val driver = ConfigDriver(pit.resolve("presets/maven"), "", scratch)
        val result = ContractSuite().check(driver)
        assertTrue(result.passed, result.findings.toString())
        val statuses = mutants(report()).map { it["status"].asText() }.toSet()
        assertEquals(setOf("Killed", "Survived", "NoCoverage", "Timeout"), statuses)
        assertTrue(driver.output.any { "PIT mutation score: " in it }, driver.output.toString())
    }

    @Test
    fun `the self-run config covers the core sources as well as the ui sources`() {
        val workspaces = ConfigJson.read(Files.readString(Path.of(".mutation-controller.json")))["workspaces"].toList()
        val roots = workspaces.associate { it["name"].asText() to it["root"].asText() }
        assertEquals("../core", roots["core"])
        assertEquals(".", roots["plugin"])
        assertTrue(Files.isDirectory(Path.of(roots.getValue("core"), "src/main/kotlin")))
    }
}
