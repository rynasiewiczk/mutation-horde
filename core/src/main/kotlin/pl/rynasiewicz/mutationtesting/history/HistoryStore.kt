package pl.rynasiewicz.mutationtesting.history

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict
import pl.rynasiewicz.mutationtesting.controller.Closures
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.controller.RunFingerprint
import pl.rynasiewicz.mutationtesting.controller.RunWarning
import pl.rynasiewicz.mutationtesting.controller.UsedTest
import pl.rynasiewicz.mutationtesting.report.Metrics
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Where a reused file's results were verified: [from] is the run id of the original verification, [hops] how many
 * runs have carried them forward since, [verifiedAtMillis] when that verification started.
 */
data class ReusedFile(val from: String = "", val hops: Int = 0, val verifiedAtMillis: Long = 0)

/**
 * One stored run. [statuses] maps each mutant key to its final status. `closures` is the retired map-per-file form of
 * [closureDigests]: an entry that holds it still loads, and reads as written before [Closures.VERSION].
 */
@JsonIgnoreProperties("closures")
data class HistoryEntry(
    val runId: String = "",
    /** [BaselineRules.ENTRY_VERSION] of the format this entry is written in. */
    val entryVersion: Int = BaselineRules.ENTRY_VERSION,
    val workspace: String = "",
    val finishedAtMillis: Long = 0,
    val report: String = "",
    val sampled: Boolean = false,
    val sampleSize: Int? = null,
    val stableIds: Boolean = false,
    val mutationScore: Double? = null,
    val statuses: Map<String, MutantStatus> = emptyMap(),
    /** The target the run was for, as passed in `${target}`. */
    val target: String? = null,
    /** The watched files' content hashes when the run started, for staleness. */
    val watched: Map<String, String> = emptyMap(),
    /** Every report file's content hash when the run started, by workspace path, so highlights know the code has not moved. */
    val sources: Map<String, String> = emptyMap(),
    /** `${tests}` was a selection, not the full test set. */
    val testsRestricted: Boolean = false,
    /** A rerun of part of an earlier run (Rerun Failed). */
    val subset: Boolean = false,
    /** What the run depended on beyond source content; null for an entry written before it was recorded. */
    val fingerprint: RunFingerprint? = null,
    /** The tests the run used, by workspace path; null for an entry written before it was recorded. */
    val tests: Map<String, UsedTest>? = null,
    /** The dependency manifests the config names (`tests.manifests`), with a content hash each; null for an older entry. */
    val manifests: Map<String, String>? = null,
    /** The user narrowed `${tests}`; null for an entry written before it was recorded, which falls back to [testsRestricted]. */
    val narrowed: Boolean? = null,
    /** When the run started; null for an older entry. An input modified after this may not be in the run. */
    val startedAtMillis: Long? = null,
    /** The run's `warning` events in arrival order; null for an entry written before they were recorded. */
    val warnings: List<RunWarning>? = null,
    /** The tests the run found flaky, sorted and unique ([FlakyNames]); null for an entry written before they were recorded. */
    val flakyTests: List<String>? = null,
    /** Run with ignores tested rather than skipped (ADR 0027): its results are not the target's real ones. */
    val audit: Boolean = false,
    /** [MutantKeys.VERSION] the [statuses] keys are in; empty for an entry written before the composite key. */
    val keyVersion: String = "",
    /** One digest of each file's import closure when the run started, by workspace path; null when none was known. */
    val closureDigests: Map<String, String>? = null,
    /** [Closures.VERSION] the [closureDigests] are in; empty for an entry written before closures were digests. */
    val closureVersion: String = "",
    /** The files whose results were carried over from an earlier run, by workspace path; null when the run reused nothing or predates reuse. */
    val reused: Map<String, ReusedFile>? = null,
    /** The run did not test everything it claims (the adapter said so, or it exited non-zero): stored for the record, never a full run. */
    val partialRun: Boolean = false,
    /** Why the adapter called the run partial, when it said. */
    val partialReason: String? = null,
    /** In an audit run, how many ignores the adapter could not test (`runFinished.unaudited`); null when it said nothing. */
    val unaudited: Int? = null,
    /** An audit run's `auditVerdict` per mutant key, like [statuses]; empty for another run or an entry written before verdicts. */
    val auditVerdicts: Map<String, AuditVerdict> = emptyMap(),
) {
    /** The run was sampled by a raw `--sample` argument in its run command (a count per file), not by the `sample` capability. */
    @get:JsonIgnore
    val samplePerFile: Boolean get() = sampled && fingerprint?.keys?.get("run.argv")?.let { it.contains("\"--sample") && !it.contains("\${sample}") } == true

    /** "sampled (20/file)" or "sampled, 30 mutants"; empty for a run that was not sampled. */
    @get:JsonIgnore
    val sampleText: String get() = when {
        !sampled -> ""
        samplePerFile && sampleSize != null -> "sampled ($sampleSize/file)"
        else -> "sampled, ${sampleSize ?: "?"} mutants"
    }

    /** Its keys can be joined to another run's: id keys always, position keys only once re-keyed. */
    @get:JsonIgnore
    val comparable: Boolean get() = stableIds || keyVersion == MutantKeys.VERSION

    /** The earliest moment any of this run's results was verified: its own start, or an older one for a reused file. */
    @get:JsonIgnore
    val verifiedSinceMillis: Long get() = (reused.orEmpty().values.map { it.verifiedAtMillis } + (startedAtMillis ?: finishedAtMillis)).min()

    @get:JsonIgnore
    val finishedAt: Instant get() = Instant.ofEpochMilli(finishedAtMillis)

    /** Sampled, user-narrowed, a subset rerun or an incomplete run: it never clears staleness. */
    @get:JsonIgnore
    val partial: Boolean get() = sampled || narrowedRun || subset || partialRun

    /** The user narrowed `${tests}`: its survivors include mutants the full suite kills. */
    @get:JsonIgnore
    val narrowedRun: Boolean get() = narrowed ?: testsRestricted

    /** May give a shown score: not a subset rerun, an audit run or an incomplete run. */
    @get:JsonIgnore
    val scored: Boolean get() = !subset && !audit && !partialRun
}

