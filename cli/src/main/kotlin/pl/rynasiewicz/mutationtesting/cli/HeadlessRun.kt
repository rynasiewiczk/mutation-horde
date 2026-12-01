package pl.rynasiewicz.mutationtesting.cli

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.ConfigSchema
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.AdapterDescription
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.CancelToken
import pl.rynasiewicz.mutationtesting.controller.CaptureOutcome
import pl.rynasiewicz.mutationtesting.controller.ChangedLines
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.ControllerRun
import pl.rynasiewicz.mutationtesting.controller.DiffBaseException
import pl.rynasiewicz.mutationtesting.controller.GitCancelledException
import pl.rynasiewicz.mutationtesting.controller.DescribeCache
import pl.rynasiewicz.mutationtesting.controller.EditorLock
import pl.rynasiewicz.mutationtesting.controller.EntryPoint
import pl.rynasiewicz.mutationtesting.controller.FlakyNames
import pl.rynasiewicz.mutationtesting.controller.Fingerprint
import pl.rynasiewicz.mutationtesting.controller.GitChangedLines
import pl.rynasiewicz.mutationtesting.controller.GitRunner
import pl.rynasiewicz.mutationtesting.controller.JavaProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.MutationRunController
import pl.rynasiewicz.mutationtesting.controller.PartialReason
import pl.rynasiewicz.mutationtesting.controller.ProcessGitRunner
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.controller.RunObserver
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import pl.rynasiewicz.mutationtesting.controller.RelatedSources
import pl.rynasiewicz.mutationtesting.controller.RerunTarget
import pl.rynasiewicz.mutationtesting.controller.RerunTests
import pl.rynasiewicz.mutationtesting.controller.ReuseRequest
import pl.rynasiewicz.mutationtesting.controller.ReuseWiring
import pl.rynasiewicz.mutationtesting.controller.RunFingerprint
import pl.rynasiewicz.mutationtesting.controller.RunMode
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import pl.rynasiewicz.mutationtesting.controller.RunSpec
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.controller.UsedTests
import pl.rynasiewicz.mutationtesting.controller.Watch
import pl.rynasiewicz.mutationtesting.decoration.DocumentRanges
import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTests
import pl.rynasiewicz.mutationtesting.discovery.TestSelection
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.MutantKeys
import pl.rynasiewicz.mutationtesting.history.RecordResult
import pl.rynasiewicz.mutationtesting.protocol.ProtocolSchema
import pl.rynasiewicz.mutationtesting.report.MutationReport
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** The parsed arguments of `run`. */
data class HeadlessOptions(
    val workspace: String,
    val target: String,
    val breakAt: Int?,
    val coveredScore: Boolean?,
    val reportOut: Path?,
    /** A diff run: only lines changed against the merge-base with this ref are mutated. */
    val since: String? = null,
    /** The Diff gate: most undetected mutants a diff run may leave on its changed lines. */
    val maxSurvivors: Int? = null,
    /** Reuse earlier results for files whose inputs are unchanged (ADR 0030); off unless asked for. */
    val reuse: Boolean = false,
    /** The baseline the run is ratcheted against: a run id or `latest-full`. */
    val ratchet: String? = null,
    /** Most points the whole-run score may lose against the baseline. */
    val maxDrop: Double? = null,
    /** Least fraction (0 to 1) of this run's mutants the baseline must share for the ratchet to compare. */
    val minOverlap: Double? = null,
    /** Most stable mutants that may survive in this run without being in the baseline. */
    val maxNewSurvivors: Int? = null,
) {
    companion object {
        const val WORKSPACE = "--workspace"
        const val TARGET = "--target"
        const val BREAK = "--break"
        const val COVERED_SCORE = "--covered-score"
        const val REPORT_OUT = "--report-out"
        const val SINCE = "--since"
        const val MAX_SURVIVORS = "--max-survivors"
        const val REUSE = "--reuse"
        const val RATCHET = "--ratchet"
        const val MAX_DROP = "--max-drop"
        const val MIN_OVERLAP = "--min-overlap"
        const val MAX_NEW_SURVIVORS = "--max-new-survivors"
        private const val MAX_BREAK = 100

        /** The least overlap a ratchet compares at when `--min-overlap` is not given. */
        const val DEFAULT_MIN_OVERLAP = 0.5

        /** Throws [IllegalArgumentException] with a one-line message for anything the command cannot run with. */
        fun parse(args: List<String>): HeadlessOptions {
            val values = mutableMapOf<String, String>()
            var covered: Boolean? = null
            var reuse: Boolean? = null
            var i = 0
            while (i < args.size) {
                when (val arg = args[i]) {
                    COVERED_SCORE -> covered = true
                    "$COVERED_SCORE=true" -> covered = true
                    "$COVERED_SCORE=false" -> covered = false
                    REUSE -> reuse = true
                    WORKSPACE, TARGET, BREAK, REPORT_OUT, SINCE, MAX_SURVIVORS, RATCHET, MAX_DROP, MIN_OVERLAP, MAX_NEW_SURVIVORS -> {
                        require(i + 1 < args.size) { "$arg needs a value" }
                        values[arg] = args[++i]
                    }
                    else -> throw IllegalArgumentException("unknown option: $arg")
                }
                i++
            }
            val breakAt = values[BREAK]?.let {
                it.toIntOrNull()?.takeIf { n -> n in 0..MAX_BREAK } ?: throw IllegalArgumentException("$BREAK must be a whole number from 0 to $MAX_BREAK")
            }
            val maxSurvivors = values[MAX_SURVIVORS]?.let {
                it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: throw IllegalArgumentException("$MAX_SURVIVORS must be a whole number, 0 or more")
            }
            val maxDrop = values[MAX_DROP]?.let {
                it.toDoubleOrNull()?.takeIf { n -> n.isFinite() && n >= 0 } ?: throw IllegalArgumentException("$MAX_DROP must be a number of points, 0 or more")
            }
            val givenOverlap = values[MIN_OVERLAP]?.let {
                it.toDoubleOrNull()?.takeIf { n -> n in 0.0..1.0 } ?: throw IllegalArgumentException("$MIN_OVERLAP must be a fraction from 0 to 1")
            }
            val maxNewSurvivors = values[MAX_NEW_SURVIVORS]?.let {
                it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: throw IllegalArgumentException("$MAX_NEW_SURVIVORS must be a whole number, 0 or more")
            }
            require(maxNewSurvivors == null || values[RATCHET] != null) { "$MAX_NEW_SURVIVORS needs $RATCHET" }
            require(givenOverlap == null || values[RATCHET] != null) { "$MIN_OVERLAP needs $RATCHET" }
            require(maxDrop == null || values[RATCHET] != null) { "$MAX_DROP needs $RATCHET" }
            require(maxDrop == null || values[SINCE] == null) { "$MAX_DROP compares whole-run scores; a $SINCE run covers only its changed lines" }
            require(values[RATCHET] == null || values[RATCHET]!!.isNotBlank() && !values[RATCHET]!!.startsWith("-")) { "$RATCHET needs a run id or ${RatchetDecision.LATEST_FULL}" }
            require(values[SINCE] == null || breakAt == null) { "$BREAK gates a full run's score; a $SINCE run gates on $MAX_SURVIVORS" }
            require(reuse != true || values[SINCE] == null) { "$REUSE does not apply to a $SINCE run: a diff run never reuses or is reused" }
            require(maxSurvivors == null || values[SINCE] != null) { "$MAX_SURVIVORS gates a $SINCE run; a full run gates on $BREAK" }
            val minOverlap = givenOverlap ?: DEFAULT_MIN_OVERLAP.takeIf { values[RATCHET] != null }
            return HeadlessOptions(
                workspace = requireNotNull(values[WORKSPACE]) { "$WORKSPACE is required" },
                target = requireNotNull(values[TARGET]) { "$TARGET is required" },
                breakAt = breakAt,
                coveredScore = covered,
                reportOut = values[REPORT_OUT]?.let(Path::of),
                maxSurvivors = maxSurvivors,
                since = values[SINCE]?.also { require(it.isNotBlank() && !it.startsWith("-")) { "$SINCE needs a base ref, not '$it'" } },
                reuse = ReuseWiring.wanted(EntryPoint.CLI, explicit = reuse),
                ratchet = values[RATCHET],
                maxDrop = maxDrop,
                minOverlap = minOverlap,
                maxNewSurvivors = maxNewSurvivors,
            )
        }
    }
}

