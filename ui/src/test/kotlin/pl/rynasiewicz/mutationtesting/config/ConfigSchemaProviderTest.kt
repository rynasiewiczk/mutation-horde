package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class ConfigSchemaProviderTest {
    @Test
    fun `IDE registration and runtime validation load the same schema resource`() {
        assertEquals(ConfigSchema.RESOURCE, ConfigSchemaProviderFactory.SCHEMA_RESOURCE)
    }

    @Test
    fun `the layer schema IDE files get is the full schema without required keys`() {
        val layer = ConfigJson.read(ConfigSchema.layerSchemaText())
        assertFalse(layer.findParents("required").isNotEmpty(), "no required left")
        assertEquals(
            ConfigJson.read(ConfigSchema.schemaText()).at("/\$defs/workspace/properties/adapter/properties/run"),
            layer.at("/\$defs/workspace/properties/adapter/properties/run"),
        )
    }
}
