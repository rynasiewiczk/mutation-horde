package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.forOs
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.protocol.ProtocolSchema
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * An adapter's `describe` output: what a run depends on that the config alone cannot tell, such as
 * the tool and SDK versions and the effective mutator set. [inputs] are the files whose change makes
 * it stale, as does any file matching [inputGlobs] appearing, disappearing or changing; [fingerprint] holds other inputs the adapter resolved itself (ADR 0027).
 */
data class AdapterDescription(
    val adapterId: String,
    val adapterVersion: String,
    val toolName: String?,
    val toolVersion: String?,
    val sdkVersion: String?,
    val mutators: List<String>?,
    val inputs: List<String>,
    val inputGlobs: List<String> = emptyList(),
    val fingerprint: Map<String, String> = emptyMap(),
) {
    /** The fingerprint keys this description contributes; a value the adapter did not report is [UNTRACKED]. */
    fun keys(): Map<String, String> = mapOf(
        ADAPTER_ID to adapterId,
        ADAPTER_VERSION to adapterVersion,
        TOOL_NAME to (toolName ?: UNTRACKED),
        TOOL_VERSION to (toolVersion ?: UNTRACKED),
        SDK_VERSION to (sdkVersion ?: UNTRACKED),
        MUTATORS to (mutators?.sorted()?.joinToString(",") ?: UNTRACKED),
    ) + fingerprint.mapKeys { (key, _) -> FINGERPRINT_PREFIX + key }

    companion object {
        /** A value nobody reported. It never compares as unchanged against a reported one, and is shown as untracked. */
        const val UNTRACKED = "untracked"
        const val ADAPTER_ID = "adapter.id"
        const val ADAPTER_VERSION = "adapter.version"
        const val TOOL_NAME = "tool.name"
        const val TOOL_VERSION = "tool.version"
        const val SDK_VERSION = "sdk.version"
        const val MUTATORS = "mutators"

        /** Prefix of the keys an adapter reports in its `fingerprint` map, so they never collide with the fixed keys. */
        const val FINGERPRINT_PREFIX = "describe."

        /** The keys of an adapter that has no usable description. */
        fun untrackedKeys(): Map<String, String> =
            listOf(ADAPTER_ID, ADAPTER_VERSION, TOOL_NAME, TOOL_VERSION, SDK_VERSION, MUTATORS).associateWith { UNTRACKED }

        /** Parses `describe` output; throws [DescribeRejected] unless it passes the protocol schema. */
        fun parse(json: String): AdapterDescription {
            val tree = runCatching { ConfigJson.read(json) }.getOrElse { throw DescribeRejected(listOf("not JSON: ${it.message}")) }
            val errors = ProtocolSchema.validateDescribe(tree)
            if (errors.isNotEmpty()) throw DescribeRejected(errors.map { "${it.pointer} ${it.message}" })
            return AdapterDescription(
                adapterId = tree.at("/adapter/id").asText(),
                adapterVersion = tree.at("/adapter/version").asText(),
                toolName = tree.at("/tool/name").textOrNull(),
                toolVersion = tree.at("/tool/version").textOrNull(),
                sdkVersion = tree.at("/sdk/version").textOrNull(),
                mutators = tree.path("mutators").takeIf { it.isArray }?.map { it.asText() },
                inputs = tree.path("inputs").map { it.asText() },
                inputGlobs = tree.path("inputGlobs").map { it.asText() },
                fingerprint = tree.path("fingerprint").properties().associate { (key, value) -> key to value.asText() },
            )
        }

        private fun JsonNode.textOrNull(): String? = if (isTextual) asText() else null
    }
}

class DescribeRejected(val errors: List<String>) :
    IllegalArgumentException("describe output was rejected: " + errors.joinToString("; "))

/** The description's fingerprint keys, and why they are untracked when `describe` failed. */
data class DescribeResult(val keys: Map<String, String>, val problem: String?, val setup: SetupProblem? = null)

/**
 * Runs `describe` only when its answer may have changed. Per workspace, a description is reused while
 * the adapter config, the dependency manifests (`tests.manifests`), every file the adapter listed in
 * `inputs`, the files matching its `inputGlobs` (by content) and the `describe` executable itself (argv[0], when it is an existing path) are unchanged,
 * the files compared by mtime and size. The SDK version is covered by the SDK executable the adapter
 * lists in `inputs`; argv[0] is not looked up on PATH, because a PATH hit on Windows is usually a
 * `.bat` shim that an upgrade leaves untouched. Hold one cache per project and call [invalidate] after
 * each completed run. A failed or rejected `describe` is never cached.
 */
class DescribeCache {
    private data class Entry(val key: String, val files: Map<Path, Stat?>, val globs: List<String>, val globbed: Map<String, String>, val result: DescribeResult)
    private data class Stat(val modifiedMillis: Long, val size: Long)

