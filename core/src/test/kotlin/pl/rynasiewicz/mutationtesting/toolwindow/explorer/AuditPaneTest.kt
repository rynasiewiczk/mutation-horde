package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict.inconclusive
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict.noLongerNeeded
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict.stillNeeded
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict.uncovered

class AuditPaneTest {
    private fun model(counts: Map<AuditVerdict, Int>, rows: List<String> = emptyList(), notAudited: Int = 0) =
        AuditPane.of("Last audit: 5 Nov", counts, rows, notAudited)

    @Test
    fun `the summary counts each verdict, actionable first, omitting zeros`() {
        val m = model(mapOf(noLongerNeeded to 2, stillNeeded to 3, inconclusive to 1, uncovered to 1), notAudited = 2)
        assertEquals(
            "Last audit: 5 Nov · 2 ignores no longer needed · 3 ignores still needed · 1 ignore inconclusive" +
                " · 1 ignore not reached by the selected tests · 2 not audited",
            m.summary,
        )
        assertEquals("Last audit: 5 Nov · every ignore is still needed", model(mapOf(stillNeeded to 1)).summary)
    }

    @Test
    fun `labels come from one table in the glossary wording`() {
        assertEquals("no longer needed", AuditPane.LABELS.getValue(noLongerNeeded))
        assertEquals("still needed", AuditPane.LABELS.getValue(stillNeeded))
        assertEquals("inconclusive", AuditPane.LABELS.getValue(inconclusive))
        assertEquals("not reached by the selected tests", AuditPane.LABELS.getValue(uncovered))
        assertEquals(AuditVerdict.entries.toSet(), AuditPane.LABELS.keys)
    }

    @Test
    fun `rows below, at and above the cap say how many more`() {
        val rows = (1..AuditPane.CAP + 3).map { "a.dart:$it" }
        assertEquals(0, model(mapOf(noLongerNeeded to 3), rows.take(3)).more)
        val at = model(mapOf(noLongerNeeded to AuditPane.CAP), rows.take(AuditPane.CAP))
        assertEquals(AuditPane.CAP, at.rows.size)
        assertEquals(0, at.more)
        val above = model(mapOf(noLongerNeeded to rows.size), rows)
        assertEquals(AuditPane.CAP, above.rows.size)
        assertEquals(3, above.more)
        assertEquals("... and 3 more ignores", above.moreText)
        assertNull(at.moreText)
    }

    @Test
    fun `no ignore matched a mutant gives a note, not a claim`() {
        val m = model(emptyMap())
        assertEquals(AuditPane.NO_IGNORES, m.note)
        assertTrue(m.rows.isEmpty())
    }

    @Test
    fun `every ignore inconclusive never says every ignore is still needed`() {
        val m = model(mapOf(inconclusive to 4))
        assertEquals("Last audit: 5 Nov · 4 ignores inconclusive", m.summary)
    }

    @Test
    fun `a missing or unreadable report is a note with no exception text`() {
        assertEquals(AuditPane.MISSING, AuditPane.missing().note)
        assertEquals(AuditPane.UNREADABLE, AuditPane.unreadable().note)
        assertNull(AuditPane.unreadable().summary)
        assertFalse("Exception" in AuditPane.UNREADABLE)
    }

    private val file = pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.FILE
    private val entry = pl.rynasiewicz.mutationtesting.history.HistoryEntry(runId = "a", target = file, finishedAtMillis = 5, audit = true)

    private class Fake(val entry: pl.rynasiewicz.mutationtesting.history.HistoryEntry, val read: () -> pl.rynasiewicz.mutationtesting.report.MutationReport) : RunHistory {
        override val entries get() = listOf(entry)
        override fun report(entry: pl.rynasiewicz.mutationtesting.history.HistoryEntry) = read()
    }

    private fun report(vararg mutants: com.fasterxml.jackson.databind.node.ObjectNode): pl.rynasiewicz.mutationtesting.report.MutationReport {
        val tree = pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.report("2")
        val f = tree["files"][file] as com.fasterxml.jackson.databind.node.ObjectNode
        val arr = f.putArray("mutants")
        mutants.forEach { arr.add(it) }
        return pl.rynasiewicz.mutationtesting.report.MutationReport.read(tree.toString())
    }

    private fun audited(id: String, line: Int, status: String, verdict: String) =
        pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.mutant(id, line, status).also { it.put("auditVerdict", verdict).put("auditIgnore", "$file:$line") }

