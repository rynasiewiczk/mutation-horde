package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.protocol.ProtocolSchema
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * An adapter's `describe` output: what a run depends on that the config alone cannot tell, such as
 * the tool and SDK versions and the effective mutator set. [inputs] are the files whose change makes
 * it stale.
 */
data class AdapterDescription(
    val adapterId: String,
    val adapterVersion: String,
    val toolName: String?,
    val toolVersion: String?,
    val sdkVersion: String?,
    val mutators: List<String>?,
    val inputs: List<String>,
) {
    /** The fingerprint keys this description contributes; a value the adapter did not report is [UNTRACKED]. */
    fun keys(): Map<String, String> = mapOf(
        ADAPTER_ID to adapterId,
        ADAPTER_VERSION to adapterVersion,
        TOOL_NAME to (toolName ?: UNTRACKED),
        TOOL_VERSION to (toolVersion ?: UNTRACKED),
        SDK_VERSION to (sdkVersion ?: UNTRACKED),
        MUTATORS to (mutators?.sorted()?.joinToString(",") ?: UNTRACKED),
    )

    companion object {
        /** A value nobody reported. It never compares as unchanged against a reported one, and is shown as untracked. */
        const val UNTRACKED = "untracked"
        const val ADAPTER_ID = "adapter.id"
        const val ADAPTER_VERSION = "adapter.version"
        const val TOOL_NAME = "tool.name"
        const val TOOL_VERSION = "tool.version"
        const val SDK_VERSION = "sdk.version"
        const val MUTATORS = "mutators"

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
            )
        }

        private fun JsonNode.textOrNull(): String? = if (isTextual) asText() else null
    }
}

class DescribeRejected(val errors: List<String>) :
    IllegalArgumentException("describe output was rejected: " + errors.joinToString("; "))

/** The description's fingerprint keys, and why they are untracked when `describe` failed. */
data class DescribeResult(val keys: Map<String, String>, val problem: String?)

/**
 * Runs `describe` only when its answer may have changed: per workspace, a description is reused while
 * the adapter config and every declared input file (by mtime and size) are unchanged, and dropped by
 * [invalidate] after each completed run. A failed or rejected `describe` is never cached.
 */
class DescribeCache(private val describe: (Workspace) -> CaptureOutcome?) {
    private data class Entry(val configHash: String, val inputs: Map<Path, Stat?>, val result: DescribeResult)
    private data class Stat(val modifiedMillis: Long, val size: Long)

    private val entries = mutableMapOf<String, Entry>()

    @Synchronized
    fun get(workspace: Workspace, root: Path): DescribeResult {
        val name = workspace.name.orEmpty()
        val configHash = configHash(workspace)
        entries[name]?.takeIf { it.configHash == configHash && it.inputs.all { (path, stat) -> stat(path) == stat } }?.let { return it.result }
        entries.remove(name)
        val outcome = describe(workspace) ?: return DescribeResult(AdapterDescription.untrackedKeys(), null)
        val description = when (outcome) {
            is CaptureOutcome.Printed -> try {
                AdapterDescription.parse(outcome.output)
            } catch (e: DescribeRejected) {
                return failed(e.message!!)
            }
            is CaptureOutcome.Failed -> return failed("describe exited with code ${outcome.exitCode}")
            CaptureOutcome.TimedOut -> return failed("describe timed out")
            is CaptureOutcome.ConfigProblem -> return failed("describe: ${outcome.message}")
        }
        val result = DescribeResult(description.keys(), null)
        val inputs = description.inputs.map { root.resolve(it).normalize() }.associateWith(::stat)
        entries[name] = Entry(configHash, inputs, result)
        return result
    }

    /** Forgets every description, so the next [get] asks the adapter again. */
    @Synchronized
    fun invalidate() = entries.clear()

    private fun failed(problem: String) = DescribeResult(AdapterDescription.untrackedKeys(), problem)

    private fun stat(path: Path): Stat? =
        if (Files.exists(path)) Stat(Files.getLastModifiedTime(path).toMillis(), Files.size(path)) else null

    private fun configHash(workspace: Workspace): String {
        val bytes = ConfigJson.mapper.writeValueAsBytes(workspace.adapter)
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
