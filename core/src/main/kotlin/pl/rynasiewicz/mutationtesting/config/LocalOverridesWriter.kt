package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode

/**
 * Edits the three run defaults a user may override per workspace, as text of the local overrides
 * file. Pure: it reads and returns text and never touches a file. The committed text is only read,
 * to match workspace names and to know the value an override would restate.
 */
object LocalOverridesWriter {
    enum class Field(val key: String) {
        TIMEOUT("timeout"),
        JOBS("jobs"),
        SAMPLE("sample");

        /** The catalogue label, so messages and the page name a setting the same way. */
        val label: String get() = ConfigLabels.forPointer(pointerOf(this))!!.label
    }

    sealed interface Result {
        /** The full new text of the local file. */
        class Written(val text: String) : Result

        /** Nothing to change. */
        data object Unchanged : Result

        class Invalid(val message: String) : Result
    }

    const val NEEDS_NAME = "Add a name to this workspace in ${ConfigFiles.COMMITTED} to override it locally."

    private const val DEFAULTS = "defaults"
    private const val WORKSPACES = "workspaces"
    private const val NAME = "name"

    fun set(committed: String, local: String?, workspace: String?, field: Field, value: String): Result =
        edit(committed, local, workspace, field) { effective ->
            validate(field, value)?.let { return@edit Edit.Reject(it) }
            val number = value.trim().toInt()
            if (number == effective) Edit.Remove else Edit.Put(number)
        }

    /** The merged-config pointer of [field] in the workspace at [index]. */
    fun pointerOf(field: Field, index: Int = 0): String = listOf("", WORKSPACES, "$index", DEFAULTS, field.key).joinToString("/")

    /** Whether [pointer] is [field] of some workspace. */
    fun isPointerOf(pointer: String, field: Field): Boolean {
        val expected = pointerOf(field).split('/')
        val actual = pointer.split('/')
        val differing = expected.zip(actual).filter { (a, b) -> a != b }
        return actual.size == expected.size && differing.size <= 1 && differing.all { (_, index) -> index.isNotEmpty() && index.all(Char::isDigit) }
    }

    /** One edit of the page: [value] blank or null means "back to the project value". */
    data class Change(val workspace: String?, val field: Field, val value: String?)

    /** Why [text] is not a valid [field] value, or null when it is. */
    fun validate(field: Field, text: String): String? =
        if (text.trim().toIntOrNull()?.let { it >= 1 } == true) null else "${field.label} must be a whole number of 1 or more"

    /** Applies [changes] in order to [local] and returns the one resulting text. */
    fun applyAll(committed: String, local: String?, changes: List<Change>): Result {
        var current = local
        for (change in changes) {
            val result = if (change.value.isNullOrBlank()) reset(committed, current, change.workspace, change.field)
            else set(committed, current, change.workspace, change.field, change.value)
            when (result) {
                is Result.Invalid -> return result
                is Result.Written -> current = result.text
                Result.Unchanged -> Unit
            }
        }
        return if (current == local) Result.Unchanged else Result.Written(current!!)
    }

    /** True when [local] has a key for the field, a null included. */
    fun hasOverride(local: String?, workspace: String?, field: Field): Boolean {
        if (local.isNullOrBlank() || workspace.isNullOrBlank()) return false
        val root = parse(local) as? ObjectNode ?: return false
        return entry(root, workspace)?.path(DEFAULTS)?.has(field.key) == true
    }

    /** The value the committed file gives the field, or null when it sets none (the built-in defaults set no run defaults). */
    fun projectValue(committed: String, workspace: String?, field: Field): Int? {
        val tree = parse(committed) ?: return null
        val workspaceNode = tree.path(WORKSPACES).firstOrNull { it.path(NAME).asText(null) == workspace } ?: return null
        return workspaceNode.path(DEFAULTS).path(field.key).takeIf(JsonNode::isInt)?.asInt()
    }

    fun reset(committed: String, local: String?, workspace: String?, field: Field): Result =
        edit(committed, local, workspace, field) { Edit.Remove }

    private sealed interface Edit {
        data object Remove : Edit
        class Put(val value: Int) : Edit
        class Reject(val message: String) : Edit
    }

    private fun edit(committed: String, local: String?, workspace: String?, field: Field, decide: (Int?) -> Edit): Result {
        if (workspace.isNullOrBlank()) return Result.Invalid(NEEDS_NAME)
        val committedTree = parse(committed) ?: return Result.Invalid("${ConfigFiles.COMMITTED} is not valid JSON")
        committedTree.path(WORKSPACES).firstOrNull { it.path(NAME).asText(null) == workspace }
            ?: return Result.Invalid("Workspace \"$workspace\" is not in ${ConfigFiles.COMMITTED}")
        val effective = projectValue(committed, workspace, field)

        val root = if (local.isNullOrBlank()) JsonNodeFactory.instance.objectNode() else
            parse(local) as? ObjectNode ?: return Result.Invalid("${ConfigFiles.LOCAL} is not a valid JSON object")
        val before = root.deepCopy()

        when (val decision = decide(effective)) {
            is Edit.Reject -> return Result.Invalid(decision.message)
            is Edit.Remove -> remove(root, workspace, field)
            is Edit.Put -> put(root, workspace, field, decision.value)
        }
        if (root == before) return Result.Unchanged

        val errors = ConfigSchema.validateLayer(root)
        if (errors.isNotEmpty()) return Result.Invalid(errors.first().message)
        return Result.Written(render(root, local))
    }

    private fun parse(text: String): JsonNode? = try {
        ConfigJson.read(text).takeIf { it.isObject }
    } catch (e: JsonProcessingException) {
        null
    }

    private fun entry(root: ObjectNode, workspace: String): ObjectNode? =
        root.path(WORKSPACES).firstOrNull { it.path(NAME).asText(null) == workspace } as? ObjectNode

    private fun put(root: ObjectNode, workspace: String, field: Field, value: Int) {
        val workspaces = root.get(WORKSPACES) as? ArrayNode ?: root.putArray(WORKSPACES)
        val target = entry(root, workspace) ?: workspaces.addObject().put(NAME, workspace)
        val defaults = target.get(DEFAULTS) as? ObjectNode ?: target.putObject(DEFAULTS)
        defaults.put(field.key, value)
    }

    private fun remove(root: ObjectNode, workspace: String, field: Field) {
        val target = entry(root, workspace) ?: return
        val defaults = target.get(DEFAULTS) as? ObjectNode ?: return
        defaults.remove(field.key)
        if (defaults.isEmpty) target.remove(DEFAULTS)
        if (target.size() == 1 && target.has(NAME)) {
            val workspaces = root.get(WORKSPACES) as ArrayNode
            workspaces.remove(workspaces.indexOf(target))
            if (workspaces.isEmpty) root.remove(WORKSPACES)
        }
    }

    // Keeps the file's own indent unit; Jackson's pretty printer would reformat colons and arrays.
    private fun render(root: ObjectNode, previous: String?): String {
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
            node.isArray -> {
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
