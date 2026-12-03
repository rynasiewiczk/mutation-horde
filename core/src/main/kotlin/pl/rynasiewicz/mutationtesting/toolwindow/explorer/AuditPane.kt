package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.AuditVerdict

/** The Explorer's audit block as plain data: a summary of verdict counts, capped rows, and a note when there is nothing to count. */
object AuditPane {
    const val CAP = 8
    const val NO_IGNORES = "No ignore matched a mutant in this audit."
    const val MISSING = "The audit report is gone. Run Audit Ignores again."
    const val UNREADABLE = "Couldn't read the audit report. Run Audit Ignores again."

    /** The only place a verdict gets its words (CONTEXT.md "Audit verdict"). */
    val LABELS: Map<AuditVerdict, String> = mapOf(
        AuditVerdict.noLongerNeeded to "no longer needed",
        AuditVerdict.stillNeeded to "still needed",
        AuditVerdict.inconclusive to "inconclusive",
        AuditVerdict.uncovered to "not reached by the selected tests",
    )

    /** Actionable verdicts first. */
    private val ORDER = listOf(AuditVerdict.noLongerNeeded, AuditVerdict.stillNeeded, AuditVerdict.inconclusive, AuditVerdict.uncovered)

    /** [moreText] is the "... and N more" line, null when every row is shown. */
    data class Model(val summary: String?, val rows: List<String>, val more: Int, val note: String?) {
        val moreText: String? get() = if (more > 0) "... and $more more ${if (more == 1) "ignore" else "ignores"}" else null
    }

    const val PARTIAL = "Partial run, some ignores may be untested"
    const val ALL_NEEDED = "every ignore is still needed"

    /**
     * [header] is the "Last audit: date" part; [counts] are per ignore; [rows] the removable ignores (one per mutant for an
     * old-format report); [notAudited] master's count of ignores the audit could not test; [partial] a cancelled run.
     */
    fun of(header: String, counts: Map<AuditVerdict, Int>, rows: List<String>, notAudited: Int, partial: Boolean = false): Model {
        val only = counts.filterValues { it > 0 }
        val unproven = notAudited > 0
        val parts = if (only.keys == setOf(AuditVerdict.stillNeeded) && !partial) {
            listOf(if (unproven) "every audited ignore is still needed" else ALL_NEEDED)
        } else {
            ORDER.mapNotNull { v -> only[v]?.let { "$it ${if (it == 1) "ignore" else "ignores"} ${LABELS.getValue(v)}" } }
        } + listOfNotNull(PARTIAL.takeIf { partial }) + listOfNotNull(notAudited.takeIf { it > 0 }?.let { "$it not audited" })
        if (parts.isEmpty() && rows.isEmpty()) return Model(header, emptyList(), 0, NO_IGNORES)
        return Model((listOf(header) + parts).joinToString(" · "), rows.take(CAP), (rows.size - CAP).coerceAtLeast(0), null)
    }

    /**
     * The pane for [path] read from [history]. A report that cannot be read is a note, never an exception text;
     * [reportExists] tells a deleted file from a damaged one. Null before any audit run.
     */
    fun forPath(
        history: RunHistory, path: String, reportRoot: String?, reportExists: (pl.rynasiewicz.mutationtesting.history.HistoryEntry) -> Boolean,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), now: java.time.Instant = java.time.Instant.now(),
    ): Model? {
        val entry = TargetRuns.of(history, path, reportRoot).audit ?: return null
        val results = try {
            AuditRun.results(history, path, reportRoot)
        } catch (e: java.io.IOException) {
            return if (reportExists(entry)) unreadable() else missing()
        } catch (e: com.fasterxml.jackson.core.JacksonException) {
            return if (reportExists(entry)) unreadable() else missing()
        }
        val counts = if (results.legacyRemovable > 0) results.verdicts + (AuditVerdict.noLongerNeeded to (results.verdicts[AuditVerdict.noLongerNeeded] ?: 0) + results.legacyRemovable) else results.verdicts
        val header = "Last audit: ${ExplorerSurvivors.shortDate(entry, zone, now)}"
        return of(header, counts, results.lines, (entry.unaudited ?: 0) + results.legacyNotAudited, entry.partialRun)
    }

    fun missing() = Model(null, emptyList(), 0, MISSING)

    fun unreadable() = Model(null, emptyList(), 0, UNREADABLE)
}
