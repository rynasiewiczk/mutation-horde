package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import pl.rynasiewicz.mutationtesting.wizard.AdapterDescriptors
import pl.rynasiewicz.mutationtesting.wizard.Prerequisite

/** Rules that keep a checked-out repo from running commands the user never saw: the local layer and argv[0]. */
class TrustRulesTest {
    private fun errors(local: String) = ConfigLayers.layerErrors(LayerSource.LOCAL, ConfigJson.read(local.replace('\'', '"')))

    @ParameterizedTest
    @ValueSource(strings = ["prepare", "listTargets", "describe", "listImports", "run", "cleanup"])
    fun `the local file may not set a command array`(key: String) {
        val found = errors("{'workspaces': [{'name': 'a', 'adapter': {'$key': ['dart', 'run']}}]}")
        assertEquals(listOf("/workspaces/0/adapter/$key"), found.map { it.pointer })
        assertTrue(found.single().message.contains(ConfigFiles.LOCAL), found.single().message)
    }

    @ParameterizedTest
    @ValueSource(strings = ["windows", "unix"])
    fun `the local file may not set a command in an OS override either`(os: String) {
        val found = errors("{'workspaces': [{'name': 'a', 'adapter': {'$os': {'run': ['x']}}}]}")
        assertEquals(listOf("/workspaces/0/adapter/$os/run"), found.map { it.pointer })
    }

    @Test
    fun `the local file may not set adapter env`() {
        val found = errors("{'workspaces': [{'name': 'a', 'adapter': {'env': {'K': 'v'}}}]}")
        assertEquals(listOf("/workspaces/0/adapter/env"), found.map { it.pointer })
    }

    @Test
    fun `the local file may still set machine paths, timeout and sample`() {
        assertEquals(emptyList<String>(), errors("{'workspaces': [{'name': 'a', 'root': '/r', 'defaults': {'timeout': 5, 'sample': 3}}]}").map { it.pointer })
    }

    @Test
    fun `the committed file may set commands`() {
        val tree = ConfigJson.read("""{"workspaces": [{"name": "a", "adapter": {"run": ["dart"]}}]}""")
        assertFalse(ConfigLayers.layerErrors(LayerSource.COMMITTED, tree).any { it.message.contains(ConfigFiles.LOCAL) })
    }

    private fun adapter(run: List<String>) = Adapter(run = run)

    @Test
    fun `an env reference in argv0 is an error, in a later element it is fine`() {
        assertTrue(ArgvRules.problems(adapter(listOf("\${env:TOOL}/bin/x", "--a"))).single().contains("argv[0]"))
        assertEquals(emptyList<String>(), ArgvRules.problems(adapter(listOf("dart", "\${env:HOME}"))))
    }

    @Test
    fun `an env reference in argv0 of an OS override is an error too`() {
        val adapter = Adapter(run = listOf("dart"), windows = OsOverride(run = listOf("\${env:X}")))
        assertTrue(ArgvRules.problems(adapter).any { it.contains("argv[0]") })
    }

    @Test
    fun `no bundled probe has a repo-relative argv0`() {
        val repoRelative = Regex("""\$\{(workspaceRoot|adapterDir|projectRoot|configDir)}|^\.{1,2}[/\\]""")
        val offenders = AdapterDescriptors.bundled().flatMap { d ->
            d.prerequisites.filterIsInstance<Prerequisite.Tool>().flatMap { t ->
                listOfNotNull(t.command, t.windowsExecutable?.let { listOf(it) }).plus(t.fallbackCommands)
            }.filter { it.isNotEmpty() && repoRelative.containsMatchIn(it.first()) }.map { "${d.id}: $it" }
        }
        assertEquals(emptyList<String>(), offenders)
    }
}
