package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class ConfigLayersTest {
    private fun q(text: String): JsonNode = ConfigJson.read(text.replace('\'', '"'))

    private fun model(workspace: String): ObjectNode =
        q("{'configVersion': ${ConfigVersionGuard.CURRENT}, 'protocolVersion': 1, 'workspaces': [$workspace]}") as ObjectNode

    @ParameterizedTest
    @CsvSource(
        value = ["C:\\x|true", "C:/x|true", "/x|true", "\\x|true", "\\\\host\\x|true", "~/x|true", "./x|false", "x|false", "a=/x|false", "''|false"],
        delimiter = '|',
    )
    fun `which whole values are machine paths`(value: String, expected: Boolean) {
        assertEquals(expected, ConfigLayers.isMachinePath(value.takeIf { it != "''" } ?: ""))
    }

    @Test
    fun `a machine path is found at an object leaf, in an array, and nowhere under the free-text keys`() {
        val tree = q(
            """{'root': '/r', 'sources': {'include': ['ok', '/build/**']}, 'prompts': {'a': '/not'},
               'output': {'noisePatterns': ['/n']}, 'x': {'eventPrefix': '/e'}, 'ref': '${'$'}{env:HOME}/x'}""",
        )

        val found = ConfigLayers.machineValues(tree)

        assertEquals(listOf("/root", "/sources/include/1"), found.map { it.pointer })
        assertEquals(listOf(listOf("root"), listOf("sources", "include")), found.map { it.unit })
    }

    @Test
    fun `the committed layer is checked for machine paths and the local layer is not`() {
        val tree = q("{'configVersion': 1, 'protocolVersion': 1, 'workspaces': [{'name': 'a', 'root': 'C:/x'}]}")

        assertEquals(listOf("/workspaces/0/root"), ConfigLayers.layerErrors(LayerSource.COMMITTED, tree).map { it.pointer })
        assertEquals(emptyList<ConfigError>(), ConfigLayers.layerErrors(LayerSource.LOCAL, tree))
    }

    @Test
    fun `split moves exactly what the loader rejects in the committed file`() {
        val workspace = "{'name': 'a', 'root': '.', 'adapter': {'windows': {'executable': 'C:/d.bat'}}, " +
            "'sources': {'include': ['lib/**', '/gen/**']}, 'tests': {'dir': '~/t'}, 'output': {'noisePatterns': ['/n']}}"

        val split = ConfigLayers.split(model(workspace), existingLocal = null)

        assertEquals(emptyList<ConfigError>(), ConfigLayers.machineValues(split.committed).map { ConfigError(it.pointer, it.value) })
        val local = split.local["workspaces"][0]
        assertEquals("C:/d.bat", local.at("/adapter/windows/executable").asText())
        assertEquals(listOf("lib/**", "/gen/**"), local.at("/sources/include").map { it.asText() })
        assertEquals("~/t", local.at("/tests/dir").asText())
        assertTrue(local.path("output").isMissingNode, local.toString())
        assertEquals("/n", split.committed.at("/workspaces/0/output/noisePatterns/0").asText())
    }

    @Test
    fun `merging the split gives the model back`() {
        val input = model("{'name': 'a', 'root': '.', 'sources': {'include': ['/gen/**']}, 'defaults': {'jobs': 3}}")

        val split = ConfigLayers.split(input, null, alwaysLocal = listOf(listOf("defaults", "jobs")))

        assertEquals(
            ConfigMerge.merge(BuiltInDefaults.tree, listOf(input)),
            ConfigMerge.merge(BuiltInDefaults.tree, listOf(split.committed, split.local)),
        )
    }

    @Test
    fun `the local file names only declared workspaces and keeps their overrides the split does not set`() {
        val existing = q(
            """{'workspaces': [{'name': 'a', 'defaults': {'timeout': 77, 'sample': 5, 'jobs': 9}},
               {'name': 'gone', 'defaults': {'timeout': 1}}]}""",
        )

        val split = ConfigLayers.split(
            model("{'name': 'a', 'root': '.', 'defaults': {'jobs': 3}}"),
            existing,
            alwaysLocal = listOf(listOf("defaults", "jobs")),
        )

        assertEquals(listOf("a"), split.local["workspaces"].map { it["name"].asText() })
        val defaults = split.local["workspaces"][0]["defaults"]
        assertEquals(listOf(77, 5, 3), listOf("timeout", "sample", "jobs").map { defaults[it].asInt() })
    }

    @Test
    fun `render keeps an existing file's indent unit and writes two spaces for a new file`() {
        val tree = q("{'a': {'b': [1, 2]}, 'c': {}}")

        assertEquals("{\n  \"a\": {\n    \"b\": [\n      1,\n      2\n    ]\n  },\n  \"c\": {}\n}\n", ConfigLayers.render(tree))
        assertTrue(ConfigLayers.render(tree, "{\n\t\"x\": 1\n}\n").contains("\n\t\"a\": {\n\t\t\"b\""))
        assertFalse(ConfigLayers.render(tree, "{\n    \"x\": 1\n}\n").contains("\n  \"a\""))
    }

    @Test
    fun `a shell switch in an adapter argv is no machine path, in any other array it is`() {
        val tree = q("{'adapter': {'prepare': ['cmd', '/c', 'x'], 'windows': {'run': ['cmd', '/c']}}, 'sources': {'include': ['/c']}}")

        assertEquals(listOf("/sources/include/0"), ConfigLayers.machineValues(tree).map { it.pointer })
    }

    @Test
    fun `a leftover local machine path or value the wizard now commits does not hide its new answer`() {
        val existing = q("{'workspaces': [{'name': 'a', 'tests': {'dir': 'C:/t'}, 'sources': {'include': ['/g']}, 'root': 'old', 'defaults': {'sample': 5}}]}")

        val split = ConfigLayers.split(model("{'name': 'a', 'root': 'new', 'tests': {'dir': 't'}, 'sources': {'include': ['lib/**']}}"), existing)

        val merged = ConfigMerge.merge(BuiltInDefaults.tree, listOf(split.committed, split.local))["workspaces"][0]
        assertEquals("t", merged.at("/tests/dir").asText())
        assertEquals(listOf("lib/**"), merged.at("/sources/include").map { it.asText() })
        assertEquals("new", merged["root"].asText())
        assertEquals(5, merged.at("/defaults/sample").asInt())
    }
}
