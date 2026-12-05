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
import org.junit.jupiter.params.provider.ValueSource
import pl.rynasiewicz.mutationtesting.config.ConfigLayers
import pl.rynasiewicz.mutationtesting.config.LayerSource
import pl.rynasiewicz.mutationtesting.config.ConfigError
import pl.rynasiewicz.mutationtesting.config.ConfigSchema
import pl.rynasiewicz.mutationtesting.config.Variables
import java.nio.file.Files
import java.nio.file.Path

class DescriptorWorkspaceTest {
    @TempDir
    lateinit var root: Path

    private fun project(descriptor: AdapterDescriptor) {
        for (marker in descriptor.markers) Files.writeString(root.resolve(marker.replace("*", "sample")), "name: sample_pkg\n")
    }

    private fun config(workspace: JsonNode) = JsonNodeFactory.instance.objectNode().apply {
        put("configVersion", 1)
        put("protocolVersion", 1)
        putArray("workspaces").add(workspace)
    }

    private fun strings(node: JsonNode): List<String> = if (node.isTextual) listOf(node.asText()) else node.flatMap(::strings)

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven", "stryker-net", "strykerjs-js", "strykerjs-ts"])
    fun `the JVM and dotnet adapters declare mutatorSelection in the generated workspace`(id: String) {
        val descriptor = AdapterDescriptors.bundled().single { it.id == id }
        project(descriptor)
        val workspace = DescriptorWorkspace.generate(descriptor, "main", ".", DescriptorWorkspace.defaultAnswers(descriptor, root))
        assertTrue(workspace["adapter"]["capabilities"].map { it.asText() }.contains("mutatorSelection"), workspace.toString())
    }

    @ParameterizedTest
    @MethodSource("descriptors")
    fun `default answers give a schema-valid workspace`(id: String) {
        val descriptor = AdapterDescriptors.bundled().single { it.id == id }
        project(descriptor)
        val workspace = DescriptorWorkspace.generate(descriptor, "main", ".", DescriptorWorkspace.defaultAnswers(descriptor, root))
        val config = config(workspace)
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(config))
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validateLayer(config))
        assertEquals(emptyList<ConfigError>(), ConfigLayers.layerErrors(LayerSource.COMMITTED, config))
        assertTrue(strings(workspace).none { "\${adapterDir}" in it || "\${answer:" in it }, workspace.toString())
        assertTrue(strings(workspace["adapter"]["run"]).any { ".mutation/adapters/${descriptor.adapter}/" in it } ||
            strings(workspace["adapter"]["prepare"] ?: JsonNodeFactory.instance.arrayNode()).any { ".mutation/adapters/${descriptor.adapter}/" in it })
    }

    @ParameterizedTest
    @MethodSource("descriptors")
    fun `adapter commands are absolute after run-time substitution`(id: String) {
        val descriptor = AdapterDescriptors.bundled().single { it.id == id }
        project(descriptor)
        val workspace = DescriptorWorkspace.generate(descriptor, "main", ".", DescriptorWorkspace.defaultAnswers(descriptor, root))
        assertEquals(emptyList<ConfigError>(), ConfigLayers.layerErrors(LayerSource.COMMITTED, config(workspace)), "the committed file has no absolute path")
        val variables = Variables(Variables.KNOWN.associateWith { "x" } + ("workspaceRoot" to root.toString())) { "x" }
        val adapter = workspace["adapter"]
        val commands = listOf("prepare", "describe", "run").flatMap { key -> listOfNotNull(adapter[key], adapter["windows"]?.get(key)) }
        assertTrue(commands.isNotEmpty())
        for (command in commands) {
            val argv = variables.expandArgv(command.map { it.asText() })
            val program = argv.first()
            assertTrue(Path.of(program).isAbsolute || ('/' !in program && '\\' !in program), "argv[0] $program in $argv")
            for (arg in argv.filter { ".mutation/adapters" in it }) {
                assertTrue(arg.substringAfter('=').startsWith(root.toString()), "$arg is not under the workspace root")
            }
        }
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
