package pl.rynasiewicz.mutationtesting.protocol

import com.fasterxml.jackson.databind.JsonNode
import com.networknt.schema.JsonSchema
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.PathType
import com.networknt.schema.SchemaLocation
import com.networknt.schema.SchemaValidatorsConfig
import com.networknt.schema.SpecVersion
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.util.Locale

/** A problem in a protocol document, at a JSON pointer ("" is the root). */
data class ProtocolError(val pointer: String, val message: String)

/**
 * The adapter protocol: event shapes, the final report's requirements, the `listTargets` and the `describe` output, all
 * in one schema resource that also carries the protocol version. The report part references the
 * vendored Stryker report schema, copied unchanged from the pinned npm package.
 */
object ProtocolSchema {
    const val RESOURCE = "/schema/mutation-controller-protocol.schema.json"
    private const val REPORT_RESOURCE = "schema/mutation-testing-report-schema.json"

    private val text: String = ProtocolSchema::class.java.getResource(RESOURCE)!!.readText()
    private val reportText: String = ProtocolSchema::class.java.getResource("/$REPORT_RESOURCE")!!.readText()
    private val tree: JsonNode = ConfigJson.read(text)
    internal val id: String = tree["\$id"].asText()
    private val reportId: String = ConfigJson.read(reportText)["\$id"].asText()

    val protocolVersion: Int = tree["protocolVersion"].asInt()

    val eventTypes: Set<String> =
        tree.at("/\$defs/event/oneOf").map { it["\$ref"].asText().substringAfterLast('/') }.toSet()

    private val factory = newFactory()

    internal fun newFactory(): JsonSchemaFactory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012) { builder ->
        // The texts are read through this class, not a `classpath:` mapping: that resolves through the
        // thread's context classloader, which in the IDE is not the plugin's, and the lookup then falls
        // back to fetching the `$id` URL.
        builder.schemaLoaders { it.schemas(mapOf(id to text, reportId to reportText)) }
    }
    private val config = SchemaValidatorsConfig.builder().pathType(PathType.JSON_POINTER).locale(Locale.ENGLISH).build()
    private val schemas = mutableMapOf<String, JsonSchema>()

    private fun def(name: String): JsonSchema = synchronized(schemas) {
        schemas.getOrPut(name) { factory.getSchema(SchemaLocation.of("$id#/\$defs/$name"), config) }
    }

    private fun errors(schema: JsonSchema, node: JsonNode): List<ProtocolError> =
        schema.validate(node).map { ProtocolError(it.instanceLocation.toString(), it.message) }

    /** Validates one event of a known type against that type's definition. */
    fun validateEvent(event: JsonNode): List<ProtocolError> {
        val type = event.path("type").asText()
        if (type !in eventTypes) return listOf(ProtocolError("/type", "unknown event type '$type'"))
        return errors(def(type), event)
    }

    fun validateReport(report: JsonNode): List<ProtocolError> = errors(def("adapterReport"), report)

    fun validateTargets(targets: JsonNode): List<ProtocolError> = errors(def("targets"), targets)

    fun validateDescribe(description: JsonNode): List<ProtocolError> = errors(def("describe"), description)
}
