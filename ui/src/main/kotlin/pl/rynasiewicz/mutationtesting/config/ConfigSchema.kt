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
    fun validateLayer(tree: JsonNode): List<ConfigError> = errors(layer, tree)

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
        tree.path("workspaces").mapIndexedNotNull { i, workspace ->
            val thresholds = workspace.path("results").path("thresholds")
            val high = thresholds.path("high")
            val low = thresholds.path("low")
            if (high.isInt && low.isInt && low.asInt() > high.asInt()) {
                ConfigError("/workspaces/$i/results/thresholds", "thresholds.low (${low.asInt()}) is above thresholds.high (${high.asInt()})")
            } else {
                null
            }
        }
}
