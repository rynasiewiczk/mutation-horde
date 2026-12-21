package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import pl.rynasiewicz.mutationtesting.history.RunRecord
import pl.rynasiewicz.mutationtesting.history.ReusedFile
import pl.rynasiewicz.mutationtesting.report.MutantState
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.Reconciler
import pl.rynasiewicz.mutationtesting.report.RunMutant
import java.nio.file.Files

/**
 * A whole run as the controller saw it: the commands' result, the reconciled mutants and what history did with them.
 * [reuse] is set when the run was asked to reuse earlier results. [skipped] is why a diff run did not start the
 * adapter (no changed line in the target); it is not a failure.
 */
data class ControllerRun(
    val run: RunResult,
    val reconciled: ReconciledRun?,
    val record: RecordResult?,
    val reuse: ReuseSummary? = null,
    val skipped: String? = null,
    /** Files changed outside the workspace, for the skipped diff run's sentence; 0 when the diff run was not skipped for that. */
    val outside: Int = 0,
)

/**
 * The adapter's related-tests capability, inverted: the source files the given changed tests exercise. [of] returns null
 * when the adapter cannot say, which is not the same as an empty answer.
 */
fun interface RelatedSources {
    fun of(tests: List<String>): List<String>?

    /** True when the mapping rests on naming and learned links, not on the adapter's own `listTargets`. */
    val fromHistory: Boolean get() = false

    companion object {
        /**
         * The mapper over a [discovery] of the workspace: a source maps when one of the changed tests is related to it by
         * a real link (`listTargets`, naming, learned); a test related only by `tests.always` links to every target and so
         * maps to nothing. Null (cannot map) when [discovery] is null, rejected (it carries problems) or listed no target
         * at all. An adapter without `listTargets` maps through naming and learned links alone ([fromHistory]).
         */
        fun fromDiscovery(workspace: Workspace, discovery: () -> Discovery?): RelatedSources {
            val history = workspace.adapter?.listTargets == null
            val found by lazy { discovery()?.takeIf { it.problems.isEmpty() && it.targets.isNotEmpty() } }
            return object : RelatedSources {
                override val fromHistory = history
                override fun of(tests: List<String>) = found?.let { d -> d.targets.filter { target ->
                    DefaultDiscovery.isSource(workspace, target.path) &&
                        target.tests.any { it.path in tests && d.stands(it) }
                }.map { it.path } }
            }
        }
    }
}

/** The earlier run a reuse draws on, and what [plan] decided for each target file. */
private class ReuseState(val plan: ReusePlan, val entry: HistoryEntry, val report: MutationReport, val reusedKeys: Set<String>, val priorFiles: Map<String, PriorFile>) {
    /** Retested files the earlier run reported with no mutant: nothing to carry over, so they never become reusable. */
    val noMutants: List<String> = plan.retest.filter { plan.reasonFor(it) == RetestReason.NO_PRIOR && priorFiles[it]?.mutants?.isEmpty() == true }

    /** Each reused file with where its results were first verified and how many runs have carried them since. */
    val records: Map<String, ReusedFile> = plan.reused.associateWith { path ->
        val before = priorFiles[path]?.reused
        ReusedFile(before?.from ?: entry.runId, (before?.hops ?: 0) + 1, before?.verifiedAtMillis ?: entry.startedAtMillis ?: entry.finishedAtMillis)
    }

    /** The run that verified each reused file, by report file key. */
    fun reusedFrom(reportRoot: String?): Map<String, String> =
        reusedKeys.mapNotNull { key -> records[ReportKeys.toWorkspace(key, reportRoot)]?.let { key to it.from } }.toMap()
}

/**
 * Sequences one run through the seams: prepare and run (through [runner]), then, before `cleanup`,
 * the final report is read, reconciled with the events and stored. No IDE class is involved, so the
 * whole cycle runs in a plain JVM.
 *
 * With a [ReuseRequest] (in [RunMode.Full]) a full run over files whose inputs have not changed since the last full run of the same
 * target does not test them again: the adapter gets only the rest as `${target}`, and the earlier statuses are merged
 * into the report that is stored. When nothing needs testing the adapter is not started.
 * A Full run stores the [RunMode.Full.closures] it is given, reusing or not, so a later run can compare import
 * closures; Subset and Diff runs store none.
 */
