package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.history.HistoryEntry

/** Why a file is tested again instead of carrying its previous statuses forward. */
enum class RetestReason {
    /** No usable previous run, or it holds nothing for this file. */
    NO_PRIOR,
    SOURCE,
    TESTS,
    MANIFEST,
    SETTINGS,
    DEPS,
    /** A previous status that is never carried forward (Timeout, RuntimeError, or one that is not final). */
    STATUS,
}

sealed interface ReuseDecision {
    /** The file's previous statuses stand. */
    data object Reuse : ReuseDecision

    data class Retest(val reason: RetestReason) : ReuseDecision
}

/** One previous mutant result: its [status] and the workspace paths of the tests that killed it, when the report named them. */
data class PriorMutant(val status: MutantStatus, val killedBy: Set<String> = emptySet())

/**
 * What the previous run recorded for one file. [closure] is the content hash of every file in the transitive
 * import closure of the file and its related tests; null when no import graph was available then.
 */
data class PriorFile(val mutants: List<PriorMutant>, val closure: Map<String, String>?)

/** What is known now for one file: the tests discovery relates to it, and its import closure hashes (null: no import graph). */
data class FileInputs(val ownTests: Set<String>, val closure: Map<String, String>?)

/** [decisions] by workspace path, in the order the files were given. */
data class ReusePlan(val decisions: Map<String, ReuseDecision>) {
    val reused: List<String> get() = decisions.filterValues { it == ReuseDecision.Reuse }.keys.toList()
    val retest: List<String> get() = decisions.filterValues { it is ReuseDecision.Retest }.keys.toList()
    fun reasonFor(path: String): RetestReason? = (decisions[path] as? ReuseDecision.Retest)?.reason
}

/**
 * Decides per file in [files] whether [prior] results can be carried forward. A file is reused only when
 * its source, the tests that could change its results, the manifests, the fingerprint and the content
 * hashes of its import closure all match what [prior] recorded. A partial, audit or subset run, or one whose
 * mutant keys cannot be joined, is never a source. The decision is conservative: every missing input is a re-test.
 *
 * Killed results survive a change to unrelated tests as long as every killing test is unchanged; Survived and
 * NoCoverage results need every related test unchanged and none added.
 */
fun reusePlan(
    prior: HistoryEntry?,
    priorFiles: Map<String, PriorFile>,
    current: CurrentInputs,
    files: Map<String, FileInputs>,
): ReusePlan {
    val global = prior?.let { globalReason(it, current) }
    return ReusePlan(files.mapValues { (path, inputs) ->
        val reason = when {
            prior == null || prior.partial || prior.audit || !prior.comparable -> RetestReason.NO_PRIOR
            global != null -> global
            else -> fileReason(prior, priorFiles[path], path, inputs, current)
        }
        if (reason == null) ReuseDecision.Reuse else ReuseDecision.Retest(reason)
    })
}

/** A reason that holds for every file: a changed fingerprint or manifest. */
private fun globalReason(prior: HistoryEntry, current: CurrentInputs): RetestReason? {
    val recorded = prior.fingerprint?.keys ?: return RetestReason.SETTINGS
    val manifests = prior.manifests ?: return RetestReason.SETTINGS
    if (prior.tests == null) return RetestReason.SETTINGS
    // A key missing now was never checked, so a mismatch rather than a pass.
    if (recorded.keys.any { it !in current.fingerprint }) return RetestReason.SETTINGS
    if (configStaleness(recorded, current.fingerprint) != null) return RetestReason.SETTINGS
    return RetestReason.MANIFEST.takeIf { (manifests.keys + current.manifests.keys).any { manifests[it] != current.manifests[it] } }
}

private fun fileReason(prior: HistoryEntry, previous: PriorFile?, path: String, now: FileInputs, current: CurrentInputs): RetestReason? {
    val recordedSource = prior.sources[path]
    if (previous == null || previous.mutants.isEmpty() || recordedSource == null) return RetestReason.NO_PRIOR
    val seen = staleness(prior, current, running = false, scope = StaleScope(path, now.ownTests))
    if (seen.reason == StaleReason.CONFIG_CHANGED) return RetestReason.SETTINGS
    val sourceNow = current.hashFiles(setOf(path))[path]
    if (sourceNow != recordedSource || (seen.reason == StaleReason.SOURCE_CHANGED && path in seen.changedPaths)) return RetestReason.SOURCE
    if (testsChanged(prior, previous, now, current)) return RetestReason.TESTS
    val before = previous.closure
    if (before == null || now.closure == null || before != now.closure) return RetestReason.DEPS
    if (previous.mutants.any { it.status == MutantStatus.Timeout || it.status == MutantStatus.RuntimeError || it.status == MutantStatus.Pending }) {
        return RetestReason.STATUS
    }
    return null
}

/** True when a related test changed, vanished or was added, unless every result is a Killed one whose killers are all intact. */
private fun testsChanged(prior: HistoryEntry, previous: PriorFile, now: FileInputs, current: CurrentInputs): Boolean {
    val recorded = prior.tests.orEmpty().mapValues { it.value.hash }
    val unrestricted = prior.tests.orEmpty().filterValues { UsedTests.ALL in it.provenance }.keys
    val related = now.ownTests + unrestricted + if (unrestricted.isNotEmpty()) current.allTests else emptyList()
    val hashes = current.hashFiles(related + previous.mutants.flatMap { it.killedBy })
    fun intact(test: String) = recorded[test] != null && hashes[test] == recorded[test]
    val anyChange = related.any { !intact(it) }
    if (!anyChange) return false
    val killedOnly = previous.mutants.all { it.status == MutantStatus.Killed && it.killedBy.isNotEmpty() && it.killedBy.all(::intact) }
    return !killedOnly
}
