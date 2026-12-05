package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy

/** Load-time validation and the execution policy agree on the same fixtures. */
class LoadTimeTrustTableTest {
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "dart|false",
            "\${env:TOOL}/x|true",
            "\$\${env:TOOL}/x|false",
        ],
    )
    fun `argv0 env reference is a load error exactly when the policy says so`(argv0: String, refused: Boolean) {
        val problems = ArgvRules.problems(Adapter(run = listOf(argv0)))
        assertEquals(refused, problems.any { it.contains("argv[0]") }, argv0)
        assertEquals(refused, ExecutionPolicy.hasEnvReference(argv0), argv0)
    }

    @Test
    fun `an env reference after argv0 is allowed by both`() {
        assertEquals(emptyList<String>(), ArgvRules.problems(Adapter(run = listOf("dart", "\${env:HOME}"))))
    }

    @ParameterizedTest
    @CsvSource(value = ["windows,executable", "windows,env", "unix,executable", "unix,env", "windows,run", "unix,cleanup"])
    fun `the local layer rejects each forbidden OS override key`(os: String, key: String) {
        val tree = ConfigJson.read("""{"workspaces": [{"name": "a", "adapter": {"$os": {"$key": "x"}}}]}""")
        val pointers = ConfigLayers.layerErrors(LayerSource.LOCAL, tree).filter { it.message.contains(ConfigFiles.LOCAL) }.map { it.pointer }
        assertEquals(listOf("/workspaces/0/adapter/$os/$key"), pointers)
        assertTrue(key in ExecutionPolicy.LOCAL_OS_FORBIDDEN_KEYS)
    }
}
