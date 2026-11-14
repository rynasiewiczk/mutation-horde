package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

/**
 * The Explorer's "Audit Ignores" button: a run of the selection with ignores tested (ADR 0027), and
 * the mutants its newest audit run found killed despite an ignore. An audit run never feeds the shown
 * score, staleness or run-to-run changes ([HistoryEntry.scored]).
 */
object AuditRun {
    const val TEXT = "Audit Ignores"
    const val DESCRIPTION = "Run the selection with its ignores tested, to find ignores that are no longer needed"

    /** The statusReason suffix the adapter gives a Killed mutant an ignore covers in an audit run. */
    private const val NO_LONGER_NEEDED = "no longer needed"

    /** [settings] is null exactly when [disabledReason] is set. */
    data class Plan(val settings: RunSettings?, val disabledReason: String?)

    /** The newest audit [entry] for a path and one `file:line reason` line per ignore no longer needed. */
    data class Results(val entry: HistoryEntry?, val lines: List<String>)

    /** [runReason] is why Run is disabled for the selection; [base] its Run settings. */
    fun plan(base: RunSettings?, runReason: String?, capabilities: Set<Capability>): Plan = when {
        Capability.AUDIT !in capabilities -> Plan(null, "The adapter does not support audit runs")
        runReason != null -> Plan(null, runReason)
        base == null -> Plan(null, "Select a folder or file to run")
        else -> Plan(base.copy(audit = true), null)
    }

    fun results(history: RunHistory, path: String, reportRoot: String?): Results {
        val entry = RunResolver.resolve(history, history.entries.filter { it.audit }, path, reportRoot)
            ?: return Results(null, emptyList())
        val lines = history.report(entry).files.flatMap { (key, file) ->
            val workspacePath = ReportKeys.toWorkspace(key, reportRoot)
            if (!ReportKeys.encloses(path, workspacePath)) return@flatMap emptyList()
            file.mutants.mapNotNull { m ->
                val reason = m.raw["statusReason"]?.takeUnless { it.isNull }?.asText()
                if (m.status != MutantStatus.Killed || reason?.endsWith(NO_LONGER_NEEDED) != true) null
                else "$workspacePath:${m.location.start.line} $reason"
            }
        }
        return Results(entry, lines)
    }
}
