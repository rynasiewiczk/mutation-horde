package pl.rynasiewicz.mutationtesting.run

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy.ArgvSource

class ExecutionPolicyTest {
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "\${workspaceRoot}/gradlew|true",
            "\${adapterDir}/bin/x|true",
            "\${projectRoot}/x|true",
            "\${configDir}/x|true",
            "./gradlew|true",
            "../tool/x|true",
            ".\\gradlew.bat|true",
            "..\\tool\\x|true",
            "\$\${workspaceRoot}/x|true",
            "dart|false",
            "C:\\tools\\dart.exe|false",
            "/usr/bin/dart|false",
            "C:\\Program Files\\dart sdk\\dart.exe|false",
            "gradlew|false",
            "\${env:HOME}/x|false",
        ],
    )
    fun `repo-relative argv0 kinds`(argv0: String, expected: Boolean) {
        assertEquals(expected, ExecutionPolicy.isRepoRelative(argv0), argv0)
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "\${env:TOOL}/bin/x|true",
            "\${env:TOOL}|true",
            "\$\${env:TOOL}/x|false",
            "dart|false",
            "\${workspaceRoot}/x|false",
        ],
    )
    fun `env reference in argv0`(argv0: String, expected: Boolean) {
        assertEquals(expected, ExecutionPolicy.hasEnvReference(argv0), argv0)
    }

    private fun may(argv: List<String>, source: ArgvSource, trusted: Boolean) = ExecutionPolicy.mayRun(argv, source, trusted)

    @Test
    fun `untrusted refuses every config command, even a PATH program`() {
        assertFalse(may(listOf("dart", "run"), ArgvSource.CONFIG, trusted = false))
        assertFalse(may(listOf("./x"), ArgvSource.CONFIG, trusted = false))
    }

    @Test
    fun `trusted runs config commands`() {
        assertTrue(may(listOf("dart", "run"), ArgvSource.CONFIG, trusted = true))
        assertTrue(may(listOf("./x"), ArgvSource.CONFIG, trusted = true))
    }

    @Test
    fun `an untrusted bundled probe runs only for a program not supplied by the repo`() {
        assertTrue(may(listOf("dart", "--version"), ArgvSource.BUNDLED_PROBE, trusted = false))
        assertTrue(may(listOf("C:\\Program Files\\dart sdk\\dart.exe", "--version"), ArgvSource.BUNDLED_PROBE, trusted = false))
        assertFalse(may(listOf("\${workspaceRoot}/gradlew", "-v"), ArgvSource.BUNDLED_PROBE, trusted = false))
        assertFalse(may(listOf(".\\gradlew.bat", "-v"), ArgvSource.BUNDLED_PROBE, trusted = false))
        assertFalse(may(listOf("../x"), ArgvSource.BUNDLED_PROBE, trusted = false))
        assertTrue(may(listOf("\${workspaceRoot}/gradlew", "-v"), ArgvSource.BUNDLED_PROBE, trusted = true))
    }

    @Test
    fun `an env reference in argv0 never runs, trusted or not`() {
        for (source in ArgvSource.entries) for (trusted in listOf(true, false)) {
            assertFalse(may(listOf("\${env:TOOL}/x"), source, trusted), "$source trusted=$trusted")
        }
    }

    @Test
    fun `an empty argv never runs`() {
        assertFalse(may(emptyList(), ArgvSource.CONFIG, trusted = true))
    }

    @Test
    fun `a project launches adapter commands only when trusted and the config has no errors`() {
        assertNull(ExecutionPolicy.launchRefusal(trusted = true) { emptyList() })
        assertEquals(ExecutionPolicy.refusal(ExecutionPolicy.Reason.RUN), ExecutionPolicy.launchRefusal(trusted = false) { emptyList() })
        assertEquals(ExecutionPolicy.refusal(ExecutionPolicy.Reason.RUN), ExecutionPolicy.launchRefusal(trusted = false) { listOf("x") })
        assertEquals("The mutation config has errors: a; b", ExecutionPolicy.launchRefusal(trusted = true) { listOf("a", "b") })
    }

    @Test
    fun `config errors are not consulted while untrusted`() {
        var asked = 0
        ExecutionPolicy.launchRefusal(trusted = false) { asked++; emptyList() }
        assertEquals(0, asked)
    }

    @Test
    fun `one sentence per reason, each naming the trust step`() {
        val sentences = ExecutionPolicy.Reason.entries.map(ExecutionPolicy::refusal)
        assertEquals(4, sentences.toSet().size)
        sentences.forEach { assertTrue(it.endsWith("until you trust this project."), it) }
        assertEquals("Mutation runs start commands from the project's config, so they stay off until you trust this project.", ExecutionPolicy.refusal(ExecutionPolicy.Reason.RUN))
    }

    @Test
    fun `local layer forbids every command key and the executable and env of an OS override`() {
        assertEquals(listOf("prepare", "listTargets", "describe", "listImports", "run", "cleanup"), ExecutionPolicy.COMMAND_KEYS)
        assertEquals(ExecutionPolicy.COMMAND_KEYS + listOf("executable", "env"), ExecutionPolicy.LOCAL_OS_FORBIDDEN_KEYS)
    }

    @ParameterizedTest
    @ValueSource(strings = ["MUTATION_AUDIT", "mutation_audit", "Mutation_Audit"])
    fun `reserved env names match in any letter case`(name: String) {
        assertTrue(ExecutionPolicy.isReservedEnv(name, setOf("MUTATION_AUDIT")))
        assertFalse(ExecutionPolicy.isReservedEnv("OTHER", setOf("MUTATION_AUDIT")))
    }
}
