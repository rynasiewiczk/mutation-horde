package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

class VariablesTest {
    private val values = mapOf(
        "projectRoot" to "/p",
        "configDir" to "/p/cfg",
        "workspaceRoot" to "/p/app",
        "target" to "lib/a",
        "tests" to "test/a_test.dart",
        "sample" to "30",
        "timeout" to "120",
        "jobs" to "2",
        "reportPath" to "/p/r.json",
        "eventsFile" to "/p/e.ndjson",
        "mutants" to "m1,m2",
        "os" to "windows",
    )
    private val env = mapOf("HOME" to "/home/me")
    private val variables = Variables(values) { env[it] }

    @ParameterizedTest
    @ValueSource(strings = ["projectRoot", "configDir", "workspaceRoot", "target", "tests", "sample", "timeout", "jobs", "reportPath", "eventsFile", "mutants", "os"])
    fun `each variable expands`(name: String) {
        assertEquals("<${values.getValue(name)}>", variables.expand("<\${$name}>"))
    }

    @Test
    fun `an env reference expands from the environment`() {
        assertEquals("/home/me/x", variables.expand("\${env:HOME}/x"))
    }

    @Test
    fun `an argv element stays one argument whatever its value holds`() {
        val tricky = Variables(values + ("tests" to "a b;\"c\" 'd'")) { null }
        assertEquals(listOf("--tests", "a b;\"c\" 'd'"), tricky.expandArgv(listOf("--tests", "\${tests}")))
    }

    @Test
    fun `an unset env variable is an error naming it, never an empty string`() {
        val error = assertThrows<VariableException> { variables.expand("\${env:MISSING}") }
        assertTrue("MISSING" in error.message!!)
    }

    @Test
    fun `an unknown variable is an error naming it`() {
        val error = assertThrows<VariableException> { variables.expand("\${foo}") }
        assertTrue("foo" in error.message!!)
    }

    @Test
    fun `a known variable with no value here is an error naming it`() {
        val error = assertThrows<VariableException> { Variables(mapOf("projectRoot" to "/p")) { null }.expand("\${target}") }
        assertTrue("target" in error.message!!)
    }

    @Test
    fun `an unclosed reference is an error`() {
        assertThrows<VariableException> { variables.expand("\${target") }
    }

    @Test
    fun `a doubled dollar keeps the reference literal`() {
        assertEquals("\${target} and lib/a", variables.expand("\$\${target} and \${target}"))
    }

    @Test
    fun `a lone dollar is kept`() {
        assertEquals("cost \$5", variables.expand("cost \$5"))
    }

    @Test
    fun `expansion does not recurse into values`() {
        val nested = Variables(values + ("target" to "\${tests}")) { "\${HOME}" }
        assertEquals("\${tests}", nested.expand("\${target}"))
        assertEquals("\${HOME}", nested.expand("\${env:X}"))
    }

    @Test
    fun `configDir is the config file's directory, not the working directory`(@TempDir dir: Path) {
        val configFile = dir.resolve("sub/.mutation-controller.json")
        val resolved = Variables.forConfigFile(configFile, projectRoot = dir, os = Os.LINUX) { null }
        assertEquals(dir.resolve("sub").toAbsolutePath().toString(), resolved.expand("\${configDir}"))
    }

    @Test
    fun `os names the platform`() {
        assertEquals("windows", Variables.forConfigFile(Path.of("c.json"), Path.of("."), Os.WINDOWS) { null }.expand("\${os}"))
        assertEquals("mac", Variables.forConfigFile(Path.of("c.json"), Path.of("."), Os.MAC) { null }.expand("\${os}"))
        assertEquals("linux", Variables.forConfigFile(Path.of("c.json"), Path.of("."), Os.LINUX) { null }.expand("\${os}"))
    }

    @Test
    fun `escape yields text that expands to itself`() {
        for (text in listOf("a + b", "\${'$'}{x}", "\${'$'}\${'$'}{x}", "x\${'$'}", "\${'$'}{unclosed")) {
            assertEquals(text, Variables(emptyMap()) { null }.expand(Variables.escape(text)))
        }
    }
}
