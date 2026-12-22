package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict
import pl.rynasiewicz.mutationtesting.controller.MutantResult
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

/**
 * The Explorer's "Audit Ignores" button: a run of the selection with ignores tested (ADR 0001), and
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

    /** The reason wording of a still-needed ignore, and the prefix naming its source, in a report written before `auditVerdict`. */
    private const val STILL_NEEDED = "still needed"
    private const val IGNORE_PREFIX = "ignore "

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
        // Without (an older adapter or history, read until protocolVersion 2): the reason text, grouped per ignore over
        // the whole report, so one surviving sibling keeps an ignore needed. A timed-out mutant is not proof (ADR 0001),
        // so it counts as not audited.
        data class Legacy(val path: String, val m: MutantResult, val reason: String)
        val groups = report.files.flatMap { (key, file) ->
            val workspacePath = ReportKeys.toWorkspace(key, reportRoot)
            file.mutants.filter { it.auditVerdict(audit = true) == null }
                .mapNotNull { m -> reasonOf(m)?.let { Legacy(workspacePath, m, it) } }
        }.groupBy { l -> l.reason.takeIf { it.startsWith(IGNORE_PREFIX) }?.removePrefix(IGNORE_PREFIX)?.substringBefore(' ') ?: "${l.path}:${l.m.location.start.line}" }
        for (group in groups.values) {
            if (group.none { ReportKeys.encloses(path, it.path) }) continue
            val timedOut = group.any { (it.m.status == MutantStatus.Timeout || TIMED_OUT in it.reason) && it.reason.endsWith(NO_LONGER_NEEDED) }
            val killed = group.filter { it.m.status == MutantStatus.Killed && TIMED_OUT !in it.reason && it.reason.endsWith(NO_LONGER_NEEDED) }
            when {
                group.any { it.reason.endsWith(STILL_NEEDED) || (it.m.status == MutantStatus.Survived && it.reason.endsWith(NO_LONGER_NEEDED)) } -> Unit
                timedOut || group.any { NOT_AUDITED in it.reason } -> { notAudited++; legacyNotAudited++ }
                killed.isNotEmpty() -> (killed.firstOrNull { ReportKeys.encloses(path, it.path) } ?: killed.first())
                    .let { lines += "${it.path}:${it.m.location.start.line} ${it.reason}" }
            }
        }
        return Results(entry, lines, notAudited, notReached, shown.groupingBy { it.verdict }.eachCount(), lines.size - verdictLines, legacyNotAudited)
    }
}
