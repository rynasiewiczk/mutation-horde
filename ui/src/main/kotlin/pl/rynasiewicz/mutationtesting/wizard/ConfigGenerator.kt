package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard

/** The two files the wizard writes: `.mutation-controller.json` and `.mutation-controller.local.json`. */
data class GeneratedConfig(val committed: ObjectNode, val local: ObjectNode)

/**
 * Splits the wizard's model (a full config, built-in defaults included) into the committed file,
 * holding only values that differ from the built-in defaults and no machine path, and the local
 * file, holding `jobs` and every absolute path. Merging the two gives the model back.
 */
object ConfigGenerator {
    private const val MUTANT_TIMEOUT = "mutantTimeout"
    private const val DEFAULTS = "defaults"
    private const val JOBS = "jobs"
    private const val TIMEOUT = "timeout"
    private const val NAME = "name"

    private val absolutePath = Regex("""^([A-Za-z]:[\\/]|[\\/])""")

    /** `timeout` is asked only when the adapter enforces it; PIT applies its own baseline-relative timeout. */
    fun asksTimeout(descriptor: AdapterDescriptor): Boolean = claimsMutantTimeout(descriptor.workspace)

    /** The `jobs` prefill: a quarter of the cores, at least one. */
    fun defaultJobs(cores: Int): Int = maxOf(1, cores / 4)

    fun generate(model: ObjectNode): GeneratedConfig {
        val committed = header(model)
        val local = header(model)
        val committedWorkspaces = committed.putArray("workspaces")
        val localWorkspaces = local.putArray("workspaces")
        for (source in model["workspaces"]) {
            val workspace = source.deepCopy<ObjectNode>()
            val machine = workspace.objectNode().put(NAME, workspace[NAME].asText())
            if (!claimsMutantTimeout(workspace)) remove(workspace, listOf(DEFAULTS, TIMEOUT))
            move(workspace, machine, listOf(DEFAULTS, JOBS))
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

    private fun claimsMutantTimeout(workspace: JsonNode): Boolean =
        workspace.path("adapter").path("capabilities").any { it.asText() == MUTANT_TIMEOUT }

    /** Key paths whose value is an absolute path, or an argv holding one; `${...}` references are not paths. */
    private fun absolutePaths(node: JsonNode, at: List<String>): List<List<String>> = node.properties().flatMap { (key, value) ->
        when {
            value.isObject -> absolutePaths(value, at + key)
            value.isTextual && absolutePath.containsMatchIn(value.asText()) -> listOf(at + key)
            value is ArrayNode && value.any { it.isTextual && absolutePath.containsMatchIn(it.asText()) } -> listOf(at + key)
            else -> emptyList()
        }
    }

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
