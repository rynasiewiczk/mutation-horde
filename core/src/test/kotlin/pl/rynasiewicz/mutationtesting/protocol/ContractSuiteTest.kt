package pl.rynasiewicz.mutationtesting.protocol

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.mutant
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.mutantStarted
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.mutantTested
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.planReady
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.report
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.runFinished
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ContractSuiteTest {
    @TempDir
    lateinit var root: Path

    /** An in-memory adapter whose every output is a field, so each broken variant changes one thing. */
    private inner class FakeAdapter(
        override val capabilities: Set<Capability> = setOf(Capability.LIVE_EVENTS, Capability.STABLE_IDS),
        override val mutatesInPlace: Boolean = false,
        val hasPrepare: Boolean = true,
        val targets: String? = """[{"target":"lib/a.dart","tests":["test/a_test.dart"]}]""",
        val hasCleanup: Boolean = true,
        val description: String? = null,
        val events: (Int) -> List<String> = { _ -> healthyEvents() },
        val report: (Int) -> JsonNode = { _ -> report() },
        val duringRun: () -> Unit = {},
        val onCleanup: () -> Unit = {},
    ) : AdapterDriver {
        var runs = 0
        override val workspaceRoot: Path get() = root
        override val targetFiles: List<Path> get() = listOf(root.resolve(ProtocolFixtures.FILE))

        override fun prepare(): Int? = if (hasPrepare) 0 else null
        override fun listTargets(): String? = targets
        override fun describe(): String? = description
        override fun run(): AdapterRun {
            val run = runs++
            duringRun()
            root.resolve("report-$run.json").writeText(report(run).toString())
            return AdapterRun(events(run).map { it.replace(REPORT, "report-$run.json") }, exitCode = 0)
        }
        override fun cleanup(): Int? = if (hasCleanup) 0.also { onCleanup() } else null
    }

    private fun healthyEvents(): List<String> {
        val (one, two) = ProtocolFixtures.defaultMutants()
        return listOf(planReady(one, two), mutantStarted("1"), mutantTested(one), mutantStarted("2"), mutantTested(two), runFinished(REPORT))
            .map { it.toString() }
    }

    private fun check(adapter: AdapterDriver) = ContractSuite().check(adapter)

    private fun assertFailsWith(rule: ContractRule, adapter: AdapterDriver) {
        val result = check(adapter)
        assertTrue(result.failures.any { it.rule == rule }, "expected $rule, got ${result.findings}")
    }

    private fun Path.source() = resolve(ProtocolFixtures.FILE).also { Files.createDirectories(it.parent); it.writeText("int a() => 1 + 2;\n") }

    @Test
    fun `the fake adapter passes`() {
        root.source()
        val result = check(FakeAdapter())
        assertEquals(emptyList<ContractFinding>(), result.findings)
        assertTrue(result.passed)
    }

    @Test
    fun `an adapter with only run passes`() {
        root.source()
        assertTrue(check(FakeAdapter(hasPrepare = false, targets = null, hasCleanup = false)).passed)
    }

    @Test
    fun `an event failing the schema fails`() {
        assertFailsWith(ContractRule.EVENT_SCHEMA, FakeAdapter(events = { healthyEvents() + """{"type":"mutantStarted"}""" }))
    }

    @Test
    fun `an unparseable event line fails`() {
        assertFailsWith(ContractRule.EVENT_SCHEMA, FakeAdapter(events = { healthyEvents() + "{not json" }))
    }

    @Test
    fun `listTargets output of the wrong shape fails`() {
        assertFailsWith(ContractRule.LIST_TARGETS_SHAPE, FakeAdapter(targets = """[{"target":"lib/a.dart"}]"""))
    }

    @Test
    fun `describe output of the wrong shape fails`() {
        assertFailsWith(ContractRule.DESCRIBE_SHAPE, FakeAdapter(description = """{"tool":{"name":"t","version":"1"}}"""))
    }

    @Test
    fun `a valid describe output passes`() {
        assertTrue(check(FakeAdapter(description = """{"adapter":{"id":"a","version":"1"}}""")).passed)
    }

    @Test
    fun `an event id missing from the report fails`() {
        assertFailsWith(ContractRule.UNKNOWN_EVENT_ID, FakeAdapter(events = { healthyEvents().dropLast(1) + mutantTested(mutant("9", 3, "Killed")).toString() + runFinished(REPORT).toString() }))
    }

    @Test
    fun `duplicate ids in the report fail`() {
        assertFailsWith(ContractRule.UNIQUE_IDS, FakeAdapter(report = { report("2", mutant("1", 1, "Killed"), mutant("1", 2, "Survived")) }))
    }

    @Test
    fun `a mutantTested id seen twice fails`() {
        val again = mutantTested(ProtocolFixtures.defaultMutants()[0]).toString()
        assertFailsWith(ContractRule.DUPLICATE_TESTED, FakeAdapter(events = { healthyEvents().dropLast(1) + again + runFinished(REPORT).toString() }))
    }

    @Test
    fun `a started mutant never tested is allowed when the report gives it a status`() {
        val (one, two) = ProtocolFixtures.defaultMutants()
        val hung = listOf(mutantStarted("1"), mutantTested(one), mutantStarted("2"), runFinished(REPORT)).map { it.toString() }
        root.source()
        assertTrue(check(FakeAdapter(events = { hung }, report = { report("2", one, two.deepCopy().put("status", "Timeout")) })).passed)
    }

    @Test
    fun `a started mutant missing from the report fails`() {
        assertFailsWith(ContractRule.UNKNOWN_EVENT_ID, FakeAdapter(events = { listOf(mutantStarted("9").toString()) + healthyEvents() }))
    }

    @Test
    fun `a planned mutant missing from the report is a reported shortfall`() {
        val extra = planReady(mutant("9", 3, "Killed")).toString()
        assertFailsWith(ContractRule.PLAN_SHORTFALL, FakeAdapter(events = { listOf(extra) + healthyEvents() }))
    }

    @Test
    fun `a mutantTested disagreeing with the report is a reported mismatch`() {
        val (one, two) = ProtocolFixtures.defaultMutants()
        listOf<(ObjectNode) -> Unit>(
            { it.put("status", "Survived") },
            { it.put("mutatorName", "Other") },
            { (it["location"]["start"] as ObjectNode).put("column", 2) },
        ).forEach { change ->
            val wrong = one.deepCopy().also(change)
            val events = listOf(mutantTested(wrong), mutantTested(two), runFinished(REPORT)).map { it.toString() }
            assertFailsWith(ContractRule.TESTED_MISMATCH, FakeAdapter(events = { events }))
        }
        val otherFile = mutantTested(one).put("file", "lib/b.dart").toString()
        assertFailsWith(ContractRule.TESTED_MISMATCH, FakeAdapter(events = { listOf(otherFile, mutantTested(two).toString(), runFinished(REPORT).toString()) }))
    }

    @Test
    fun `a final report with a Pending mutant fails`() {
        assertFailsWith(ContractRule.REPORT_SCHEMA, FakeAdapter(events = { listOf(runFinished(REPORT).toString()) }, report = { report("2", mutant("1", 1, "Pending")) }))
    }

    @Test
    fun `a report failing the pinned schema fails with the schema error`() {
        val result = check(FakeAdapter(report = { report().also { it.remove("thresholds") } }))
        assertTrue(result.failures.any { it.rule == ContractRule.REPORT_SCHEMA && "thresholds" in it.message }, result.findings.toString())
    }

    @Test
    fun `a report file key with a backslash fails`() {
        val broken = report().also { val files = it["files"] as ObjectNode; files.set<ObjectNode>("lib\\a.dart", files.remove(ProtocolFixtures.FILE)) }
        assertFailsWith(ContractRule.REPORT_SCHEMA, FakeAdapter(events = { listOf(runFinished(REPORT).toString()) }, report = { broken }))
    }

    @Test
    fun `a location past the file's last line fails`() {
        assertFailsWith(ContractRule.REPORT_LOCATION, FakeAdapter(events = { listOf(runFinished(REPORT).toString()) }, report = { report("2", mutant("1", 40, "Killed")) }))
    }

    @Test
    fun `a run without runFinished fails`() {
        assertFailsWith(ContractRule.RUN_FINISHED, FakeAdapter(events = { healthyEvents().dropLast(1) }))
    }

    @Test
    fun `declaring liveEvents without emitting mutantTested fails`() {
        assertFailsWith(ContractRule.LIVE_EVENTS, FakeAdapter(events = { listOf(runFinished(REPORT).toString()) }))
    }

    @Test
    fun `emitting mutantTested without declaring liveEvents passes with a warning`() {
        root.source()
        val result = check(FakeAdapter(capabilities = setOf(Capability.STABLE_IDS)))
        assertTrue(result.passed)
        assertTrue(result.findings.any { it.rule == ContractRule.LIVE_EVENTS && it.severity == Severity.WARNING })
    }

    @Test
    fun `declaring stableIds with ids that change between runs fails`() {
        val (one, two) = ProtocolFixtures.defaultMutants()
        val renamed = { run: Int -> report("2", one.deepCopy().put("id", "${run}a"), two.deepCopy().put("id", "${run}b")) }
        assertFailsWith(ContractRule.STABLE_IDS, FakeAdapter(capabilities = setOf(Capability.STABLE_IDS), events = { listOf(runFinished(REPORT).toString()) }, report = renamed))
    }

    @Test
    fun `ids that change between runs pass without stableIds`() {
        root.source()
        val (one, two) = ProtocolFixtures.defaultMutants()
        val renamed = { run: Int -> report("2", one.deepCopy().put("id", "${run}a"), two.deepCopy().put("id", "${run}b")) }
        assertTrue(check(FakeAdapter(capabilities = emptySet(), events = { listOf(runFinished(REPORT).toString()) }, report = renamed)).passed)
    }

    @Test
    fun `a mutatesInPlace adapter that leaves a target changed fails`() {
        val file = root.source()
        assertFailsWith(ContractRule.IN_PLACE_RESTORE, FakeAdapter(mutatesInPlace = true, duringRun = { file.writeText("mutated") }))
    }

    @Test
    fun `a mutatesInPlace adapter that restores in cleanup still fails the after-run check`() {
        val file = root.source()
        val original = file.readText()
        val result = check(FakeAdapter(mutatesInPlace = true, duringRun = { file.writeText("mutated") }, onCleanup = { file.writeText(original) }))
        assertTrue(result.failures.any { it.rule == ContractRule.IN_PLACE_RESTORE && "after run" in it.message }, result.findings.toString())
    }

    @Test
    fun `a mutatesInPlace adapter that restores its files passes`() {
        val file = root.source()
        val original = file.readText()
        assertTrue(check(FakeAdapter(mutatesInPlace = true, duringRun = { file.writeText("mutated"); file.writeText(original) })).passed)
    }

    @Test
    fun `an unsupported protocolVersion is rejected naming both versions`() {
        val events = healthyEvents().map { withProtocolVersion(it, ProtocolSchema.protocolVersion + 1) }
        val result = check(FakeAdapter(events = { events }))
        val finding = result.failures.single { it.rule == ContractRule.PROTOCOL_VERSION }
        assertTrue("${ProtocolSchema.protocolVersion + 1}" in finding.message && "${ProtocolSchema.protocolVersion}" in finding.message, finding.message)
    }

    @Test
    fun `an unknown event type is a warning, not a failure`() {
        root.source()
        val result = check(FakeAdapter(events = { listOf("""{"type":"heartbeat"}""") + healthyEvents() }))
        assertTrue(result.passed)
        assertTrue(result.findings.any { it.rule == ContractRule.UNKNOWN_EVENT_TYPE && it.severity == Severity.WARNING })
    }

    @Test
    fun `no test drives the contract suite with this repo's config before the dart_mutant adapter exists`() {
        // The committed config's run argv passes run.sh flags (--events, --timeout) that run.sh does not have yet.
        val testRoot = Path.of("src/test/kotlin")
        val offenders = Files.walk(testRoot).use { paths ->
            paths.filter { it.toString().endsWith(".kt") }.filter {
                val text = it.readText()
                "ContractSuite()" in text && ".mutation-controller" + ".json" in text
            }.toList()
        }
        assertEquals(emptyList<Path>(), offenders)
    }

    private companion object {
        const val REPORT = "\$REPORT"
    }
}

private fun withProtocolVersion(line: String, version: Int): String =
    (ConfigJson.read(line) as ObjectNode).put("protocolVersion", version).toString()
