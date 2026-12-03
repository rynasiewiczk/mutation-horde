package pl.rynasiewicz.mutationtesting.report

import pl.rynasiewicz.mutationtesting.controller.MutantStatus

/** One test's tally: mutants it killed, and mutants it covered (kills included). */
data class TestRow(val id: String, val name: String, val file: String, val kills: Int, val covered: Int) {
    val coveredNotKilled: Int get() = covered - kills
}

/**
 * Per-test view of a report: what each test killed, and which tests never kill. The universe of
 * tests is the report's `testFiles`; a test absent from it is dropped. Ignored mutants are not counted.
 * [reportsKillers] is false when the report has Killed mutants but no `killedBy` anywhere.
 * [reportsCoverage] is false when live mutants exist but none carries `coveredBy`; `covered` then equals `kills`.
 * [listsAllTests] is false when the adapter says `testFiles` holds only the killers, so [neverKill] would be empty by construction.
 */
class TestMatrix private constructor(val rows: List<TestRow>, val reportsKillers: Boolean, val reportsCoverage: Boolean, val listsAllTests: Boolean = true) {
    /** Tests with no kills, including those covering nothing. */
    val neverKill: List<TestRow> get() = rows.filter { it.kills == 0 }

    companion object {
        /** [inScope] takes a mutant's report file key; the counts cover only the mutants it accepts (a target's own). */
        fun of(report: MutationReport, inScope: (String) -> Boolean = { true }): TestMatrix {
            val live = report.mutants.filter { inScope(it.file) }.map { it.mutant }.filter { it.status != MutantStatus.Ignored }
            val reportsKillers = live.none { it.status == MutantStatus.Killed } || live.any { it.raw.has("killedBy") }
            val reportsCoverage = live.isEmpty() || live.any { it.raw.has("coveredBy") }
            val kills = live.flatMap { ids(it.raw["killedBy"]) }.groupingBy { it }.eachCount()
            val covered = live.flatMap { (ids(it.raw["coveredBy"]) + ids(it.raw["killedBy"])).distinct() }.groupingBy { it }.eachCount()
            val rows = report.testFiles?.properties().orEmpty().flatMap { (file, node) ->
                node.path("tests").map { t ->
                    val id = t.path("id").asText()
                    TestRow(id, t.path("name").asText(id), file, kills[id] ?: 0, covered[id] ?: 0)
                }
            }.sortedWith(compareByDescending<TestRow> { it.kills }.thenByDescending { it.covered }.thenBy { it.file }.thenBy { it.name })
            return TestMatrix(rows, reportsKillers, reportsCoverage, !report.testFilesIncomplete)
        }

        private fun ids(node: com.fasterxml.jackson.databind.JsonNode?): List<String> = node?.map { it.asText() }.orEmpty()
    }
}
