package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.config.forOs
import pl.rynasiewicz.mutationtesting.history.BaselineRules
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.protocol.ProtocolSchema
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/**
 * What a front-end knows about one run before it is prepared. [context] carries everything but `targetFiles`, which
 * [RunPreparation.prepare] fills in. [reuse] is the entry point's policy for *using* stored results (the IDE by
 * default, the CLI with `--reuse`); whether a run *stores* closures follows from the run itself (ADR 0030).
 */
class RunIntent(
    val workspace: Workspace,
    val projectRoot: Path,
    /** The run's target (a path, a comma-separated list of paths or an adapter id); null for the whole workspace. */
    val target: String?,
    val context: RunContext,
    val sampleSize: Int? = null,
    val subset: Boolean = false,
    val testsRestricted: Boolean = false,
    /** Each `${tests}` entry with the sources that related it. */
    val testProvenance: Map<String, List<String>> = emptyMap(),
    val narrowed: Boolean = false,
    /** The base ref of a Diff run. */
    val since: String? = null,
    val reuse: Boolean = false,
)

/** The outcome of [RunPreparation.prepare]. */
sealed interface Prepared {
    data class Ready(val spec: RunSpec) : Prepared

    /** A Diff run with no changed line anywhere; [outside] files changed outside the workspace. */
    data class NothingChanged(val outside: Int) : Prepared

    /** The Diff base cannot be used; [message] is git's own explanation. */
    data class BadBase(val message: String) : Prepared

    /** The target names nothing the run can start from. */
    data class BadTarget(val message: String) : Prepared

    /** The run was cancelled while git computed the changed lines. */
    data object Cancelled : Prepared
}

/**
 * The files an in-place adapter may rewrite for a target: the **protected set**, which `CommandRunner` snapshots and
 * editor-locks. [byPath] is false when a part of the target is not a file or directory under the root (an adapter id),
 * in which case every source file is protected and no file has reuse inputs.
 */
object ProtectedFiles {
    class Result(val files: List<Path>, val byPath: Boolean)

    private const val SEPARATOR = ','

    /**
     * The target itself, or every file under a target directory; a comma-separated target (a Rerun Failed file list)
     * protects each part. A missing target, a blank one or `.` (the whole workspace), an id that is not a path, or a path outside [root] protects every
     * [sources] file instead (`/` paths relative to [root]).
     */
    fun of(root: Path, target: String?, sources: () -> List<String>): Result {
        if (target.isNullOrBlank() || target.trim() == ".") return Result(everySource(root, sources), byPath = true)
        var byPath = true
        val files = target.split(SEPARATOR).flatMap { part ->
            val path = runCatching { root.resolve(part).normalize() }.getOrNull()?.takeIf { it.startsWith(root) }
            when {
                path != null && path.isRegularFile() -> listOf(path)
                path != null && Files.isDirectory(path) -> Files.walk(path).use { stream -> stream.filter { it.isRegularFile() }.toList() }
                else -> {
                    byPath = false
                    everySource(root, sources)
                }
            }
        }.distinct()
        return Result(files, byPath)
    }

    private fun everySource(root: Path, sources: () -> List<String>): List<Path> = sources().map { root.resolve(it).normalize() }
}

/**
 * Prepares a run for [MutationRunController.run] the same way for the IDE and the CLI: the protected set, the Diff
 * base, the adapter's description and the run fingerprint, the tests the run uses and, when the run is a full one,
 * the import closures it stores and the reuse request it may use. It runs processes (`describe`, `listImports`, git),
 * so it blocks and is called only from the run's background task, never on the EDT. [describeCache] is the
 * caller's instance: core never looks up the IDE's per-project service.
 */
