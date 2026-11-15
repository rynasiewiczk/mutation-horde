package pl.rynasiewicz.mutationtesting.toolwindow.explorer

/**
 * What the banner above the survivors list says: the run's warnings collapsed to "n warnings . Show"
 * and the adapter-update notice. [headline] is null without warnings; [details] is empty while collapsed.
 */
data class SurvivorBanner(val headline: String?, val details: List<String>, val updateNotice: String?) {
    companion object {
        /** Null when there is nothing to say. A warning equal to [updateNotice], or repeated, is listed once at most. */
        fun of(warnings: List<String>, updateNotice: String?, expanded: Boolean): SurvivorBanner? {
            val shown = warnings.filterNot { it == updateNotice }.distinct()
            if (shown.isEmpty() && updateNotice == null) return null
            if (shown.isEmpty()) return SurvivorBanner(null, emptyList(), updateNotice)
            val noun = if (shown.size == 1) "warning" else "warnings"
            val toggle = if (expanded) "Hide" else "Show"
            return SurvivorBanner("${shown.size} $noun · $toggle", if (expanded) shown else emptyList(), updateNotice)
        }
    }
}
