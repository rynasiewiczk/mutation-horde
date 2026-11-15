package pl.rynasiewicz.mutationtesting.toolwindow.explorer

/**
 * What the banner above the survivors list says: the run's warnings collapsed to a "n warnings" [summary]
 * with a Show/Hide [toggle], and the adapter-update notice. Both are null without warnings; [details] is empty while collapsed.
 */
data class SurvivorBanner(val summary: String?, val toggle: String?, val details: List<String>, val updateNotice: String?) {
    companion object {
        /** Null when there is nothing to say. A warning equal to [updateNotice], or repeated, is listed once at most. */
        fun of(warnings: List<String>, updateNotice: String?, expanded: Boolean): SurvivorBanner? {
            val shown = warnings.filterNot { it == updateNotice }.distinct()
            if (shown.isEmpty() && updateNotice == null) return null
            if (shown.isEmpty()) return SurvivorBanner(null, null, emptyList(), updateNotice)
            val noun = if (shown.size == 1) "warning" else "warnings"
            return SurvivorBanner("${shown.size} $noun", if (expanded) "Hide" else "Show", if (expanded) shown else emptyList(), updateNotice)
        }
    }
}
