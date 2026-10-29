package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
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

    private val schema: JsonSchema by lazy {
        val config = SchemaValidatorsConfig.builder().pathType(PathType.JSON_POINTER).build()
        ConfigSchema::class.java.getResourceAsStream(RESOURCE)!!.use {
            JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(it, config)
        }
    }

    fun validate(tree: JsonNode): List<ConfigError> =
        schema.validate(tree).map { ConfigError(it.instanceLocation.toString(), it.message) } + crossFieldErrors(tree)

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
