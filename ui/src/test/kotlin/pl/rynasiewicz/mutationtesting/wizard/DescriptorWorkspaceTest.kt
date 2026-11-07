package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import pl.rynasiewicz.mutationtesting.config.AbsolutePaths
import pl.rynasiewicz.mutationtesting.config.ConfigError
import pl.rynasiewicz.mutationtesting.config.ConfigSchema
import java.nio.file.Files
import java.nio.file.Path

class DescriptorWorkspaceTest {
    @TempDir
    lateinit var root: Path

    private fun project(descriptor: AdapterDescriptor) {
        for (marker in descriptor.markers) Files.writeString(root.resolve(marker), "name: sample_pkg\n")
    }

    private fun config(workspace: JsonNode) = JsonNodeFactory.instance.objectNode().apply {
        put("configVersion", 1)
        put("protocolVersion", 1)
        putArray("workspaces").add(workspace)
    }

    private fun strings(node: JsonNode): List<String> = if (node.isTextual) listOf(node.asText()) else node.flatMap(::strings)

    @ParameterizedTest
    @MethodSource("descriptors")
    fun `default answers give a schema-valid workspace`(id: String) {
        val descriptor = AdapterDescriptors.bundled().single { it.id == id }
        project(descriptor)
        val workspace = DescriptorWorkspace.generate(descriptor, "main", ".", DescriptorWorkspace.defaultAnswers(descriptor, root))
        val config = config(workspace)
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(config))
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validateLayer(config))
        assertEquals(emptyList<ConfigError>(), AbsolutePaths.find(config))
        assertTrue(strings(workspace).none { "\${adapterDir}" in it || "\${answer:" in it }, workspace.toString())
        assertTrue(strings(workspace["adapter"]["run"]).any { ".mutation/adapters/${descriptor.adapter}/" in it } ||
            strings(workspace["adapter"]["prepare"] ?: JsonNodeFactory.instance.arrayNode()).any { ".mutation/adapters/${descriptor.adapter}/" in it })
    }

    @Test
    fun `a defaultFrom answer is read from the project`() {
        val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }
        project(dart)
        assertEquals(mapOf("package" to "sample_pkg"), DescriptorWorkspace.defaultAnswers(dart, root))
    }

    @Test
    fun `a template answer without a value is an error naming it`() {
        val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }
        val e = assertThrows<IllegalArgumentException> { DescriptorWorkspace.generate(dart, "main", ".", emptyMap()) }
        assertTrue("package" in e.message!!, e.message)
    }

    companion object {
        @JvmStatic
        fun descriptors(): List<String> = AdapterDescriptors.bundled().map { it.id }
    }
}
