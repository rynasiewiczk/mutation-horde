package pl.rynasiewicz.mutationtesting.protocol

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Variables
import java.nio.file.Files
import java.nio.file.Path

/**
 * The adapter authoring guide names every part of the adapter contract, each as a backticked token. Every
 * set is read from the code or a schema when the test runs, so a new capability, event, descriptor field,
 * environment variable, argv variable or adapter command fails the build until the guide explains it.
 */
class AdapterAuthoringGuideTest {
    private val guide = Path.of("../docs/adapter-authoring.md")
    private val schemaDir = Path.of("src/main/resources/schema")
    private val controllerSources = Path.of("src/main/kotlin")

    /** Each contract name with where it comes from, for the failure message. */
    private fun contract(): List<Pair<String, String>> = buildList {
        Capability.entries.forEach { add(ConfigJson.mapper.convertValue(it, String::class.java) to "capability enum (MutationConfig.kt)") }
        ProtocolSchema.eventTypes.forEach { add(it to "event type (mutation-controller-protocol.schema.json)") }
        propertyNames(schema("adapter-descriptor.schema.json")).forEach { add(it to "descriptor property (adapter-descriptor.schema.json)") }
        controllerEnv().forEach { add(it to "controller env var (core sources)") }
        Variables.KNOWN.forEach { add(it to "argv variable (Variables.kt)") }
        adapterCommands().forEach { add(it to "adapter command (mutation-controller.schema.json)") }
    }

    private fun schema(name: String): JsonNode = ConfigJson.read(Files.readString(schemaDir.resolve(name)))

    /** Every key of every `properties` object, at any depth. */
    private fun propertyNames(node: JsonNode): Set<String> = when {
        node.isObject -> node.properties().flatMap { (key, value) ->
            (if (key == "properties" && value.isObject) value.fieldNames().asSequence().toSet() else emptySet()) + propertyNames(value)
        }.toSet()
        node.isArray -> node.flatMap(::propertyNames).toSet()
        else -> emptySet()
    }

    /** The `MUTATION_*` names the controller passes to an adapter, as string literals in its sources. */
    private fun controllerEnv(): Set<String> = Files.walk(controllerSources).use { paths ->
        paths.filter { it.toString().endsWith(".kt") }.toList()
    }.flatMap { file -> ENV_LITERAL.findAll(Files.readString(file)).map { it.groupValues[1] }.toList() }.toSet()

    /** The argv commands of a workspace's `adapter` block. */
    private fun adapterCommands(): Set<String> =
        schema("mutation-controller.schema.json").at("/\$defs/workspace/properties/adapter/properties").properties()
            .filter { (_, value) -> value.path("\$ref").asText() == "#/\$defs/argv" }
            .map { it.key }
            .toSet()

    @Test
    fun `every contract name is in the adapter authoring guide`() {
        assertTrue(Files.exists(guide), "missing ${guide.toAbsolutePath().normalize()}")
        val text = Files.readString(guide)
        val missing = contract().filterNot { (name, _) -> "`$name`" in text || "`\${$name}`" in text }
        assertEquals(
            emptyList<String>(),
            missing.map { (name, source) -> "$name: $source" },
            "docs/adapter-authoring.md does not mention these names as `name` (or `\${name}` for a variable)",
        )
    }

    @Test
    fun `the guide states the compatibility rules`() {
        val section = Files.readString(guide).replace("\r\n", "\n").substringAfter("\n## 10. Compatibility and versions\n", "")
        assertTrue(section.isNotEmpty(), "no \"## 10. Compatibility and versions\" section")
        listOf("N/N-1", "Additive-only", "`stableIds` promise", "Deprecation window", "names the version that removes it", "Adapter contract")
            .forEach { assertTrue(it in section, "the compatibility section does not state: $it") }
    }

    @Test
    fun `every contract set is read from a non-empty source`() {
        assertTrue(Capability.entries.isNotEmpty())
        assertTrue(ProtocolSchema.eventTypes.isNotEmpty())
        assertTrue(propertyNames(schema("adapter-descriptor.schema.json")).isNotEmpty())
        assertTrue(controllerEnv().isNotEmpty())
        assertTrue(Variables.KNOWN.isNotEmpty())
        assertTrue("run" in adapterCommands(), adapterCommands().toString())
    }

    @Test
    fun `the guide says a controller variable set in adapter env is dropped`() {
        val text = Files.readString(guide)
        assertTrue("A name in this table set in `adapter.env` is dropped" in text, "docs/adapter-authoring.md section 4 must say reserved names in adapter.env are dropped")
    }

    private companion object {
        val ENV_LITERAL = Regex("\"(MUTATION_[A-Z_]+)\"")
    }
}