    @Test
    fun `forPath counts ignores per verdict and lists the removable ones`() {
        val history = Fake(entry) { report(audited("1", 1, "Killed", "noLongerNeeded"), audited("2", 2, "Survived", "stillNeeded"), audited("3", 3, "Timeout", "inconclusive")) }
        val m = AuditPane.forPath(history, file, null, { true })!!
        assertEquals(1, m.rows.size)
        assertTrue("1 ignore no longer needed" in m.summary!! && "1 ignore still needed" in m.summary!! && "1 ignore inconclusive" in m.summary!!, m.summary)
    }

    @Test
    fun `forPath tells a deleted report from an unreadable one and is null before any audit`() {
        val failing = Fake(entry) { throw java.io.IOException("secret path") }
        assertEquals(AuditPane.MISSING, AuditPane.forPath(failing, file, null, { false })!!.note)
        assertEquals(AuditPane.UNREADABLE, AuditPane.forPath(failing, file, null, { true })!!.note)
        assertNull(AuditPane.forPath(Fake(entry.copy(audit = false)) { report() }, file, null, { true }))
    }

    @Test
    fun `one inconclusive ignore is counted once, not also as not audited`() {
        val history = Fake(entry) { report(audited("1", 1, "Timeout", "inconclusive")) }
        assertEquals("Last audit: ${AuditPane.forPath(history, file, null, { true })!!.summary!!.substringAfter("Last audit: ").substringBefore(" · ")} · 1 ignore inconclusive", AuditPane.forPath(history, file, null, { true })!!.summary)
    }

    @Test
    fun `entry-level unaudited and a partial run are shown`() {
        val partial = entry.copy(unaudited = 2, partialRun = true)
        val m = AuditPane.forPath(Fake(partial) { report(audited("1", 1, "Killed", "noLongerNeeded")) }, file, null, { true })!!
        assertTrue(m.summary!!.endsWith("1 ignore no longer needed · ${AuditPane.PARTIAL} · 2 not audited"), m.summary)
    }

    @Test
    fun `the adapter's unaudited count is not added to legacy not-audited ignores`() {
        val legacy = pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.mutant("1", 1, "RuntimeError").also { it.put("statusReason", "ignore $file:1 not audited (RuntimeError)") }
        val withCount = AuditPane.forPath(Fake(entry.copy(unaudited = 1)) { report(legacy) }, file, null, { true })!!
        assertTrue(withCount.summary!!.endsWith(" · 1 not audited"), withCount.summary)
        val without = AuditPane.forPath(Fake(entry) { report(legacy) }, file, null, { true })!!
        assertTrue(without.summary!!.endsWith(" · 1 not audited"), without.summary)
    }

    @Test
    fun `an old-format report shows its removable rows, never the no-match note`() {
        val legacy = pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.mutant("1", 1, "Killed").also { it.put("statusReason", "ignore $file:1 no longer needed") }
        val m = AuditPane.forPath(Fake(entry) { report(legacy) }, file, null, { true })!!
        assertNull(m.note)
        assertEquals(listOf("$file:1 ignore $file:1 no longer needed"), m.rows)
        assertTrue("1 ignore no longer needed" in m.summary!!, m.summary)
    }

    @Test
    fun `every ignore still needed only when nothing else is open, and mixed counts list each`() {
        assertTrue(model(mapOf(stillNeeded to 2)).summary!!.endsWith(AuditPane.ALL_NEEDED))
        assertTrue(model(mapOf(stillNeeded to 2), notAudited = 1).summary!!.contains("every audited ignore is still needed"))
        val mixed = model(mapOf(stillNeeded to 2, uncovered to 1)).summary!!
        assertFalse("every" in mixed, mixed)
        assertTrue("2 ignores still needed" in mixed && "1 ignore not reached by the selected tests" in mixed, mixed)
    }

    @Test
    fun `a report with verdict mutants and legacy mutants counts each removable ignore once`() {
        val legacy = pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.mutant("2", 2, "Killed").also { it.put("statusReason", "ignore $file:2 no longer needed") }
        val m = AuditPane.forPath(Fake(entry) { report(audited("1", 1, "Killed", "noLongerNeeded"), legacy) }, file, null, { true })!!
        assertEquals(2, m.rows.size)
        assertTrue("2 ignores no longer needed" in m.summary!!, m.summary)
    }
}
