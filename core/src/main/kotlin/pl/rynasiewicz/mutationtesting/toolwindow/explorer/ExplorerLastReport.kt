package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.console.RelatedTest
import java.nio.file.Path
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong

/** A stored report to open in a Run window tab: its [file] and the tab [name] naming the run. */
data class LastReport(val file: Path, val name: String)

/**
 * "Open Last Report": the stored report of the run [RunResolver] picks for a target, the same run its
 * score and survivors come from, subset reruns aside. Null when the target has no run.
 */
object ExplorerLastReport {
    fun of(history: RunHistory, path: String, reportRoot: String?, reportsDir: Path, workspace: String, zone: ZoneId = ZoneId.systemDefault()): LastReport? {
        val entry = TargetRuns.of(history, path, reportRoot).shown ?: return null
        return LastReport(reportsDir.resolve(entry.report), "${ExplorerSurvivors.header(entry, zone)} ($workspace)")
    }
}

/**
 * What the Explorer's context actions need to decide whether they are enabled, computed on a pooled
 * thread when the selection or the run history changes. Actions read Swing selection, so they stay on
 * the EDT, and must not touch the file system there: they read only this snapshot.
 */
data class ExplorerActionState(
    val lastReport: LastReport? = null,
    val survivorTests: Map<String, List<RelatedTest>> = emptyMap(),
    /** The survivor rows' workspace files found on disk; null until the pooled job has looked, when every file counts as present. */
    val existingFiles: Set<String>? = null,
) {
    /** Whether a survivor's workspace [file] is still on disk, as far as the pooled job has found out. */
    fun fileExists(file: String): Boolean = existingFiles?.contains(file) ?: true

    /** "Open Last Report" is enabled exactly when the stored report file was found. */
    val canOpenLastReport: Boolean get() = lastReport != null

    /** The tests "Open Test" offers for a Survivors row; empty disables the action. */
    fun survivorTests(row: SurvivorRow?): List<RelatedTest> = row?.let { survivorTests[it.mutantId] }.orEmpty()

    companion object {
        val EMPTY = ExplorerActionState()

        /**
         * Runs the slow reads: [lastReport] resolves the stored report (null when the file does not
         * [exists] or the read fails), [testsFor] resolves each survivor row's tests (empty on failure).
         */
        fun compute(
            lastReport: () -> LastReport?,
            exists: (Path) -> Boolean,
            rows: List<SurvivorRow>,
            fileExists: (String) -> Boolean = { true },
            testsFor: (SurvivorRow) -> List<RelatedTest>,
        ): ExplorerActionState {
            val last = runCatching { lastReport()?.takeIf { exists(it.file) } }.getOrNull()
            val tests = rows.associate { row -> row.mutantId to runCatching { testsFor(row) }.getOrDefault(emptyList()) }
                .filterValues { it.isNotEmpty() }
            val existing = rows.map { it.file }.distinct().filter { runCatching { fileExists(it) }.getOrDefault(false) }.toSet()
            return ExplorerActionState(last, tests, existing)
        }
    }
}

/**
 * Holds the latest [ExplorerActionState]. Each recompute takes a generation from [begin]; [publish]
 * keeps a result only when no newer recompute started since, so a slow, stale job never overwrites
 * the state of the current selection.
 */
class ExplorerActionStateCache {
    private val generation = AtomicLong()

    @Volatile
    var state: ExplorerActionState = ExplorerActionState.EMPTY
        private set

    /** Starts a recompute; the state is cleared so actions stay disabled until its result lands. */
    fun begin(): Long = synchronized(this) {
        state = ExplorerActionState.EMPTY
        generation.incrementAndGet()
    }

    /** Keeps [result] when [gen] is still the latest generation; returns whether it was kept. */
    fun publish(gen: Long, result: ExplorerActionState): Boolean = synchronized(this) {
        if (gen != generation.get()) return false
        state = result
        true
    }
}
