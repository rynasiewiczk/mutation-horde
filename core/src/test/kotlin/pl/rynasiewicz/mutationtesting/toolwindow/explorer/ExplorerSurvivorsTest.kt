package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.controller.RunWarning
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.time.Instant
import java.time.ZoneOffset

class ExplorerSurvivorsTest {
    /** A mutant on [line]:[column]..[column]+3 of the fixture source. */
    private fun mutant(id: String, line: Int, status: String, column: Int = 1, reason: String? = null): ObjectNode =
        ProtocolFixtures.mutant(id, line, status).also { m ->
            (m["location"]["start"] as ObjectNode).put("column", column)
            (m["location"]["end"] as ObjectNode).put("column", column + 3)
            if (reason != null) m.put("statusReason", reason)
        }

    private fun report(vararg files: Pair<String, List<ObjectNode>>): MutationReport {
        val tree = ProtocolFixtures.report("2")
        val template = tree["files"][ProtocolFixtures.FILE] as ObjectNode
        val out = (tree["files"] as ObjectNode).also { it.removeAll() }
        files.forEach { (key, mutants) ->
            val file = template.deepCopy()
            (file.putArray("mutants") as ArrayNode).addAll(mutants)
            out.set<ObjectNode>(key, file)
        }
        return MutationReport.read(tree)
    }

    private class FakeHistory(val runs: List<Pair<HistoryEntry, MutationReport>>, override val skipped: List<pl.rynasiewicz.mutationtesting.history.SkippedRow> = emptyList()) : RunHistory {
        override val entries get() = runs.map { it.first }.sortedByDescending { it.runId }
        override fun report(entry: HistoryEntry) = runs.first { it.first == entry }.second
    }

    private fun entry(runId: String, target: String, sampled: Boolean = false, subset: Boolean = false, narrowed: Boolean = false, partialRun: Boolean = false) = HistoryEntry(
        runId = runId,
        partialRun = partialRun,
        target = target,
        sampled = sampled,
        narrowed = narrowed,
        sampleSize = if (sampled) 20 else null,
        subset = subset,
        finishedAtMillis = Instant.parse("2026-11-05T10:30:00Z").toEpochMilli(),
    )

    private fun rows(path: String, vararg runs: Pair<HistoryEntry, MutationReport>) =
        ExplorerSurvivors.rows(FakeHistory(runs.toList()), path, reportRoot = null, zone = ZoneOffset.UTC)

