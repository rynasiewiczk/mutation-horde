package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict
import pl.rynasiewicz.mutationtesting.controller.MutantResult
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

    /**
     * The statuses that count as detecting a mutant an ignore covers, for a report without `auditVerdict` (older adapter
     * or history; ADR 0031 keeps this path until protocolVersion 2). With a verdict a Timeout is inconclusive (ADR 0027).
     */
    private val LEGACY_DETECTED = setOf(MutantStatus.Killed, MutantStatus.Timeout)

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

    private fun reasonOf(m: MutantResult): String? = m.raw["statusReason"]?.takeUnless { it.isNull }?.asText()

    fun results(history: RunHistory, path: String, reportRoot: String?): Results {
        val entry = TargetRuns.of(history, path, reportRoot).audit
            ?: return Results(null, emptyList())
        val lines = mutableListOf<String>()
        var notAudited = 0
        for ((key, file) in history.report(entry).files) {
            val workspacePath = ReportKeys.toWorkspace(key, reportRoot)
            if (!ReportKeys.encloses(path, workspacePath)) continue
            val (structured, legacy) = file.mutants.partition { it.auditVerdict(audit = true) != null }
            // With verdicts: one line per ignore, the strongest evidence among its mutants deciding.
            val audited = structured.map { AuditIgnores.Audited(it.auditIgnore, workspacePath, it.location.start.line, it.auditVerdict(audit = true)!!) }
            AuditIgnores.perIgnore(audited).values.filter { it.verdict == AuditVerdict.noLongerNeeded }.forEach { ignore ->
                val first = structured.first { (it.auditIgnore ?: "$workspacePath:${it.location.start.line}") == ignore.id }
                lines += "$workspacePath:${ignore.line} ${reasonOf(first).orEmpty()}".trimEnd()
            }
            notAudited += audited.count { it.verdict == AuditVerdict.inconclusive }
            // Without: the reason text says it, mutant by mutant; a timed-out mutant counts as detected there.
            legacy.forEach { m ->
                val reason = reasonOf(m)
                if (m.status in LEGACY_DETECTED && reason?.endsWith(NO_LONGER_NEEDED) == true) lines += "$workspacePath:${m.location.start.line} $reason"
                // An ignored mutant that came back CompileError or RuntimeError says no more about its ignore.
                if (reason?.contains(NOT_AUDITED) == true) notAudited++
            }
        }
        return Results(entry, lines, notAudited)
    }
}
