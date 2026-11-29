package pl.rynasiewicz.mutationtesting.toolwindow.explorer

/**
 * What the banner above the survivors list says: the run's warnings collapsed to a "n warnings" [summary]
 * with a Show/Hide [toggle], the flaky-test line with its own [flakyToggle], and the adapter-update notice.
 * [details] and [flakyDetails] are empty while collapsed.
 */
data class SurvivorBanner(
    val summary: String?,
    val toggle: String?,
    val details: List<String>,
    val updateNotice: String?,
    val flakyLine: String? = null,
    val flakyToggle: String? = null,
    val flakyDetails: List<String> = emptyList(),
) {
    companion object {
        /**
         * Null when there is nothing to say. A warning equal to [updateNotice], or repeated, is listed once at most.
         * [flaky] is kept out of the generic warnings count: pass the other warnings in [warnings].
         */
        fun of(
            warnings: List<String>,
            updateNotice: String?,
            expanded: Boolean,
            flaky: ExplorerBadges.FlakyNote? = null,
            flakyExpanded: Boolean = false,
        ): SurvivorBanner? {
            val shown = warnings.filterNot { it == updateNotice }.distinct()
            if (shown.isEmpty() && updateNotice == null && flaky == null) return null
            val flakyLine = flaky?.line
            val flakyToggle = flaky?.let { if (flakyExpanded) "Hide tests" else "Show tests" }
            val flakyDetails = if (flaky != null && flakyExpanded) flaky.listed else emptyList()
            if (shown.isEmpty()) return SurvivorBanner(null, null, emptyList(), updateNotice, flakyLine, flakyToggle, flakyDetails)
            val noun = if (shown.size == 1) "warning" else "warnings"
            return SurvivorBanner("${shown.size} $noun", if (expanded) "Hide" else "Show", if (expanded) shown else emptyList(), updateNotice, flakyLine, flakyToggle, flakyDetails)
        }
    }
}