class MutationRunController(private val runner: CommandRunner, private val clock: () -> Long = System::currentTimeMillis) {
    fun run(spec: RunSpec, observer: RunObserver, history: HistoryStore, cancel: CancelToken = CancelToken()): ControllerRun {
        spec.workspace.adapter?.minAdapterVersion?.let { required ->
            AdapterVersions.problem(required, spec.adapterVersion)?.let { reason ->
                return ControllerRun(RunResult(RunOutcome.ConfigProblem(reason), emptyList(), invalid = false), null, RecordResult.Skipped(reason))
            }
        }
        return when (val mode = spec.mode) {
            is RunMode.Diff -> runDiff(spec, mode, observer, history, cancel)
            is RunMode.Full -> execute(spec, Plan(mode.sampleSize, subset = false, mode.reuse, mode.closures, scope = null), observer, history, cancel)
            is RunMode.Subset -> execute(spec, Plan(mode.sampleSize, subset = true, reuse = null, closures = null, scope = null), observer, history, cancel)
        }
    }

    /** What [execute] needs of a mode: the sample, whether the run is stored as a subset, reuse and closures, and a diff run's changed lines. */
    private class Plan(val sampleSize: Int?, val subset: Boolean, val reuse: ReuseRequest?, val closures: Map<String, String>?, val scope: ChangedLines?)

