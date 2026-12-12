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
        val project = FixtureCopy.of("js-ts", fixtures)
        IdeScenario.run("fullrun", project) {
            completeWizard()
            val explorer = Explorer(this)
            explorer.open()
            explorer.select("src")
            IdeScenario.eventually("Run enabled", describe = { explorer.state("Run") }) { explorer.isEnabled("Run") }
            explorer.press("Run")
            IdeScenario.eventually("one stored report and its parsable history entry", 240.seconds, describe = { "files: ${runFiles(project)}" }) {
                reports(project).size == 1 && entries(project).size == 1 && runCatching { mapper.readTree(entries(project).single().toFile()) }.isSuccess
            }
        }
        val report = mapper.readTree(reports(project).single().toFile())
        val entry = mapper.readTree(entries(project).single().toFile())
        val expected = mapper.readTree(fixtures.resolve("js-ts.expected.json").toFile())

        // Per file and in total, every status (absent ones count as zero), and the exact file set.
        val perFile = report["files"].properties().associate { (path, f) -> path to f["mutants"].map { it["status"].asText() }.groupingBy { it }.eachCount() }
        assertEquals(expected["files"].properties().map { it.key }.toSet(), perFile.keys, "the exact file set")
        for ((path, counts) in expected["files"].properties()) {
            assertEquals(counts.properties().associate { it.key to it.value.asInt() }, perFile.getValue(path), "statuses of $path")
        }
        val totals = perFile.values.flatMap { it.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() }
        for ((status, count) in expected["statuses"].properties()) assertEquals(count.asInt(), totals[status] ?: 0, "status $status in $totals")
        for (path in expected["absentFiles"]) assertFalse(path.asText() in perFile.keys, "${path.asText()} is path-ignored and absent")

        // Killed and Timeout are one detected bucket; the infinite-loop mutants are Timeout (hit limit, not wall clock).
        assertEquals(expected["killedPlusTimeout"].asInt(), (totals["Killed"] ?: 0) + (totals["Timeout"] ?: 0))
        for (t in expected["timeouts"]) assertEquals("Timeout", mutantStatus(report, t), "timeout mutant $t")
        for (i in expected["ignored"]) {
            val m = mutant(report, i)
            assertEquals("Ignored", m["status"].asText(), "ignored mutant $i")
            assertTrue(m["statusReason"].asText().contains(i["reasonContains"].asText()), "reason of $i: ${m["statusReason"]}")
            i["testedAs"]?.let { assertTrue(m["statusReason"].asText().contains("tested: ${it.asText()}"), "relabelled from a tested status: ${m["statusReason"]}") }
        }

        // The history entry: a full run, its score in percent, and the controller's warnings.
        val killed = (totals["Killed"] ?: 0) + (totals["Timeout"] ?: 0)
        val score = killed * 100.0 / (killed + (totals["Survived"] ?: 0) + (totals["NoCoverage"] ?: 0))
        assertEquals(score, entry["mutationScore"].asDouble(), 0.01, "history score in percent")
        assertFalse(entry["sampled"].asBoolean(), "a full run, not a sample")
        val warnings = entry["warnings"].toString()
        for (w in listOf("mutation-ignore.json#1 cannot be applied before testing", "src/ignored.js")) assertTrue(w in warnings, "warning '$w' in $warnings")
        FixtureCopy.delete(project)
    }

    private fun mutant(report: JsonNode, key: JsonNode): JsonNode =
        report["files"][key["file"].asText()]["mutants"].single { m ->
            m["mutatorName"].asText() == key["mutator"].asText() && m["location"]["start"]["line"].asInt() == key["line"].asInt() &&
                (m["replacement"]?.asText() ?: "") == key["replacement"].asText()
        }

    private fun mutantStatus(report: JsonNode, key: JsonNode) = mutant(report, key)["status"].asText()

    /** The controller's stored runs: `<run>.json` and its `<run>.json.entry.json` history entry. */
    private fun runFiles(project: Path): List<Path> {
        val dir = project.resolve("reports/mutation/runs")
        if (!Files.isDirectory(dir)) return emptyList()
        return Files.list(dir).use { it.toList() }
    }

    private fun reports(project: Path) = runFiles(project).filter { it.fileName.toString().endsWith(".json") && !it.fileName.toString().endsWith(".entry.json") }

    private fun entries(project: Path) = runFiles(project).filter { it.fileName.toString().endsWith(".entry.json") }
}
