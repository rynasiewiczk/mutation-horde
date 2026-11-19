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
     * Each of [files] with its related tests ([ownTests]) and import-closure hashes. The graph comes from the adapter's
     * `listImports`; when the adapter declares none, or prints nothing usable, every closure is null so a reuse run
     * tests the file again rather than guessing.
     */
    fun inputs(
        commands: CommandRunner,
        workspace: Workspace,
        context: RunContext,
        observer: RunObserver,
        files: Collection<String>,
        ownTests: (String) -> Set<String>,
        hashFiles: (Set<String>) -> Map<String, String>,
    ): Map<String, FileInputs> {
        val printed = commands.listImports(workspace, context, observer) as? CaptureOutcome.Printed
        val graph = printed?.let { ImportGraph.parse(it.output) }.orEmpty()
        return files.associateWith { file ->
            val tests = ownTests(file)
            FileInputs(tests, closure(graph, file, tests, hashFiles))
        }
    }

    /**
     * Content hashes of [file], its [tests] and everything they import, transitively. Null when [graph] has no entry
     * for [file], or when any file of the closure is missing or unreadable: an unknown input never counts as an
     * unchanged one. A path dependency's source is hashed like any other file once the graph has an edge to it
     * (a `..`-relative path when the package lies outside the workspace).
     */
    fun closure(
        graph: Map<String, List<String>>,
        file: String,
        tests: Set<String>,
        hashFiles: (Set<String>) -> Map<String, String>,
    ): Map<String, String>? {
        if (file !in graph) return null
        val seen = linkedSetOf(file).also { it += tests }
        val pending = ArrayDeque(seen)
        while (pending.isNotEmpty()) graph[pending.removeFirst()].orEmpty().filter(seen::add).forEach(pending::add)
        val hashed = hashFiles(seen)
        return hashed.takeIf { seen.all { it in hashed } }
    }

    /** The closures to store with a run, by file; null when none is known. */
    fun closures(files: Map<String, FileInputs>): Map<String, Map<String, String>>? =
        files.mapNotNull { (path, inputs) -> inputs.closure?.let { path to it } }.toMap().ifEmpty { null }
}