    /** One run through the seams; [Plan.scope], set by a diff run, is the changed lines the stored report is cut down to. */
    private fun execute(spec: RunSpec, plan: Plan, observer: RunObserver, history: HistoryStore, cancel: CancelToken): ControllerRun {
        val workspace = spec.workspace
        val target = spec.target
        val context = spec.context
        val sampleSize = plan.sampleSize
        val subset = plan.subset
        val testsRestricted = spec.testsRestricted
        val fingerprint = spec.fingerprint
        val narrowed = spec.narrowed
        val reuse = plan.reuse
        val closures = plan.closures
        val scope = plan.scope
        val capabilities = workspace.adapter!!.capabilities.orEmpty()
        if (MutatorEnv.unsupported(workspace)) observer.warning("mutator selection not supported by this adapter; every mutator is used")
        val startedAt = clock()
        // Hashed before the run starts, so the tool's own in-place edits never count as a change.
        val watched = Watch.fingerprint(context.workspaceRoot, workspace.watch.orEmpty())
        // A run that used no test records an empty set, not null: null is the legacy "not recorded" that reads as a settings change.
        val tests = UsedTests.hash(context.workspaceRoot, spec.usedTests) ?: emptyMap()
        val manifests = Watch.fingerprint(context.workspaceRoot, workspace.tests?.manifests.orEmpty())
        // Only the target's own files, known up front: a save during the run must not be recorded as
        // what was mutated, and the target list never means a walk of the whole workspace.
        val targetKeys = context.targetFiles.map { context.workspaceRoot.relativize(it.toAbsolutePath()).joinToString("/") }.toSet()
        val targetSources = Watch.hashFiles(context.workspaceRoot, targetKeys)
        val stable = Capability.STABLE_IDS in capabilities
        val reuseState = reuse
            ?.takeIf { canReuse(capabilities, targetKeys, sampleSize != null || subset || narrowed || context.audit, observer) }
            ?.let { planReuse(it, workspace, target, targetKeys, history) }
        val summary = reuseState?.let { ReuseSummary(it.plan.reused.size, it.plan.decisions.size, it.noMutants) }

        fun store(run: ReconciledRun, report: MutationReport, result: RunResult): RecordResult {
            // A run that did not test everything it claims is kept for the record but never as a full run; a non-zero
            // exit after runFinished without `partial` is treated the same way, as a defensive rule.
            val outcome = result.outcome
            val partialRun = result.isIncomplete()
            val partialReason = (outcome as? RunOutcome.Partial)?.detail
            val reported = report.files.keys.map { ReportKeys.toWorkspace(it, workspace.adapter.reportRoot) }.toSet()
            // Report files outside the target are hashed here, for highlights: in-place edits are already
            // restored before this callback, and walking the target ("" is the whole workspace) would
            // read build output.
            val sources = targetSources + Watch.hashFiles(context.workspaceRoot, reported - targetKeys)
            return history.record(RunRecord(
                run, report, result.invalid, stable, sampleSize, target, watched, testsRestricted = testsRestricted, subset = subset, sources = sources,
                fingerprint = fingerprint, tests = tests, manifests = manifests, narrowed = narrowed, startedAtMillis = startedAt,
                warnings = result.events.filterIsInstance<AdapterEvent.Warning>().map { it.toRunWarning() }, flakyTests = FlakyNames.of(result.events),
                audit = context.audit, closures = closures, reused = reuseState?.records, partialRun = partialRun, partialReason = partialReason,
                unaudited = if (context.audit) result.events.filterIsInstance<AdapterEvent.RunFinished>().lastOrNull()?.unaudited else null,
            ))
        }

        if (reuseState != null && reuseState.plan.retest.isEmpty()) {
            val merged = ReportMerge.merge(null, reuseState.report, reuseState.reusedKeys, stable, reuseState.reusedFrom(workspace.adapter.reportRoot))
            val run = ReconciledRun(merged.report.mutants.map { RunMutant(it, MutantState.REPORTED) }, partial = false, sampled = false, lost = 0, added = 0, changed = 0, testFiles = merged.report.testFiles)
            val result = RunResult(RunOutcome.Finished(history.reportPath(reuseState.entry).toString(), 0), emptyList(), invalid = false)
            observer.output(summary!!.text())
            return ControllerRun(result, run, store(run, merged.report, result), summary)
        }
        val withHistory = historyContext(workspace, context, fingerprint)
        val runContext = if (reuseState == null || reuseState.plan.reused.isEmpty()) withHistory else withHistory.copy(
            variables = withHistory.variables + ("target" to reuseState.plan.retest.joinToString(",")),
            targetFiles = reuseState.plan.retest.map(context.workspaceRoot::resolve),
        )

        var reconciled: ReconciledRun? = null
        var record: RecordResult? = null
        val result = runner.run(workspace, runContext, observer, cancel) { result ->
            val outcome = result.outcome
            val reportPath = when (outcome) {
                is RunOutcome.Finished -> outcome.report
                is RunOutcome.Partial -> outcome.report
                else -> null
            }
            if (reportPath == null) {
                if (outcome is RunOutcome.Partial) reconciled = Reconciler.reconcile(result.events, null, sampleSize != null)
                return@run
            }
            val read = try {
                MutationReport.read(Files.readString(context.workspaceRoot.resolve(reportPath)))
            } catch (e: Exception) {
                observer.warning("The final report $reportPath was rejected: ${e.message}")
                record = RecordResult.Skipped("the report failed validation")
                return@run
            }
            // The adapter is asked to leave out mutants off the changed lines; whatever it let through is cut here
            // by line number, so a mutant it failed to match or drop can never count towards the diff score.
            val cut = scope?.let { cutToScope(it, workspace.adapter.reportRoot, read, result.events) }
            cut?.dropped?.takeIf { it > 0 }?.let { observer.warning("$it mutant(s) outside the changed lines were dropped from the report") }
            val fresh = cut?.report ?: read
            val run = Reconciler.reconcile(cut?.events ?: result.events, fresh, sampleSize != null)
            // Stored as given, shown as partial: an incomplete run carries no score in the console or the gate.
            fun shown(r: ReconciledRun) = if (result.isIncomplete()) r.copy(partial = true) else r
            if (reuseState == null || reuseState.plan.reused.isEmpty()) {
                reconciled = shown(run)
                record = store(run, fresh, result)
                return@run
            }
            val merged = try {
                ReportMerge.merge(fresh, reuseState.report, reuseState.reusedKeys, stable, reuseState.reusedFrom(workspace.adapter.reportRoot))
            } catch (e: Exception) {
                observer.warning("The reused results could not be merged into the report: ${e.message}")
                record = RecordResult.Skipped("the reused results could not be merged")
                reconciled = shown(run)
                return@run
            }
            merged.warnings.forEach(observer::warning)
            val whole = run.copy(mutants = run.mutants + merged.reused.map { RunMutant(it, MutantState.REPORTED) }, testFiles = merged.report.testFiles)
            reconciled = shown(whole)
            record = store(whole, merged.report, result)
        }
        if (summary != null && result.outcome is RunOutcome.Finished) observer.output(summary.text())
        return ControllerRun(result, reconciled, record, summary)
    }

