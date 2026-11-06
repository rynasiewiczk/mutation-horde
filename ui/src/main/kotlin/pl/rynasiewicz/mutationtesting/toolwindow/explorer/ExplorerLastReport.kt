package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import java.nio.file.Path
import java.time.ZoneId

/** A stored report to open in a Run window tab: its [file] and the tab [name] naming the run. */
data class LastReport(val file: Path, val name: String)

/**
 * "Open Last Report": the stored report of the run [RunResolver] picks for a target, the same run its
 * score and survivors come from, subset reruns aside. Null when the target has no run.
 */
object ExplorerLastReport {
    fun of(history: RunHistory, path: String, reportRoot: String?, reportsDir: Path, workspace: String, zone: ZoneId = ZoneId.systemDefault()): LastReport? {
        val entry = RunResolver.resolve(history, history.entries.filter { !it.subset }, path, reportRoot) ?: return null
        return LastReport(reportsDir.resolve(entry.report), "${ExplorerSurvivors.header(entry, zone)} ($workspace)")
    }
}
