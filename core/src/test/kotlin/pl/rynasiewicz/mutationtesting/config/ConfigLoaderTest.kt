package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path

class ConfigLoaderTest {
    @TempDir
    lateinit var root: Path

    private val committedPath get() = root.resolve(ConfigFiles.COMMITTED)
    private val localPath get() = root.resolve(ConfigFiles.LOCAL)

    private fun write(path: Path, text: String) = Files.writeString(path, text.trimIndent().replace('\'', '"'))

    private fun load() = ConfigLoader.load(root, extraLayers = emptyList())

    private val validCommitted = """
        {
          'configVersion': 1,
          'protocolVersion': 1,
          'workspaces': [{
            'name': 'app',
            'root': 'mobile/app',
            'adapter': { 'run': ['bash', 'run.sh'] }
          }]
        }
    """

    @Test
    fun `a version 1 file loads to the same config as the same file at version 2`() {
        write(committedPath, validCommitted)
        val v1 = load()
        write(committedPath, validCommitted.replace("'configVersion': 1", "'configVersion': 2"))
        val v2 = load()
        assertEquals(emptyList<LocatedError>(), v1.errors)
        assertEquals(v2.config!!.workspaces, v1.config!!.workspaces)
    }

    @Test
    fun `a valid committed file loads with no errors`() {
        write(committedPath, validCommitted)
        val result = load()
        assertEquals(emptyList<LocatedError>(), result.errors)
        assertEquals("mobile/app", result.config!!.workspaces!!.single().root)
    }

    @Test
    fun `no config files gives one error saying so and no config`() {
        val result = load()
        assertNull(result.config)
        assertTrue(result.errors.single().message.contains(ConfigFiles.COMMITTED))
    }

    @Test
    fun `a schema error in the committed file has its file, 1-based line and column, and pointer`() {
        write(
            committedPath,
            """
            {
              'configVersion': 1,
              'protocolVersion': 1,
              'workspaces': [{
                'name': 'app',
                'root': 'mobile/app',
                'adapter': { 'run': 'bash run.sh' }
              }]
            }
            """,
        )
        val error = load().errors.single()
        assertEquals(committedPath, error.location!!.file)
        assertEquals(7, error.location!!.line)
        assertEquals(25, error.location!!.column)
        assertEquals("/workspaces/0/adapter/run", error.pointer)
    }

    @Test
    fun `a schema error in the local file is reported against the local file`() {
        write(committedPath, validCommitted)
        write(
            localPath,
            """
            {
              'workspaces': [{ 'name': 'app', 'defaults': { 'jobs': 0 } }]
            }
            """,
        )
        val error = load().errors.single()
        assertEquals(localPath, error.location!!.file)
        assertEquals(2, error.location!!.line)
        assertEquals("/workspaces/0/defaults/jobs", error.pointer)
    }

    @Test
    fun `a partial local file is not an error`() {
        write(committedPath, validCommitted)
        write(localPath, "{ 'workspaces': [{ 'name': 'app', 'defaults': { 'timeout': 5 } }] }")
        assertEquals(emptyList<LocatedError>(), load().errors)
    }

    @ParameterizedTest
    @ValueSource(strings = ["{ 'configVersion': 1, }", "{ 'configVersion': 1"])
    fun `a syntax error is reported with its location, not thrown`(text: String) {
        write(committedPath, text)
        val error = load().errors.single()
        assertEquals(committedPath, error.location!!.file)
        assertEquals(1, error.location!!.line)
        assertTrue(error.location!!.column > 1)
    }