    /**
     * A diff run: the target narrows to the changed files in it, an adapter declaring changedLines also gets the
     * line ranges as `MUTATION_CHANGED_LINES`, and the run is stored as a subset, so it never clears staleness, is
     * never the shown score and is never a reuse source. With no changed line the adapter is not started: the run is
     * skipped, saying "only tests changed" when every change is a test. A diff run never samples, reuses or records
     * import closures, so those arguments of [run] do not apply to it.
     */
    private fun runDiff(spec: RunSpec, mode: RunMode.Diff, observer: RunObserver, history: HistoryStore, cancel: CancelToken): ControllerRun {
        val workspace = spec.workspace
        val target = spec.target
        val context = spec.context
        val changedAll = mode.changed
        val related = mode.related
        val scope = context.targetFiles.map { context.workspaceRoot.relativize(it.toAbsolutePath()).joinToString("/") }.toSet()
        val prefix = target.trim('/').takeIf { it.isNotEmpty() && it != "." }
        fun inTarget(file: String) = if (scope.isNotEmpty()) file in scope else prefix == null || file == prefix || file.startsWith("$prefix/")
        val touched = changedAll.touched
        val testSide = touched.filter { DefaultDiscovery.isTestSide(workspace, it) }.sorted()
        // With a related-tests mapping, a changed test is mapped to the sources it exercises instead of being a target itself.
        // A deleted test and a shared helper that is no test itself cannot be mapped, so they never count as covered.
        val fromHistory = related?.fromHistory == true
        val unmappable = testSide.filter { it in changedAll.deleted || !DefaultDiscovery.isCandidateTest(workspace, it) }
        val tests = if (related == null) emptyList() else testSide.filter { it !in unmappable }
        val mapped = if (tests.isEmpty()) emptyList() else related?.of(tests)
        val whole = mapped.orEmpty().filter(::inTarget).toSortedSet()
        val changed = ChangedLines(changedAll.files.filterKeys { it !in tests }, changedAll.outside)
        val files = (changed.files.filterValues { it.isNotEmpty() }.keys.filter(::inTarget) + whole).distinct().sorted()
        if (files.isEmpty()) {
            val reason = when {
                testSide.isEmpty() -> ChangedLines.NOTHING_CHANGED
                related == null -> ChangedLines.ONLY_TESTS_CHANGED
                mapped == null || unmappable.isNotEmpty() || (fromHistory && mapped.isEmpty()) -> ChangedLines.CANNOT_MAP
                else -> ChangedLines.NO_SOURCE_FOUND
            }
            return ControllerRun(RunResult(RunOutcome.ConfigProblem(reason), emptyList(), invalid = false), null, RecordResult.Skipped(reason), skipped = reason, outside = changedAll.outside)
        }
        if (related != null && unmappable.isNotEmpty()) observer.warning("Not run, no source to map them to: ${unmappable.joinToString()}")
        if (tests.isNotEmpty() && mapped == null) observer.warning("Changed tests were not run: the adapter cannot map tests to sources")
        if (fromHistory && mapped != null && tests.isNotEmpty()) {
            observer.output("Tests mapped to sources by mapping from history (naming, and learned links where the adapter reports them); not a gate for removing tests.")
            val unmapped = tests.filter { related?.of(listOf(it)).isNullOrEmpty() }
            if (unmapped.isNotEmpty()) observer.warning("Not run, no source to map them to: ${unmapped.joinToString()}")
        }
        val effective = changed.withWhole(whole) { runCatching { ChangedLines.countLines(Files.readString(context.workspaceRoot.resolve(it))) }.getOrNull() }
        val capable = Capability.CHANGED_LINES in workspace.adapter!!.capabilities.orEmpty()
        val file = if (capable) Files.createTempFile("mutation-changed-lines", ".json") else null
        if (file != null) ChangedLines(effective.files.filterKeys { it in files }).write(file)
        else observer.warning("The adapter does not declare changedLines, so every mutant in the changed files is tested, not only those on changed lines")
        try {
            val scoped = context.copy(
                variables = context.variables - "sample" + ("target" to files.joinToString(",")),
                targetFiles = files.map(context.workspaceRoot::resolve),
                changedLinesFile = file,
            )
            return execute(
                spec.copy(context = scoped, narrowed = spec.testsRestricted),
                Plan(sampleSize = null, subset = true, reuse = null, closures = null, scope = ChangedLines(effective.files.filterKeys { it in files })),
                observer, history, cancel,
            )
        } finally {
            file?.let(Files::deleteIfExists)
        }
    }

