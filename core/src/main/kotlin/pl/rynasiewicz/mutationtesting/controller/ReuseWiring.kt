package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.Workspace
import java.nio.file.Path

/** Where a run was started from; each entry point has its own default for reusing earlier results (ADR 0030). */
enum class EntryPoint { IDE, CLI }

/**
 * What the entry points prepare before [MutationRunController.run]: whether to reuse, a fresh `describe`, and the
 * per-file import-closure hashes from the adapter's `listImports`.
 */
object ReuseWiring {
    /** The IDE reuses unless told otherwise; the CLI only when asked with `--reuse`. An [explicit] choice wins. */
    fun wanted(entry: EntryPoint, explicit: Boolean? = null): Boolean = explicit ?: (entry == EntryPoint.IDE)

    /** Said once when reuse is off because the adapter declares no `listImports` command. */
    const val NO_IMPORTS_NOTE = "Reuse is off: the adapter has no List imports command, so every file is tested again"

    /** Said once when `listImports` ran but printed no usable import graph. */
    const val NO_GRAPH_NOTE = "Reuse is off: List imports ran but printed no import graph, so every file is tested again"

    /** Said once when `listImports` failed, timed out or was misconfigured. */
    const val IMPORTS_FAILED_NOTE = "Reuse is off: List imports failed, so every file is tested again"

    /** Said once when the adapter cannot test a chosen subset of files. */
    const val NO_FILE_TARGET_NOTE = "Reuse is off: the adapter has no per-file target, so every file is tested again"

    /**
     * Whether the adapter can give the import graph reuse compares closures with. Without a `listImports` command it
     * could only ever retest every file, so reuse is switched off here, before the forced `describe`, with one line.
     */
    fun listsImports(commands: CommandRunner, workspace: Workspace, observer: RunObserver): Boolean {
        if (commands.declaresListImports(workspace)) return true
        observer.output(NO_IMPORTS_NOTE)
        return false
    }

    /** Whether any file of [files] has an import closure; without one a reuse run would only retest everything. */
    fun known(files: Map<String, FileInputs>): Boolean = files.values.any { it.closure != null }

    /** A [ReuseRequest] when [reuse] is on, otherwise null so the run tests every file. */
    fun request(reuse: Boolean, current: CurrentInputs, files: Map<String, FileInputs>): ReuseRequest? =
        if (reuse) ReuseRequest(current, files) else null

    /**
     * The adapter's description. A run that reuses results asks `describe` again ([fresh]) instead of trusting a cached
     * answer, because the fingerprint it yields decides whether any earlier result still stands.
     */
    fun described(cache: DescribeCache, workspace: Workspace, root: Path, fresh: Boolean, describe: (Workspace) -> CaptureOutcome?): DescribeResult {
        if (fresh) cache.invalidate()
        return cache.get(workspace, root, describe)
    }

    /** The [CurrentInputs] a reuse decision compares against, hashed from the workspace as it is now. */
    fun current(workspace: Workspace, root: Path, fingerprint: Map<String, String>, allTests: List<String>): CurrentInputs = CurrentInputs(
        watched = Watch.fingerprint(root, workspace.watch.orEmpty()),
        fingerprint = fingerprint,
        manifests = Watch.fingerprint(root, workspace.tests?.manifests.orEmpty()),
        allTests = allTests,
        hashFiles = { Watch.hashFiles(root, it) },
    )

    /**
     * Each of [files] with its related tests ([ownTests], for the staleness scope) and its import closure, seeded with
     * the file and [seeds], every test the run uses (the keys of [UsedTests.select]; null when that set is unknown). The
     * graph comes from the adapter's `listImports`; when the adapter declares none, or prints nothing usable, every
     * closure is null so a reuse run tests the file again rather than guessing. A declared `listImports` that yields no
     * graph, or fails, says so once when [announce] is set; a run that did not ask for reuse is not told reuse is off.
     */
    fun inputs(
        commands: CommandRunner,
        workspace: Workspace,
        context: RunContext,
        observer: RunObserver,
        files: Collection<String>,
        ownTests: (String) -> Set<String>,
        seeds: Set<String>?,
        hashFiles: (Set<String>) -> Map<String, String>,
        announce: Boolean = true,
    ): Map<String, FileInputs> {
        val outcome = commands.listImports(workspace, context, observer)
        val graph = (outcome as? CaptureOutcome.Printed)?.let { ImportGraph.parse(it.output) }.orEmpty()
        if (announce && outcome != null && graph.isEmpty() && files.isNotEmpty()) {
            observer.output(if (outcome is CaptureOutcome.Printed) NO_GRAPH_NOTE else IMPORTS_FAILED_NOTE)
        }
        val hashes = HashMemo(hashFiles)
        // The seeds are the same for every file of a run, so what they reach is walked once.
        val seeded = seeds?.let { SeedClosure.of(graph, it) }
        val problem = if (graph.isEmpty()) null else seedProblem(graph, seeds, seeded, hashes::of)
        if (announce && problem != null && files.isNotEmpty()) observer.output(problem)
        val usable = seeded.takeIf { problem == null }
        return files.associateWith { file -> FileInputs(ownTests(file), usable?.closure(graph, file, hashes::of)) }
    }

