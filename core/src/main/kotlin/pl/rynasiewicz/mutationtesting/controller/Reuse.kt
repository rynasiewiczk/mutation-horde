package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.decoration.ReportKeys
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.ReusedFile
import pl.rynasiewicz.mutationtesting.report.MutationReport

/** Why a file is tested again instead of carrying its previous statuses forward. */
enum class RetestReason {
    /** No usable previous run, or it holds nothing for this file. */
    NO_PRIOR,
    SOURCE,
    MANIFEST,
    SETTINGS,
    /** The import closure changed: a member's content or the tests the run uses (its seeds), or it is unknown. */
    DEPS,
    /** A previous status that is never carried forward (Timeout, RuntimeError, or one that is not final). */
    STATUS,
    /** Its results were already carried forward [MAX_REUSE_HOPS] times without a fresh verification. */
    HOPS,
    /** The run that last verified this file was discarded or unreadable, so its results can no longer be traced. */
    ORIGIN,
}

/** How many runs in a row may carry one file's results forward before it is tested again (ADR 0030). */
const val MAX_REUSE_HOPS = 5

sealed interface ReuseDecision {
    /** The file's previous statuses stand. */
    data object Reuse : ReuseDecision

    data class Retest(val reason: RetestReason) : ReuseDecision
}

/** One previous mutant result. */
data class PriorMutant(val status: MutantStatus)

/**
 * What the previous run recorded for one file. [closure] is the digest ([Closure.digest]) of the transitive import
 * closure of the file and every test that run used; null when no import graph was available then. [reused] is set
 * when that run itself carried the file's results over from an earlier one.
 */
data class PriorFile(val mutants: List<PriorMutant>, val closure: String?, val reused: ReusedFile? = null)

/**
 * A file's transitive import closure as it is now: the workspace [paths] of its members, and one [digest] over their
 * content hashes. Reuse only compares closures for equality, so the digest is what a history entry stores.
 */
data class Closure(val paths: Set<String>, val digest: String)

/**
 * What is known now for one file: the tests discovery relates to it, and its import closure seeded with every test the
 * run uses (null: no import graph or no known test set). [ownTests] only scopes the staleness check; no reuse decision
 * depends on it, because every test the run uses is a closure seed.
 */
data class FileInputs(val ownTests: Set<String>, val closure: Closure?)

/** [decisions] by workspace path, in the order the files were given. */
data class ReusePlan(val decisions: Map<String, ReuseDecision>) {
    val reused: List<String> get() = decisions.filterValues { it == ReuseDecision.Reuse }.keys.toList()
    val retest: List<String> get() = decisions.filterValues { it is ReuseDecision.Retest }.keys.toList()
    fun reasonFor(path: String): RetestReason? = (decisions[path] as? ReuseDecision.Retest)?.reason
}

/**
 * Decides per file in [files] whether [prior] results can be carried forward. A file is reused only when its source,
 * the manifests, the fingerprint and its import closure all match what [prior] recorded. The closure is seeded with
 * every test the run uses, so the tests are judged by closure equality alone, for every reusable status (ADR 0030).
 * A partial, audit or subset run, or one whose mutant keys cannot be joined, is never a source. The decision is
 * conservative: every missing input is a re-test.
 */
fun reusePlan(
    prior: HistoryEntry?,
    priorFiles: Map<String, PriorFile>,
    current: CurrentInputs,
    files: Map<String, FileInputs>,
    discardedRuns: Set<String> = emptySet(),
): ReusePlan {
    val global = prior?.let { globalReason(it, current) }
    return ReusePlan(files.mapValues { (path, inputs) ->
        val reason = when {
            prior == null || prior.partial || prior.audit || !prior.comparable || prior.closureVersion != Closures.VERSION -> RetestReason.NO_PRIOR
            global != null -> global
            else -> fileReason(prior, priorFiles[path], path, inputs, current, files.keys - path, discardedRuns)
        }
        if (reason == null) ReuseDecision.Reuse else ReuseDecision.Retest(reason)
    })
}

/** A reason that holds for every file: a changed fingerprint or manifest. */
private fun globalReason(prior: HistoryEntry, current: CurrentInputs): RetestReason? {
    val recorded = prior.fingerprint?.keys ?: return RetestReason.SETTINGS
    val manifests = prior.manifests ?: return RetestReason.SETTINGS
    // An empty set is a run whose tests were not known, so no closure was seeded from them.
    if (prior.tests.isNullOrEmpty()) return RetestReason.SETTINGS
    // A key missing now was never checked, so a mismatch rather than a pass.
    if (recorded.keys.any { it !in current.fingerprint }) return RetestReason.SETTINGS
    if (configStaleness(recorded, current.fingerprint) != null) return RetestReason.SETTINGS
    return RetestReason.MANIFEST.takeIf { (manifests.keys + current.manifests.keys).any { manifests[it] != current.manifests[it] } }
}