    private val entries = mutableMapOf<String, Entry>()
    /** Problems a failed `describe` reported, and those a run's adapter reported (kept until a re-check or a finished run). Read without the lock: `describe` runs under it. */
    private val described = java.util.concurrent.ConcurrentHashMap<String, SetupProblem>()
    private val noted = java.util.concurrent.ConcurrentHashMap<String, SetupProblem>()

    @Synchronized
    fun get(workspace: Workspace, root: Path, describe: (Workspace) -> CaptureOutcome?): DescribeResult {
        val name = workspace.name.orEmpty()
        val key = key(workspace, root)
        valid(name, key, root)?.let { return it }
        entries.remove(name)
        described.remove(name)
        val outcome = describe(workspace) ?: return DescribeResult(AdapterDescription.untrackedKeys(), null)
        val description = when (outcome) {
            is CaptureOutcome.Printed -> try {
                AdapterDescription.parse(outcome.output)
            } catch (e: DescribeRejected) {
                return failed(e.message!!)
            }
            is CaptureOutcome.Failed -> {
                val setup = SetupProblem.parse(outcome.stderrTail)
                if (setup != null) described[name] = setup
                return failed("describe exited with code ${outcome.exitCode}" + outcome.stderrTail.joinToString("") { "\n$it" }, setup)
            }
            is CaptureOutcome.TimedOut -> return failed("describe timed out")
            is CaptureOutcome.ConfigProblem -> return failed("describe: ${outcome.message}")
        }
        val result = DescribeResult(description.keys(), null)
        val files = (description.inputs.map { root.resolve(it).normalize() } + listOfNotNull(executable(workspace, root)))
            .associateWith(::stat)
        entries[name] = Entry(key, files, description.inputGlobs, Watch.fingerprint(root, description.inputGlobs), result)
        return result
    }

    /** The cached description while it is still valid, without ever running `describe`; null otherwise. */
    @Synchronized
    fun peek(workspace: Workspace, root: Path): DescribeResult? = valid(workspace.name.orEmpty(), key(workspace, root), root)

    private fun valid(name: String, key: String, root: Path): DescribeResult? =
        entries[name]?.takeIf { it.key == key && it.files.all { (path, stat) -> stat(path) == stat } && it.globbed == Watch.fingerprint(root, it.globs) }?.result

    /** Forgets every description, so the next [get] asks the adapter again. */
    @Synchronized
    fun invalidate() = entries.clear()

    private fun failed(problem: String, setup: SetupProblem? = null) = DescribeResult(AdapterDescription.untrackedKeys(), problem, setup)

    /** The standing setup problem of [workspace]: what its last `describe` reported, else what a run noted. */
    fun setupProblem(workspace: Workspace): SetupProblem? = workspace.name.orEmpty().let { described[it] ?: noted[it] }

    /** Every standing setup problem by workspace name. Never waits for a running `describe`, so the EDT may call it. */
    fun setupProblems(): Map<String, SetupProblem> = noted + described

    /** Records a setup problem a run's adapter reported; it blocks Run until a re-check or a finished run clears it. */
    fun noteSetupProblem(workspace: Workspace, problem: SetupProblem) {
        noted[workspace.name.orEmpty()] = problem
    }

    /** Forgets the problems of [workspace], after a run that finished. */
    fun clearSetupProblem(workspace: Workspace) {
        noted.remove(workspace.name.orEmpty())
        described.remove(workspace.name.orEmpty())
    }

    /** Asks the adapter again ("Re-check"): forgets what is cached for [workspace] and runs `describe`. */
    @Synchronized
    fun recheck(workspace: Workspace, root: Path, describe: (Workspace) -> CaptureOutcome?): SetupProblem? {
        entries.remove(workspace.name.orEmpty())
        noted.remove(workspace.name.orEmpty())
        get(workspace, root, describe)
        return setupProblem(workspace)
    }

    private fun stat(path: Path): Stat? =
        if (Files.exists(path)) Stat(Files.getLastModifiedTime(path).toMillis(), Files.size(path)) else null

    private fun executable(workspace: Workspace, root: Path): Path? {
        val first = workspace.adapter?.forOs(Os.current())?.describe?.firstOrNull() ?: return null
        return runCatching { root.resolve(first).normalize() }.getOrNull()?.takeIf(Files::isRegularFile)
    }

    private fun key(workspace: Workspace, root: Path): String {
        val manifests = Watch.fingerprint(root, workspace.tests?.manifests.orEmpty()).toSortedMap()
        val bytes = ConfigJson.mapper.writeValueAsBytes(listOf(workspace.adapter, manifests))
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
