package pl.rynasiewicz.mutationtesting.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.report.MutationReport

class TargetTestsTest {
    private fun m(id: String, killedBy: String = "[]", coveredBy: String = "[]") =
        """{"id":"$id","mutatorName":"M","replacement":"x","status":"Killed","killedBy":$killedBy,"coveredBy":$coveredBy,
            "location":{"start":{"line":1,"column":1},"end":{"line":1,"column":2}}}"""

    private val report = MutationReport.read(
        """{"schemaVersion":"2","thresholds":{"high":80,"low":60},
        "files":{
          "lib/a.dart":{"language":"dart","source":"x","mutants":[${m("1", killedBy = """["t1"]""")},${m("2", killedBy = """["t2"]""")},${m("3", killedBy = """["t2"]""", coveredBy = """["t4"]""")}]},
          "lib/sub/b.dart":{"language":"dart","source":"x","mutants":[${m("4", killedBy = """["t3"]""")}]}},
        "testFiles":{
          "test/a_test.dart":{"tests":[{"id":"t1","name":"one","location":{"start":{"line":9,"column":1}}},{"id":"t2","name":"two","location":{"start":{"line":20,"column":1}}}]},
          "test/other_test.dart":{"tests":[{"id":"t4","name":"cov"}]},
          "test/sub/b_test.dart":{"tests":[{"id":"t3","name":"b","location":{"start":{"line":5,"column":1}}}]}}}""",
    )

    @Test
    fun `one entry per test file, the line of its top killer`() {
        assertEquals(
            listOf(TargetTest("test/a_test.dart", 20, kills = 3), TargetTest("test/other_test.dart", null, kills = 0)),
            RelatedTests.forTarget(report, "lib/a.dart", null),
        )
    }

    @Test
    fun `a tie on kills picks the earliest line`() {
        val r = MutationReport.read(
            """{"schemaVersion":"2","thresholds":{"high":80,"low":60},"files":{"lib/a.dart":{"language":"dart","source":"x","mutants":[${m("1", killedBy = """["t2"]""")},${m("2", killedBy = """["t1"]""")}]}},
            "testFiles":{"test/a_test.dart":{"tests":[{"id":"t1","name":"one","location":{"start":{"line":9,"column":1}}},{"id":"t2","name":"two","location":{"start":{"line":20,"column":1}}}]}}}""",
        )
        assertEquals(listOf(TargetTest("test/a_test.dart", 9, kills = 2)), RelatedTests.forTarget(r, "lib/a.dart", null))
    }

    @Test
    fun `a folder aggregates every file below it, ordered by kills`() {
        assertEquals(listOf("test/a_test.dart", "test/sub/b_test.dart", "test/other_test.dart"), RelatedTests.forTarget(report, "lib", null).map { it.file })
        assertEquals(listOf("test/sub/b_test.dart"), RelatedTests.forTarget(report, "lib/sub", null).map { it.file })
    }

    @Test
    fun `report keys are mapped to workspace paths`() {
        assertEquals("pkg/test/sub/b_test.dart", RelatedTests.forTarget(report, "pkg/lib/sub", "pkg").single().file)
    }

    @Test
    fun `no testFiles or no mutants give nothing`() {
        val bare = MutationReport.read("""{"schemaVersion":"2","thresholds":{"high":80,"low":60},"files":{"lib/a.dart":{"language":"dart","source":"x","mutants":[${m("1", killedBy = """["t1"]""")}]}}}""")
        assertEquals(emptyList<TargetTest>(), RelatedTests.forTarget(bare, "lib/a.dart", null))
        assertEquals(emptyList<TargetTest>(), RelatedTests.forTarget(report, "lib/none.dart", null))
    }
}
