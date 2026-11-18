package pl.rynasiewicz.mutationtesting.toolwindow.explorer

/**
 * The score column text for a row: the score as the last full run measured it, marked as approximate when
 * the row is not fresh. A running row keeps the text of its underlying status; only its badge changes.
 */
object ScoreText {
    const val REPORT_MISSING = "Report missing or unreadable"
    private const val APPROXIMATE = "~"
    private const val SAMPLED = " · sampled"

    /**
     * [score] is the formatted percentage of the entry the row shows, null when there is none (no run, no
     * related tests, a partial run without an older full score) or when its report is missing or unreadable.
     * [status] is the row's underlying status, never [RowStatus.RUNNING].
     */
    fun text(status: RowStatus, score: String?, sampled: Boolean = false): String = when {
        score == null -> ""
        status == RowStatus.NOT_RUN || status == RowStatus.NO_RELATED_TESTS -> ""
        status == RowStatus.FRESH -> score + if (sampled) SAMPLED else ""
        else -> APPROXIMATE + score
    }

    /** The note for a sampled run newer than the shown full run, given its formatted [score] and, when known, its [sampleSize]. */
    fun sampledNote(score: String, sampleSize: Int? = null): String =
        "sampled ≈ $score" + if (sampleSize != null) " ($sampleSize ${if (sampleSize == 1) "mutant" else "mutants"})" else ""

    /** The tooltip line explaining an empty score: [REPORT_MISSING] when an entry exists but its report cannot be read. */
    fun emptyTooltip(entryExists: Boolean, score: String?): String? = REPORT_MISSING.takeIf { entryExists && score == null }

    private const val SAMPLED_MARKER = " (sampled"

    /**
     * The column text of [label] for a row in [status]: its percentage through [text], a message such as
     * "no mutants generated" unchanged, and the "no score" placeholder as empty.
     */
    fun display(status: RowStatus, label: ScoreLabel): String {
        if (label.level == null) return if (label.text == ExplorerModel.NO_SCORE) "" else label.text
        val sampled = SAMPLED_MARKER in label.text
        return text(status, label.text.substringBefore(SAMPLED_MARKER), sampled)
    }
}
