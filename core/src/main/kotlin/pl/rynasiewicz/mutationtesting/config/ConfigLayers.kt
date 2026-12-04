package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode

/**
 * The one place that decides what belongs in the committed config file and what in the local
 * overrides file, and how either is written: [isMachinePath] and the exempt keys (read by the loader
 * and the wizard's generator alike), [split] (the wizard's committed/local division of a model),
 * [layerErrors] (what the loader rejects in one layer) and [render] (the text of a file, shared with
 * the settings page's writer).
 */
object ConfigLayers {
    /** A whole value that is an absolute path on some machine: `C:\`, `C:/`, `/`, `\`, `\\host`, `~/`. */
    private val machinePath = Regex("""^([A-Za-z]:[\\/]|[\\/]|~[\\/])""")

    /** Free text, not paths. */
    private val freeText = setOf("prompts", "output", "eventPrefix", "\$schema")

    /** The adapter keys holding an argv, and the per-OS blocks that hold the same keys. */
    private val argvKeys = setOf("prepare", "run", "cleanup", "describe", "listTargets", "listImports")
    private val osKeys = setOf("windows", "unix")

    /** A shell switch such as `cmd /c`: a slash and letters, no further path segment. */
    private val shellSwitch = Regex("""^/[A-Za-z?]+$""")

    private const val WORKSPACES = "workspaces"
    private const val NAME = "name"

    fun isMachinePath(value: String): Boolean = machinePath.containsMatchIn(value)

    /** Whether [element] of an adapter argv is a shell switch, never a machine path. */
    fun isShellSwitch(element: String): Boolean = shellSwitch.matches(element)

    /** Whether the value at [at] is an element of an adapter argv (`adapter.<cmd>` or `adapter.<os>.<cmd>`). */
    private fun isArgvElement(at: List<String>): Boolean {
        val array = at.dropLast(1)
        val key = array.lastOrNull() ?: return false
        val parent = array.dropLast(1)
        return key in argvKeys && (parent.lastOrNull() == "adapter" || (parent.dropLast(1).lastOrNull() == "adapter" && parent.last() in osKeys))
    }

    /**
     * A machine path found in a tree: [segments] reach the value; [unit] is the key path the generator
     * moves with it, the outermost array holding it (an array is replaced whole by a later layer, so
     * one element cannot move alone), or [segments] when no array is on the way.
     */
    class MachineValue(val segments: List<String>, val value: String, val unit: List<String>) {
        val pointer: String get() = segments.joinToString("") { "/$it" }
    }

    /** Every machine path in [tree], skipping the free-text keys at any depth. */
    fun machineValues(tree: JsonNode): List<MachineValue> = buildList { scan(tree, emptyList(), null, this) }

    private fun scan(node: JsonNode, at: List<String>, unit: List<String>?, out: MutableList<MachineValue>) {
        when {
            node.isTextual && isMachinePath(node.asText()) && !(isShellSwitch(node.asText()) && isArgvElement(at)) -> out += MachineValue(at, node.asText(), unit ?: at)
            node.isObject -> node.properties().filter { it.key !in freeText }.forEach { (key, value) -> scan(value, at + key, unit, out) }
            node.isArray -> node.forEachIndexed { i, value -> scan(value, at + i.toString(), unit ?: at, out) }
        }
    }

    /** What the loader rejects in one layer: schema errors, and in the committed file machine paths. */
    fun layerErrors(source: LayerSource, tree: JsonNode): List<ConfigError> {
        val schemaErrors = ConfigSchema.validateLayer(tree)
        val pathErrors = if (source == LayerSource.COMMITTED) machineValues(tree).map {
            ConfigError(it.pointer, "Absolute path \"${it.value}\" in ${ConfigFiles.COMMITTED}; put machine paths in ${ConfigFiles.LOCAL}")
        } else emptyList()
        val commandErrors = if (source == LayerSource.LOCAL) localCommandErrors(tree) else emptyList()
        return schemaErrors + pathErrors + commandErrors
    }

    private val COMMAND_KEYS = listOf("prepare", "listTargets", "describe", "listImports", "run", "cleanup")

    /**
     * The local file is not reviewed with the repo, so it may not say what to execute: no command array, no OS
     * override command or executable, and no `adapter.env`. It keeps machine paths, timeouts and sample sizes.
     */
    private fun localCommandErrors(tree: JsonNode): List<ConfigError> = tree.path("workspaces").flatMapIndexed { i, workspace ->
        val adapter = workspace.path("adapter")
        val base = "/workspaces/$i/adapter"
        val forbidden = buildList {
            COMMAND_KEYS.filter { adapter.has(it) }.forEach { add("$base/$it") }
            if (adapter.has("env")) add("$base/env")
            for (os in listOf("windows", "unix")) {
                val override = adapter.path(os)
                (COMMAND_KEYS + "executable" + "env").filter { override.has(it) }.forEach { add("$base/$os/$it") }
            }
        }
        forbidden.map { ConfigError(it, "${ConfigFiles.LOCAL} may not set a command or environment (${it.substringAfterLast('/')}); put it in ${ConfigFiles.COMMITTED}, which is reviewed with the repo") }
    }

    /** The two layers of one [split]. */
    class Split(val committed: ObjectNode, val local: ObjectNode)

