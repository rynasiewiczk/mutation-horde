package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard

/** What [ConfigGenerator.generate] returns: the files to write, or why it refused. */
sealed interface Generation {
    /** An adapter argv element at [key] holds the machine path [element]. */
    data class Refused(val key: String, val element: String) : Generation {
        val message: String
            get() = "$key holds the absolute path $element, which only exists on this machine. " +
                "Use a path relative to the workspace, for example tool/mutate.sh, or an environment variable such as \${env:DART_HOME}."
    }
}

/** A failed Finish: a plain [sentence] for the dialog and [details] for its fold. */
data class FinishFailure(val sentence: String, val details: String)

/** The two files the wizard writes: `.mutation-controller.json` and `.mutation-controller.local.json`. */
data class GeneratedConfig(val committed: ObjectNode, val local: ObjectNode) : Generation

/**
 * Splits the wizard's model (a full config, built-in defaults included) into the committed file,
 * holding only values that differ from the built-in defaults and no machine path, and the local
 * file, holding `jobs` and every absolute path. Merging the two gives the model back.
 */
object ConfigGenerator {
    private const val MUTANT_TIMEOUT = "mutantTimeout"
    private const val PARALLEL_JOBS = "parallelJobs"
    private const val DEFAULTS = "defaults"
    private const val JOBS = "jobs"
    private const val TIMEOUT = "timeout"
    private const val NAME = "name"

    /** A whole value that is an absolute path: `C:\`, `/`, `\`, `~/`. */
    private val absolutePath = Regex("""^([A-Za-z]:[\\/]|[\\/]|~[\\/])""")

    /** Also a path after `=`, as in `--sdk=/opt/dart` or `-Dhome=C:\jdk`. */
    private val embeddedPath = Regex("""(^|=)([A-Za-z]:[\\/]|[\\/]|~[\\/])""")

    /** A shell switch such as `cmd /c`: a slash and letters, no further path segment. */
    private val shellSwitch = Regex("""^/[A-Za-z?]+$""")

    private const val ADAPTER = "adapter"

    /** The adapter keys holding an argv; other arrays (sources, tests, noise patterns) are not commands. */
    private val argvKeys = setOf("prepare", "run", "cleanup", "describe", "listTargets", "listImports")

    /** Per-OS overrides that hold the same argv keys. */
    private val osKeys = setOf("windows", "unix")

    /** `timeout` is asked only when the adapter enforces it; PIT applies its own baseline-relative timeout. */
    fun asksTimeout(descriptor: AdapterDescriptor): Boolean = claimsMutantTimeout(descriptor.workspace)

    /** `jobs` is asked only when the adapter can run jobs in parallel safely. */
    fun asksJobs(descriptor: AdapterDescriptor): Boolean = claims(descriptor.workspace, PARALLEL_JOBS)

    /** Step errors, one per line. */
    fun errorList(errors: List<String>): String = errors.joinToString("\n")

    /** What the dialog says when writing failed; an exception without a message is named by its type. */
    fun finishFailure(e: Throwable): FinishFailure = FinishFailure(
        "Nothing was written. The configuration files could not be saved.",
        e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName,
    )

    /** The `jobs` prefill: a quarter of the cores, at least one. */
    fun defaultJobs(cores: Int): Int = maxOf(1, cores / 4)

    /**
     * The committed/local split of [model], or [Generation.Refused] when an adapter argv holds a
     * machine path: moving the whole argv to the local file would leave the committed file without a
     * required command on every other clone.
     */
    fun generate(model: ObjectNode): Generation {
        for (workspace in model["workspaces"]) {
            argvMachinePaths(workspace).firstOrNull()?.let { (key, element) -> return Generation.Refused(key, element) }
        }
        val committed = header(model)
        val local = header(model)
        val committedWorkspaces = committed.putArray("workspaces")
        val localWorkspaces = local.putArray("workspaces")
        for (source in model["workspaces"]) {
            val workspace = source.deepCopy<ObjectNode>()
            val machine = workspace.objectNode().put(NAME, workspace[NAME].asText())
            if (!claimsMutantTimeout(workspace)) remove(workspace, listOf(DEFAULTS, TIMEOUT))
            if (claims(workspace, PARALLEL_JOBS)) move(workspace, machine, listOf(DEFAULTS, JOBS)) else remove(workspace, listOf(DEFAULTS, JOBS))
            absolutePaths(workspace, emptyList()).forEach { move(workspace, machine, it) }
            trim(workspace, BuiltInDefaults.tree)
            committedWorkspaces.add(workspace)
            localWorkspaces.add(machine)
        }
        return GeneratedConfig(committed, local)
    }

    private fun header(model: ObjectNode): ObjectNode = ConfigJson.mapper.createObjectNode()
        .put("configVersion", ConfigVersionGuard.CURRENT)
        .put("protocolVersion", model["protocolVersion"].asInt())

    private fun claimsMutantTimeout(workspace: JsonNode): Boolean = claims(workspace, MUTANT_TIMEOUT)

    private fun claims(workspace: JsonNode, capability: String): Boolean =
        workspace.path("adapter").path("capabilities").any { it.asText() == capability }

    /** Key paths whose scalar value is an absolute path; `${...}` references are not paths. */
    private fun absolutePaths(node: JsonNode, at: List<String>): List<List<String>> = node.properties().flatMap { (key, value) ->
        when {
            value.isObject -> absolutePaths(value, at + key)
            value.isTextual && absolutePath.containsMatchIn(value.asText()) -> listOf(at + key)
            else -> emptyList()
        }
    }

    /** Each adapter argv element in [workspace] that [generate] would refuse, as `adapter.<cmd>` to the element. */
    internal fun argvMachinePaths(workspace: JsonNode, at: List<String> = emptyList()): List<Pair<String, String>> =
        workspace.properties().flatMap { (key, value) ->
            when {
                value.isObject -> argvMachinePaths(value, at + key)
                value is ArrayNode && isArgv(at, key) ->
                    value.filter { it.isTextual && isPathElement(it.asText()) }.map { (at + key).joinToString(".") to it.asText() }
                else -> emptyList()
            }
        }

    private fun isArgv(at: List<String>, key: String): Boolean =
        key in argvKeys && (at == listOf(ADAPTER) || osKeys.any { at == listOf(ADAPTER, it) })

    private fun isPathElement(element: String): Boolean =
        !shellSwitch.matches(element) && embeddedPath.containsMatchIn(element)

    private fun move(from: ObjectNode, to: ObjectNode, path: List<String>) {
        val parent = path.dropLast(1).fold<String, JsonNode?>(from) { node, key -> node?.get(key) } as? ObjectNode ?: return
        val value = parent[path.last()] ?: return
        path.dropLast(1).fold(to) { node, key -> node.with(key) }.set<JsonNode>(path.last(), value)
        remove(from, path)
    }

    /** Removes [path] and every object it leaves empty. */
    private fun remove(root: ObjectNode, path: List<String>) {
        val parent = path.dropLast(1).fold<String, JsonNode?>(root) { node, key -> node?.get(key) } as? ObjectNode ?: return
        parent.remove(path.last())
        if (parent.isEmpty && path.size > 1) remove(root, path.dropLast(1))
    }

    private fun trim(node: ObjectNode, defaults: JsonNode) {
        for ((key, default) in defaults.properties()) {
            val value = node[key] ?: continue
            if (value == default) {
                node.remove(key)
            } else if (value is ObjectNode && default.isObject) {
                trim(value, default)
                if (value.isEmpty) node.remove(key)
            }
        }
    }
}