/**
 * Everything [HistoryStore.record] stores about one finished run. [report] is null when the report failed validation;
 * [invalid] is set when the user saved a target during the run.
 */
data class RunRecord(
    val run: ReconciledRun,
    val report: MutationReport?,
    val invalid: Boolean,
    val stableIds: Boolean,
    val sampleSize: Int?,
    val target: String? = null,
    val watched: Map<String, String> = emptyMap(),
    val testsRestricted: Boolean = false,
    val sources: Map<String, String> = emptyMap(),
    val subset: Boolean = false,
    val fingerprint: RunFingerprint? = null,
    val tests: Map<String, UsedTest>? = null,
    val manifests: Map<String, String>? = null,
    val narrowed: Boolean = testsRestricted,
    val startedAtMillis: Long? = null,
    val warnings: List<RunWarning> = emptyList(),
    val flakyTests: List<String> = emptyList(),
    val audit: Boolean = false,
    val closures: Map<String, String>? = null,
    val reused: Map<String, ReusedFile>? = null,
    val partialRun: Boolean = false,
    val partialReason: String? = null,
    val unaudited: Int? = null,
)

sealed interface RecordResult {
    data class Stored(val entry: HistoryEntry) : RecordResult
    data class Skipped(val reason: String) : RecordResult
}

/** [skipped] are the rows that gave no entry, for the delta search; each also has its notice in [problems]. */
data class HistoryLoad(val entries: List<HistoryEntry>, val problems: List<String>, val skipped: List<SkippedRow> = emptyList())

/** The run a score comes from, and a sampled run newer than it, if any. */
data class ShownScore(val entry: HistoryEntry, val sampledNewer: HistoryEntry?)

