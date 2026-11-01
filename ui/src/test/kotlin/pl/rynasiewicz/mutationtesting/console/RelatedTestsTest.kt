package pl.rynasiewicz.mutationtesting.console

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.Reconciler

class RelatedTestsTest {
    private val testFiles = """{
        "test/a_test.dart":{"tests":[{"id":"t1","name":"adds","location":{"start":{"line":7,"column":3}}},{"id":"t2","name":"no location"}]},
        "test/b_test.dart":{"tests":[{"id":"t3","name":"other"}]}}"""

    private fun run(vararg mutants: ObjectNode, withTestFiles: Boolean = true) =
        Reconciler.reconcile(
            emptyList(),
            MutationReport.read(
                ProtocolFixtures.report("2", *mutants).also { if (withTestFiles) it.set<ObjectNode>("testFiles", ConfigJson.read(testFiles)) },
            ),
            sampled = false,
        )

    private fun mutant(killedBy: String? = null, coveredBy: String? = null) = ProtocolFixtures.mutant("1", 1, "Killed").also { m ->
        killedBy?.let { m.set<ObjectNode>("killedBy", ConfigJson.read(it)) }
        coveredBy?.let { m.set<ObjectNode>("coveredBy", ConfigJson.read(it)) }
    }

    @Test
    fun `a killing test resolves to its file and line`() {
        val tests = RelatedTests.of(run(mutant(killedBy = """["t1"]""")), "1") { true }
        assertEquals(listOf(RelatedTest("test/a_test.dart", "adds", 7, killed = true)), tests)
    }

    @Test
    fun `a test without a location opens the file without a line`() {
        val tests = RelatedTests.of(run(mutant(coveredBy = """["t2"]""")), "1") { true }
        assertEquals(listOf(RelatedTest("test/a_test.dart", "no location", null, killed = false)), tests)
    }

    @Test
    fun `killers come first and a test in both lists appears once`() {
        val tests = RelatedTests.of(run(mutant(killedBy = """["t3"]""", coveredBy = """["t1","t3"]""")), "1") { true }
        assertEquals(listOf("other", "adds"), tests.map { it.name })
        assertEquals(listOf(true, false), tests.map { it.killed })
    }

    @Test
    fun `no related test gives an empty list`() {
        assertEquals(emptyList<RelatedTest>(), RelatedTests.of(run(mutant()), "1") { true })
        assertEquals(emptyList<RelatedTest>(), RelatedTests.of(run(mutant(killedBy = """["t1"]""")), "unknown") { true })
        assertEquals(emptyList<RelatedTest>(), RelatedTests.of(run(mutant(killedBy = """["t1"]"""), withTestFiles = false), "1") { true })
        assertEquals(emptyList<RelatedTest>(), RelatedTests.of(run(mutant(killedBy = """["missing"]""")), "1") { true })
    }

    @Test
    fun `a test whose file no longer exists is dropped`() {
        val tests = RelatedTests.of(run(mutant(killedBy = """["t1","t3"]""")), "1") { it != "test/a_test.dart" }
        assertEquals(listOf("test/b_test.dart"), tests.map { it.file })
    }
}