class RunPreparation(
    private val commands: CommandRunner,
    private val describeCache: DescribeCache,
    private val discovery: () -> Discovery,
    private val git: GitRunner? = null,
) {
    fun prepare(intent: RunIntent, observer: RunObserver, cancel: CancelToken = CancelToken()): Prepared {
        val workspace = intent.workspace
        val root = intent.context.workspaceRoot
        val adapter = workspace.adapter
        val protect = ProtectedFiles.of(root, intent.target) { DefaultDiscovery.sourceFiles(workspace, root) }
        badTarget(workspace, root, intent.target, protect)?.let { return Prepared.BadTarget(it) }
        if (adapter?.mutatesInPlace == true && protect.files.isEmpty()) return Prepared.BadTarget(NOTHING_TO_PROTECT)

        val changed = try {
            intent.since?.let { base -> GitChangedLines.compute(root, base, git ?: ProcessGitRunner(isCancelled = { cancel.cancelled })) }
        } catch (e: DiffBaseException) {
            return Prepared.BadBase(diffBaseProblem(e, intent.since.orEmpty()))
        } catch (e: GitCancelledException) {
            return Prepared.Cancelled
        }
        if (changed != null && changed.isEmpty) return Prepared.NothingChanged(changed.outside)

        val context = intent.context.copy(targetFiles = protect.files, testsNarrowed = intent.testsRestricted)
        // A raw `--sample N` in the run command samples without the `sample` capability: the run is still labelled sampled.
        val sampleSize = intent.sampleSize ?: BaselineRules.sampleFromArgv(adapter?.forOs(Os.current())?.run)
        val full = changed == null && !intent.subset && sampleSize == null && !context.audit && !intent.narrowed && context.rerun == null
        val declaresImports = commands.declaresListImports(workspace)
        if (full && intent.reuse && !declaresImports) observer.output(ReuseInputs.NO_IMPORTS_NOTE)
        // An id target has no reuse file keys, so its import graph would be asked for and thrown away.
        val storesClosures = full && declaresImports && protect.byPath
        val reuseOn = storesClosures && intent.reuse

        // A run that stores closures may become a reuse source, so its fingerprint must come from the adapter as it is now.
        if (storesClosures) describeCache.invalidate()
        val described = describeCache.get(workspace, root) { commands.describe(it, context, observer) }
        described.problem?.let { observer.output("The run fingerprint is untracked: $it") }
        val fingerprint = Fingerprint.of(workspace, intent.projectRoot, described.keys, ProtocolSchema.protocolVersion, Os.current(), root, audit = context.audit)

        val selectsTests = Capability.TEST_SELECTION in adapter?.capabilities.orEmpty()
        val allTests by lazy { DefaultDiscovery.testSet(workspace, root).second }
        val used = UsedTests.ofRun(intent.testsRestricted, selectsTests, intent.testProvenance, if (intent.testsRestricted && selectsTests) emptyList() else allTests)

        val mode = when {
            changed != null -> RunMode.Diff(changed, RelatedSources.fromDiscovery(workspace, discovery))
            intent.subset -> RunMode.Subset(sampleSize)
            else -> {
                val files = if (storesClosures) {
                    val keys = if (protect.byPath) protect.files.map { root.relativize(it.toAbsolutePath()).joinToString("/") } else emptyList()
                    val found = discovery()
                    ReuseInputs.inputs(
                        commands, workspace, context, observer, keys, { found.select(it).tests.toSet() }, used?.keys,
                        { Watch.hashFiles(root, it) }, announce = intent.reuse,
                    )
                } else emptyMap()
                val request = if (reuseOn && files.values.any { it.closure != null }) {
                    ReuseRequest(ReuseInputs.current(workspace, root, fingerprint.keys, allTests), files)
                } else null
                RunMode.Full(sampleSize, request, ReuseInputs.closures(files))
            }
        }
        return Prepared.Ready(RunSpec(workspace, intent.target.orEmpty(), context, mode, intent.testsRestricted, fingerprint, used, intent.narrowed))
    }

    companion object {
        /** Why [target] cannot start a run, or null: an adapter declaring `fileTarget` takes paths only, so a target naming no file or directory is a typo. */
        fun badTarget(workspace: Workspace, root: Path, target: String?, protect: ProtectedFiles.Result = ProtectedFiles.of(root, target) { DefaultDiscovery.sourceFiles(workspace, root) }): String? =
            if (!protect.byPath && Capability.FILE_TARGET in workspace.adapter?.capabilities.orEmpty()) "The target '$target' is not a file or directory under $root" else null

        const val NOTHING_TO_PROTECT = "Nothing to protect: the adapter mutates in place, but neither the target nor the sources globs name a file"

        /** What the console says when the diff base cannot be used: git's own explanation, with no exception class. */
        fun diffBaseProblem(e: DiffBaseException, base: String): String =
            e.message?.takeIf { it.isNotBlank() } ?: "The diff base '$base' cannot be used"
    }
}
