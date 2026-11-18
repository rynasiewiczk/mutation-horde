package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

object ConfigJson {
    val mapper: ObjectMapper = ObjectMapper()
        .setSerializationInclusion(JsonInclude.Include.NON_NULL)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)

    fun read(text: String): JsonNode = mapper.readTree(text)

    /** The JSON property names Jackson reads and writes for [type]. */
    fun propertyNames(type: Class<*>): Set<String> =
        mapper.serializationConfig.introspect(mapper.constructType(type)).findProperties().map { it.name }.toSet()
}

/** The built-in defaults layer: a workspace fragment applied under every workspace. */
object BuiltInDefaults {
    private const val RESOURCE = "/schema/workspace-defaults.json"

    val tree: JsonNode = ConfigJson.read(BuiltInDefaults::class.java.getResource(RESOURCE)!!.readText())
    val workspace: Workspace = ConfigJson.mapper.treeToValue(tree, Workspace::class.java)
}
