package pl.rynasiewicz.mutationtesting.wizard

/** The one reading of a prerequisite result for the summary, the technical details and the Preview step. */
object PrerequisiteReport {
    /** Shown on Preview only while some row is still [PrerequisiteGuide.Row.checking]. */
    const val STILL_CHECKING_NOTE = "Prerequisites still being checked are checked again after Finish."

    /**
     * `<name>: <description>: <status words>. <hint>`; [name] is the workspace, left out when null.
     * The status is [PrerequisiteGuide.statusLabel], never the enum name; [detail] adds the probe's detail.
     */
    fun line(name: String?, result: PrerequisiteCheck.Result, detail: Boolean = false): String {
        val extra = if (detail) result.detail?.let { " ($it)" }.orEmpty() else ""
        val prefix = name?.let { "$it: " }.orEmpty()
        return "$prefix${result.prerequisite.description}: ${PrerequisiteGuide.statusLabel(result)}$extra. ${result.hint}".trim()
    }

    /** One line per row that is checking or needs attention (not OK, not created by setup), plus [STILL_CHECKING_NOTE] when any row is still checking. */
    fun previewNotes(rows: List<PrerequisiteGuide.Row>): List<String> {
        val lines = rows.mapNotNull { row ->
            when {
                row.checking -> "${row.workspace.name}: ${row.result.prerequisite.description}: Checking…"
                row.status != PrerequisiteCheck.Status.OK && row.status != PrerequisiteCheck.Status.WILL_RUN_IN_SETUP -> line(row.workspace.name, row.result, detail = true)
                else -> null
            }
        }
        return if (rows.any { it.checking }) lines + STILL_CHECKING_NOTE else lines
    }
}
