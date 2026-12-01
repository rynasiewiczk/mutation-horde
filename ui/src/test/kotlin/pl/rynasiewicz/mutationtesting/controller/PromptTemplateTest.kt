package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Variables
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RunRecord
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.Reconciler
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

class PromptTemplateTest {
    @TempDir
    lateinit var root: Path

    private val values = mapOf("target" to "lib/a", "tests" to "t", "survivors" to "s", "lastRun" to "r", "workspaceRoot" to "/w")

    @Test
    fun `every allowed placeholder is substituted`() {
        assertEquals("lib/a t s r /w", PromptTemplate.render("{target} {tests} {survivors} {lastRun} {workspaceRoot}", values))
    }

    @Test
    fun `an unknown placeholder is an error naming it`() {
        val error = assertThrows<PromptException> { PromptTemplate.render("fix {target} in {module}", values) }
        assertTrue("{module}" in error.message!!)
    }

    @Test
    fun `an argv reference inside a prompt stays literal`() {
        assertEquals("run \${target} on lib/a", PromptTemplate.render("run \${target} on {target}", values))
    }

    @Test
    fun `a prompt placeholder inside argv stays literal`() {
        assertEquals(listOf("{target}", "lib/a"), Variables(mapOf("target" to "lib/a")) { null }.expandArgv(listOf("{target}", "\${target}")))
    }

    @Test
    fun `substituted values are not expanded again`() {
        assertEquals("x {target} y", PromptTemplate.render("x {survivors} y", values + ("survivors" to "{target}")))
    }

    private var now = Instant.parse("2026-10-29T10:00:00Z")

    private fun record(store: HistoryStore, vararg statuses: String) {
        val mutants = statuses.mapIndexed { i, s -> ProtocolFixtures.mutant("${i + 1}", i + 1, s, replacement = "r${i + 1}") }.toTypedArray()
        val report = MutationReport.read(ProtocolFixtures.report("2", *mutants))
        store.record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, invalid = false, stableIds = true, sampleSize = null, target = "lib"))
        now = now.plus(Duration.ofMinutes(1))
    }

    private fun store() = HistoryStore(root, "app", Storage(reportName = "{runId}.json")) { now }

    @Test
    fun `survivors lists Survived and NoCoverage mutants of the last full run`() {
        val store = store()
        record(store, "Killed", "Survived", "NoCoverage", "Timeout")
        val values = PromptValues.of("lib", listOf("test/a_test.dart"), store, root)
        assertEquals("- lib/a.dart:2 ArithmeticOperator -> r2\n- lib/a.dart:3 ArithmeticOperator -> r3", values.getValue("survivors"))
        assertEquals("- test/a_test.dart", values.getValue("tests"))
        assertEquals(root.toString(), values.getValue("workspaceRoot"))
        assertTrue("50.00%" in values.getValue("lastRun"))
    }

    @Test
    fun `survivors is empty after a newer run killed them`() {
        val store = store()
        record(store, "Killed", "Survived")
        record(store, "Killed", "Killed")
        assertEquals("", PromptValues.of("lib", emptyList(), store, root).getValue("survivors"))
    }

    @Test
    fun `a target never run has no survivors and says so in lastRun`() {
        val values = PromptValues.of("lib", emptyList(), store(), root)
        assertEquals("", values.getValue("survivors"))
        assertEquals("no run", values.getValue("lastRun"))
    }

    @Test
    fun `the Explorer prompt keeps no template text of its own`() {
        val source = Files.readString(Path.of("../core/src/main/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerPrompt.kt"))
        assertFalse("Surviving mutants" in source)
        assertFalse("Add or tighten tests" in source)
        assertFalse("Related tests" in source)
    }
}
