package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.decoration.DocumentRanges
import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.MutantKeys
import pl.rynasiewicz.mutationtesting.history.RunDelta
import pl.rynasiewicz.mutationtesting.history.text
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One undetected mutant as the Explorer lists it; [file] is the workspace path, [line]/[column] 1-based. */
data class SurvivorRow(
    val file: String,
    val reportKey: String,
    val mutantId: String,
    val line: Int,
    val column: Int,
    val mutator: String,
    val original: String,
    val replacement: String?,
    val noCoverage: Boolean,
    val reason: String?,
    /** Where "Ignore..." writes its marker and the filter it carries ([IgnoreMarker.target]). */
    val ignoreTarget: IgnoreMarker.Target = IgnoreMarker.Target(line, null, null),
    /** The marked line as the run saw it, so "Ignore..." refuses once the file has changed. */
    val lineText: String = "",
    /** Newly survived since the previous run of the target. */
    val isNew: Boolean = false,
    /** The mutant's span and unflattened replacement, for the diff popup ([SurvivorActions.diff]). */
    val location: pl.rynasiewicz.mutationtesting.controller.Location? = null,
    val rawReplacement: String? = null,
    /** The token the adapter says a marker for this mutant names (`ignoreMarkerFilter` on the report's mutant), if it sent one. */
    val ignoreMarkerFilter: String? = null,
    /** Whether any mutant of the row's report carried `ignoreMarkerFilter`; false means an adapter that predates the field. */
    val markerFiltersReported: Boolean = false,
) {
    /** "line 12 · Replaced > with >="; a NoCoverage mutant never ran, so it says that too, and a newly survived one is marked new. */
    val text: String
        get() = "line $line · $description" + (if (noCoverage) " · $NOT_REACHED" else "") + if (isNew) " · $NEW" else ""

    /** What the mutation did, or the mutator id when the report carries no replacement. */
    val description: String
        get() = replacement?.let { "Replaced $original with $it" } ?: "Mutation: $mutator"

    val icon: SurvivorIcon get() = if (noCoverage) SurvivorIcon.NOT_REACHED else SurvivorIcon.SURVIVED

    /** The mutator id, the column and the report's status reason. */
    val tooltip: String
        get() = listOfNotNull("$mutator · line $line, column $column", reason).joinToString("\n")

    companion object {
        const val NOT_REACHED = "Not reached by the selected tests"
        const val NEW = "new"
    }
}

/** The empty Survivors list's text and whether it offers a Run link. */
data class EmptyText(val text: String, val runLink: RunLink, val runDisabledReason: String?)

enum class RunLink { NONE, ENABLED, DISABLED }

/** A survivor row's icon. Distinct from [StatusIcon]: "not reached" is a runtime fact, not a discovery one. */
enum class SurvivorIcon { SURVIVED, NOT_REACHED }

/** The survivors of a target: [header] names the run they come from, [note] explains an empty list. */
/** [warnings] are the run's `warning` events as one line each, empty when it had none or predates them. */
/** [flakyNames] are the tests the run found flaky, from its `flakyTests` events; empty when none or it predates them. */
/** [newerIncomplete]: a newer run of the same target did not finish, so [entry] is not the latest word on it. */
data class SurvivorList(val entry: HistoryEntry?, val header: String?, val note: String?, val rows: List<SurvivorRow>, val warnings: List<String> = emptyList(), val delta: RunDelta? = null, val deltaNote: String? = null, val newerIncomplete: Boolean = false, val flakyNames: List<String> = emptyList())

/**
 * The Survived and NoCoverage mutants of a target file, or of every file below a folder, from the run
 * [RunResolver] picks for it (the same run its score comes from), subset reruns aside. Sorted by file,
 * then line, then column.
 */
object ExplorerSurvivors {
    const val NO_RUN = "Not run yet"
    const val NO_SURVIVORS = "No surviving mutants."
    const val UNREADABLE = "The run's report could not be read. See idea.log."
    const val NO_SELECTION = "Select a target above to see its survivors"
    private val UNDETECTED = setOf(MutantStatus.Survived, MutantStatus.NoCoverage)
    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val SHORT_DATE_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", java.util.Locale.ENGLISH)
    private val SHORT_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM HH:mm", java.util.Locale.ENGLISH)

