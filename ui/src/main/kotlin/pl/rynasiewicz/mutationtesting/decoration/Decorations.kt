package pl.rynasiewicz.mutationtesting.decoration

import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.controller.Location
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.report.Metrics
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.ExplorerModel
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.RunHistory
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.RunResolver
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.ScoreLabel
import java.nio.file.Path

/**
 * Report file keys and workspace paths. A file's workspace path keeps its on-disk case and `/`
 * separators; it is compared with report keys case-sensitively on every OS, as globs are. Only the
 * workspace root itself is compared by the file system's own rule.
 */
object ReportKeys {
    private const val SEPARATOR = "/"

    /** [file] relative to [workspaceRoot] with `/` separators, or null when it lies outside. */
    fun workspacePath(file: Path, workspaceRoot: Path): String? {
        val path = file.toAbsolutePath().normalize()
        val root = workspaceRoot.toAbsolutePath().normalize()
        if (!path.startsWith(root)) return null
        return root.relativize(path).joinToString(SEPARATOR).takeUnless { path == root }.orEmpty()
    }

    fun toWorkspace(key: String, reportRoot: String?): String = join(segments(reportRoot) + segments(key))

    /** The report key for [workspacePath], or null when it is not under `reportRoot`. */
    fun toReport(workspacePath: String, reportRoot: String?): String? {
        val base = segments(reportRoot)
        val path = segments(workspacePath)
        if (path.size < base.size || path.subList(0, base.size) != base) return null
        return join(path.drop(base.size))
    }

    /** Whether [path] is [folder] or below it; `""` is the workspace root. */
    fun encloses(folder: String, path: String) = folder.isEmpty() || path == folder || path.startsWith(folder + SEPARATOR)

    private fun segments(path: String?) = path.orEmpty().split(SEPARATOR).filter { it.isNotEmpty() }

    private fun join(segments: List<String>) = segments.joinToString(SEPARATOR)
}

/** Report locations as document offsets: 1-based line and column, end exclusive; anything out of range is clamped. */
object DocumentRanges {
    fun range(text: CharSequence, location: Location): IntRange {
        val starts = lineStarts(text)
        val start = offset(text, starts, location.start.line, location.start.column)
        val end = offset(text, starts, location.end.line, location.end.column).coerceAtLeast(start)
        return start until end
    }

    private fun lineStarts(text: CharSequence): List<Int> = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }

    private fun offset(text: CharSequence, starts: List<Int>, line: Int, column: Int): Int {
        if (line > starts.size) return text.length
        val index = line.coerceAtLeast(1) - 1
        val lineStart = starts[index]
        val lineEnd = if (index + 1 < starts.size) starts[index + 1] - 1 else text.length
        return (lineStart + column.coerceAtLeast(1) - 1).coerceAtMost(lineEnd)
    }
}

enum class HighlightKind { SURVIVED, NO_COVERAGE }

data class Highlight(val range: IntRange, val kind: HighlightKind, val tooltip: String)

/**
 * The undetected mutants of one file from the run [RunResolver.resolveSurvivors] picks for it (newest full run, else sampled; never narrowed or subset).
 * Nothing is shown once the file's content hash differs from the one the run recorded (`sources`, else
 * `watched`), so a highlight never points at code that has since moved; a file with no recorded hash
 * is still shown, labelled unverified, rather than hidden.
 */
object SurvivorHighlights {
    private val KINDS = mapOf(MutantStatus.Survived to HighlightKind.SURVIVED, MutantStatus.NoCoverage to HighlightKind.NO_COVERAGE)

    /** [text] is mapped as an editor document holds it: CRLF counts as one line break, as in an LF-normalised document. */
    fun of(workspacePath: String, text: CharSequence, contentHash: String, runs: RunHistory, reportRoot: String?): List<Highlight> {
        val documentText = text.toString().replace("\r\n", "\n")
        val key = ReportKeys.toReport(workspacePath, reportRoot) ?: return emptyList()
        val entry = RunResolver.resolveSurvivors(runs, workspacePath, reportRoot) ?: return emptyList()
        val report = runs.report(entry).takeIf { key in it.files } ?: return emptyList()
        val recorded = entry.sources[workspacePath] ?: entry.watched[workspacePath]
        if (recorded != null && recorded != contentHash) return emptyList()
        val sampled = if (entry.sampled) " (sampled run, ${entry.sampleSize ?: "?"} mutants)" else ""
        val unverified = if (recorded == null) " (unverified: the run recorded no content hash for this file)" else ""
        return report.files.getValue(key).mutants.mapNotNull { mutant ->
            val kind = KINDS[mutant.status] ?: return@mapNotNull null
            val replacement = mutant.replacement?.let { " -> $it" }.orEmpty()
            Highlight(DocumentRanges.range(documentText, mutant.location), kind, "${mutant.status}: ${mutant.mutatorName}$replacement$sampled$unverified")
        }
    }
}

/**
 * A Project-view score: every file at or below a path contributes its mutants from the run [RunResolver]
 * picks for that file, so a newer run of one file is not hidden by an older run of its folder.
 */
object FolderScores {
    fun label(path: String, runs: RunHistory, reportRoot: String?, thresholds: Thresholds): ScoreLabel? {
        val scored = runs.entries.filter { it.scored }
        val full = scored.filter { !it.partial }
        val usable = scored.filter { !it.narrowedRun }
        // A sampled run never stands in for a full run of the same file; it scores only what no full run covers.
        // A narrowed run reports mutants as surviving that the full suite kills, so it never counts.
        fun pick(target: String) = RunResolver.resolve(runs, full, target, reportRoot) ?: RunResolver.resolve(runs, usable, target, reportRoot)
        // Only a path some run covers is scored; a folder whose files were run piecemeal stays unscored.
        pick(path) ?: return null
        val files = usable.flatMap { entry ->
            runs.report(entry).files.keys.map { ReportKeys.toWorkspace(it, reportRoot) }.filter { ReportKeys.encloses(path, it) }
        }.distinct()
        val picks = files.mapNotNull { file -> pick(file)?.let { file to it } }
        if (picks.isEmpty()) return null
        val statuses = picks.flatMap { (file, entry) ->
            runs.report(entry).mutants.filter { ReportKeys.toWorkspace(it.file, reportRoot) == file }.map { it.mutant.status }
        }
        val metrics = Metrics.of(statuses)
        if (metrics.mutationScore == null) return null
        // Any pick that is not a full run makes the folder's score an estimate, so the label carries that run's sampled note.
        val chosen = picks.map { it.second }.let { entries -> entries.filter { it.partial } .ifEmpty { entries } }
        val newest = chosen.minByOrNull { scored.indexOf(it) }!!
        return ExplorerModel.label(metrics, newest, thresholds)
    }
}
