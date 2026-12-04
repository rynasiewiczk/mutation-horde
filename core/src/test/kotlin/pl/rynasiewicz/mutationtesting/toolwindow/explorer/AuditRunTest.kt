package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.RunDefaults
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings
import java.nio.file.Path

class AuditRunTest {
    @TempDir
    lateinit var root: Path

    private fun mutant(id: String, line: Int, status: String, reason: String? = null): ObjectNode =
        ProtocolFixtures.mutant(id, line, status).also { if (reason != null) it.put("statusReason", reason) }

    private fun audited(id: String, line: Int, status: String, verdict: String, ignore: String, reason: String? = null): ObjectNode =
        mutant(id, line, status, reason).also { it.put("auditVerdict", verdict).put("auditIgnore", ignore) }

    private fun auditOf(vararg mutants: ObjectNode) =
        AuditRun.results(FakeHistory(listOf(HistoryEntry(runId = "v", target = file, finishedAtMillis = 5, audit = true) to report(*mutants))), file, reportRoot = null)

    @Test
    fun `a report with verdicts lists an ignore once all its mutants say no longer needed`() {
        val results = auditOf(
            audited("1", 1, "Killed", "noLongerNeeded", "$file:1", "ignore $file:1 no longer needed"),
            audited("2", 1, "Killed", "noLongerNeeded", "$file:1", "ignore $file:1 no longer needed"),
            audited("3", 5, "Killed", "noLongerNeeded", "mutation-ignore.json:path=lib/**", "ignore mutation-ignore.json#0 no longer needed"),
            audited("4", 6, "Survived", "stillNeeded", "mutation-ignore.json:path=lib/**", "ignore mutation-ignore.json#0 still needed"),
        )
        assertEquals(listOf("$file:1 ignore $file:1 no longer needed"), results.lines)
    }

    @Test
    fun `the verdict wins over the reason text`() {
        val results = auditOf(audited("1", 1, "Killed", "stillNeeded", "$file:1", "ignore $file:1 no longer needed"))
        assertTrue(results.lines.isEmpty())
    }

    @Test
    fun `a config rule killed in one file and surviving in another is not removable from either file`() {
        val rule = "mutation-ignore.json:path=lib/**"
        val tree = ProtocolFixtures.report("2")
        val files = tree["files"] as ObjectNode
        val a = files[file] as ObjectNode
        (a.putArray("mutants") as ArrayNode).add(audited("1", 1, "Killed", "noLongerNeeded", rule, "ignore mutation-ignore.json#0 no longer needed"))
        val b = a.deepCopy().also { (it.putArray("mutants") as ArrayNode).add(audited("2", 2, "Survived", "stillNeeded", rule, "ignore mutation-ignore.json#0 still needed")) }
        files.set<ObjectNode>("lib/other.dart", b)
        val history = FakeHistory(listOf(HistoryEntry(runId = "x", target = "lib", finishedAtMillis = 5, audit = true) to MutationReport.read(tree)))
        assertTrue(AuditRun.results(history, file, reportRoot = null).lines.isEmpty())
        assertTrue(AuditRun.results(history, "lib", reportRoot = null).lines.isEmpty())
    }

    @Test
    fun `a removable config rule's line names its location and the rule`() {
        val rule = "mutation-ignore.json:path=lib/**"
        val results = auditOf(audited("1", 4, "Killed", "noLongerNeeded", rule, "ignore mutation-ignore.json#0 no longer needed"))
        assertEquals(listOf("$file:4 $rule ignore mutation-ignore.json#0 no longer needed"), results.lines)
    }

    @Test
    fun `not audited counts undecided ignores, not mutants`() {
        val results = auditOf(
            audited("1", 1, "CompileError", "inconclusive", "$file:1"),
            audited("2", 1, "CompileError", "inconclusive", "$file:1"),
            audited("3", 3, "Survived", "stillNeeded", "$file:3"),
            audited("4", 3, "Timeout", "inconclusive", "$file:3"),
        )
        assertEquals(1, results.notAudited)
    }

    @Test
    fun `an ignore not reached by the selected tests is counted and keeps every-ignore off`() {
        val results = auditOf(audited("1", 1, "NoCoverage", "uncovered", "$file:1"))
        assertEquals(1, results.notReached)
        val line = AuditRun.text(results)!![0]
        assertTrue("every ignore" !in line && line.endsWith("· 1 not reached by the selected tests"), line)
    }

    @Test
    fun `a Timeout with a verdict is inconclusive, never removable, and counted not audited`() {
        val results = auditOf(audited("1", 1, "Timeout", "inconclusive", "$file:1", "ignore $file:1 (timed out, not proven)"))
        assertTrue(results.lines.isEmpty())
        assertEquals(1, results.notAudited)
    }

