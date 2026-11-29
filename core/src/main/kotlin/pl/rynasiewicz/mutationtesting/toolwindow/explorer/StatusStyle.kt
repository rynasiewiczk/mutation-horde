package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.report.ScoreLevel

/** A theme colour: the IDE theme [key] with [light] and [dark] RGB fallbacks for a theme that lacks it. */
data class ThemeColor(val key: String, val light: Int, val dark: Int)

/** The colours and text style the Explorer renderer applies; platform-free so each choice can be unit tested. */
object StatusStyle {
    private val ERROR = ThemeColor("Label.errorForeground", 0xC7222D, 0xFF5261)
    private val WARNING = ThemeColor("Label.warningForeground", 0xB86E00, 0xE0A030)
    private val INFO = ThemeColor("Label.infoForeground", 0x2E6BD0, 0x6FA0E8)
    private val MUTED = ThemeColor("Label.disabledForeground", 0x8C8C8C, 0x7A7A7A)
    private val SUCCESS = ThemeColor("Label.successForeground", 0x2F7D32, 0x62B565)

    /** The badge colour for [tone]; null for [StatusTone.NONE], which shows no badge. */
    fun badgeColor(tone: StatusTone): ThemeColor? = when (tone) {
        StatusTone.ERROR -> ERROR
        StatusTone.WARNING -> WARNING
        StatusTone.INFO -> INFO
        StatusTone.MUTED -> MUTED
        StatusTone.NONE -> null
    }

    /** The score colour: the level's colour when the score is exact, grey when it is approximate. */
    fun scoreColor(level: ScoreLevel?, approximate: Boolean): ThemeColor = when {
        approximate || level == null -> MUTED
        else -> when (level) {
            ScoreLevel.HIGH -> SUCCESS
            ScoreLevel.WARNING -> WARNING
            ScoreLevel.LOW -> ERROR
        }
    }

    /** Whether [status] shows its score as approximate (any non-fresh status that still has a score). */
    fun approximate(status: RowStatus): Boolean = status != RowStatus.FRESH && status != RowStatus.NOT_RUN && status != RowStatus.NO_RELATED_TESTS
}