    @Test
    fun `a mutant's ignoreMarkerFilter reaches its row, and an older report without it gives a null filter`() {
        val withFilter = mutant("a1", 1, "Survived").also { it.put("ignoreMarkerFilter", "Equality") }
        val without = mutant("a2", 2, "Survived")
        val run = entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(withFilter, without))
        assertEquals(listOf("Equality", null), rows("lib/a.dart", run).rows.map { it.ignoreMarkerFilter })
        assertEquals(listOf(true, true), rows("lib/a.dart", run).rows.map { it.markerFiltersReported })
    }

    @Test
    fun `survivors come from the newest full run, not a newer sampled run`() {
        val full = entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(mutant("f1", 1, "Survived"), mutant("f2", 2, "Survived")))
        val sampled = entry("r2", "lib/a.dart", sampled = true) to report("lib/a.dart" to listOf(mutant("s1", 1, "Survived")))
        assertEquals(listOf("f1", "f2"), rows("lib/a.dart", full, sampled).rows.map { it.mutantId })
    }

    @Test
    fun `a sampled run supplies survivors when no full run exists`() {
        val sampled = entry("r2", "lib/a.dart", sampled = true) to report("lib/a.dart" to listOf(mutant("s1", 1, "Survived")))
        assertEquals(listOf("s1"), rows("lib/a.dart", sampled).rows.map { it.mutantId })
    }

    @Test
    fun `a narrowed run never supplies survivors`() {
        val narrowed = entry("r2", "lib/a.dart", narrowed = true) to report("lib/a.dart" to listOf(mutant("n1", 1, "Survived")))
        assertEquals(ExplorerSurvivors.NO_RUN, rows("lib/a.dart", narrowed).note)
        val full = entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(mutant("f1", 1, "Survived")))
        assertEquals(listOf("f1"), rows("lib/a.dart", full, narrowed).rows.map { it.mutantId })
    }

    @Test
    fun `only Survived and NoCoverage appear, NoCoverage marked`() {
        val statuses = listOf("Killed", "Timeout", "CompileError", "Ignored", "RuntimeError", "Survived", "NoCoverage")
        val list = rows("lib/a.dart", entry("r1", "lib/a.dart") to report("lib/a.dart" to statuses.mapIndexed { i, s -> mutant("$i", 1, s, column = i + 1) }))
        assertEquals(listOf("5", "6"), list.rows.map { it.mutantId })
        assertEquals(listOf(false, true), list.rows.map { it.noCoverage })
    }

    @Test
    fun `Run Survivors reruns only the Survived and NoCoverage ids of a mixed-status report`() {
        val statuses = listOf("Killed", "Timeout", "CompileError", "Ignored", "RuntimeError", "Survived", "NoCoverage")
        val list = rows("lib/a.dart", entry("r1", "lib/a.dart") to report("lib/a.dart" to statuses.mapIndexed { i, s -> mutant("$i", 1, s, column = i + 1) }))
        val caps = setOf(Capability.MUTANT_TARGET, Capability.STABLE_IDS)
        val plan = SurvivorRun.plan(list, null, false, pl.rynasiewicz.mutationtesting.console.RerunCapabilities(caps, idsInArgv = true), RunSettings(workspace = "ws", target = "lib/a.dart"))
        assertEquals("5,6", plan.settings?.mutants)
    }

    @Test
    fun `a row gives file, line and column, mutator, original to replacement and statusReason`() {
        val row = rows("lib/a.dart", entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(mutant("1", 1, "Survived", reason = "no assertion"))))
            .rows.single()
        assertEquals("lib/a.dart", row.file)
        assertEquals(1 to 1, row.line to row.column)
        assertEquals("ArithmeticOperator", row.mutator)
        assertEquals("int", row.original)
        assertEquals("x", row.replacement)
        assertEquals("no assertion", row.reason)
    }

    private fun one(status: String = "Survived", reason: String? = null) =
        rows("lib/a.dart", entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(mutant("1", 1, status, reason = reason)))).rows.single()

    @Test
    fun `a row reads line plus mutation description with no raw status tag`() {
        val row = one()
        assertEquals("line 1 · Replaced int with x", row.text)
        assertFalse(row.text.contains("NoCoverage"))
        assertFalse(row.text.contains("ArithmeticOperator"))
    }

    @Test
    fun `the tooltip carries the mutator id and the status reason`() {
        val tip = one(reason = "no assertion").tooltip
        assertTrue(tip.contains("ArithmeticOperator"), tip)
        assertTrue(tip.contains("no assertion"), tip)
        assertFalse(one().tooltip.contains("null"))
    }

    @Test
    fun `a NoCoverage survivor reads not reached by the selected tests`() {
        val row = one("NoCoverage")
        assertEquals("line 1 · Replaced int with x · Not reached by the selected tests", row.text)
        assertEquals(SurvivorIcon.NOT_REACHED, row.icon)
    }

    @Test
    fun `the NoCoverage icon differs from the no related tests icon`() {
        assertEquals(SurvivorIcon.SURVIVED, one().icon)
        assertTrue(one("NoCoverage").icon != one().icon)
        // Discovery ("no related tests") and runtime ("not reached") facts never share an icon.
        assertTrue(StatusIcon.values().none { it.name == "TEST_IGNORED" })
    }

    @Test
    fun `a missing replacement falls back to the mutator id`() {
        val row = SurvivorRow("lib/a.dart", "lib/a.dart", "1", 7, 1, "BooleanLiteral", "a", null, false, null)
        assertEquals("line 7 · Mutation: BooleanLiteral", row.text)
    }

    @Test
    fun `a missing statusReason is null`() {
        val row = rows("lib/a.dart", entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(mutant("1", 1, "Survived")))).rows.single()
        assertNull(row.reason)
    }

    @Test
    fun `rows sort by line then column`() {
        val list = rows(
            "lib/a.dart",
            entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(mutant("a", 3, "Survived"), mutant("b", 1, "Survived", column = 5), mutant("c", 1, "Survived"))),
        )
        assertEquals(listOf("c", "b", "a"), list.rows.map { it.mutantId })
    }

    @Test
    fun `a folder gives every file below it, grouped by file`() {
        val list = rows(
            "lib",
            entry("r1", "lib") to report(
                "lib/b.dart" to listOf(mutant("1", 2, "Survived")),
                "lib/a.dart" to listOf(mutant("2", 3, "Survived"), mutant("3", 1, "NoCoverage")),
                "other/c.dart" to listOf(mutant("4", 1, "Survived")),
            ),
        )
        assertEquals(listOf("lib/a.dart", "lib/a.dart", "lib/b.dart"), list.rows.map { it.file })
        assertEquals(listOf("3", "2", "1"), list.rows.map { it.mutantId })
    }

    @Test
    fun `a target sliced from an enclosing folder run gives only its own rows`() {
        val list = rows(
            "lib/a.dart",
            entry("r1", "lib") to report("lib/a.dart" to listOf(mutant("1", 1, "Survived")), "lib/b.dart" to listOf(mutant("2", 1, "Survived"))),
        )
        assertEquals(listOf("1"), list.rows.map { it.mutantId })
    }

    @Test
    fun `rows come from the run that produced the score, subset reruns aside`() {
        val older = entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(mutant("old", 1, "Survived")))
        val newer = entry("r2", "lib") to report("lib/a.dart" to listOf(mutant("new", 1, "Survived")))
        val subset = entry("r3", "lib/a.dart", subset = true) to report("lib/a.dart" to listOf(mutant("subset", 1, "Survived")))
        val list = rows("lib/a.dart", older, newer, subset)
        assertEquals(listOf("new"), list.rows.map { it.mutantId })
        assertEquals("r2", list.entry?.runId)
    }

    @Test
    fun `the header names the run, and says sampled for a sampled run`() {
        assertEquals("run r1 · 2026-11-05 10:30", rows("lib/a.dart", entry("r1", "lib/a.dart") to report("lib/a.dart" to emptyList())).header)
        val sampled = rows("lib/a.dart", entry("r1", "lib/a.dart", sampled = true) to report("lib/a.dart" to emptyList())).header!!
        assertTrue(sampled.contains("sampled, 20 mutants"), sampled)
    }

    @Test
    fun `a newer run that did not finish makes the header say Last full run and the title shows it`() {
        val full = entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(mutant("f1", 1, "Survived")))
        val unfinished = entry("r2", "lib/a.dart", partialRun = true) to report("lib/a.dart" to emptyList())
        val list = rows("lib/a.dart", full, unfinished)
        assertTrue(list.newerIncomplete)
        assertEquals("Last full run: 5 Nov 10:30 · newer run incomplete", ExplorerSurvivors.lastRun(full.first, ZoneOffset.UTC, Instant.parse("2026-11-15T00:00:00Z"), newerIncomplete = true))
        assertEquals(
            "Survivors (1) — Last full run: 5 Nov 10:30 · newer run incomplete",
            SurvivorActions.title(list, ZoneOffset.UTC, Instant.parse("2026-11-15T00:00:00Z")),
        )
        assertFalse(rows("lib/a.dart", full).newerIncomplete)
        assertFalse(rows("lib/a.dart", full, entry("r2", "lib/other.dart", partialRun = true) to report("lib/other.dart" to emptyList())).newerIncomplete)
    }

    @Test
    fun `the survivors header reads Last run with a short date, and the run id is in the tooltip`() {
        val e = entry("r1", "lib/a.dart")
        assertEquals("Last run: 5 Nov 10:30", ExplorerSurvivors.lastRun(e, ZoneOffset.UTC, Instant.parse("2026-11-15T00:00:00Z")))
        assertEquals("Last run: 5 Nov 10:30 · sampled, 20 mutants", ExplorerSurvivors.lastRun(entry("r1", "lib/a.dart", sampled = true), ZoneOffset.UTC, Instant.parse("2026-11-15T00:00:00Z")))
        assertTrue("r1" in ExplorerSurvivors.runTooltip(e))
    }

    @Test
    fun `the resolved run's warnings are listed with their source`() {
        val e = entry("r1", "lib/a.dart").copy(warnings = listOf(RunWarning("matched no mutant", "lib/a.dart:3"), RunWarning("bad rule", null)))
        val list = rows("lib/a.dart", e to report("lib/a.dart" to listOf(mutant("1", 1, "Killed"))))
        assertEquals(listOf("lib/a.dart:3: matched no mutant", "bad rule"), list.warnings)
    }

    @Test
    fun `the resolved run's flaky test names are carried, none for an older entry`() {
        val e = entry("r1", "lib/a.dart").copy(flakyTests = listOf("a", "b"))
        assertEquals(listOf("a", "b"), rows("lib/a.dart", e to report("lib/a.dart" to listOf(mutant("1", 1, "Killed")))).flakyNames)
        val old = entry("r1", "lib/a.dart")
        assertNull(old.flakyTests)
        assertTrue(rows("lib/a.dart", old to report("lib/a.dart" to listOf(mutant("1", 1, "Killed")))).flakyNames.isEmpty())
    }

    @Test
    fun `a run with no warnings, or one stored before warnings were recorded, lists none`() {
        val none = entry("r1", "lib/a.dart").copy(warnings = emptyList())
        assertTrue(rows("lib/a.dart", none to report("lib/a.dart" to listOf(mutant("1", 1, "Killed")))).warnings.isEmpty())
        val old = entry("r1", "lib/a.dart")
        assertNull(old.warnings)
        assertTrue(rows("lib/a.dart", old to report("lib/a.dart" to listOf(mutant("1", 1, "Killed")))).warnings.isEmpty())
        assertTrue(rows("lib/a.dart").warnings.isEmpty())
    }

    @Test
    fun `no run gives an empty list with a no run note`() {
        val list = rows("lib/a.dart")
        assertTrue(list.rows.isEmpty())
        assertEquals(ExplorerSurvivors.NO_RUN, list.note)
        assertNull(list.header)
    }

    @Test
    fun `no run reads not run yet with a Run link, disabled when Run is`() {
        val none = rows("lib/a.dart")
        assertEquals(EmptyText("Not run yet", RunLink.ENABLED, null), ExplorerSurvivors.emptyText(true, none, runReason = null))
        assertEquals(EmptyText("Not run yet", RunLink.DISABLED, "No tests ticked"), ExplorerSurvivors.emptyText(true, none, runReason = "No tests ticked"))
    }

    @Test
    fun `no survivors and no selection have no Run link`() {
        val killed = rows("lib/a.dart", entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(mutant("1", 1, "Killed"))))
        assertEquals(EmptyText("No surviving mutants.", RunLink.NONE, null), ExplorerSurvivors.emptyText(true, killed, runReason = null))
        assertEquals(EmptyText("Select a target above to see its survivors", RunLink.NONE, null), ExplorerSurvivors.emptyText(false, none(), runReason = null))
    }

    private fun none() = SurvivorList(null, null, null, emptyList())

    @Test
    fun `an unreadable report names no raw exception and shows as the empty text`() {
        assertEquals("The run's report could not be read. See idea.log.", ExplorerSurvivors.UNREADABLE)
        val unreadable = SurvivorList(null, null, ExplorerSurvivors.UNREADABLE, emptyList())
        assertEquals(EmptyText(ExplorerSurvivors.UNREADABLE, RunLink.NONE, null), ExplorerSurvivors.emptyText(true, unreadable, runReason = null))
    }

    @Test
    fun `a run from an earlier year shows the year`() {
        val e = entry("r1", "lib/a.dart")
        val now = Instant.parse("2027-01-02T00:00:00Z")
        assertEquals("Last run: 5 Nov 2026 10:30", ExplorerSurvivors.lastRun(e, ZoneOffset.UTC, now))
        assertEquals("Last run: 5 Nov 10:30", ExplorerSurvivors.lastRun(e, ZoneOffset.UTC, Instant.parse("2026-12-01T00:00:00Z")))
    }

    @Test
    fun `a run with no survivors says so`() {
        val list = rows("lib/a.dart", entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(mutant("1", 1, "Killed"))))
        assertTrue(list.rows.isEmpty())
        assertEquals("No surviving mutants.", list.note)
        assertFalse(list.header.isNullOrEmpty())
    }

    @Test
    fun `a 74-mutant run with 3 survivors gives exactly 3 rows`() {
        val mutants = (1..74).map { i ->
            val status = when (i) { 10, 40 -> "Survived"; 70 -> "NoCoverage"; else -> if (i % 7 == 0) "Timeout" else "Killed" }
            mutant("$i", 1 + i % 3, status, column = 1 + i % 5)
        }
        assertEquals(3, rows("lib/a.dart", entry("r1", "lib/a.dart") to report("lib/a.dart" to mutants)).rows.size)
    }

    @Test
    fun `a location past EOF is clamped, never throws`() {
        val row = rows("lib/a.dart", entry("r1", "lib/a.dart") to report("lib/a.dart" to listOf(mutant("1", 99, "Survived")))).rows.single()
        assertEquals("", row.original)
    }

    private fun row(id: String) = SurvivorRow("lib/a.dart", "lib/a.dart", id, 1, 1, "M", "a", "b", false, null)

    @Test
    fun `survivor tests are resolved per row in the background and read back by mutant id`() {
        val test = pl.rynasiewicz.mutationtesting.console.RelatedTest("test/a_test.dart", "t", 3, false)
        val state = ExplorerActionState.compute({ null }, { true }, listOf(row("1"), row("2"))) { r ->
            if (r.mutantId == "1") listOf(test) else error("report unreadable")
        }
        assertEquals(listOf(test), state.survivorTests(row("1")))
        assertTrue(state.survivorTests(row("2")).isEmpty())
        assertTrue(state.survivorTests(null).isEmpty())
    }

    @Test
    fun `only the mutant that went from killed to survived is new, and the title counts it`() {
        fun run(id: String, a: MutantStatus, aStatus: String) = HistoryEntry(
            runId = id, target = "lib/a.dart", stableIds = true, statuses = mapOf("id:a1" to a, "id:a2" to MutantStatus.Survived),
            finishedAtMillis = Instant.parse("2026-11-05T10:30:00Z").toEpochMilli(),
        ) to report("lib/a.dart" to listOf(mutant("a1", 1, aStatus), mutant("a2", 2, "Survived")))
        val list = rows("lib/a.dart", run("r1", MutantStatus.Killed, "Killed"), run("r2", MutantStatus.Survived, "Survived"))
        assertEquals(mapOf("a1" to true, "a2" to false), list.rows.associate { it.mutantId to it.isNew })
        assertTrue(SurvivorActions.title(list).endsWith(" · 1 newly survived"), SurvivorActions.title(list))
    }

    @Test
    fun `the delta covers the selected path only`() {
        fun folderRun(id: String, a: MutantStatus, b: MutantStatus, aStatus: String, bStatus: String) = HistoryEntry(
            runId = id, target = "lib", stableIds = true, statuses = mapOf("id:a1" to a, "id:b1" to b),
            finishedAtMillis = Instant.parse("2026-11-05T10:30:00Z").toEpochMilli(),
        ) to report("lib/a.dart" to listOf(mutant("a1", 1, aStatus)), "lib/b.dart" to listOf(mutant("b1", 1, bStatus)))
        val old = folderRun("r1", MutantStatus.Killed, MutantStatus.Killed, "Killed", "Killed")
        val new = folderRun("r2", MutantStatus.Survived, MutantStatus.Survived, "Survived", "Survived")
        val file = rows("lib/a.dart", old, new)
        assertEquals(1, file.rows.count { it.isNew })
        assertEquals(setOf("id:a1"), file.delta!!.newlySurvivedKeys)
        val folder = rows("lib", old, new)
        assertEquals(2, folder.rows.count { it.isNew })
        assertEquals(setOf("id:a1", "id:b1"), folder.delta!!.newlySurvivedKeys)
    }

    @Test
    fun `an adapter version change shows the no-count notice in the title instead of staying silent`() {
        fun fp(v: String) = pl.rynasiewicz.mutationtesting.controller.RunFingerprint(mapOf(pl.rynasiewicz.mutationtesting.controller.AdapterDescription.ADAPTER_VERSION to v, pl.rynasiewicz.mutationtesting.controller.AdapterDescription.TOOL_VERSION to "1"))
        fun run(id: String, version: String, at: Long) = HistoryEntry(
            runId = id, target = "lib/a.dart", stableIds = true, statuses = mapOf("id:a1" to MutantStatus.Survived),
            finishedAtMillis = at, fingerprint = fp(version),
        ) to report("lib/a.dart" to listOf(mutant("a1", 1, "Survived")))
        val list = ExplorerSurvivors.rows(FakeHistory(listOf(run("r1", "1.0.0", 1), run("r2", "2.0.0", 2))), "lib/a.dart", reportRoot = null, zone = ZoneOffset.UTC)
        assertNull(list.delta)
        assertEquals("no newly survived count: adapter version changed", list.deltaNote)
        assertTrue(SurvivorActions.title(list).endsWith(" · no newly survived count: adapter version changed"), SurvivorActions.title(list))
    }

    @Test
    fun `a discarded row between the runs shows the fresh-baseline notice`() {
        fun run(id: String, at: Long) = HistoryEntry(
            runId = id, target = "lib/a.dart", stableIds = true, statuses = mapOf("id:a1" to MutantStatus.Survived), finishedAtMillis = at,
        ) to report("lib/a.dart" to listOf(mutant("a1", 1, "Survived")))
        val skipped = listOf(pl.rynasiewicz.mutationtesting.history.SkippedRow(pl.rynasiewicz.mutationtesting.history.SkippedRow.Kind.CORRUPT, 2, "x"))
        val list = ExplorerSurvivors.rows(FakeHistory(listOf(run("r1", 1), run("r3", 3)), skipped), "lib/a.dart", reportRoot = null, zone = ZoneOffset.UTC)
        assertEquals("no newly survived count: fresh baseline, a history row was discarded", list.deltaNote)
    }
}