    @Test
    fun `several errors are all reported`() {
        write(
            committedPath,
            """
            {
              'configVersion': 3,
              'protocolVersion': 1,
              'workspaces': [{ 'name': 'app', 'root': 'a', 'adapter': { 'run': [] }, 'defaults': { 'jobs': 0 } }]
            }
            """,
        )
        assertEquals(
            setOf("/configVersion", "/workspaces/0/adapter/run", "/workspaces/0/defaults/jobs"),
            load().errors.map { it.pointer }.toSet(),
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["C:\\\\x", "C:/x", "/x", "\\\\\\\\host\\\\x"])
    fun `an absolute path is an error in the committed file and accepted in the local file`(path: String) {
        val withPath = { text: String -> text.replace("'root': 'mobile/app'", "'root': '$path'") }
        write(committedPath, withPath(validCommitted))
        val committedError = load().errors.single()
        assertEquals("/workspaces/0/root", committedError.pointer)
        assertEquals(committedPath, committedError.location!!.file)

        write(committedPath, validCommitted)
        write(localPath, "{ 'workspaces': [{ 'name': 'app', 'root': '$path' }] }")
        assertEquals(emptyList<LocatedError>(), load().errors)
    }

    @Test
    fun `an absolute executable in a committed argv is an error`() {
        write(committedPath, validCommitted.replace("['bash', 'run.sh']", "['C:/Git/bin/bash.exe', 'run.sh']"))
        assertEquals("/workspaces/0/adapter/run/0", load().errors.single().pointer)
    }

    @Test
    fun `an error in the merged config points at the layer that set the bad value`() {
        write(committedPath, validCommitted.replace("'adapter'", "'results': { 'thresholds': { 'high': 70 } }, 'adapter'"))
        write(localPath, "{\n  'workspaces': [{ 'name': 'app', 'results': { 'thresholds': { 'low': 90 } } }]\n}")
        val error = load().errors.single()
        assertEquals("/workspaces/0/results/thresholds", error.pointer)
        assertEquals(localPath, error.location!!.file)
        assertEquals(2, error.location!!.line)
    }

    @Test
    fun `a value missing after merging is reported against the committed file`() {
        write(committedPath, validCommitted.replace("'adapter': { 'run': ['bash', 'run.sh'] }", "'adapter': { 'prepare': ['x'] }"))
        val error = load().errors.single()
        assertEquals("/workspaces/0/adapter", error.pointer)
        assertEquals(committedPath, error.location!!.file)
    }

    @Test
    fun `an extra layer merges last`() {
        write(committedPath, validCommitted)
        val dialog = ConfigJson.read("{\"workspaces\": [{\"name\": \"app\", \"defaults\": {\"sample\": 5}}]}")
        val result = ConfigLoader.load(root, extraLayers = listOf(ConfigLayer(LayerSource.DIALOG, null, dialog)))
        assertEquals(5, result.config!!.workspaces!!.single().defaults!!.sample)
    }

    @Test
    fun `built-in defaults reach the merged config`() {
        write(committedPath, validCommitted)
        assertNotNull(load().config!!.workspaces!!.single().results!!.statusMap)
    }

    @Test
    fun `both config file names are recognised and nothing else`() {
        assertTrue(ConfigFiles.isConfigFile(".mutation-controller.json"))
        assertTrue(ConfigFiles.isConfigFile(".mutation-controller.local.json"))
        assertTrue(!ConfigFiles.isConfigFile("mutation-controller.json"))
        assertTrue(!ConfigFiles.isConfigFile("package.json"))
    }

    @Test
    fun `a local workspace with an unknown name is an error at its line, and is not added`() {
        write(committedPath, validCommitted)
        write(
            localPath,
            """
            {
              'workspaces': [{ 'name': 'ghost', 'defaults': { 'timeout': 5 } }]
            }
            """,
        )
        val result = load()
        assertNull(result.config)
        val error = result.errors.single()
        assertEquals("/workspaces/0", error.pointer)
        assertTrue(error.message.contains("ghost"))
        assertEquals(FileLocation(localPath, 2, 18), error.location)
    }

    @Test
    fun `a local workspace without a name is an error`() {
        write(committedPath, validCommitted)
        write(localPath, "{ 'workspaces': [{ 'defaults': { 'timeout': 5 } }] }")
        val error = load().errors.single()
        assertTrue(error.message.contains("name"))
    }

    @Test
    fun `two local workspaces with the same name are an error at the second`() {
        write(committedPath, validCommitted)
        write(localPath, "{ 'workspaces': [{ 'name': 'app' }, { 'name': 'app' }] }")
        val error = load().errors.single()
        assertEquals("/workspaces/1", error.pointer)
        assertTrue(error.message.contains("is used twice"))
    }
}
