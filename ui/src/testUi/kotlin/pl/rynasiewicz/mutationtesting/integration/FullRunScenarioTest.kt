package pl.rynasiewicz.mutationtesting.integration

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** A full run from the Mutation Explorer on the JS + TS fixture: one stored report, one history entry, the recorded counts. */
class FullRunScenarioTest {
    private val fixtures: Path = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })
    private val mapper = ObjectMapper()

    @Test
    fun `a full run stores one report and one history entry with the recorded counts`() {
        val project = FixtureCopy.of("js-ts", fixtures).also { FixtureCopy.npmCi(it) }
        IdeScenario.run("fullrun", project) {
            completeWizard()
            val explorer = Explorer(this)
            explorer.open()
            explorer.select("src")
            IdeScenario.eventually("Run enabled", describe = { explorer.state("Run") }) { explorer.state("Run").contains("enabled=Success(true)") }
            explorer.press("Run")
            IdeScenario.eventually("one stored report and its history entry", 240.seconds, describe = { "files: ${runFiles(project)}" }) {
                reports(project).size == 1 && entries(project).size == 1
            }
        }
        val report = mapper.readTree(reports(project).single().toFile())
        val entry = mapper.readTree(entries(project).single().toFile())
        val expected = mapper.readTree(fixtures.resolve("js-ts.expected.json").toFile())
        val counts = statusCounts(report)
        for ((status, count) in expected["statuses"].properties()) {
            assertEquals(count.asInt(), counts[status.toString()] ?: 0, "status $status in $counts")
        }
        val killed = counts["Killed"] ?: 0
        val timeout = counts["Timeout"] ?: 0
        val denominator = killed + timeout + (counts["Survived"] ?: 0) + (counts["NoCoverage"] ?: 0)
        val score = (killed + timeout) * 100.0 / denominator
        val stored = entry["mutationScore"].asDouble()
        assertTrue(Math.abs(stored - score) < 0.01 || Math.abs(stored * 100 - score) < 0.01, "history score $stored equals $score")
        val files = report["files"].properties().map { it.key }.toSet()
        for (path in expected["files"]) assertTrue(path.asText() in files, "${path.asText()} is in the report: $files")
        for (path in expected["absentFiles"]) assertFalse(path.asText() in files, "${path.asText()} is path-ignored and absent: $files")
        FixtureCopy.delete(project)
    }

    private fun statusCounts(report: JsonNode): Map<String, Int> =
        report["files"].properties().flatMap { f -> f.value["mutants"].map { it["status"].asText() } }.groupingBy { it }.eachCount()

    /** The controller's stored runs: `<run>.json` and its `<run>.json.entry.json` history entry. */
    private fun runFiles(project: Path): List<Path> {
        val dir = project.resolve("reports/mutation/runs")
        if (!Files.isDirectory(dir)) return emptyList()
        return Files.list(dir).use { it.toList() }
    }

    private fun reports(project: Path) = runFiles(project).filter { it.fileName.toString().endsWith(".json") && !it.fileName.toString().endsWith(".entry.json") }

    private fun entries(project: Path) = runFiles(project).filter { it.fileName.toString().endsWith(".entry.json") }
}
