package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.LocalOverridesWriter.Field
import pl.rynasiewicz.mutationtesting.config.LocalOverridesWriter.Result

class LocalOverridesWriterTest {
    private fun q(text: String) = text.replace('\'', '"')

    private val committed = q(
        "{'workspaces': [{'name': 'app', 'defaults': {'timeout': 160, 'sample': 20}}, {'name': 'lib'}]}",
    )

    private fun written(result: Result): String = (result as Result.Written).text

    private fun tree(text: String): JsonNode = ConfigJson.read(text)

    private fun set(local: String?, workspace: String?, field: Field, value: String, committed: String = this.committed) =
        LocalOverridesWriter.set(committed, local, workspace, field, value)

    @Test
    fun `creates the local file when missing`() {
        val text = written(set(null, "app", Field.TIMEOUT, "300"))
        assertEquals(300, tree(text).at("/workspaces/0/defaults/timeout").asInt())
        assertEquals("app", tree(text).at("/workspaces/0/name").asText())
        assertTrue(text.endsWith("\n"))
    }

    @Test
    fun `preserves unrelated keys, key order and indentation`() {
        val local = "{\n\t\"protocolVersion\": 1,\n\t\"workspaces\": [\n\t\t{\n\t\t\t\"name\": \"app\",\n\t\t\t\"tests\": {\"preset\": \"x\"}\n\t\t}\n\t],\n\t\"configVersion\": 1\n}\n"
        val text = written(set(local, "app", Field.JOBS, "3"))
        assertEquals(listOf("protocolVersion", "workspaces", "configVersion"), tree(text).fieldNames().asSequence().toList())
        assertEquals("x", tree(text).at("/workspaces/0/tests/preset").asText())
        assertTrue(text.contains("\n\t\t\t\"name\": \"app\""), text)
        assertEquals(3, tree(text).at("/workspaces/0/defaults/jobs").asInt())
    }

    @Test
    fun `sets and replaces by workspace name, not index`() {
        val local = q("{'workspaces': [{'name': 'lib', 'defaults': {'timeout': 5}}, {'name': 'app'}]}")
        val first = written(set(local, "app", Field.SAMPLE, "7", committed = q("{'workspaces': [{'name': 'lib'}, {'name': 'app'}]}")))
        assertEquals(7, tree(first).at("/workspaces/1/defaults/sample").asInt())
        assertEquals(5, tree(first).at("/workspaces/0/defaults/timeout").asInt())
        val second = written(set(first, "app", Field.SAMPLE, "9", committed = q("{'workspaces': [{'name': 'lib'}, {'name': 'app'}]}")))
        assertEquals(9, tree(second).at("/workspaces/1/defaults/sample").asInt())
    }

    @Test
    fun `reset removes the key, then defaults and the workspace entry when empty`() {
        val local = q("{'workspaces': [{'name': 'app', 'defaults': {'jobs': 2}}], 'configVersion': 1}")
        val text = written(LocalOverridesWriter.reset(committed, local, "app", Field.JOBS))
        assertTrue(tree(text).path("workspaces").isMissingNode, text)
        assertEquals(1, tree(text).path("configVersion").asInt())
    }

    @Test
    fun `reset keeps sibling keys and never writes null`() {
        val local = q("{'workspaces': [{'name': 'app', 'defaults': {'jobs': 2, 'sample': 5}}]}")
        val text = written(LocalOverridesWriter.reset(committed, local, "app", Field.JOBS))
        assertEquals(5, tree(text).at("/workspaces/0/defaults/sample").asInt())
        assertTrue(tree(text).at("/workspaces/0/defaults").path("jobs").isMissingNode)
        assertTrue(!text.contains("null"))
    }

    @Test
    fun `a local null is replaced by a value and removed by reset`() {
        val local = q("{'workspaces': [{'name': 'app', 'defaults': {'timeout': null}}]}")
        assertEquals(300, tree(written(set(local, "app", Field.TIMEOUT, "300"))).at("/workspaces/0/defaults/timeout").asInt())
        val reset = written(LocalOverridesWriter.reset(committed, local, "app", Field.TIMEOUT))
        assertTrue(tree(reset).path("workspaces").isMissingNode, reset)
    }

    @Test
    fun `setting the committed value while an override exists removes it`() {
        val local = q("{'workspaces': [{'name': 'app', 'defaults': {'timeout': 300}}]}")
        val text = written(set(local, "app", Field.TIMEOUT, "160"))
        assertTrue(tree(text).path("workspaces").isMissingNode, text)
    }

    @Test
    fun `setting the committed value with no override is a no-op`() {
        assertEquals(Result.Unchanged, set(null, "app", Field.TIMEOUT, "160"))
        assertEquals(Result.Unchanged, set(q("{}"), "app", Field.SAMPLE, "20"))
    }