private fun fileReason(prior: HistoryEntry, previous: PriorFile?, path: String, now: FileInputs, current: CurrentInputs, others: Set<String>, discardedRuns: Set<String>): RetestReason? {
    val recordedSource = prior.sources[path]
    if (previous == null || previous.mutants.isEmpty() || recordedSource == null) return RetestReason.NO_PRIOR
    if ((previous.reused?.hops ?: 0) >= MAX_REUSE_HOPS) return RetestReason.HOPS
    if (previous.reused?.from in discardedRuns) return RetestReason.ORIGIN
    val seen = staleness(prior, current, running = false, scope = StaleScope(path, now.ownTests))
    if (seen.reason == StaleReason.CONFIG_CHANGED) return RetestReason.SETTINGS
    val sourceNow = current.hashFiles(setOf(path))[path]
    if (sourceNow != recordedSource || (seen.reason == StaleReason.SOURCE_CHANGED && path in seen.changedPaths)) return RetestReason.SOURCE
    // A changed watched file that is neither another target file nor in this file's import closure has no judge below.
    if (seen.reason == StaleReason.SOURCE_CHANGED && seen.changedPaths.any { it != path && it !in others && it !in now.closure?.paths.orEmpty() }) return RetestReason.DEPS
    val before = previous.closure
    if (before == null || now.closure == null || before != now.closure.digest) return RetestReason.DEPS
    if (previous.mutants.any { it.status == MutantStatus.Timeout || it.status == MutantStatus.RuntimeError || it.status == MutantStatus.Pending }) {
        return RetestReason.STATUS
    }
    return null
}

/** What a caller supplies to let a run reuse earlier results: the inputs as they are now, and what is known per target file. */
data class ReuseRequest(val current: CurrentInputs, val files: Map<String, FileInputs>)

/**
 * How many of a run's [total] planned files kept their earlier statuses. [noMutants] are source files the earlier run
 * reported without a mutant: they have nothing to carry over, so they are tested again every run.
 */
data class ReuseSummary(val reused: Int, val total: Int, val noMutants: List<String> = emptyList()) {
    /** The summary line; names at most [NAMED] of the files without mutants (sorted) and counts the rest. */
    fun text(): String {
        val head = "Reused $reused of $total files"
        if (noMutants.isEmpty()) return head
        val sorted = noMutants.sorted()
        val subject = if (sorted.size == 1) "1 file has no mutants to reuse and is" else "${sorted.size} files have no mutants to reuse and are"
        val rest = sorted.size - NAMED
        val names = sorted.take(NAMED).joinToString(", ") + if (rest > 0) " and $rest more" else ""
        return "$head; $subject tested again every run: $names"
    }

    companion object {
        const val NAMED = 5
    }
}

/**
 * Whether [path] is a source file of [workspace] (`sources` include minus exclude); every file is one when the
 * workspace declares no `sources.include`.
 */
fun isSourceFile(workspace: Workspace, path: String): Boolean {
    val include = workspace.sources?.include ?: return true
    return DefaultDiscovery.isSource(path, include, workspace.sources.exclude.orEmpty())
}

private fun JsonNode?.items(): List<JsonNode> = this?.toList().orEmpty()

/** The per-file results [report] recorded, by workspace path, for [reusePlan]. */
fun priorFilesOf(entry: HistoryEntry, report: MutationReport, reportRoot: String?): Map<String, PriorFile> =
    report.files.entries.associate { (key, file) ->
        val path = ReportKeys.toWorkspace(key, reportRoot)
        path to PriorFile(file.mutants.map { PriorMutant(it.status) }, entry.closureDigests?.get(path), entry.reused?.get(path))
    }

/** A final report built from a fresh one and the reused files of an earlier one; [reused] are the carried-over mutants as they stand in [report]. */
class MergedReport(val report: MutationReport, val reused: List<FileMutant>, val warnings: List<String> = emptyList())

/**
 * Merges the files [reuse] (report file keys) of [prior] into [fresh], the report of the run that tested the rest, or
 * into nothing when no run was needed. Mutant ids and test ids are only unique within one report, so each carried-over
 * id that the merged report already uses is replaced by an unused one, and `killedBy` / `coveredBy` follow their tests:
 * a test the fresh report also lists (same file, same name) keeps the fresh id, any other is copied in.
 *
 * With [stableIds] a mutant id is its identity across runs, so a collision cannot be remapped and fails the merge.
 * A reused file the fresh report also holds fails the merge when the fresh one has mutants; with none, the earlier
 * mutants stand and a warning says so.
 */