enum class Change { NEWLY_KILLED, NEWLY_SURVIVED }

/**
 * A workspace's run history under `storage.reports`: each complete, valid run's reconciled report,
 * named by `storage.reportName`, beside a small entry file. Partial and invalid runs and runs whose
 * report failed validation are not results and are never stored.
 */
class HistoryStore(private val dir: Path, private val workspace: String, private val storage: Storage, private val now: () -> Instant = Instant::now) {
    /** Stores a finished run described by [r]. */
    fun record(r: RunRecord): RecordResult {
        val (run, report, invalid, stableIds, sampleSize) = r
        val target = r.target
        val watched = r.watched
        val testsRestricted = r.testsRestricted
        val sources = r.sources
        val subset = r.subset
        val fingerprint = r.fingerprint
        val tests = r.tests
        val manifests = r.manifests
        val narrowed = r.narrowed
        val startedAtMillis = r.startedAtMillis
        val warnings = r.warnings
        val flakyTests = r.flakyTests
        val audit = r.audit
        val closures = r.closures
        val reused = r.reused
        val partialRun = r.partialRun
        val partialReason = r.partialReason
        val unaudited = r.unaudited
        when {
            run.partial -> return RecordResult.Skipped("the run ended without runFinished")
            invalid -> return RecordResult.Skipped("a target file was saved during the run")
            report == null -> return RecordResult.Skipped("the report failed validation")
        }
        val runId = nextRunId()
        val name = storage.reportName!!.replace(RUN_ID, runId).replace(WORKSPACE, workspace)
        Files.createDirectories(dir)
        Files.write(dir.resolve(name), ConfigJson.mapper.writeValueAsBytes(report!!.toJson()))
        val keys = MutantKeys.compute(report.mutants, report.files.mapValues { it.value.source }, stableIds).map { it.key }
        val entry = HistoryEntry(
            runId = runId,
            workspace = workspace,
            finishedAtMillis = now().toEpochMilli(),
            report = name,
            sampled = run.sampled,
            sampleSize = sampleSize,
            stableIds = stableIds,
            mutationScore = Metrics.of(report.mutants.map { it.mutant.status }).mutationScore,
            statuses = keys.zip(report.mutants.map { it.mutant.status }).toMap(),
            target = target,
            watched = watched,
            sources = sources,
            testsRestricted = testsRestricted,
            subset = subset,
            fingerprint = fingerprint,
            tests = tests,
            manifests = manifests,
            narrowed = narrowed,
            startedAtMillis = startedAtMillis,
            warnings = warnings,
            flakyTests = flakyTests,
            audit = audit,
            keyVersion = MutantKeys.VERSION,
            closureDigests = closures,
            closureVersion = Closures.VERSION,
            reused = reused?.ifEmpty { null },
            partialRun = partialRun,
            partialReason = partialReason,
            unaudited = unaudited,
            auditVerdicts = keys.zip(report.mutants).mapNotNull { (key, m) -> m.mutant.auditVerdict(audit)?.let { key to it } }.toMap(),
        )
        Files.write(dir.resolve(name + ENTRY_SUFFIX), ConfigJson.mapper.writeValueAsBytes(entry))
        prune()
        return RecordResult.Stored(entry)
    }

