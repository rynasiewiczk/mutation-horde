package pl.rynasiewicz.mutationtesting.toolwindow

import pl.rynasiewicz.mutationtesting.model.LastRun
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** The grey text beside a folder node. */
fun lastRunLabel(run: LastRun?, zone: ZoneId): String {
    if (run == null) return "not run yet"
    val date = dateFormat.format(run.date.atZone(zone))
    if (run.failed) return "$date · ${run.outcome}"
    val parts = mutableListOf(
        date,
        run.score?.let { "$it%" } ?: "no score",
        "${run.killed} killed / ${run.survived} survived",
    )
    if (run.sampled) parts += "sampled"
    return parts.joinToString(" · ")
}

fun folderName(path: String) = path.substringAfterLast('/')

fun testName(path: String) = path.substringAfterLast('/')