object ReportMerge {
    /** Marks where a carried mutant's status was verified; stripped before a re-stamp so provenance never stacks. */
    private const val PROVENANCE = "Reused from run "
    private const val SEPARATOR = "; "

    private fun stamped(reason: String?, from: String): String {
        val own = reason.orEmpty().let { if (it.startsWith(PROVENANCE)) it.substringAfter(SEPARATOR, "") else it }
        return PROVENANCE + from + if (own.isEmpty()) "" else SEPARATOR + own
    }

    fun merge(
        fresh: MutationReport?,
        prior: MutationReport,
        reuse: Set<String>,
        stableIds: Boolean = false,
        reusedFrom: Map<String, String> = emptyMap(),
    ): MergedReport {
        val root = (fresh ?: prior).toJson() as ObjectNode
        if (fresh == null) {
            root.putObject("files")
            root.remove("testFiles")
        }
        val files = root["files"] as ObjectNode
        val usedMutantIds = files.properties().flatMap { (_, f) -> f["mutants"].map { it["id"].asText() } }.toMutableSet()
        val tests = TestIds(root, prior)
        val priorJson = prior.toJson()
        val warnings = mutableListOf<String>()
        val carried = reuse.filter { it in prior.files }
        for (key in carried) {
            val inFresh = files[key] ?: continue
            if (inFresh["mutants"].size() > 0) throw IllegalStateException("$key was reused but the fresh report also holds mutants for it")
            warnings += "$key is in the fresh report without mutants; its earlier results are kept"
        }
        for (key in carried) {
            val node = (priorJson["files"][key] as ObjectNode).deepCopy()
            val mutants = node.putArray("mutants")
            prior.files.getValue(key).mutants.forEach { mutant ->
                val copy = mutant.raw.deepCopy<ObjectNode>()
                if (stableIds && mutant.id in usedMutantIds) throw IllegalStateException("mutant id ${mutant.id} of $key is already used and ids are stable")
                val id = mutant.id.takeIf { it !in usedMutantIds } ?: unused(usedMutantIds)
                usedMutantIds += id
                copy.put("id", id)
                reusedFrom[key]?.let { copy.put("statusReason", stamped(copy["statusReason"]?.asText(), it)) }
                for (field in listOf("killedBy", "coveredBy")) {
                    val ids = copy[field] as? ArrayNode ?: continue
                    val mapped = ids.mapNotNull { tests.map(it.asText()) }
                    copy.putArray(field).also { array -> mapped.forEach(array::add) }
                }
                mutants.add(copy)
            }
            files.set<ObjectNode>(key, node)
        }
        val merged = MutationReport.read(root)
        return MergedReport(merged, merged.mutants.filter { it.file in carried }, warnings)
    }

    private fun unused(used: Set<String>): String = generateSequence(used.size) { it + 1 }.map { it.toString() }.first { it !in used }

    /** Maps a test id of the earlier report to its id in the merged one, adding the test to the merged `testFiles` when it is not there. */
    private class TestIds(private val root: ObjectNode, prior: MutationReport) {
        private val priorTests = prior.testFiles?.properties().orEmpty().flatMap { (key, file) -> file["tests"].items().map { it["id"].asText() to (key to file) } }.toMap()
        private val mapped = HashMap<String, String?>()
        private val used = (root["testFiles"]?.properties().orEmpty().flatMap { (_, f) -> f["tests"].items().map { it["id"].asText() } }).toMutableSet()

        fun map(priorId: String): String? = mapped.getOrPut(priorId) { add(priorId) }

        private fun add(priorId: String): String? {
            val (key, file) = priorTests[priorId] ?: return null
            val test = file["tests"].first { it["id"].asText() == priorId } as ObjectNode
            val testFiles = root["testFiles"] as? ObjectNode ?: root.putObject("testFiles")
            val target = testFiles[key] as? ObjectNode ?: testFiles.putObject(key).also { node ->
                (file as ObjectNode).properties().filter { it.key != "tests" }.forEach { node.set<JsonNode>(it.key, it.value.deepCopy()) }
                node.putArray("tests")
            }
            val tests = target["tests"] as ArrayNode
            tests.firstOrNull { it["name"].asText() == test["name"].asText() }?.let { return it["id"].asText() }
            val id = priorId.takeIf { it !in used } ?: unused(used)
            used += id
            tests.add(test.deepCopy().put("id", id))
            return id
        }
    }
}