/**
 * The IDE's run without the IDE: the same [MutationRunController] and [HistoryStore], so a stored run is the one
 * the plugin would have stored. Returns the process exit code (ADR 0029); never calls `exitProcess`.
 */
class HeadlessRun(
    private val projectRoot: Path,
    private val out: PrintStream,
    private val err: PrintStream,
    private val launcher: ProcessLauncher = JavaProcessLauncher(),
    private val env: (String) -> String? = System::getenv,
    private val git: GitRunner? = null,
) {
    private class Prepared(val fingerprint: RunFingerprint, val usedTests: Map<String, List<String>>?, val reuse: ReuseRequest?, val closures: Map<String, String>?)

    private object NoLock : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private inner class Printer : RunObserver {
        private val flakyShown = mutableSetOf<String>()

        /** A flaky test is warned about once, whether it came as a `flakyTests` event, the legacy warning or both. */
        override fun event(event: AdapterEvent) {
            when (event) {
                is AdapterEvent.Warning -> {
                    val flaky = FlakyNames.legacyName(event.message)
                    if (flaky == null || flakyShown.add(flaky)) err.println("warning: ${event.message}")
                }
                is AdapterEvent.FlakyTests -> event.names.distinct().filter(flakyShown::add).forEach { err.println("warning: flaky test: $it") }
                else -> Unit
            }
        }
        override fun output(line: String) = out.println(line)
        override fun warning(message: String) = err.println("warning: $message")
    }

    fun run(options: HeadlessOptions, cancel: CancelToken = CancelToken()): Int {
        var events: Path? = null
        var report: Path? = null
        try {
            val load = ConfigLoader.load(projectRoot, emptyList())
            val config = load.config ?: return usage(load.errors.joinToString("\n") { "${it.pointer}: ${it.message}".trim(' ', ':') })
            load.merged?.let(ConfigSchema::warnings)?.forEach { err.println("warning: ${it.pointer}: ${it.message}") }
            val workspace = config.workspaces.orEmpty().firstOrNull { it.name == options.workspace }
                ?: return usage("unknown workspace '${options.workspace}'; the config has: ${config.workspaces.orEmpty().joinToString { it.name.orEmpty() }}")
            val adapter = workspace.adapter?.takeIf { it.run != null }
            if (adapter == null) return usage("workspace '${options.workspace}' declares no adapter run command")
            val root = projectRoot.resolve(workspace.root.orEmpty()).toAbsolutePath().normalize()
            val targetFiles = targetFiles(root, options.target)
            if (adapter.mutatesInPlace == true && targetFiles.isEmpty()) {
                return usage("target '${options.target}' names no file under $root, and the adapter mutates in place")
            }
            val changed = options.since?.let { GitChangedLines.compute(root, it, git ?: ProcessGitRunner(isCancelled = { cancel.cancelled })) }
            if (changed != null && changed.isEmpty) {
                out.println(ChangedLines.skipSentence(ChangedLines.NOTHING_CHANGED, options.target, options.since.orEmpty(), changed.outside))
                return GateDecision.PASS
            }
            val selection = selectTests(workspace, root, options.target)
            if (selection.tests.isEmpty()) return usage("No related tests for ${options.target}: nothing to run")
            val thresholds = (workspace.results?.thresholds ?: Thresholds()).withOverrides(options.breakAt, options.coveredScore)
            val storage = workspace.storage
            val reports = root.resolve(storage?.reports ?: return usage("workspace '${options.workspace}' declares no storage.reports"))
            val history = HistoryStore(reports, workspace.name.orEmpty(), storage)
            // Resolved before the run, so latest-full never names the run about to be stored.
            val baseline = options.ratchet?.let { RatchetDecision.resolveBaseline(it, options.target, history.load().entries) }
            val commands = CommandRunner(launcher, RunSlots(), NoLock)
            val eventsFile = Files.createTempFile("mutation-events", ".jsonl").also { events = it }
            val reportFile = Files.createTempFile("mutation-report", ".json").also { report = it }.also(Files::delete)
            // A diff run is never sampled: it would be gated as complete.
            val sample = workspace.defaults?.sample?.takeIf { changed == null && Capability.SAMPLE in adapter.capabilities.orEmpty() }
            val context = RunContext(
                workspaceRoot = root,
                variables = variables(workspace, options.target, selection.tests, sample, eventsFile, reportFile),
                env = env,
                targetFiles = targetFiles,
                journal = reports.resolve(workspace.name + ".journal"),
            )
            val printer = Printer()
            // The same preparation as the IDE run; a diff run is a subset that never reuses or is reused, so it skips it.
            val prepared = if (changed == null) {
                val reuse = options.reuse && ReuseWiring.listsImports(commands, workspace, printer)
                val described = ReuseWiring.described(DescribeCache(), workspace, root, fresh = reuse) { commands.describe(it, context, printer) }
                described.problem?.let { printer.output("The run fingerprint is untracked: $it") }
                val fingerprint = Fingerprint.of(workspace, projectRoot, described.keys, ProtocolSchema.protocolVersion, Os.current(), root)
                val fileKeys = targetFiles.map { root.relativize(it.toAbsolutePath()).joinToString("/") }
                val discovery = discovery(workspace, root)
                val allTests = DefaultDiscovery.testSet(workspace, root).second
                val used = UsedTests.ofRun(selection.restricted, Capability.TEST_SELECTION in adapter.capabilities.orEmpty(), selection.provenance, allTests)
                val files = ReuseWiring.inputs(commands, workspace, context, printer, fileKeys, { discovery.select(it).tests.toSet() }, used?.keys, { Watch.hashFiles(root, it) }, announce = options.reuse)
                Prepared(fingerprint, used, ReuseWiring.request(reuse && ReuseWiring.known(files), ReuseWiring.current(workspace, root, fingerprint.keys, allTests), files), ReuseWiring.closures(files))
            } else null
            // A diff run skips describe, which is also where the adapter's version is read; a descriptor that needs one still gets it.
            val diffVersion = if (changed != null && adapter.minAdapterVersion != null) {
                ReuseWiring.described(DescribeCache(), workspace, root, fresh = false) { commands.describe(it, context, printer) }.keys[AdapterDescription.ADAPTER_VERSION]
            } else null
            val mode = when {
                changed != null -> RunMode.Diff(changed, relatedSources(workspace, root))
                else -> RunMode.Full(sample, prepared?.reuse, prepared?.closures)
            }
            val spec = RunSpec(
                workspace, options.target, context, mode, testsRestricted = selection.restricted, fingerprint = prepared?.fingerprint,
                usedTests = prepared?.usedTests, narrowed = false,
                adapterVersion = if (changed != null) diffVersion else prepared?.fingerprint?.keys?.get(AdapterDescription.ADAPTER_VERSION),
            )
            val result = MutationRunController(commands).run(spec, printer, history, cancel)
            val flaky = FlakyNames.of(result.run.events).toSet()
            val confirm = { entry: HistoryEntry, keys: List<String> -> confirmSurvivors(workspace, history, entry, baseline, keys, context, commands, printer, cancel, flaky) }
            return verdict(result, thresholds, options, cancel, history, baseline, confirm)
        } catch (e: GitCancelledException) {
            return EXIT_INTERRUPTED
        } catch (e: DiffBaseException) {
            return usage(e.message.orEmpty())
        } catch (e: Exception) {
            return crash(e.toString())
        } finally {
            events?.let(Files::deleteIfExists)
            report?.let(Files::deleteIfExists)
        }
    }

    private fun verdict(result: ControllerRun, thresholds: Thresholds, options: HeadlessOptions, cancel: CancelToken, history: HistoryStore, baseline: HistoryEntry?, confirm: (HistoryEntry, List<String>) -> Confirmation): Int {
        if (cancel.cancelled) return EXIT_INTERRUPTED
        result.skipped?.let {
            out.println(ChangedLines.skipSentence(it, options.target, options.since.orEmpty(), result.outside))
            return if (it in ChangedLines.NO_SCORE_REASONS) GateDecision.NO_SCORE else GateDecision.PASS
        }
        when (val outcome = result.run.outcome) {
            // A non-zero exit after runFinished is treated as partial, whatever the report says.
            is RunOutcome.Finished -> if (outcome.exitCode != 0) return incomplete("the adapter exited with ${outcome.exitCode} after finishing the run")
            is RunOutcome.Partial -> return when (outcome.reason) {
                PartialReason.CANCELLED -> EXIT_INTERRUPTED
                // A non-zero exit means the adapter broke; a clean exit without runFinished is an unfinished run.
                PartialReason.CRASHED ->
                    if (outcome.exitCode == 0) incomplete("the adapter exited without finishing the run")
                    else crash("the adapter ended without finishing the run (exit ${outcome.exitCode})")
                PartialReason.TIMED_OUT -> incomplete("the run timed out")
                PartialReason.ADAPTER_REPORTED -> incomplete("the adapter reported a partial run" + outcome.detail?.let { ": $it" }.orEmpty())
            }
            is RunOutcome.PrepareFailed -> return crash("prepare failed with exit ${outcome.exitCode}")
            is RunOutcome.ConfigProblem -> return crash(outcome.message)
            RunOutcome.Busy -> return crash("the workspace is already running")
        }
        val stored = result.record as? RecordResult.Stored
            ?: return crash("the run was not stored: ${(result.record as? RecordResult.Skipped)?.reason ?: "no record"}")
        val reconciled = result.reconciled ?: return crash("the run produced no report")
        options.reportOut?.let { target ->
            target.toAbsolutePath().parent?.let(Files::createDirectories)
            Files.copy(history.reportPath(stored.entry), target, StandardCopyOption.REPLACE_EXISTING)
        }
        val metrics = reconciled.metrics ?: return incomplete("the run did not finish")
        val gate = if (options.since != null) {
            // Only the flag selects the covered count of a diff run; the config's coveredScore is for the full run's score.
            val covered = options.coveredScore == true
            GateDecision.survivors(reconciled, covered).forEach(out::println)
            GateDecision.decideDiff(GateDecision.diffMetrics(reconciled) ?: metrics, options.maxSurvivors, covered)
        } else GateDecision.decide(metrics, thresholds.`break`, thresholds.usesCoveredScore(), sampled = reconciled.sampled)
        (if (gate.exitCode == GateDecision.PASS) out else err).println(gate.reason)
        if (options.ratchet == null) return gate.exitCode
        // A failed gate decides the exit whatever the ratchet finds, so its newly survived mutants are not re-run.
        val ratchet = RatchetDecision.decide(baseline, stored.entry, options.maxDrop, options.minOverlap, options.maxNewSurvivors,
            confirm = if (gate.exitCode == GateDecision.PASS) { keys -> confirm(stored.entry, keys) } else null)
        if (cancel.cancelled) return EXIT_INTERRUPTED
        ratchet.summary?.let(out::println)
        if (ratchet.summary != null && ratchet.decision.exitCode != RatchetDecision.NO_BASELINE) out.println("${ratchet.newSurvivors.size} new mutants survived (not in baseline)")
        ratchet.warnings.forEach { err.println("warning: $it") }
        ratchet.newlySurvived.forEach { err.println("newly survived: $it") }
        (if (ratchet.decision.exitCode == GateDecision.PASS) out else err).println(ratchet.decision.reason)
        // ADR 0029 precedence: the lower-ranked code of 2, 5, 6 wins, which is the first listed.
        return if (gate.exitCode != GateDecision.PASS) gate.exitCode else ratchet.decision.exitCode
    }

    /** What one confirm re-run found. */
    private sealed interface Rerun {
        data object Survived : Rerun

        /** The mutant did not survive, or the re-run ended without saying; [why] is warned about when set. */
        data class NotReproduced(val why: String? = null) : Rerun

        /** The mutant could not be re-run, so the first run's result stands; [why] is warned about. */
        data class Unable(val why: String) : Rerun
    }

    /**
     * Re-runs each of [keys], the mutants of [entry] that newly survived, once through the adapter's `mutantTarget`.
     * Only a mutant that survives again stays a regression. A re-run that cannot answer (no result, the adapter
     * failing or timing out, NoCoverage, RuntimeError, CompileError, Ignored, or a kill by flaky tests alone), an adapter
     * without the capability, no test to run, and an unreadable report all leave the first-run result standing, with a
     * warning. Only a kill by a stable test, or the mutant's own Timeout, clears it (ADR 0031).
     */
    private fun confirmSurvivors(
        workspace: Workspace, history: HistoryStore, entry: HistoryEntry, baseline: HistoryEntry?, keys: List<String>,
        context: RunContext, commands: CommandRunner, printer: Printer, cancel: CancelToken, flaky: Set<String>,
    ): Confirmation {
        if (Capability.MUTANT_TARGET !in workspace.adapter?.capabilities.orEmpty()) {
            return Confirmation(keys, listOf("newly survived mutants were not re-run: the adapter does not declare mutantTarget"))
        }
        val report = runCatching { history.report(entry) }.getOrElse {
            return Confirmation(keys, listOf("newly survived mutants were not re-run: the stored report cannot be read: ${it.message}"))
        }
        val byKey = MutantKeys.compute(report.mutants, report.files.mapValues { it.value.source }, entry.stableIds).map { it.key }.zip(report.mutants).toMap()
        val regressions = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val (toRun, over) = ConfirmCap.split(keys)
        if (over.isNotEmpty()) {
            regressions += over
            warnings += ConfirmCap.warning(over.size)
        }
        for (key in toRun) {
            val found = byKey[key]
            val result = when {
                cancel.cancelled -> Rerun.Unable("the run was interrupted")
                found == null -> Rerun.Unable("it is not in the stored report")
                else -> runCatching { rerun(workspace, history, entry, baseline, report, found, key, context, commands, printer, cancel, flaky, warnings) }
                    .getOrElse { Rerun.Unable("the re-run failed: ${it.message ?: it}") }
            }
            when (result) {
                Rerun.Survived -> regressions += key
                is Rerun.NotReproduced -> result.why?.let { warnings += "re-run of $key: $it" }
                is Rerun.Unable -> {
                    regressions += key
                    warnings += "newly survived mutant $key was not re-run: ${result.why}"
                }
            }
        }
        return Confirmation(regressions, warnings)
    }

    private fun rerun(
        workspace: Workspace, history: HistoryStore, entry: HistoryEntry, baseline: HistoryEntry?, report: MutationReport, mutant: FileMutant, key: String,
        context: RunContext, commands: CommandRunner, printer: Printer, cancel: CancelToken, flaky: Set<String>, warnings: MutableList<String>,
    ): Rerun {
        val id = mutant.mutant.id
        val source = report.files.getValue(mutant.file).source
        val file = ReportKeys.toWorkspace(mutant.file, workspace.adapter?.reportRoot)
        val covering = mutant.mutant.raw["coveredBy"]?.map { it.asText() }.orEmpty().toSet()
        val covered = RerunTests.coveringFiles(covering, report.testFiles)
        val tests = RerunTests.forMutant(file, covered, entry.tests)
        if (tests.isEmpty()) return Rerun.Unable("no test is recorded for it")
        baselineKillers(history, baseline, key)?.let { killers ->
            RerunTests.missingKillers(killers, tests).forEach { warnings += "re-run of $key: baseline killer $it was not run" }
        }
        val original = source.substring(DocumentRanges.range(source, mutant.mutant.location))
        val events = Files.createTempFile("mutation-events", ".jsonl")
        val reportFile = Files.createTempFile("mutation-report", ".json").also(Files::delete)
        try {
            val rerunContext = context.copy(
                variables = context.variables - "sample" + mapOf(
                    "target" to file, "tests" to tests.joinToString(";"), "mutants" to id,
                    "eventsFile" to events.toString(), "reportPath" to reportFile.toString(),
                ),
                targetFiles = listOf(context.workspaceRoot.resolve(file)),
                rerun = RerunTarget(id, original, flaky.toList()),
            )
            val result = commands.run(workspace, rerunContext, printer, cancel)
            if (result.outcome !is RunOutcome.Finished) return Rerun.Unable(unfinished(result.outcome))
            val tested = result.events.filterIsInstance<AdapterEvent.MutantTested>().lastOrNull { it.mutant.mutant.id == id }
                ?: return Rerun.Unable("the re-run produced no result for it")
            return when (val status = tested.mutant.mutant.status) {
                MutantStatus.Survived -> Rerun.Survived
                MutantStatus.Killed -> {
                    val killers = tested.mutant.mutant.raw["killedBy"]?.map { it.asText() }.orEmpty()
                    val names = testNames(report)
                    val stable = killers.filterNot { it in flaky || names[it].orEmpty().any { name -> name in flaky } }
                    if (killers.isNotEmpty() && stable.isEmpty()) Rerun.Unable("it was killed only by flaky tests (${killers.joinToString()})") else Rerun.NotReproduced()
                }
                MutantStatus.Timeout -> Rerun.NotReproduced("the re-run timed the mutant out, which counts as detected")
                else -> Rerun.Unable("the re-run ended $status")
            }
        } finally {
            Files.deleteIfExists(events)
            Files.deleteIfExists(reportFile)
        }
    }

    /** Report test id to the names a flaky test may carry: its bare `testFiles` name and the `file: name` form. */
    private fun testNames(report: MutationReport): Map<String, List<String>> =
        report.testFiles?.properties().orEmpty().flatMap { (file, node) ->
            node.path("tests").map { it.path("id").asText() to listOf(it.path("name").asText(), "$file: ${it.path("name").asText()}") }
        }.toMap()

    /** The test files the baseline's `killedBy` named for the mutant under [key]; null when the baseline or its mutant cannot be read. */
    private fun baselineKillers(history: HistoryStore, baseline: HistoryEntry?, key: String): List<String>? {
        val report = baseline?.let { runCatching { history.report(it) }.getOrNull() } ?: return null
        val mutant = MutantKeys.compute(report.mutants, report.files.mapValues { it.value.source }, baseline.stableIds).map { it.key }.zip(report.mutants).toMap()[key] ?: return null
        val ids = mutant.mutant.raw["killedBy"]?.map { it.asText() }.orEmpty().toSet()
        return report.testFiles?.properties().orEmpty().filter { (_, node) -> node.path("tests").any { it.path("id").asText() in ids } }.map { it.key }
    }

    private fun unfinished(outcome: RunOutcome): String = when (outcome) {
        is RunOutcome.Partial -> when (outcome.reason) {
            PartialReason.TIMED_OUT -> "the re-run timed out"
            PartialReason.CANCELLED -> "the re-run was interrupted"
            PartialReason.CRASHED -> "the re-run crashed (exit ${outcome.exitCode})"
            PartialReason.ADAPTER_REPORTED -> "the adapter reported a partial re-run" + outcome.detail?.let { ": $it" }.orEmpty()
        }
        is RunOutcome.PrepareFailed -> "prepare failed with exit ${outcome.exitCode}"
        is RunOutcome.ConfigProblem -> outcome.message
        else -> "the workspace is busy"
    }

    private fun usage(message: String): Int {
        err.println("error: $message")
        return EXIT_USAGE
    }

    private fun crash(message: String): Int {
        err.println("error: $message")
        return EXIT_CRASH
    }

    private fun incomplete(message: String): Int {
        err.println("incomplete: $message")
        return GateDecision.INCOMPLETE
    }

    /** The tests a run on [target] passes; each comma-separated target is selected on its own. */
    private fun selectTests(workspace: Workspace, root: Path, target: String): TestSelection {
        val discovery = discovery(workspace, root)
        val selections = target.split(',').map(discovery::select)
        return TestSelection(
            selections.flatMap { it.tests }.distinct().sorted(), selections.all { it.restricted },
            selections.flatMap { it.provenance.entries }.groupBy({ it.key }, { it.value }).mapValues { (_, v) -> v.flatten().distinct() },
        )
    }

    private fun relatedSources(workspace: Workspace, root: Path): RelatedSources = RelatedSources.fromDiscovery(workspace) { discovery(workspace, root) }

    private fun variables(workspace: Workspace, target: String, tests: List<String>, sample: Int?, events: Path, report: Path): Map<String, String> {
        val defaults = workspace.defaults
        return listOfNotNull(
            "target" to target,
            "tests" to tests.joinToString(";"),
            sample?.let { "sample" to it.toString() },
            defaults?.jobs?.let { "jobs" to it.toString() },
            defaults?.timeout?.let { "timeout" to it.toString() },
            "eventsFile" to events.toString(),
            "reportPath" to report.toString(),
        ).toMap()
    }

    private fun discovery(workspace: Workspace, root: Path): Discovery = RelatedTests(DefaultDiscovery, learned = { _, _ -> emptyList() }) {
        val runner = CommandRunner(launcher, RunSlots(), NoLock)
        when (val outcome = runner.listTargets(it, RunContext(root, emptyMap(), env), Printer())) {
            is CaptureOutcome.Printed -> Discovery.fromListTargets(outcome.output)
            else -> Discovery(emptyList(), emptyList())
        }
    }.of(workspace, root)

    /** The target as a file, or every file under it; empty when it is neither (an adapter-specific id). */
    private fun targetFiles(root: Path, target: String): List<Path> = target.split(',').flatMap { part ->
        val path = runCatching { root.resolve(part).normalize() }.getOrNull()?.takeIf { it.startsWith(root) }
        when {
            path == null -> emptyList()
            Files.isRegularFile(path) -> listOf(path)
            Files.isDirectory(path) -> Files.walk(path).use { stream -> stream.filter { Files.isRegularFile(it) }.toList() }
            else -> emptyList()
        }
    }.distinct()

    companion object {
        const val EXIT_CRASH = 1
        const val EXIT_USAGE = 64
        const val EXIT_INTERRUPTED = 130

    }
}