    @Test
    fun `an unknown verdict is inconclusive and never falls back to the reason`() {
        val results = auditOf(audited("1", 1, "Killed", "probablyFine", "$file:1", "ignore $file:1 no longer needed"))
        assertTrue(results.lines.isEmpty())
        assertEquals(1, results.notAudited)
    }

    private fun report(vararg mutants: ObjectNode): MutationReport {
        val tree = ProtocolFixtures.report("2")
        val file = tree["files"][ProtocolFixtures.FILE] as ObjectNode
        (file.putArray("mutants") as ArrayNode).addAll(mutants.toList())
        return MutationReport.read(tree)
    }

    private class FakeHistory(val runs: List<Pair<HistoryEntry, MutationReport>>) : RunHistory {
        override val entries get() = runs.map { it.first }.sortedByDescending { it.finishedAtMillis }
        override fun report(entry: HistoryEntry) = runs.first { it.first == entry }.second
    }

    private val file = ProtocolFixtures.FILE
    private val normal = HistoryEntry(runId = "r1", target = file, finishedAtMillis = 1) to
        report(mutant("1", 1, "Ignored", "log only (ignored by $file:1)"), mutant("2", 2, "Survived"))
    private val audit = HistoryEntry(runId = "r2", target = file, finishedAtMillis = 2, audit = true) to
        report(
            mutant("1", 1, "Killed", "ignore $file:1 no longer needed"),
            mutant("2", 2, "Survived"),
            mutant("3", 3, "Survived", "ignore mutation-ignore.json#0 still needed"),
        )

    private val base = RunSettings(workspace = "app", target = file)
    private val withAudit = setOf(Capability.FILE_TARGET, Capability.AUDIT, Capability.IGNORES)

    @Test
    fun `the button starts an audit run of the selected target`() {
        val plan = AuditRun.plan(base, runReason = null, capabilities = withAudit)
        assertNull(plan.disabledReason)
        assertEquals(base.copy(audit = true), plan.settings)
    }

    @Test
    fun `the button is disabled without the audit capability, a selection, or a runnable target`() {
        assertTrue(AuditRun.plan(base, null, setOf(Capability.FILE_TARGET)).disabledReason!!.contains("audit"))
        assertEquals("Select a folder or file to run", AuditRun.plan(null, null, withAudit).disabledReason)
        assertEquals("no tests", AuditRun.plan(base, "no tests", withAudit).disabledReason)
    }

    @Test
    fun `the button is shown only for an adapter declaring audit`() {
        assertTrue(AuditRun.offered(withAudit))
        assertFalse(AuditRun.offered(setOf(Capability.FILE_TARGET, Capability.IGNORES)))
        assertFalse(AuditRun.offered(emptySet()))
    }

    @Test
    fun `an audit request carries the flag, survives a settings round trip and is never sampled`() {
        val settings = RunSettings.fromMap(base.copy(audit = true).toMap())
        assertEquals(true, settings.audit)
        val config = MutationConfig(workspaces = listOf(Workspace(name = "app", root = ".", defaults = RunDefaults(sample = 10))))
        val request = RunRequest.of(settings, config, root, null) { null }
        assertTrue(request.audit)
        assertNull(request.sampleSize)
    }

    @Test
    fun `the results list the mutants whose ignore is no longer needed, from the newest audit run`() {
        val results = AuditRun.results(FakeHistory(listOf(normal, audit)), file, reportRoot = null)
        assertEquals("r2", results.entry!!.runId)
        assertEquals(listOf("$file:1 ignore $file:1 no longer needed"), results.lines)
    }

    @Test
    fun `a legacy Timeout ignore is not removable and counts as not audited`() {
        val withTimeout = HistoryEntry(runId = "r3", target = file, finishedAtMillis = 3, audit = true) to report(
            mutant("1", 1, "Killed", "ignore $file:1 no longer needed"),
            mutant("2", 2, "Timeout", "ignore $file:2 (timed out) no longer needed"),
            mutant("3", 3, "Survived", "ignore $file:3 still needed"),
            mutant("4", 4, "CompileError"),
            mutant("5", 5, "RuntimeError"),
            mutant("6", 6, "Survived", "ignore $file:6 no longer needed"),
        )
        val results = AuditRun.results(FakeHistory(listOf(withTimeout)), file, reportRoot = null)
        assertEquals(listOf("$file:1 ignore $file:1 no longer needed"), results.lines)
        assertEquals(1, results.notAudited)
        assertTrue(AuditRun.text(results)!![0].endsWith("1 ignore is no longer needed · 1 not audited"))
    }