    private class Cut(val report: MutationReport, val events: List<AdapterEvent>, val dropped: Int)

    /** [report] and [events] without the mutants whose lines miss [scope]; [Cut.dropped] counts the report's. */
    private fun cutToScope(scope: ChangedLines, reportRoot: String?, report: MutationReport, events: List<AdapterEvent>): Cut {
        fun keeps(file: String, mutant: MutantResult) = scope.covers(ReportKeys.toWorkspace(file, reportRoot), mutant.location)
        val kept = report.retaining(::keeps)
        val cutEvents = events.mapNotNull { event ->
            when (event) {
                is AdapterEvent.PlanReady -> event.copy(mutants = event.mutants.filter { keeps(it.file, it.mutant) })
                is AdapterEvent.MutantTested -> event.takeIf { keeps(it.mutant.file, it.mutant.mutant) }
                else -> event
            }
        }
        return Cut(kept, cutEvents, report.mutants.size - kept.mutants.size)
    }

    /** [context] plus `${historyDir}` when a command of the adapter uses it; the directory is emptied first if the fingerprint changed. */
    private fun historyContext(workspace: Workspace, context: RunContext, fingerprint: RunFingerprint?): RunContext {
        if (!ToolHistoryDir.used(workspace.adapter!!)) return context
        val adapterId = fingerprint?.keys?.get(AdapterDescription.ADAPTER_ID)?.takeIf { it != AdapterDescription.UNTRACKED } ?: "adapter"
        val dir = ToolHistoryDir.prepare(context.workspaceRoot, adapterId, fingerprint, workspace.name)
        return context.copy(variables = context.variables + (ToolHistoryDir.VARIABLE to dir.toAbsolutePath().toString()))
    }

    /** Whether a reuse request can be honoured; says why once when the adapter cannot test a chosen subset of files. */
    private fun canReuse(capabilities: List<Capability>, targetKeys: Set<String>, notFull: Boolean, observer: RunObserver): Boolean {
        if (notFull || targetKeys.isEmpty()) return false
        if (Capability.FILE_TARGET !in capabilities) {
            observer.output(ReuseInputs.NO_FILE_TARGET_NOTE)
            return false
        }
        return true
    }

    /** The earlier full run for [target], when one can be read, and the per-file decision against it. */
    private fun planReuse(request: ReuseRequest, workspace: Workspace, target: String, targetKeys: Set<String>, history: HistoryStore): ReuseState? {
        val entry = history.lastFullFor(target) ?: return null
        val report = runCatching { history.report(entry) }.getOrNull() ?: return null
        val reportRoot = workspace.adapter!!.reportRoot
        val priorFiles = priorFilesOf(entry, report, reportRoot)
        // A file that is no source and has no earlier mutant can never be reused, so it must not keep "all reused" out of reach.
        val files = targetKeys.filter { isSourceFile(workspace, it) || priorFiles[it]?.mutants?.isNotEmpty() == true }
            .associateWith { request.files[it] ?: FileInputs(emptySet(), null) }
        if (files.isEmpty()) return null
        val plan = reusePlan(entry, priorFiles, request.current, files, history.load().skipped.mapNotNull { it.runId }.toSet())
        return ReuseState(plan, entry, report, report.files.keys.filter { ReportKeys.toWorkspace(it, reportRoot) in plan.reused }.toSet(), priorFiles)
    }
}

/** The adapter reported a partial run, or exited non-zero after `runFinished`. */
private fun RunResult.isIncomplete(): Boolean =
    outcome is RunOutcome.Partial || (outcome is RunOutcome.Finished && outcome.exitCode != 0)
