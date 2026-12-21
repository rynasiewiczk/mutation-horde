package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.networknt.schema.JsonSchema
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.PathType
import com.networknt.schema.SchemaValidatorsConfig
import com.networknt.schema.SpecVersion

/** A problem in a configuration tree, at a JSON pointer ("" is the root). */
data class ConfigError(val pointer: String, val message: String)

object ConfigSchema {
    /** The one schema file: runtime validation and the IDE's JSON Schema registration both load it. */
    const val RESOURCE = "/schema/mutation-controller.schema.json"

    fun schemaText(): String = ConfigSchema::class.java.getResource(RESOURCE)!!.readText()

    /**
     * The schema for one layer file: the same rules with every `required` removed, because a layer
     * sets only what it overrides. What is required is checked once the layers are merged.
     */
    fun layerSchemaText(): String = ConfigJson.mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
        ConfigJson.read(schemaText()).also(::removeRequired),
    )

    private val full: JsonSchema by lazy { compile(schemaText()) }
    private val layer: JsonSchema by lazy { compile(layerSchemaText()) }

    /** Validates a merged configuration. */
    fun validate(tree: JsonNode): List<ConfigError> = errors(full, tree) + crossFieldErrors(tree)

    /** Validates one layer file, which may leave required keys to other layers. */
    fun validateLayer(tree: JsonNode): List<ConfigError> = errors(layer, tree) + duplicateNameErrors(tree.path("workspaces")) + nameShapeErrors(tree.path("workspaces"))

    /** Problems that do not block a run: `thresholds.break` above `thresholds.low` gates on a score already shown as poor. */
    fun warnings(tree: JsonNode): List<ConfigError> = tree.path("workspaces").flatMapIndexed { i, workspace ->
        val thresholds = workspace.path("results").path("thresholds")
        val gate = thresholds.path("break")
        val low = thresholds.path("low")
        if (gate.isInt && low.isInt && gate.asInt() > low.asInt()) {
            listOf(ConfigError("/workspaces/$i/results/thresholds/break", "thresholds.break (${gate.asInt()}) is above thresholds.low (${low.asInt()})"))
        } else {
            emptyList()
        }
    }

    private fun compile(text: String): JsonSchema {
        val config = SchemaValidatorsConfig.builder().pathType(PathType.JSON_POINTER).build()
        return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(text, config)
    }

    private fun errors(schema: JsonSchema, tree: JsonNode): List<ConfigError> =
        schema.validate(tree).map { ConfigError(it.instanceLocation.toString(), it.message) }

    private fun removeRequired(node: JsonNode) {
        if (node is ObjectNode && node["required"]?.isArray == true) node.remove("required")
        node.forEach(::removeRequired)
    }

    /** Rules JSON Schema cannot express. */
    private fun crossFieldErrors(tree: JsonNode): List<ConfigError> =
        tree.path("workspaces").flatMapIndexed { i, workspace -> thresholdErrors(i, workspace) + namingErrors(i, workspace) + markerErrors("/workspaces/$i", workspace, tree.path("configVersion").asInt(0)) } +
            duplicateNameErrors(tree.path("workspaces")) + nameShapeErrors(tree.path("workspaces"))

    /**
     * A workspace name keys its history directory and its local overrides, so it must read as a name: not a path
     * (`.` or `a/b`) and not hidden (leading dot). A wizard once produced `.-dart_mutant` from the root `.`.
     */
    private fun nameShapeErrors(workspaces: JsonNode): List<ConfigError> = workspaces.mapIndexedNotNull { i, workspace ->
        val name = workspace.path("name").takeIf { it.isTextual }?.asText()
        if (name != null && name.isNotEmpty() && (name.startsWith(".") || '/' in name || '\\' in name)) {
            ConfigError("/workspaces/$i/name", "Workspace name \"$name\" must not start with a dot or contain a slash; name it after its folder")
        } else null
    }

    private fun markerErrors(pointer: String, workspace: JsonNode, configVersion: Int): List<ConfigError> {
        val adapter = workspace.path("adapter")
        val marker = adapter.get("ignoreMarker") ?: return emptyList()
        val at = "$pointer/adapter/ignoreMarker"
        val own = buildList {
            if (configVersion < 2) add("ignoreMarker needs configVersion 2 or newer (ADR 0033)")
            if (adapter.has("ignoreMarkerDialect")) add("set either ignoreMarker or ignoreMarkerDialect, not both")
        }
        return (own + MarkerDescription.problemsOf(marker)).map { ConfigError(at, it) }
    }

    private fun duplicateNameErrors(workspaces: JsonNode): List<ConfigError> {
        val seen = mutableSetOf<String>()
        return workspaces.mapIndexedNotNull { i, workspace ->
            val name = workspace.path("name")
            if (name.isTextual && !seen.add(name.asText())) ConfigError("/workspaces/$i", "Workspace name \"${name.asText()}\" is used twice") else null
        }
    }

    private fun thresholdErrors(i: Int, workspace: JsonNode): List<ConfigError> {
        val thresholds = workspace.path("results").path("thresholds")
        val high = thresholds.path("high")
        val low = thresholds.path("low")
        return if (high.isInt && low.isInt && low.asInt() > high.asInt()) {
            listOf(ConfigError("/workspaces/$i/results/thresholds", "thresholds.low (${low.asInt()}) is above thresholds.high (${high.asInt()})"))
        } else {
            emptyList()
        }
    }

    /** Naming placeholders and preset names, which the schema can only check as strings. */
    private fun namingErrors(i: Int, workspace: JsonNode): List<ConfigError> {
        val tests = workspace.path("tests")
        val preset = tests.path("preset")
        val presetError = if (preset.isTextual && NamingPresets.load(preset.asText()) == null) {
            listOf(ConfigError("/workspaces/$i/tests/preset", "Unknown naming preset \"${preset.asText()}\"; known: ${NamingPresets.NAMES.joinToString()}"))
        } else {
            emptyList()
        }
        val patternErrors = tests.path("naming").mapIndexedNotNull { j, entry ->
            try {
                val parsed = ConfigJson.mapper.treeToValue(entry, NamingEntry::class.java)
                listOfNotNull(parsed.source, parsed.test).forEach(NamingPattern::parse)
                null
            } catch (e: NamingException) {
                ConfigError("/workspaces/$i/tests/naming/$j", e.message!!)
            } catch (e: Exception) {
                null // a malformed entry is already a schema error
            }
        }
        return presetError + patternErrors
    }
}