    @Test
    fun `a legacy PIT ignore is removable for Killed only, whatever file or marker names it`() {
        val pit = HistoryEntry(runId = "r4", target = file, finishedAtMillis = 4, audit = true) to report(
            mutant("1", 1, "Killed", "ignore mutation-ignore.json#2 no longer needed"),
            mutant("2", 2, "Timeout", "ignore $file:7 (timed out) no longer needed"),
            mutant("3", 3, "Survived", "ignore mutation-ignore.json#0 still needed"),
            mutant("4", 4, "NoCoverage", "ignore mutation-ignore.json#1 still needed"),
            mutant("5", 5, "CompileError", "p.JTest.kills()"),
        )
        val results = AuditRun.results(FakeHistory(listOf(pit)), file, reportRoot = null)
        assertEquals(
            listOf("$file:1 ignore mutation-ignore.json#2 no longer needed"),
            results.lines,
        )
    }

    private fun auditWith(unaudited: Int?, vararg mutants: ObjectNode) =
        AuditRun.Results(HistoryEntry(runId = "r9", target = file, finishedAtMillis = 9, audit = true, unaudited = unaudited), AuditRun.results(FakeHistory(listOf(HistoryEntry(runId = "r9", target = file, finishedAtMillis = 9, audit = true) to report(*mutants))), file, null).lines)

    @Test
    fun `the audit line says how many ignores were not audited, only when the adapter said so`() {
        val killed = mutant("1", 1, "Killed", "ignore $file:1 no longer needed")
        assertTrue(AuditRun.text(auditWith(null, killed))!![0].endsWith("1 ignore is no longer needed"))
        assertTrue(AuditRun.text(auditWith(0, killed))!![0].endsWith("1 ignore is no longer needed"))
        assertTrue(AuditRun.text(auditWith(3, killed))!![0].endsWith("1 ignore is no longer needed · 3 not audited"))
    }

    @Test
    fun `an audit with nothing removable and some ignores not audited never reads every ignore is still needed`() {
        val survived = mutant("1", 1, "Survived", "ignore $file:1 still needed")
        assertTrue(AuditRun.text(auditWith(null, survived))!![0].endsWith("every ignore is still needed"))
        val line = AuditRun.text(auditWith(2, survived))!![0]
        assertTrue("every ignore is still needed" !in line, line)
        assertTrue(line.endsWith("every audited ignore is still needed · 2 not audited"), line)
    }

    @Test
    fun `audit without ignores is neither offered nor planned`() {
        val auditOnly = setOf(Capability.FILE_TARGET, Capability.AUDIT)
        assertFalse(AuditRun.offered(auditOnly))
        assertTrue(AuditRun.plan(base, null, auditOnly).settings == null)
    }

    @Test
    fun `a partial audit says it is incomplete and never that every ignore is needed`() {
        val survived = mutant("1", 1, "Survived", "ignore $file:1 still needed")
        val partial = HistoryEntry(runId = "r8", target = file, finishedAtMillis = 8, audit = true, partialRun = true)
        val line = AuditRun.text(AuditRun.Results(partial, emptyList()))!![0]
        assertTrue("Partial run" in line && "every" !in line, line)
    }

    @Test
    fun `ignored mutants whose test said nothing count as not audited`() {
        val entry = HistoryEntry(runId = "r7", target = file, finishedAtMillis = 7, audit = true)
        val report = report(
            mutant("1", 1, "Survived", "ignore $file:1 still needed"),
            mutant("2", 2, "RuntimeError", "ignore $file:2 not audited (RuntimeError)"),
        )
        val results = AuditRun.results(FakeHistory(listOf(entry to report)), file, reportRoot = null)
        assertEquals(1, results.notAudited)
        val line = AuditRun.text(results)!![0]
        assertTrue("every ignore" !in line && line.endsWith("· 1 not audited"), line)
    }

    @Test
    fun `no audit run gives no results`() {
        val results = AuditRun.results(FakeHistory(listOf(normal)), file, reportRoot = null)
        assertNull(results.entry)
        assertTrue(results.lines.isEmpty())
    }

    @Test
    fun `the shown survivors and their run are unchanged by a newer audit run`() {
        val before = ExplorerSurvivors.rows(FakeHistory(listOf(normal)), file, reportRoot = null)
        val after = ExplorerSurvivors.rows(FakeHistory(listOf(normal, audit)), file, reportRoot = null)
        assertEquals("r1", after.entry!!.runId)
        assertEquals(before.rows, after.rows)
    }
}