    /** Said once when the run's tests are not known, so no closure can be seeded. */
    const val NO_TEST_SET_NOTE = "Reuse is off: the tests the run uses are unknown, so every file is tested again"

    /** Why [seeds] give every file no closure, in the words of a reuse-off note; null when they give closures. */
    private fun seedProblem(graph: Map<String, List<String>>, seeds: Set<String>?, seeded: SeedClosure?, hashFiles: (Set<String>) -> Map<String, String>): String? {
        if (seeds.isNullOrEmpty()) return NO_TEST_SET_NOTE
        seeds.sorted().firstOrNull { it !in graph }?.let { return "Reuse is off: $it is not in the import graph, so every file is tested again" }
        val members = seeded?.members ?: return null
        val hashed = hashFiles(members)
        return members.sorted().firstOrNull { it !in hashed }?.let { "Reuse is off: $it, which the run's tests import, cannot be read, so every file is tested again" }
    }

    /** Reads each file once however many closures hold it. */
    private class HashMemo(private val hashFiles: (Set<String>) -> Map<String, String>) {
        private val known = HashMap<String, String?>()

        fun of(paths: Set<String>): Map<String, String> {
            val missing = paths.filter { it !in known }.toSet()
            if (missing.isNotEmpty()) {
                val hashed = hashFiles(missing)
                missing.forEach { known[it] = hashed[it] }
            }
            return paths.mapNotNull { path -> known[path]?.let { path to it } }.toMap()
        }
    }

    /**
     * The closure of [file], the [seeds] (every test the run uses) and everything they import, transitively, with a
     * [Closure.digest] over the content hashes of its members and the seed list. Null when [seeds] is empty (an unknown
     * test set), when [graph] has no entry for [file] or for any seed (every test file is a key of a graph), or when any
     * member is missing or unreadable: an unknown input never counts as an unchanged one. A path dependency's source is
     * hashed like any other file once the graph has an edge to it (a `..`-relative path when the package lies outside
     * the workspace).
     */
    fun closure(
        graph: Map<String, List<String>>,
        file: String,
        seeds: Set<String>,
        hashFiles: (Set<String>) -> Map<String, String>,
    ): Closure? = SeedClosure.of(graph, seeds)?.closure(graph, file, hashFiles)

    /** What the [seeds] of a run reach in an import graph, shared by every file's closure. */
    private class SeedClosure(private val seeds: Set<String>, val members: Set<String>) {
        fun closure(graph: Map<String, List<String>>, file: String, hashFiles: (Set<String>) -> Map<String, String>): Closure? {
            if (file !in graph) return null
            val seen = LinkedHashSet(members)
            if (seen.add(file)) reach(graph, seen, listOf(file))
            val hashed = hashFiles(seen)
            if (!seen.all { it in hashed }) return null
            return Closure(seen, Closures.digest(hashed, seeds))
        }

        companion object {
            fun of(graph: Map<String, List<String>>, seeds: Set<String>): SeedClosure? {
                if (seeds.isEmpty() || seeds.any { it !in graph }) return null
                val seen = LinkedHashSet(seeds)
                reach(graph, seen, seeds)
                return SeedClosure(seeds, seen)
            }

            /** Adds to [seen] everything [from] imports, transitively. */
            private fun reach(graph: Map<String, List<String>>, seen: MutableSet<String>, from: Collection<String>) {
                val pending = ArrayDeque(from)
                while (pending.isNotEmpty()) graph[pending.removeFirst()].orEmpty().filter(seen::add).forEach(pending::add)
            }
        }
    }

    /** The closure digests to store with a run, by file; null when none is known. */
    fun closures(files: Map<String, FileInputs>): Map<String, String>? =
        files.mapNotNull { (path, inputs) -> inputs.closure?.let { path to it.digest } }.toMap().ifEmpty { null }
}

/** The digest of a closure, and the version of its form in a history entry. */
object Closures {
    /** Bumped when [digest] or its storage changes: an entry in another version is never a reuse source. */
    const val VERSION = "d2"

    /**
     * SHA-256 over the `path<NUL>hash` pairs of [hashes], sorted by path, then the `seed<NUL>path` entries of [seeds],
     * sorted, so equal closures seeded alike give equal digests, and a test joining or leaving the run's test set changes
     * the digest even when the graph already made it a member.
     */
    fun digest(hashes: Map<String, String>, seeds: Set<String>): String {
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        hashes.toSortedMap().forEach { (path, hash) -> sha.update("$path\u0000$hash\u0000".toByteArray(Charsets.UTF_8)) }
        seeds.sorted().forEach { sha.update("seed\u0000$it\u0000".toByteArray(Charsets.UTF_8)) }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }
}
