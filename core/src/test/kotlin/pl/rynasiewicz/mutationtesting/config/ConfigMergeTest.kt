package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConfigMergeTest {
    private fun json(text: String): JsonNode = ConfigJson.read(text.replace('\'', '"'))

    private fun doc(workspace: String) = json("{'workspaces': [$workspace]}")

    private val empty = json("{}")

    private fun merged(vararg documents: JsonNode, defaults: JsonNode = empty): JsonNode =
        ConfigMerge.merge(defaults, documents.toList())

    @Test
    fun `each later layer overrides a scalar set in an earlier one`() {
        val defaults = json("{'defaults': {'sample': 1}}")
        val layers = listOf(
            doc("{'name': 'a', 'defaults': {'sample': 2}}"),
            doc("{'name': 'a', 'defaults': {'sample': 3}}"),
            doc("{'name': 'a', 'defaults': {'sample': 4}}"),
            doc("{'name': 'a', 'defaults': {'sample': 5}}"),
        )
        for (n in 0..layers.size) {
            val result = ConfigMerge.merge(defaults, layers.take(n).ifEmpty { listOf(doc("{'name': 'a'}")) })
            assertEquals(n + 1, result.at("/workspaces/0/defaults/sample").asInt(), "after ${n + 1} layers")
        }
    }

    @Test
    fun `a key absent from a later layer keeps the earlier value`() {
        val result = merged(
            doc("{'name': 'a', 'defaults': {'sample': 30, 'jobs': 2}}"),
            doc("{'name': 'a', 'defaults': {'jobs': 4}}"),
        )
        assertEquals(30, result.at("/workspaces/0/defaults/sample").asInt())
        assertEquals(4, result.at("/workspaces/0/defaults/jobs").asInt())
    }

    @Test
    fun `objects merge deep`() {
        val result = merged(
            doc("{'name': 'a', 'adapter': {'run': ['x'], 'env': {'A': '1'}}}"),
            doc("{'name': 'a', 'adapter': {'env': {'B': '2'}}}"),
        )
        assertEquals(json("{'run': ['x'], 'env': {'A': '1', 'B': '2'}}"), result.at("/workspaces/0/adapter"))
    }

    @Test
    fun `arrays are replaced whole, not concatenated`() {
        val result = merged(
            doc("{'name': 'a', 'adapter': {'run': ['x', 'y'], 'capabilities': ['sample', 'nested']}, 'sources': {'exclude': ['a', 'b']}}"),
            doc("{'name': 'a', 'adapter': {'run': ['z'], 'capabilities': ['sample']}, 'sources': {'exclude': ['c']}}"),
        )
        assertEquals(json("['z']"), result.at("/workspaces/0/adapter/run"))
        assertEquals(json("['sample']"), result.at("/workspaces/0/adapter/capabilities"))
        assertEquals(json("['c']"), result.at("/workspaces/0/sources/exclude"))
    }

    @Test
    fun `tests naming is replaced whole while preset and learn merge as keys`() {
        val result = merged(
            doc("{'name': 'a', 'tests': {'preset': 'dart', 'naming': ['{name}_test.{ext}', {'source': '{name}.{ext}', 'test': '{name}_spec.{ext}'}]}}"),
            doc("{'name': 'a', 'tests': {'learn': false, 'naming': ['{name}Test.{ext}']}}"),
            defaults = json("{'tests': {'learn': true}}"),
        )
        assertEquals(json("{'preset': 'dart', 'learn': false, 'naming': ['{name}Test.{ext}']}"), result.at("/workspaces/0/tests"))
    }

    @Test
    fun `an explicit null unsets the key`() {
        val result = merged(
            doc("{'name': 'a', 'adapter': {'run': ['x'], 'prepare': ['p']}, 'defaults': {'sample': 30}}"),
            doc("{'name': 'a', 'adapter': {'prepare': null}, 'defaults': null}"),
        )
        assertTrue(result.at("/workspaces/0/adapter/prepare").isMissingNode)
        assertTrue(result.at("/workspaces/0/defaults").isMissingNode)
        assertEquals(json("['x']"), result.at("/workspaces/0/adapter/run"))
    }

    @Test
    fun `an explicit null unsets a built-in default`() {
        val result = merged(doc("{'name': 'a', 'results': {'thresholds': null}}"), defaults = json("{'results': {'thresholds': {'high': 80}}}"))
        assertTrue(result.at("/workspaces/0/results/thresholds").isMissingNode)
    }

    @Test
    fun `workspaces merge by name and a later workspace with an unknown name is not added`() {
        val result = merged(
            json("{'workspaces': [{'name': 'a', 'root': 'x'}, {'name': 'b', 'root': 'y'}]}"),
            json("{'workspaces': [{'name': 'b', 'root': 'z'}, {'name': 'c', 'root': 'w'}, {'root': 'v'}]}"),
        )
        assertEquals(listOf("a" to "x", "b" to "z"), result["workspaces"].map { it["name"].asText() to it["root"].asText() })
    }

    @Test
    fun `built-in defaults apply under every workspace and lose to any file`() {
        val result = merged(
            json("{'workspaces': [{'name': 'a', 'defaults': {'jobs': 4}}, {'name': 'b'}]}"),
            defaults = json("{'defaults': {'jobs': 1, 'sample': 30}}"),
        )
        assertEquals(json("{'jobs': 4, 'sample': 30}"), result.at("/workspaces/0/defaults"))
        assertEquals(json("{'jobs': 1, 'sample': 30}"), result.at("/workspaces/1/defaults"))
    }

    @Test
    fun `top-level scalars follow the same rule`() {
        val result = merged(json("{'configVersion': 1, 'protocolVersion': 1}"), json("{'protocolVersion': 2}"))
        assertEquals(json("{'configVersion': 1, 'protocolVersion': 2}"), result)
    }

    @Test
    fun `the run-configuration and dialog layers merge like the files`() {
        val committed = doc("{'name': 'a', 'defaults': {'sample': 30, 'timeout': 120}}")
        val local = doc("{'name': 'a', 'defaults': {'timeout': 60}}")
        val runConfiguration = doc("{'name': 'a', 'defaults': {'sample': 10}}")
        val dialog = doc("{'name': 'a', 'defaults': {'sample': 5}}")
        val result = merged(committed, local, runConfiguration, dialog)
        assertEquals(json("{'sample': 5, 'timeout': 60}"), result.at("/workspaces/0/defaults"))
    }

    @Test
    fun `merging does not change its inputs`() {
        val base = doc("{'name': 'a', 'defaults': {'sample': 30}}")
        val before = base.deepCopy<JsonNode>()
        merged(base, doc("{'name': 'a', 'defaults': {'sample': null}}"))
        assertEquals(before, base)
    }
}