    /** Every readable entry, newest first; an unreadable entry file is reported and skipped. */
    fun load(): HistoryLoad {
        if (!Files.isDirectory(dir)) return HistoryLoad(emptyList(), emptyList())
        val problems = mutableListOf<String>()
        val skipped = mutableListOf<SkippedRow>()
        fun skip(kind: SkippedRow.Kind, atMillis: Long, notice: String, target: String? = null, runId: String? = null) {
            problems += notice
            skipped += SkippedRow(kind, atMillis, notice, target, runId)
        }
        val entries = Files.list(dir).use { files -> files.filter { it.fileName.toString().endsWith(ENTRY_SUFFIX) }.toList() }.mapNotNull { file ->
            val tree = runCatching { ConfigJson.mapper.readTree(file.toFile()) }.getOrNull()
            val modified = runCatching { Files.getLastModifiedTime(file).toMillis() }.getOrDefault(0L)
            if (tree == null || !tree.isObject) {
                skip(SkippedRow.Kind.CORRUPT, modified, "Skipped unreadable history file $file; no newly survived count across it")
                return@mapNotNull null
            }
            if (tree.path("entryVersion").asInt(BaselineRules.ENTRY_VERSION) > BaselineRules.ENTRY_VERSION) {
                skip(SkippedRow.Kind.NEWER_PLUGIN, tree.path("finishedAtMillis").asLong(modified), "Skipped history file $file written by a newer plugin version; it is left as it is", tree.path("target").takeIf { it.isTextual }?.asText(), tree.path("runId").takeIf { it.isTextual }?.asText())
                return@mapNotNull null
            }
            val entry = runCatching { ConfigJson.mapper.treeToValue(tree, HistoryEntry::class.java) }.getOrElse {
                skip(SkippedRow.Kind.CORRUPT, tree.path("finishedAtMillis").asLong(modified), "Skipped unreadable history file $file: ${it.message}", tree.path("target").takeIf { t -> t.isTextual }?.asText(), tree.path("runId").takeIf { t -> t.isTextual }?.asText())
                return@mapNotNull null
            }
            rekey(file, entry) ?: run {
                skip(SkippedRow.Kind.UNMIGRATABLE, entry.finishedAtMillis, "Discarded history entry ${entry.runId}: it could not be migrated, a fresh baseline is taken", entry.target, entry.runId)
                null
            }
        }
        return HistoryLoad(entries.sortedWith(NEWEST_FIRST), problems, skipped)
    }

    /**
     * An entry stored under an older key version, re-keyed in memory by zipping the keys [MutantKeys.compute] gives its
     * stored report with that report's final statuses, so a key-version bump never drops a status and mutants whose old
     * keys collided keep their own. The migrated entry is written back once, through a temp file and an atomic move, so
     * the next load finds it current; a failed write leaves the stored file as it was. When the report cannot be read the
     * entry cannot be migrated: null, and the caller discards it.
     */
    private fun rekey(file: Path, entry: HistoryEntry): HistoryEntry? {
        if (entry.stableIds || entry.keyVersion == MutantKeys.VERSION) return entry
        val report = runCatching { report(entry) }.getOrNull() ?: return null
        val keys = MutantKeys.compute(report.mutants, report.files.mapValues { it.value.source }, false)
        val statuses = keys.map { it.key }.zip(report.mutants.map { it.mutant.status }).toMap()
        return entry.copy(statuses = statuses, keyVersion = MutantKeys.VERSION).also { writeBack(file, it) }
    }

    /** Runs just before a migrated entry is written back; a test uses it to interleave a concurrent change. */
    internal var beforeWriteBack: () -> Unit = {}