    @Test
    fun `a committed workspace without a value gets the override written and reset leaves it absent`() {
        val text = written(set(null, "lib", Field.TIMEOUT, "160"))
        assertEquals(160, tree(text).at("/workspaces/0/defaults/timeout").asInt())
        assertEquals(Result.Unchanged, LocalOverridesWriter.reset(committed, null, "lib", Field.TIMEOUT))
        assertNull(LocalOverridesWriter.projectValue(committed, "lib", Field.TIMEOUT))
    }

    @Test
    fun `validation messages use the catalogue label`() {
        val message = (set(null, "app", Field.SAMPLE, "0") as Result.Invalid).message
        assertTrue(message.startsWith(ConfigLabels.forPointer(LocalOverridesWriter.pointerOf(Field.SAMPLE))!!.label), message)
    }

    @Test
    fun `never creates a workspace for a name the committed file lacks`() {
        val result = set(null, "ghost", Field.JOBS, "2")
        assertTrue(result is Result.Invalid)
        assertTrue((result as Result.Invalid).message.contains("ghost"))
    }

    @Test
    fun `refuses a workspace without a name`() {
        for (name in listOf(null, "", " ")) {
            val result = set(null, name, Field.JOBS, "2") as Result.Invalid
            assertEquals("Add a name to this workspace in .mutation-controller.json to override it locally.", result.message)
        }
    }

    @Test
    fun `rejects values the schema would reject`() {
        for ((field, bad) in listOf(
            Field.TIMEOUT to "0", Field.TIMEOUT to "-5", Field.JOBS to "0", Field.SAMPLE to "0",
            Field.SAMPLE to "2.5", Field.SAMPLE to "abc", Field.SAMPLE to "",
        )) {
            val result = set(null, "app", field, bad)
            assertTrue(result is Result.Invalid && result.message.isNotBlank(), "$field=$bad -> $result")
        }
    }

    @Test
    fun `the result passes layer validation and the committed file is untouched`() {
        val before = committed
        val text = written(set(null, "app", Field.JOBS, "4"))
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validateLayer(tree(text)))
        assertEquals(before, committed)
    }

    @Test
    fun `reset with nothing to remove is a no-op`() {
        assertEquals(Result.Unchanged, LocalOverridesWriter.reset(committed, null, "app", Field.JOBS))
        assertNull((LocalOverridesWriter.reset(committed, q("{}"), "app", Field.JOBS) as? Result.Written))
    }

    @Test
    fun `applyAll threads several changes into one text and treats blank as reset`() {
        val local = q("{'workspaces': [{'name': 'app', 'defaults': {'jobs': 2}}]}")
        val text = written(
            LocalOverridesWriter.applyAll(
                committed, local,
                listOf(
                    LocalOverridesWriter.Change("app", Field.TIMEOUT, "300"),
                    LocalOverridesWriter.Change("app", Field.JOBS, " "),
                    LocalOverridesWriter.Change("app", Field.SAMPLE, "5"),
                ),
            ),
        )
        val defaults = tree(text).at("/workspaces/0/defaults")
        assertEquals(300, defaults.path("timeout").asInt())
        assertEquals(5, defaults.path("sample").asInt())
        assertTrue(defaults.path("jobs").isMissingNode)
    }

    @Test
    fun `applyAll stops at the first invalid change and is unchanged when nothing differs`() {
        val bad = LocalOverridesWriter.applyAll(committed, null, listOf(LocalOverridesWriter.Change("app", Field.JOBS, "0")))
        assertTrue(bad is Result.Invalid)
        assertEquals(Result.Unchanged, LocalOverridesWriter.applyAll(committed, null, listOf(LocalOverridesWriter.Change("app", Field.TIMEOUT, "160"))))
    }

    @Test
    fun `hasOverride sees a value and a null, projectValue gives the committed value`() {
        val local = q("{'workspaces': [{'name': 'app', 'defaults': {'timeout': null, 'jobs': 2}}]}")
        assertTrue(LocalOverridesWriter.hasOverride(local, "app", Field.TIMEOUT))
        assertTrue(LocalOverridesWriter.hasOverride(local, "app", Field.JOBS))
        assertTrue(!LocalOverridesWriter.hasOverride(local, "app", Field.SAMPLE))
        assertTrue(!LocalOverridesWriter.hasOverride(null, "app", Field.JOBS))
        assertEquals(160, LocalOverridesWriter.projectValue(committed, "app", Field.TIMEOUT))
        assertNull(LocalOverridesWriter.projectValue(committed, "lib", Field.SAMPLE))
    }
}
