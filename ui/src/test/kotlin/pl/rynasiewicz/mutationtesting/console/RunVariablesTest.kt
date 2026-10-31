package pl.rynasiewicz.mutationtesting.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Variables
import java.nio.file.Path

class RunVariablesTest {
    private val events = Path.of("events.jsonl")
    private val report = Path.of("report.json")

    @Test
    fun `an IDE run gives the adapter both its events file and its report path`() {
        val variables = MutationRunState.runVariables(mapOf("target" to "lib/a.dart"), events, report)
        assertEquals(events.toString(), variables["eventsFile"])
        assertEquals(report.toString(), variables["reportPath"])
        assertEquals("lib/a.dart", variables["target"])
        assertNotEquals(variables["eventsFile"], variables["reportPath"])
    }

    @Test
    fun `a run command passing reportPath and eventsFile expands`() {
        val variables = Variables(MutationRunState.runVariables(emptyMap(), events, report)) { null }
        assertEquals("--report=$report --events=$events", variables.expand("--report=\${reportPath} --events=\${eventsFile}"))
    }
}