    fun rows(history: RunHistory, path: String, reportRoot: String?, zone: ZoneId = ZoneId.systemDefault()): SurvivorList {
        val entry = TargetRuns.of(history, path, reportRoot).survivors
            ?: return SurvivorList(null, null, NO_RUN, emptyList())
        val report = history.report(entry)
        val outcome = RunDelta.find(history.entries, history.skipped, entry)
        val runDelta = (outcome as? pl.rynasiewicz.mutationtesting.history.DeltaOutcome.Found)?.delta
        val keys = MutantKeys.compute(report.mutants, report.files.mapValues { it.value.source }, entry.stableIds)
        val inPath = report.mutants.zip(keys).filter { ReportKeys.encloses(path, ReportKeys.toWorkspace(it.first.file, reportRoot)) }
        val inPathKeys = inPath.map { it.second.key }.toSet()
        val delta = runDelta?.copy(
            newlySurvivedKeys = runDelta.newlySurvivedKeys.intersect(inPathKeys),
            newlyKilledKeys = runDelta.newlyKilledKeys.intersect(inPathKeys),
        )
        val newlySurvived = inPath.filter { it.second.key in delta?.newlySurvivedKeys.orEmpty() }
            .map { it.first.file to it.first.mutant.id }.toSet()
        val markerFiltersReported = report.files.values.any { f -> f.mutants.any { it.raw.has("ignoreMarkerFilter") } }
        val rows = report.files.flatMap { (key, file) ->
            val workspacePath = ReportKeys.toWorkspace(key, reportRoot)
            if (!ReportKeys.encloses(path, workspacePath)) return@flatMap emptyList()
            val source = file.source.replace("\r\n", "\n")
            val lines = source.split('\n')
            file.mutants.filter { it.status in UNDETECTED }.map { m ->
                val target = IgnoreMarker.target(source, m.location, m.replacement.orEmpty())
                SurvivorRow(
                    file = workspacePath,
                    reportKey = key,
                    mutantId = m.id,
                    line = m.location.start.line,
                    column = m.location.start.column,
                    mutator = m.mutatorName,
                    original = source.substring(DocumentRanges.range(source, m.location)).let(::oneLine),
                    replacement = m.replacement?.let(::oneLine),
                    noCoverage = m.status == MutantStatus.NoCoverage,
                    reason = m.raw["statusReason"]?.takeUnless { it.isNull }?.asText(),
                    ignoreTarget = target,
                    lineText = lines.getOrElse(target.line - 1) { "" },
                    isNew = (key to m.id) in newlySurvived,
                    location = m.location,
                    rawReplacement = m.replacement,
                    ignoreMarkerFilter = m.raw["ignoreMarkerFilter"]?.takeUnless { it.isNull }?.asText(),
                    markerFiltersReported = markerFiltersReported,
                )
            }
        }.sortedWith(compareBy<SurvivorRow> { it.file }.thenBy { it.line }.thenBy { it.column })
        // History is newest first, so the entries ahead of [entry] are the newer runs.
        val newerIncomplete = history.entries.takeWhile { it !== entry }.any { it.partialRun && it.target == entry.target }
        return SurvivorList(entry, header(entry, zone), if (rows.isEmpty()) NO_SURVIVORS else null, rows, entry.warnings.orEmpty().map { it.text() }, delta, outcome.takeUnless { it is pl.rynasiewicz.mutationtesting.history.DeltaOutcome.Found }?.text, newerIncomplete, entry.flakyTests.orEmpty())
    }

    /** What the empty Survivors list says; only a target that never ran offers the Run link. */
    fun emptyText(selected: Boolean, list: SurvivorList, runReason: String?): EmptyText = when {
        !selected -> EmptyText(NO_SELECTION, RunLink.NONE, null)
        list.note == NO_RUN -> EmptyText(NO_RUN, if (runReason == null) RunLink.ENABLED else RunLink.DISABLED, runReason)
        else -> EmptyText(list.note ?: NO_SURVIVORS, RunLink.NONE, null)
    }

    /** The rows as a prompt's `{survivors}` value: one line per row, empty with none. */
    fun promptText(list: SurvivorList): String = list.rows.joinToString("\n") { r ->
        val kind = if (r.noCoverage) " [NoCoverage]" else ""
        "- ${r.file}:${r.line}:${r.column} ${r.mutator} ${r.original} -> ${r.replacement.orEmpty()}$kind"
    }

    /**
     * The Survivors header's run part: "Last run: 14 Nov 10:32", plus its size when it was sampled. When a newer run
     * did not finish ([newerIncomplete]) and this one is a full run, it reads "Last full run: ... · newer run incomplete".
     */
    fun lastRun(entry: HistoryEntry, zone: ZoneId = ZoneId.systemDefault(), now: Instant = Instant.now(), newerIncomplete: Boolean = false): String {
        val sampled = if (entry.sampled) " · ${entry.sampleText}" else ""
        val full = newerIncomplete && !entry.partial
        return "Last ${if (full) "full run" else "run"}: ${shortDate(entry, zone, now)}$sampled" + if (newerIncomplete) " · newer run incomplete" else ""
    }

    /** "14 Nov 10:32", with the year when the run is from an earlier one. */
    fun shortDate(entry: HistoryEntry, zone: ZoneId = ZoneId.systemDefault(), now: Instant = Instant.now()): String {
        val sameYear = entry.finishedAt.atZone(zone).year == now.atZone(zone).year
        return (if (sameYear) SHORT_DATE else SHORT_DATE_YEAR).withZone(zone).format(entry.finishedAt)
    }

    /** The run id, kept out of the header text. */
    fun runTooltip(entry: HistoryEntry): String = "Run ${entry.runId}"

    /** The run's id and finish time, plus its size when it was sampled. */
    fun header(entry: HistoryEntry, zone: ZoneId = ZoneId.systemDefault()): String {
        val sampled = if (entry.sampled) " · ${entry.sampleText}" else ""
        return "run ${entry.runId} · ${DATE.withZone(zone).format(entry.finishedAt)}$sampled"
    }

    private fun oneLine(text: String) = text.lines().joinToString(" ") { it.trim() }.trim()
}