    /**
     * Divides [model] (a full config, built-in defaults included) into the committed file, holding only
     * values that differ from the built-in defaults and no machine path, and the local file, holding
     * each [alwaysLocal] key path of a workspace and every machine path. Merging the two gives the
     * model back. Every override in [existingLocal] that the split does not set itself is kept, for
     * a workspace the committed file still declares; the rest could not load.
     */
    fun split(model: ObjectNode, existingLocal: JsonNode?, alwaysLocal: List<List<String>> = emptyList()): Split {
        val committed = header(model)
        val local = header(model)
        val committedWorkspaces = committed.putArray(WORKSPACES)
        val localWorkspaces = local.putArray(WORKSPACES)
        for (source in model[WORKSPACES]) {
            val workspace = source.deepCopy<ObjectNode>()
            val machine = workspace.objectNode().put(NAME, workspace[NAME].asText())
            alwaysLocal.forEach { move(workspace, machine, it) }
            machineValues(workspace).map { it.unit }.distinct().forEach { move(workspace, machine, it) }
            trim(workspace, BuiltInDefaults.tree)
            committedWorkspaces.add(workspace)
            localWorkspaces.add(keepExisting(machine, workspace, existingLocal))
        }
        return Split(committed, local)
    }

    private fun header(model: ObjectNode): ObjectNode = ConfigJson.mapper.createObjectNode()
        .put("configVersion", ConfigVersionGuard.CURRENT)
        .put("protocolVersion", model["protocolVersion"].asInt())

    /** [set] laid over the existing local entry of the same name, if any. */
    private fun keepExisting(set: ObjectNode, committed: ObjectNode, existingLocal: JsonNode?): ObjectNode {
        val name = set[NAME].asText()
        val existing = existingLocal?.path(WORKSPACES)?.firstOrNull { it.path(NAME).asText(null) == name } as? ObjectNode ?: return set
        val kept = existing.deepCopy()
        // The wizard owns machine paths and the values it keeps committed; a leftover would hide its new answer.
        machineValues(kept).map { it.unit }.distinct().forEach { remove(kept, it) }
        committedUnits(committed).forEach { remove(kept, it) }
        return overlay(kept, set)
    }

    /** The key paths the committed workspace sets outside `defaults`, an array being one unit. */
    private fun committedUnits(node: ObjectNode, at: List<String> = emptyList()): List<List<String>> =
        node.properties().flatMap { (key, value) ->
            when {
                at.isEmpty() && (key == NAME || key == "defaults") -> emptyList()
                value is ObjectNode -> committedUnits(value, at + key)
                else -> listOf(at + key)
            }
        }

    private fun overlay(base: ObjectNode, over: ObjectNode): ObjectNode {
        for ((key, value) in over.properties()) {
            val current = base[key]
            if (current is ObjectNode && value is ObjectNode) overlay(current, value) else base.set<JsonNode>(key, value)
        }
        return base
    }

    private fun move(from: ObjectNode, to: ObjectNode, path: List<String>) {
        val parent = path.dropLast(1).fold<String, JsonNode?>(from) { node, key -> node?.get(key) } as? ObjectNode ?: return
        val value = parent[path.last()] ?: return
        path.dropLast(1).fold(to) { node, key -> node.with(key) }.set<JsonNode>(path.last(), value)
        remove(from, path)
    }

    /** Removes [path] and every object it leaves empty. */
    internal fun remove(root: ObjectNode, path: List<String>) {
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

    /** The text of a config file: [previous]'s indent unit kept (Jackson's pretty printer would reformat colons and arrays), two spaces otherwise. */
    fun render(root: JsonNode, previous: String? = null): String {
        val unit = previous?.let(::indentUnit) ?: "  "
        val out = StringBuilder()
        emit(root, out, unit, 0)
        return out.append('\n').toString()
    }

    private fun indentUnit(text: String): String? =
        text.lineSequence().firstOrNull { it.startsWith(" ") || it.startsWith("\t") }
            ?.takeWhile { it == ' ' || it == '\t' }
            ?.let { lead -> if (lead.startsWith("\t")) "\t" else lead }

    private fun emit(node: JsonNode, out: StringBuilder, unit: String, depth: Int) {
        val pad = unit.repeat(depth + 1)
        when {
            node.isObject && node.isEmpty -> out.append("{}")
            node.isArray && node.isEmpty -> out.append("[]")
            node.isObject -> {
                out.append("{\n")
                node.properties().forEachIndexed { i, (key, value) ->
                    out.append(pad).append(ConfigJson.mapper.writeValueAsString(key)).append(": ")
                    emit(value, out, unit, depth + 1)
                    out.append(if (i < node.size() - 1) ",\n" else "\n")
                }
                out.append(unit.repeat(depth)).append('}')
            }
            node is ArrayNode -> {
                out.append("[\n")
                node.forEachIndexed { i, value ->
                    out.append(pad)
                    emit(value, out, unit, depth + 1)
                    out.append(if (i < node.size() - 1) ",\n" else "\n")
                }
                out.append(unit.repeat(depth)).append(']')
            }
            else -> out.append(ConfigJson.mapper.writeValueAsString(node))
        }
    }
}
