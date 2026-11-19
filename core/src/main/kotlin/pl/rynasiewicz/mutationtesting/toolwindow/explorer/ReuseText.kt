package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.MAX_REUSE_HOPS
import pl.rynasiewicz.mutationtesting.history.ReusedFile
import java.time.Instant
import java.time.ZoneId

/**
 * How the Explorer marks reused results: as provenance next to a score, never as a status of its own, so the
 * score is unchanged and reuse never gates anything.
 */
object ReuseText {
    /** The muted text after a file node's name. */
    fun fileNote(file: ReusedFile, zone: ZoneId = ZoneId.systemDefault()): String =
        "reused - verified ${date(file.verifiedAtMillis, zone)} (hop ${file.hops}/$MAX_REUSE_HOPS)"

    /** The score tooltip line for a run that carried [reused] of its [total] files over; null when it carried none. */
    fun scoreNote(reused: List<ReusedFile>, total: Int, zone: ZoneId = ZoneId.systemDefault()): String? {
        if (reused.isEmpty()) return null
        return "${reused.size} of $total files reused, oldest verified ${date(reused.minOf { it.verifiedAtMillis }, zone)}"
    }

    /** [tooltip] with [note] on its own line after it. */
    fun join(tooltip: String?, note: String?): String? = listOfNotNull(tooltip, note).takeIf { it.isNotEmpty() }?.joinToString("\n")

    private fun date(millis: Long, zone: ZoneId) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toString()
}
