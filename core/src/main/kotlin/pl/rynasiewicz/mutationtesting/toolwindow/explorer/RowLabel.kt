package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.report.ScoreLevel

/**
 * Everything one Explorer row shows, decided once so the renderer only maps it to icons and colours:
 * the [icon] (a folder overlays it, with [folderCheck] on a scored folder), the name's weight, the
 * [score] text and the colour keys behind it, the [badge] and its [badgeTone] (null reads grey italic),
 * the file's [note], the plain-text [tooltip], and whether hovering offers Dismiss.
 */
data class RowLabel(
    val icon: StatusIcon,
    val folder: Boolean,
    val folderCheck: ScoreLevel?,
    val bold: Boolean,
    val score: String,
    val scoreLevel: ScoreLevel?,
    val approximate: Boolean,
    val badge: String?,
    val badgeTone: StatusTone?,
    val note: String?,
    val tooltip: String,
    val dismissable: Boolean,
) {
    companion object {
        fun of(node: ExplorerNode): RowLabel {
            val status = ExplorerBadges.status(node)
            val presentation = ExplorerStatus.presentation(status)
            val folder = node as? ExplorerFolder
            val file = node as? ExplorerTarget
            return RowLabel(
                icon = presentation.icon,
                folder = folder != null,
                folderCheck = folder?.let(FolderCheck::level),
                bold = folder != null,
                score = ScoreText.display(status, node.score),
                scoreLevel = node.score.level,
                approximate = ExplorerStatus.approximate(status),
                badge = if (folder != null) ExplorerBadges.rollUp(folder) else ExplorerBadges.badge(file!!),
                badgeTone = if (folder != null) null else presentation.tone.takeIf { it != StatusTone.NONE },
                note = file?.reuseNote,
                tooltip = if (file != null) ExplorerBadges.tooltip(file, node.score.tooltip) else ExplorerBadges.tooltip(node.staleness, node.score.tooltip),
                dismissable = file?.dismissKey != null,
            )
        }
    }
}
