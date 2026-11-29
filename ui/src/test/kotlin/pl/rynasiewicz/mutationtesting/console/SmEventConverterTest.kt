package pl.rynasiewicz.mutationtesting.console

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import pl.rynasiewicz.mutationtesting.config.Display
import pl.rynasiewicz.mutationtesting.config.Grouping
import pl.rynasiewicz.mutationtesting.config.ReportStatus
import pl.rynasiewicz.mutationtesting.config.Results
import pl.rynasiewicz.mutationtesting.config.TreeOptions
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.ChangedLines
import pl.rynasiewicz.mutationtesting.controller.ControllerRun
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantResult
import pl.rynasiewicz.mutationtesting.controller.PartialReason
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import pl.rynasiewicz.mutationtesting.controller.RunResult
import pl.rynasiewicz.mutationtesting.controller.StdoutEventReader
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.Reconciler
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class SmEventConverterTest {
    private val events = mutableListOf<SmEvent>()

    private fun converter(workspace: Workspace = Workspace()) = SmEventConverter(workspace) { events += it }

    private fun mutant(id: String, status: String, file: String = ProtocolFixtures.FILE, line: Int = id.toIntOrNull() ?: 1, reason: String? = null): FileMutant {
        val node = ProtocolFixtures.mutant(id, line, status)
        reason?.let { node.put("statusReason", it) }
        return FileMutant(file, MutantResult.fromJson(node))
    }

    private fun report(vararg mutants: ObjectNode = ProtocolFixtures.defaultMutants()) = MutationReport.read(ProtocolFixtures.report("2", *mutants))

    private inline fun <reified T : SmEvent> of() = events.filterIsInstance<T>()

    private fun outputs() = of<SmEvent.Output>().map { it.text }

    @Test
    fun `the converter imports no IDE class`() {
        val source = Files.readString(Path.of("../core/src/main/kotlin/pl/rynasiewicz/mutationtesting/console/SmEventConverter.kt"))
        val imports = source.lines().filter { it.startsWith("import ") }
        assertTrue(imports.none { "com.intellij" in it || "jetbrains" in it }, imports.toString())
    }

    @Test
    fun `planReady builds root, file suite and mutant tests before any result`() {
        val c = converter()
        c.event(AdapterEvent.PlanReady(listOf(mutant("1", "Pending"), mutant("2", "Pending"))))
        assertEquals(SmEvent.TestCount(2), events[0])
        assertEquals(SmEvent.SuiteStarted("f:lib/a.dart", "0", "lib/a.dart", "mutant://lib/a.dart"), events[1])
        val tests = of<SmEvent.TestStarted>()
        assertEquals(listOf("m:1", "m:2"), tests.map { it.nodeId })
        assertTrue(tests.all { it.parentId == "f:lib/a.dart" })
        assertEquals(listOf("1", "2"), tests.map { it.metainfo })
        assertEquals("mutant://lib/a.dart:2:1", tests[1].location)
        assertTrue(of<SmEvent.TestFinished>().isEmpty())
    }

    @Test
    fun `mutantTested without mutantStarted goes straight to its result`() {
        val c = converter()
        c.event(AdapterEvent.MutantTested(mutant("1", "Killed")))
        assertEquals(listOf("m:1"), of<SmEvent.TestStarted>().map { it.nodeId })
        assertEquals(Display.PASSED, of<SmEvent.TestFinished>().single().display)
    }

    @Test
    fun `a started mutant with no result stays unfinished, never Survived`() {
        val c = converter()
        c.event(AdapterEvent.PlanReady(listOf(mutant("1", "Pending"))))
        c.event(AdapterEvent.MutantStarted("1"))
        c.finish(RunEnd.Incomplete)
        assertEquals(1, of<SmEvent.TestStarted>().size)
        assertTrue(of<SmEvent.TestFinished>().isEmpty())
        assertTrue(outputs().none { "Survived" in it })
    }

    @ParameterizedTest
    @CsvSource("Killed,PASSED", "Timeout,PASSED", "Survived,FAILED", "NoCoverage,FAILED", "CompileError,IGNORED", "RuntimeError,IGNORED", "Ignored,IGNORED")
    fun `each status maps through the default statusMap`(status: String, display: Display) {
        converter().event(AdapterEvent.MutantTested(mutant("1", status)))
        assertEquals(display, of<SmEvent.TestFinished>().single().display)
    }

    @Test
    fun `a remap changes the leaf state but not the score`() {
        val report = report(ProtocolFixtures.mutant("1", 1, "Killed"), ProtocolFixtures.mutant("2", 2, "RuntimeError"))
        val run = Reconciler.reconcile(emptyList(), report, sampled = false)
        converter().finish(RunEnd.Reconciled(run, invalid = false, sampleSize = null))
        val defaultScore = outputs().filter { it.startsWith("Mutation score") }
        events.clear()
        val remapped = Workspace(results = Results(statusMap = mapOf(ReportStatus.RuntimeError to Display.FAILED)))
        converter(remapped).finish(RunEnd.Reconciled(run, invalid = false, sampleSize = null))
        assertEquals(Display.FAILED, of<SmEvent.TestFinished>().single { it.nodeId == "m:2" }.display)
        assertEquals(defaultScore, outputs().filter { it.startsWith("Mutation score") })
        assertEquals(listOf("Mutation score: 100.00%, high"), defaultScore)
    }

    @Test
    fun `a leaf's output names status, reason, mutator, replacement and location`() {
        converter().event(AdapterEvent.MutantTested(mutant("2", "Survived", reason = "no test failed")))
        val out = of<SmEvent.TestFinished>().single().output
        listOf("Status: Survived", "Reason: no test failed", "Mutator: ArithmeticOperator", "Replacement: x", "Location: lib/a.dart:2:1-2:4")
            .forEach { assertTrue(it in out, "$it in $out") }
    }

    @Test
    fun `an Ignored leaf's message and output show the ignore's reason and source`() {
        val reason = "dispose has no observable effect (ignored by lib/a.dart:1)"
        converter().event(AdapterEvent.MutantTested(mutant("2", "Ignored", reason = reason)))
        val leaf = of<SmEvent.TestFinished>().single()
        assertEquals("Ignored: dispose has no observable effect [lib/a.dart:1]", leaf.message)
        listOf("Ignore reason: dispose has no observable effect", "Ignored by: lib/a.dart:1")
            .forEach { assertTrue(it in leaf.output, "$it in ${leaf.output}") }
    }

    @Test
    fun `an Ignored leaf whose reason names no source shows the reason whole`() {
        converter().event(AdapterEvent.MutantTested(mutant("2", "Ignored", reason = "generated code")))
        val leaf = of<SmEvent.TestFinished>().single()
        assertEquals("Ignored: generated code", leaf.message)
        assertFalse("Ignored by:" in leaf.output)
    }

    @Test
    fun `the legend claims caught only when passed holds Killed and Timeout alone`() {
        assertTrue("(the tests caught the mutant)" in converter().legend())
        val remapped = Workspace(results = Results(statusMap = mapOf(ReportStatus.Survived to Display.PASSED)))
        assertFalse("caught" in converter(remapped).legend())
    }

    @Test
    fun `the legend opens the pane and follows the statusMap`() {
        converter().start()
        assertEquals(
            "Mutation run: passed = Killed, Timeout (the tests caught the mutant); failed = Survived, NoCoverage; " +
                "ignored = CompileError, RuntimeError, Ignored.",
            outputs().single(),
        )
        events.clear()
        converter(Workspace(results = Results(statusMap = mapOf(ReportStatus.RuntimeError to Display.FAILED)))).start()
        assertTrue("failed = Survived, NoCoverage, RuntimeError;" in outputs().single())
    }

    @Test
    fun `a complete run prints the score and the covered-code score`() {
        val report = report(ProtocolFixtures.mutant("1", 1, "Killed"), ProtocolFixtures.mutant("2", 2, "NoCoverage"), ProtocolFixtures.mutant("3", 3, "Survived"))
        converter().finish(RunEnd.Reconciled(Reconciler.reconcile(emptyList(), report, false), invalid = false, sampleSize = null))
        assertTrue("Mutation score: 33.33%, low" in outputs())
        assertTrue("Score on covered code: 50.00%" in outputs())
    }

    @Test
    fun `a warning event is printed to the run console with its source`() {
        converter().event(AdapterEvent.Warning("rule matches no mutant", "mutation-ignore.json#0"))
        converter().event(AdapterEvent.Warning("not valid JSON", null))
        assertEquals(listOf("Warning: mutation-ignore.json#0: rule matches no mutant", "Warning: not valid JSON"), outputs())
    }

    @Test
    fun `a flakyTests event is printed once, and an empty one prints nothing`() {
        converter().event(AdapterEvent.FlakyTests(listOf("b", "a")))
        converter().event(AdapterEvent.FlakyTests(emptyList()))
        assertEquals(listOf("Flaky tests: a, b"), outputs())
    }

    @Test
    fun `a flaky test sent as an event and a legacy warning prints once, in either order`() {
        val c = converter()
        c.event(AdapterEvent.FlakyTests(listOf("t: a")))
        c.event(AdapterEvent.Warning("flaky test: t: a", null))
        c.event(AdapterEvent.Warning("flaky test: t: b", null))
        c.event(AdapterEvent.FlakyTests(listOf("t: b", "t: c")))
        c.event(AdapterEvent.FlakyTests(listOf("t: c")))
        assertEquals(listOf("Flaky tests: t: a", "Warning: flaky test: t: b", "Flaky tests: t: c"), outputs())
    }

    @Test
    fun `an empty denominator prints no score`() {
        val report = report(ProtocolFixtures.mutant("1", 1, "CompileError"))
        converter().finish(RunEnd.Reconciled(Reconciler.reconcile(emptyList(), report, false), invalid = false, sampleSize = null))
        assertTrue("Mutation score: no score" in outputs())
    }

    @Test
    fun `a sampled run is labelled`() {
        converter().finish(RunEnd.Reconciled(Reconciler.reconcile(emptyList(), report(), true), invalid = false, sampleSize = 30))
        assertTrue(SmEvent.RootLabel("sampled") in events)
        assertTrue("Mutation score: 50.00% (sampled, 30 mutants), low" in outputs(), outputs().toString())
    }

    @Test
    fun `runFinished patches the event tree with the report's results`() {
        val c = converter()
        c.event(AdapterEvent.PlanReady(listOf(mutant("3", "Pending"))))
        val tested = listOf(mutant("1", "Survived"), mutant("9", "Killed"))
        tested.forEach { c.event(AdapterEvent.MutantTested(it)) }
        val all = listOf(AdapterEvent.PlanReady(listOf(mutant("3", "Pending")))) + tested.map { AdapterEvent.MutantTested(it) }
        // Report: 1 Killed (disagrees), 2 Survived (report only), 3 Killed (unfinished live), 9 missing (lost).
        val report = report(ProtocolFixtures.mutant("1", 1, "Killed"), ProtocolFixtures.mutant("2", 2, "Survived"), ProtocolFixtures.mutant("3", 3, "Killed"))
        val run = Reconciler.reconcile(all, report, sampled = false)
        events.clear()
        c.finish(RunEnd.Reconciled(run, invalid = false, sampleSize = null))
        val started = of<SmEvent.TestStarted>().associateBy { it.nodeId }
        val results = of<SmEvent.TestFinished>().associateBy { it.nodeId }
        assertEquals(setOf("m:2", "m:1:report"), started.keys)
        assertEquals("ArithmeticOperator @1:1 -> x (final report)", started.getValue("m:1:report").name)
        assertEquals("1", started.getValue("m:1:report").metainfo)
        assertEquals(Display.PASSED, results.getValue("m:1:report").display)
        assertEquals(Display.FAILED, results.getValue("m:2").display)
        assertEquals(Display.PASSED, results.getValue("m:3").display)
        assertTrue("lost" in of<SmEvent.TestOutput>().single { it.nodeId == "m:9" }.text)
        assertTrue("Events and report disagree on 3 mutants: 1 lost, 1 added, 1 changed" in outputs(), outputs().toString())
        assertTrue("Superseded by the final report: Killed" in of<SmEvent.TestOutput>().single { it.nodeId == "m:1" }.text)
        assertTrue(outputs().any { it.startsWith("The final report superseded 1 live result") }, outputs().toString())
        assertEquals(SmEvent.TestCount(5), of<SmEvent.TestCount>().single())
    }

    @Test
    fun `an agreeing report leaves the live tree untouched`() {
        val c = converter()
        val tested = ProtocolFixtures.defaultMutants().map { AdapterEvent.MutantTested(FileMutant(ProtocolFixtures.FILE, MutantResult.fromJson(it))) }
        tested.forEach(c::event)
        events.clear()
        c.finish(RunEnd.Reconciled(Reconciler.reconcile(tested, report(), false), invalid = false, sampleSize = null))
        assertTrue(of<SmEvent.TestStarted>().isEmpty() && of<SmEvent.TestFinished>().isEmpty() && of<SmEvent.TestOutput>().isEmpty())
    }

    @Test
    fun `a lost mutant that never finished is finished as lost`() {
        val c = converter()
        val plan = AdapterEvent.PlanReady(listOf(mutant("9", "Pending")))
        c.event(plan)
        c.finish(RunEnd.Reconciled(Reconciler.reconcile(listOf(plan), report(), false), invalid = false, sampleSize = null))
        assertTrue("lost" in of<SmEvent.TestFinished>().single { it.nodeId == "m:9" }.message)
    }

    @Test
    fun `a run without runFinished keeps its event tree marked partial with no score`() {
        val c = converter()
        val tested = AdapterEvent.MutantTested(mutant("1", "Killed"))
        c.event(tested)
        c.finish(RunEnd.Reconciled(Reconciler.reconcile(listOf(tested), null, false), invalid = false, sampleSize = null))
        assertTrue(of<SmEvent.TestFinished>().size == 1)
        assertTrue(SmEvent.RootLabel("partial") in events)
        assertTrue(outputs().none { it.startsWith("Mutation score") })
        assertTrue("Partial run: no score" in outputs())
    }

    @Test
    fun `a partial run says why it stopped`() {
        fun finishedWith(outcome: RunOutcome): List<String> {
            events.clear()
            val tested = AdapterEvent.MutantTested(mutant("1", "Killed"))
            val converter = converter()
            converter.event(tested)
            val reconciled = Reconciler.reconcile(listOf(tested), null, false)
            converter.finish(MutationRunState.end(ControllerRun(RunResult(outcome, listOf(tested), invalid = false), reconciled, null), null))
            return outputs()
        }
        assertTrue("Partial run: no score. The adapter said: 3 mutant(s) left Pending" in finishedWith(RunOutcome.Partial(PartialReason.ADAPTER_REPORTED, 0, "r.json", "3 mutant(s) left Pending")))
        assertTrue("Run cancelled: no score" in finishedWith(RunOutcome.Partial(PartialReason.CANCELLED, null)))
        assertTrue("Run timed out: no score" in finishedWith(RunOutcome.Partial(PartialReason.TIMED_OUT, null)))
        assertTrue("The adapter ended without finishing the run (exit 3): no score" in finishedWith(RunOutcome.Partial(PartialReason.CRASHED, 3)))
    }

    @Test
    fun `a stopped run with no result also says why`() {
        val result = ControllerRun(RunResult(RunOutcome.Partial(PartialReason.TIMED_OUT, null), emptyList(), invalid = false), null, null)
        assertEquals(RunEnd.Stopped("Run timed out: no score"), MutationRunState.end(result, null))
        converter().finish(RunEnd.Stopped("Run timed out: no score"))
        assertTrue(SmEvent.RootLabel("partial") in events)
        assertTrue("Run timed out: no score" in outputs())
    }

    @Test
    fun `a diff run that cannot tell which source its changed tests cover is labelled as having no score`() {
        for (reason in ChangedLines.NO_SCORE_REASONS) {
            val result = ControllerRun(RunResult(RunOutcome.ConfigProblem(reason), emptyList(), invalid = false), null, null, skipped = reason)
            val end = MutationRunState.end(result, null, "lib", "main") as RunEnd.Skipped
            assertEquals(TESTS_CHANGED_NO_SCORE, end.label)
            events.clear()
            converter().finish(end)
            assertEquals(listOf("tests changed, no score"), of<SmEvent.RootLabel>().map { it.text })
        }
    }

    @Test
    fun `an invalid run is marked invalid with no score`() {
        converter().finish(RunEnd.Reconciled(Reconciler.reconcile(emptyList(), report(), false), invalid = true, sampleSize = null))
        assertTrue(SmEvent.RootLabel("invalid") in events)
        assertTrue(outputs().none { it.startsWith("Mutation score") })
    }

    @Test
    fun `a rejected report shows the schema error and no score`() {
        converter().finish(RunEnd.Rejected("/files missing"))
        assertTrue(SmEvent.RootLabel("report rejected") in events)
        assertTrue(outputs().any { "/files missing" in it })
        assertTrue("No score" in outputs())
    }

    @Test
    fun `a run that never started is not labelled partial`() {
        converter().finish(RunEnd.NotStarted)
        assertTrue(of<SmEvent.RootLabel>().isEmpty())
        assertTrue("No score" in outputs())
    }

    @Test
    fun `end maps outcomes that never reached run to NotStarted`() {
        for (outcome in listOf(RunOutcome.Busy, RunOutcome.ConfigProblem("x"), RunOutcome.PrepareFailed(2))) {
            val result = ControllerRun(RunResult(outcome, emptyList(), invalid = false), null, null)
            assertEquals(RunEnd.NotStarted, MutationRunState.end(result, null), outcome.toString())
        }
    }

    @Test
    fun `a skipped diff run is neither a config problem nor a missing score`() {
        val outcome = RunOutcome.ConfigProblem("nothing changed")
        val result = ControllerRun(RunResult(outcome, emptyList(), invalid = false), null, null, skipped = "nothing changed")
        val sentence = "No changed lines in lib since main; nothing to mutate."
        assertEquals(RunEnd.Skipped(sentence), MutationRunState.end(result, null, "lib", "main"))
        assertEquals(null, MutationRunState.problem(result))
        converter().finish(RunEnd.Skipped(sentence))
        assertTrue("No score" !in outputs())
        assertEquals(listOf("nothing to mutate"), of<SmEvent.RootLabel>().map { it.text })
        assertTrue(sentence in outputs())
    }

    @Test
    fun `a skipped diff run with changes outside the workspace names how many`() {
        val outcome = RunOutcome.ConfigProblem("nothing changed")
        val result = ControllerRun(RunResult(outcome, emptyList(), invalid = false), null, null, skipped = "nothing changed", outside = 3)
        val end = MutationRunState.end(result, null, "lib", "main") as RunEnd.Skipped
        assertTrue("(3 files changed outside this workspace)" in end.reason, end.reason)
    }

    @Test
    fun `a diff run where only tests changed says so with the base`() {
        val outcome = RunOutcome.ConfigProblem(ChangedLines.ONLY_TESTS_CHANGED)
        val result = ControllerRun(RunResult(outcome, emptyList(), invalid = false), null, null, skipped = ChangedLines.ONLY_TESTS_CHANGED)
        val end = MutationRunState.end(result, null, "lib", "main")
        assertEquals(RunEnd.Skipped("Only tests changed since main; no mutants on changed lines."), end)
    }

    @Test
    fun `directory grouping nests file suites under their directory`() {
        val c = converter(Workspace(tree = TreeOptions(grouping = Grouping.DIRECTORY)))
        c.event(AdapterEvent.MutantTested(mutant("1", "Killed", file = "lib/x/a.dart")))
        c.event(AdapterEvent.MutantTested(mutant("2", "Killed", file = "lib/x/b.dart")))
        c.event(AdapterEvent.MutantTested(mutant("3", "Killed", file = "top.dart")))
        val suites = of<SmEvent.SuiteStarted>()
        assertEquals(listOf("d:lib/x", "f:lib/x/a.dart", "f:lib/x/b.dart", "f:top.dart"), suites.map { it.nodeId })
        assertEquals(listOf("0", "d:lib/x", "d:lib/x", "0"), suites.map { it.parentId })
        assertEquals("a.dart", suites[1].name)
    }

    @Test
    fun `file grouping puts every file suite under the root`() {
        val c = converter(Workspace(tree = TreeOptions(grouping = Grouping.FILE)))
        c.event(AdapterEvent.MutantTested(mutant("1", "Killed", file = "lib/x/a.dart")))
        assertEquals(listOf(SmEvent.SuiteStarted("f:lib/x/a.dart", "0", "lib/x/a.dart", "mutant://lib/x/a.dart")), of<SmEvent.SuiteStarted>())
    }

    @Test
    fun `noise lines reach the pane only after output noisePatterns`() {
        val c = converter()
        val reader = StdoutEventReader(null, listOf("^Downloading"), c)
        reader.feed("Downloading x\nreal line\n")
        reader.finish()
        assertEquals(listOf("real line"), outputs())
    }

    @Test
    fun `suites are closed when the run ends`() {
        val c = converter()
        c.event(AdapterEvent.MutantTested(mutant("1", "Killed")))
        c.finish(RunEnd.Incomplete)
        assertEquals(listOf("f:lib/a.dart"), of<SmEvent.SuiteFinished>().map { it.nodeId })
    }

    @Test
    fun `6,500 mutants convert without blocking`() {
        val plan = (1..6500).map { mutant("$it", "Pending", file = "lib/f${it % 100}.dart", line = 1) }
        val count = CompletableFuture.supplyAsync {
            var n = 0
            val c = SmEventConverter(Workspace()) { n++ }
            c.event(AdapterEvent.PlanReady(plan))
            plan.forEach { c.event(AdapterEvent.MutantTested(FileMutant(it.file, it.mutant.copy(status = pl.rynasiewicz.mutationtesting.controller.MutantStatus.Survived)))) }
            c.finish(RunEnd.Incomplete)
            n
        }.get(5, TimeUnit.SECONDS)
        assertTrue(count > 13000)
    }
}
