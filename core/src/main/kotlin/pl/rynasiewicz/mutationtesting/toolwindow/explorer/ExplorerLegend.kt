package pl.rynasiewicz.mutationtesting.toolwindow.explorer

/** The legend behind the Targets header's help icon: one row per [RowStatus], read from [ExplorerStatus] so it cannot drift. */
object ExplorerLegend {
    data class Row(val status: RowStatus, val icon: StatusIcon, val tone: StatusTone, val label: String, val action: String)

    /** Every status in severity order, most urgent first; statuses outside the order follow. */
    fun rows(): List<Row> = RowStatus.entries
        .map { it to ExplorerStatus.presentation(it) }
        .sortedByDescending { (_, p) -> p.severity }
        .map { (status, p) -> Row(status, p.icon, p.tone, p.label ?: NO_BADGE, p.tooltipAction) }

    /** The legend as tooltip HTML, one "label: action" line per row. */
    fun html(): String = rows().joinToString("<br>", "<html>", "</html>") { "<b>${escape(it.label)}</b>: ${escape(it.action)}" }

    private const val NO_BADGE = "Up to date"

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
