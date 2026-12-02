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

    /** The reason wording the adapter gives an ignored mutant whose test could not say. */
    private const val NOT_AUDITED = "not audited"

    /** The statuses that count as detecting a mutant an ignore covers. */
    private val DETECTED = setOf(MutantStatus.Killed, MutantStatus.Timeout)

    /** [settings] is null exactly when [disabledReason] is set. */
    data class Plan(val settings: RunSettings?, val disabledReason: String?)

    /** The newest audit [entry] for a path and one `file:line reason` line per ignore no longer needed. */
    data class Results(val entry: HistoryEntry?, val lines: List<String>, val notAudited: Int = 0)

    /**
     * Whether an adapter with the [declared] capabilities can audit: `audit` and `ignores`. An audit run is a full
     * run of the selection with `MUTATION_AUDIT=1`, never ids or a re-run file, so it needs nothing from [pl.rynasiewicz.mutationtesting.console.RerunCapabilities].
     */
    fun supported(declared: Set<Capability>): Boolean = Capability.AUDIT in declared && Capability.IGNORES in declared

    /** Whether the button is shown at all: an adapter without `audit` has nothing to audit. */
    fun offered(capabilities: Set<Capability>): Boolean = supported(capabilities)

    /** [runReason] is why Run is disabled for the selection; [base] its Run settings. */
    fun plan(base: RunSettings?, runReason: String?, capabilities: Set<Capability>): Plan = when {
        !supported(capabilities) -> Plan(null, "The adapter does not support audit runs")
        runReason != null -> Plan(null, runReason)
        base == null -> Plan(null, "Select a folder or file to run")
        else -> Plan(base.copy(audit = true), null)
    }

    /** The audit line and one line per ignore no longer needed; null before any audit run. */
    fun text(results: Results, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), now: java.time.Instant = java.time.Instant.now()): List<String>? {
        val entry = results.entry ?: return null
        val n = results.lines.size
        val unaudited = ((entry.unaudited ?: 0) + results.notAudited).takeIf { it > 0 }
        // With ignores the audit could not test, "every ignore" would claim more than it checked.
        val verdict = if (entry.partialRun) "Partial run, some ignores may be untested" else when (n) {
            0 -> if (unaudited == null) "every ignore is still needed" else "every audited ignore is still needed"
            1 -> "1 ignore is no longer needed"
            else -> "$n ignores are no longer needed"
        }
        val skipped = unaudited?.let { " · $it not audited" }.orEmpty()
        return listOf("Last audit: ${ExplorerSurvivors.shortDate(entry, zone, now)} · $verdict$skipped") + results.lines
    }

    fun tooltip(entry: HistoryEntry): String = ExplorerSurvivors.runTooltip(entry)

    fun results(history: RunHistory, path: String, reportRoot: String?): Results {
        val entry = RunResolver.resolve(history, history.entries.filter { it.audit }, path, reportRoot)
            ?: return Results(null, emptyList())
        val lines = history.report(entry).files.flatMap { (key, file) ->
            val workspacePath = ReportKeys.toWorkspace(key, reportRoot)
            if (!ReportKeys.encloses(path, workspacePath)) return@flatMap emptyList()
            file.mutants.mapNotNull { m ->
                val reason = m.raw["statusReason"]?.takeUnless { it.isNull }?.asText()
                // A timed-out mutant is detected too; the adapter marks it in the reason's wording only.
                if (m.status !in DETECTED || reason?.endsWith(NO_LONGER_NEEDED) != true) null
                else "$workspacePath:${m.location.start.line} $reason"
            }
        }
        // An ignored mutant that came back CompileError or RuntimeError says no more about its ignore.
        val notAudited = history.report(entry).files.entries.sumOf { (key, file) ->
            if (!ReportKeys.encloses(path, ReportKeys.toWorkspace(key, reportRoot))) 0
            else file.mutants.count { it.raw["statusReason"]?.takeUnless { r -> r.isNull }?.asText()?.contains(NOT_AUDITED) == true }
        }
        return Results(entry, lines, notAudited)
    }
}
