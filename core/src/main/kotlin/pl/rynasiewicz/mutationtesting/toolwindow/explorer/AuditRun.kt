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

    /** The reason wording of a timed-out mutant in a report written before `auditVerdict`. */
    private const val TIMED_OUT = "(timed out)"

    /** [settings] is null exactly when [disabledReason] is set. */
    data class Plan(val settings: RunSettings?, val disabledReason: String?)

    /** The newest audit [entry] for a path and one `file:line reason` line per ignore no longer needed. */
    data class Results(val entry: HistoryEntry?, val lines: List<String>, val notAudited: Int = 0, val notReached: Int = 0,
        /** Ignores per verdict among those shown; empty for a report without verdicts. */
        val verdicts: Map<AuditVerdict, Int> = emptyMap(),
        /** Old-format (no `auditVerdict`) mutants: removable lines, and ones the audit could not decide. */
        val legacyRemovable: Int = 0,
        val legacyNotAudited: Int = 0,
    )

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
        val reached = results.notReached.takeIf { it > 0 }
        // With ignores the audit could not test, "every ignore" would claim more than it checked.
        val verdict = if (entry.partialRun) "Partial run, some ignores may be untested" else when (n) {
            0 -> if (unaudited == null && reached == null) "every ignore is still needed" else "every audited ignore is still needed"
            1 -> "1 ignore is no longer needed"
            else -> "$n ignores are no longer needed"
        }
        val skipped = unaudited?.let { " · $it not audited" }.orEmpty() + reached?.let { " · $it not reached by the selected tests" }.orEmpty()
        return listOf("Last audit: ${ExplorerSurvivors.shortDate(entry, zone, now)} · $verdict$skipped") + results.lines
    }

    fun tooltip(entry: HistoryEntry): String = ExplorerSurvivors.runTooltip(entry)

    private fun reasonOf(m: MutantResult): String? = m.raw["statusReason"]?.takeUnless { it.isNull }?.asText()

    fun results(history: RunHistory, path: String, reportRoot: String?): Results {
        val entry = TargetRuns.of(history, path, reportRoot).audit
            ?: return Results(null, emptyList())
        val report = history.report(entry)
        // With verdicts: one verdict per ignore over the whole report, since a config rule spans files and one
        // survivor anywhere keeps it needed; an ignore is shown when any of its mutants lies under [path].
        val structured = report.files.flatMap { (key, file) ->
            val workspacePath = ReportKeys.toWorkspace(key, reportRoot)
            file.mutants.mapNotNull { m -> m.auditVerdict(audit = true)?.let { Triple(workspacePath, m, it) } }
        }
        val audited = structured.map { (p, m, v) -> AuditIgnores.Audited(m.auditIgnore, p, m.location.start.line, v) }
        fun idOf(a: AuditIgnores.Audited) = a.ignore ?: "${a.file}:${a.line}"
        val shown = AuditIgnores.perIgnore(audited).values.filter { ignore ->
            audited.any { idOf(it) == ignore.id && ReportKeys.encloses(path, it.file) }
        }
        val lines = shown.filter { it.verdict == AuditVerdict.noLongerNeeded }.map { ignore ->
            val (firstFile, first) = structured[audited.indexOfFirst { idOf(it) == ignore.id }].let { it.first to it.second }
            // A config rule's id is no location, so its row also names where one of its mutants is.
            val location = "$firstFile:${first.location.start.line}"
            val head = if (ignore.id == location) location else "$location ${ignore.id}"
            "$head ${reasonOf(first).orEmpty()}".trimEnd()
        }.toMutableList()
        var notAudited = shown.count { it.verdict == AuditVerdict.inconclusive }
        var legacyNotAudited = 0
        val verdictLines = lines.size
        val notReached = shown.count { it.verdict == AuditVerdict.uncovered }
        // Without (an older adapter or history, read until protocolVersion 2): the reason text, mutant by mutant. A
        // timed-out mutant is not proof (ADR 0027), so it counts as not audited.
        for ((key, file) in report.files) {
            val workspacePath = ReportKeys.toWorkspace(key, reportRoot)
            if (!ReportKeys.encloses(path, workspacePath)) continue
            file.mutants.filter { it.auditVerdict(audit = true) == null }.forEach { m ->
                val reason = reasonOf(m) ?: return@forEach
                when {
                    m.status == MutantStatus.Timeout || TIMED_OUT in reason -> if (reason.endsWith(NO_LONGER_NEEDED)) { notAudited++; legacyNotAudited++ }
                    m.status == MutantStatus.Killed && reason.endsWith(NO_LONGER_NEEDED) -> lines += "$workspacePath:${m.location.start.line} $reason"
                    NOT_AUDITED in reason -> { notAudited++; legacyNotAudited++ }
                }
            }
        }
        return Results(entry, lines, notAudited, notReached, shown.groupingBy { it.verdict }.eachCount(), lines.size - verdictLines, legacyNotAudited)
    }
}
