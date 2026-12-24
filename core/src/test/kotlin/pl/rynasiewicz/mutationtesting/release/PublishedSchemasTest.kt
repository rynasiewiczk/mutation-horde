package pl.rynasiewicz.mutationtesting.release

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigSchema
import pl.rynasiewicz.mutationtesting.protocol.ProtocolError
import pl.rynasiewicz.mutationtesting.protocol.ProtocolSchema
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists

/**
 * Release spec 19: the protocol and config schemas are published on GitHub Pages at one URL per contract major, that
 * URL being the schema's `$id`, and the published file is the schema the plugin bundles. The protocol schema is open
 * (ADR 0005: unknown fields are ignored); the config schema stays strict (ADR 0006). The report schema is not
 * republished: the protocol schema references the upstream `$id`.
 */
class PublishedSchemasTest {
    private val repo = Path.of("..")

    /** The published majors of [name], `schema/<name>/v<N>.json`, by N. */
    private fun published(name: String): Map<Int, Path> = Files.list(repo.resolve("schema/$name")).use { files ->
        files.toList().mapNotNull { file -> MAJOR.matchEntire(file.fileName.toString())?.let { it.groupValues[1].toInt() to file } }.toMap()
    }

    private fun bundled(resource: String): JsonNode = ConfigJson.read(javaClass.getResource(resource)!!.readText())

    @Test
    fun `every published major has its own Pages URL as id`() {
        for (name in SCHEMAS.keys) {
            val majors = published(name)
            assertTrue(1 in majors, "schema/$name/v1.json is published (spec 19)")
            assertEquals((1..majors.keys.max()).toSet(), majors.keys, "schema/$name majors have no gap")
            majors.forEach { (n, file) -> assertEquals("$PAGES/schema/$name/v$n.json", ConfigJson.read(Files.readString(file))["\$id"].asText(), "$file \$id") }
        }
    }

    @Test
    fun `the bundled schema is the newest published major`() {
        for ((name, resource) in SCHEMAS) {
            val (n, newest) = published(name).maxBy { it.key }
            assertEquals(
                ConfigJson.read(Files.readString(newest)),
                bundled(resource),
                "the bundled $resource differs from schema/$name/v$n.json: a published major never changes, so publish " +
                    "the edited schema as schema/$name/v${n + 1}.json with that URL as \$id (contract major, ADR 0005)",
            )
        }
    }

    @Test
    fun `the report schema is not republished and the protocol schema references the upstream id`() {
        assertFalse(repo.resolve("schema/report").exists(), "schema/report must not exist")
        val protocol = javaClass.getResource(ProtocolSchema.RESOURCE)!!.readText()
        assertTrue("\"http://stryker-mutator.io/report.schema.json" in protocol, "the protocol schema does not reference the upstream report \$id")
        assertEquals("3.9.0", ConfigJson.read(protocol)["reportSchemaVersion"].asText())
    }

    @Test
    fun `the protocol schema allows unknown properties everywhere`() {
        assertEquals(emptyList<String>(), closedObjects(bundled(ProtocolSchema.RESOURCE), ""))
    }

    @Test
    fun `describe and listTargets output with a field from a later protocol still validate`() {
        val describe = ConfigJson.read("""{"adapter": {"id": "a", "version": "1", "future": 1}, "tool": {"name": "t", "version": "2", "future": 1}, "future": true}""")
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateDescribe(describe))
        val targets = ConfigJson.read("""[{"target": "lib/a", "tests": [], "future": "x"}]""")
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateTargets(targets))
    }

    @Test
    fun `the config schema stays strict`() {
        val config = bundled(ConfigSchema.RESOURCE)
        assertTrue(closedObjects(config, "").isNotEmpty(), "ADR 0006: an older plugin refuses unknown config keys")
    }

    /** JSON pointers of every `"additionalProperties": false` in [node]. */
    private fun closedObjects(node: JsonNode, pointer: String): List<String> = when {
        node is ObjectNode -> node.properties().flatMap { (key, value) ->
            if (key == "additionalProperties" && value.isBoolean && !value.asBoolean()) listOf(pointer) else closedObjects(value, "$pointer/$key")
        }
        node.isArray -> node.flatMapIndexed { i, item -> closedObjects(item, "$pointer/$i") }
        else -> emptyList()
    }

    private companion object {
        const val PAGES = "https://rynasiewiczk.github.io/mutation-horde"
        val MAJOR = Regex("""v(\d+)\.json""")
        val SCHEMAS = mapOf("protocol" to ProtocolSchema.RESOURCE, "config" to ConfigSchema.RESOURCE)
    }
}