    private fun writeBack(file: Path, entry: HistoryEntry) {
        var temp: Path? = null
        try {
            temp = Files.createTempFile(file.parent, file.fileName.toString(), ".tmp")
            Files.write(temp, ConfigJson.mapper.writeValueAsBytes(entry))
            beforeWriteBack()
            if (!Files.exists(file) || !Files.exists(dir.resolve(entry.report))) {
                Files.deleteIfExists(temp)
                return
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            temp?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    /**
     * The score to show: the newest full run, with a sampled run newer than it beside as [ShownScore.sampledNewer]. With no
     * full run there is no score (a sampled run's score is an estimate, labelled as such and never the shown one). Subset
     * and audit runs never count.
     */
    fun shownScore(): ShownScore? {
        val scored = load().entries.filter { it.scored }
        val full = scored.firstOrNull { !it.partial } ?: return null
        return ShownScore(full, scored.takeWhile { it !== full }.firstOrNull { it.sampled })
    }

    /** The run whose score is shown: the newest full run, else the newest sampled one; see [shownScore]. */
    fun lastScore(): HistoryEntry? = shownScore()?.entry

    /** The newest stored run for [target], subset reruns aside. */
    fun lastFor(target: String): HistoryEntry? = load().entries.firstOrNull { it.target == target && it.scored }

    /** The newest full run for [target], not [HistoryEntry.partial], the one [staleness] judges; a partial run never clears a stale badge. */
    fun lastFullFor(target: String): HistoryEntry? = load().entries.firstOrNull { it.target == target && !it.partial && !it.audit }

    /** Where [entry]'s stored report is on disk. */
    fun reportPath(entry: HistoryEntry): Path = dir.resolve(entry.report).toAbsolutePath()

    /** The reconciled report stored with [entry]. */
    fun report(entry: HistoryEntry): MutationReport = MutationReport.read(Files.readString(dir.resolve(entry.report)))

    /**
     * Drops runs past `keepRuns` or older than `keepDays`, whichever is stricter. The newest run always stays, and so
     * does the newest full run of each target (neither partial nor audit): it is the reuse source and the staleness
     * baseline, and a burst of diff or sampled runs must not push it out.
     */
    fun prune() {
        val entries = load().entries
        val cutoff = storage.keepDays?.let { now().minus(Duration.ofDays(it.toLong())) }
        val kept = entries.take(1).toSet() + entries.filter { !it.partial && !it.audit }.distinctBy { it.target }
        entries.filterIndexed { i, entry ->
            val pastCount = storage.keepRuns?.let { i >= it } == true
            val pastAge = cutoff?.let { entry.finishedAt.isBefore(it) } == true
            entry !in kept && (pastCount || pastAge)
        }.forEach { entry ->
            Files.deleteIfExists(dir.resolve(entry.report))
            Files.deleteIfExists(dir.resolve(entry.report + ENTRY_SUFFIX))
        }
    }

    private fun nextRunId(): String {
        val base = ID_FORMAT.format(now())
        val taken = load().entries.map { it.runId }.toSet()
        return generateSequence(0) { it + 1 }.map { if (it == 0) base else "$base-$it" }.first { it !in taken }
    }

    companion object {
        /** By finish time, then by run id with a longer collision suffix (`-10`) after a shorter one (`-9`). */
        private val NEWEST_FIRST: Comparator<HistoryEntry> =
            compareByDescending<HistoryEntry> { it.finishedAtMillis }.thenByDescending { it.runId.length }.thenByDescending { it.runId }
        const val RUN_ID = "{runId}"
        const val WORKSPACE = "{workspace}"

        /** Appended to a stored report's file name for its history entry. */
        const val ENTRY_SUFFIX = ".entry.json"

        /** UTC to the millisecond, so run ids sort in time order. */
        private val ID_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS'Z'").withZone(ZoneOffset.UTC)

        /** Per-mutant status changes between two runs, for stable keys present in both; none across an audit run or an entry that is not [HistoryEntry.comparable]. */
        fun changes(older: HistoryEntry, newer: HistoryEntry): Map<String, Change> =
            if (older.audit || newer.audit || !older.comparable || !newer.comparable) emptyMap() else newer.statuses.mapNotNull { (key, status) ->
                if (!MutantKeys.isStable(key)) return@mapNotNull null
                val before = older.statuses[key] ?: return@mapNotNull null
                when {
                    before.undetected() && status.detected() -> key to Change.NEWLY_KILLED
                    before.detected() && status.undetected() -> key to Change.NEWLY_SURVIVED
                    else -> null
                }
            }.toMap()

        private fun MutantStatus.detected() = this == MutantStatus.Killed || this == MutantStatus.Timeout
        private fun MutantStatus.undetected() = this == MutantStatus.Survived || this == MutantStatus.NoCoverage
    }
}
