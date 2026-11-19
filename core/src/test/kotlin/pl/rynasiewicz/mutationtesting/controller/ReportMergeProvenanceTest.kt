package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.report.MutationReport

/** A carried-over mutant says where its status was verified, in `statusReason`; the status and the counts stay as they were. */
class ReportMergeProvenanceTest {
    private fun mutant(id: String, status: String, reason: String? = null) =
        """{"id":"$id","mutatorName":"Arithmetic","replacement":"x","status":"$status",
            "location":{"start":{"line":1,"column":1},"end":{"line":1,"column":4}}
            ${reason?.let { ""","statusReason":"$it"""" }.orEmpty()}}"""

    private fun report(vararg files: Pair<String, List<String>>) =
        MutationReport.read(
            """{"schemaVersion":"2","thresholds":{"high":80,"low":60},"files":{${
                files.joinToString(",") { (key, mutants) -> "\"$key\":{\"language\":\"dart\",\"source\":\"x\",\"mutants\":[${mutants.joinToString(",")}]}" }
            }}}""",
        )

    private fun reasons(report: MutationReport, file: String) =
        report.files.getValue(file).mutants.map { it.raw["statusReason"]?.asText() }

    @Test
    fun `a carried mutant gets Reused from run prepended to its reason`() {
        val prior = report("lib/a.dart" to listOf(mutant("1", "Killed"), mutant("2", "Ignored", "generated code (ignored by rule)")))
        val merged = ReportMerge.merge(null, prior, setOf("lib/a.dart"), reusedFrom = mapOf("lib/a.dart" to "run-7"))
        assertEquals(listOf("Reused from run run-7", "Reused from run run-7; generated code (ignored by rule)"), reasons(merged.report, "lib/a.dart"))
        assertEquals(listOf("Killed", "Ignored"), merged.report.files.getValue("lib/a.dart").mutants.map { it.status.name })
    }

    @Test
    fun `a freshly tested file keeps its own reason`() {
        val fresh = report("lib/b.dart" to listOf(mutant("1", "Survived", "fresh")))
        val prior = report("lib/a.dart" to listOf(mutant("1", "Killed")))
        val merged = ReportMerge.merge(fresh, prior, setOf("lib/a.dart"), reusedFrom = mapOf("lib/a.dart" to "r1"))
        assertEquals(listOf("fresh"), reasons(merged.report, "lib/b.dart"))
    }

    @Test
    fun `carrying a mutant a second time replaces the old provenance instead of stacking it`() {
        val prior = report("lib/a.dart" to listOf(mutant("1", "Killed", "Reused from run r1"), mutant("2", "Ignored", "Reused from run r1; why (ignored by x)")))
        val merged = ReportMerge.merge(null, prior, setOf("lib/a.dart"), reusedFrom = mapOf("lib/a.dart" to "r1"))
        assertEquals(listOf("Reused from run r1", "Reused from run r1; why (ignored by x)"), reasons(merged.report, "lib/a.dart"))
    }

    @Test
    fun `without a source run the reasons are untouched`() {
        val prior = report("lib/a.dart" to listOf(mutant("1", "Killed")))
        assertEquals(listOf<String?>(null), reasons(ReportMerge.merge(null, prior, setOf("lib/a.dart")).report, "lib/a.dart"))
    }
}
