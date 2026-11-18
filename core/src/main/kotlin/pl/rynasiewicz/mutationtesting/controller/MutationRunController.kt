package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.Reconciler
import java.nio.file.Files

/** A whole run as the controller saw it: the commands' result, the reconciled mutants and what history did with them. */
data class ControllerRun(val run: RunResult, val reconciled: ReconciledRun?, val record: RecordResult?)

/**
 * Sequences one run through the seams: prepare and run (through [runner]), then, before `cleanup`,
 * the final report is read, reconciled with the events and stored. No IDE class is involved, so the
 * whole cycle runs in a plain JVM.
 */
class MutationRunController(private val runner: CommandRunner, private val clock: () -> Long = System::currentTimeMillis) {
    fun run(
        workspace: Workspace,
        target: String,
        context: RunContext,
        observer: RunObserver,
        history: HistoryStore,
        cancel: CancelToken = CancelToken(),
        sampleSize: Int? = null,
        subset: Boolean = false,
        testsRestricted: Boolean = false,
        fingerprint: RunFingerprint? = null,
        usedTests: Map<String, List<String>>? = null,
        narrowed: Boolean = testsRestricted,
    ): ControllerRun {
        val capabilities = workspace.adapter!!.capabilities.orEmpty()
        val startedAt = clock()
        // Hashed before the run starts, so the tool's own in-place edits never count as a change.
        val watched = Watch.fingerprint(context.workspaceRoot, workspace.watch.orEmpty())
        val tests = UsedTests.hash(context.workspaceRoot, usedTests)
        val manifests = Watch.fingerprint(context.workspaceRoot, workspace.tests?.manifests.orEmpty())
        // Only the target's own files, known up front: a save during the run must not be recorded as
        // what was mutated, and the target list never means a walk of the whole workspace.
        val targetKeys = context.targetFiles.map { context.workspaceRoot.relativize(it.toAbsolutePath()).joinToString("/") }.toSet()
        val targetSources = Watch.hashFiles(context.workspaceRoot, targetKeys)
        var reconciled: ReconciledRun? = null
        var record: RecordResult? = null
        val result = runner.run(workspace, context, observer, cancel) { result ->
            val outcome = result.outcome
            if (outcome !is RunOutcome.Finished) {
                if (outcome is RunOutcome.Partial) reconciled = Reconciler.reconcile(result.events, null, sampleSize != null)
                return@run
            }
            val report = try {
                MutationReport.read(Files.readString(context.workspaceRoot.resolve(outcome.report)))
            } catch (e: Exception) {
                observer.warning("The final report ${outcome.report} was rejected: ${e.message}")
                record = RecordResult.Skipped("the report failed validation")
                return@run
            }
            val run = Reconciler.reconcile(result.events, report, sampleSize != null)
            reconciled = run
            val reported = report.files.keys.map { ReportKeys.toWorkspace(it, workspace.adapter.reportRoot) }.toSet()
            // Report files outside the target are hashed here, for highlights: in-place edits are already
            // restored before this callback, and walking the target ("" is the whole workspace) would
            // read build output.
            val sources = targetSources + Watch.hashFiles(context.workspaceRoot, reported - targetKeys)
            record = history.record(run, report, result.invalid, Capability.STABLE_IDS in capabilities, sampleSize, target, watched, testsRestricted = testsRestricted, subset = subset, sources = sources, fingerprint = fingerprint, tests = tests, manifests = manifests, narrowed = narrowed, startedAtMillis = startedAt, warnings = result.events.filterIsInstance<AdapterEvent.Warning>().map { it.toRunWarning() }, audit = context.audit)
        }
        return ControllerRun(result, reconciled, record)
    }
}
