package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.DiscoveredTarget
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest

class RelatedSourcesTest {
    private fun workspace(listTargets: Boolean = true, testGlob: String = "test/**/*_test.dart") = Workspace(
        name = "app",
        sources = SourceFiles(include = listOf("lib/**/*.dart")),
        tests = TestFiles(include = listOf(testGlob)),
        adapter = Adapter(run = listOf("run"), listTargets = if (listTargets) listOf("lt") else null),
    )

    private fun discovery(vararg targets: DiscoveredTarget, problems: List<String> = emptyList()) = Discovery(targets.toList(), emptyList(), problems = problems)

    private fun target(path: String, vararg tests: RelatedTest) = DiscoveredTarget(path, tests.toList())

    private fun test(path: String, vararg provenance: String) = RelatedTest(path, provenance.toList())

    @Test
    fun `a source maps when a changed test is related to it by listTargets or by naming`() {
        val found = discovery(
            target("lib/a.dart", test("test/a_test.dart", Discovery.LIST_TARGETS)),
            target("lib/b.dart", test("test/a_test.dart", "naming:{name}_test")),
            target("lib/c.dart", test("test/c_test.dart", Discovery.LIST_TARGETS)),
        )
        assertEquals(listOf("lib/a.dart", "lib/b.dart"), RelatedSources.fromDiscovery(workspace()) { found }.of(listOf("test/a_test.dart")))
    }

    @Test
    fun `a test related only through always maps to nothing`() {
        val found = discovery(target("lib/a.dart", test("test/a_test.dart", Discovery.ALWAYS)))
        assertEquals(emptyList<String>(), RelatedSources.fromDiscovery(workspace()) { found }.of(listOf("test/a_test.dart")))
    }

    @Test
    fun `an adapter without listTargets maps by naming and learned links and says so`() {
        val found = discovery(
            target("lib/a.dart", test("test/a_test.dart", "naming:x")),
            target("lib/b.dart", test("test/a_test.dart", "learned:killed")),
            target("lib/c.dart", test("test/a_test.dart", Discovery.ALWAYS)),
        )
        val sources = RelatedSources.fromDiscovery(workspace(listTargets = false)) { found }
        assertEquals(listOf("lib/a.dart", "lib/b.dart"), sources.of(listOf("test/a_test.dart")))
        assertTrue(sources.fromHistory)
    }

    @Test
    fun `a stale learned link alone is no evidence, a stale one beside naming is`() {
        val found = discovery(
            target("lib/a.dart", RelatedTest("test/a_test.dart", listOf("learned:killed"), stale = true)),
            target("lib/b.dart", RelatedTest("test/a_test.dart", listOf("learned:killed", "naming:x"), stale = true)),
        )
        assertEquals(listOf("lib/b.dart"), RelatedSources.fromDiscovery(workspace(listTargets = false)) { found }.of(listOf("test/a_test.dart")))
    }

    @Test
    fun `an adapter with listTargets is not a history mapping`() {
        assertFalse(RelatedSources.fromDiscovery(workspace()) { null }.fromHistory)
    }

    @Test
    fun `without listTargets nothing maps when discovery is missing or rejected`() {
        assertNull(RelatedSources.fromDiscovery(workspace(listTargets = false)) { null }.of(listOf("test/a_test.dart")))
    }

    @Test
    fun `no discovery, a rejected one and an empty one all cannot map`() {
        val tests = listOf("test/a_test.dart")
        assertNull(RelatedSources.fromDiscovery(workspace()) { null }.of(tests))
        assertNull(RelatedSources.fromDiscovery(workspace()) { discovery(problems = listOf("rejected")) }.of(tests))
        assertNull(RelatedSources.fromDiscovery(workspace()) { discovery() }.of(tests))
    }

    @Test
    fun `a shared helper below a tests directory is on the test side, a source and a stray file are not`() {
        val ws = workspace()
        assertTrue(DefaultDiscovery.isTestSide(ws, "test/a_test.dart"))
        assertTrue(DefaultDiscovery.isTestSide(ws, "test/helpers/fake_backend.dart"))
        assertFalse(DefaultDiscovery.isTestSide(ws, "lib/a.dart"))
        assertFalse(DefaultDiscovery.isTestSide(ws, "README.md"))
    }

    @Test
    fun `a tests glob with no literal directory claims only the files it matches`() {
        val ws = workspace(testGlob = "**/*_test.dart")
        assertTrue(DefaultDiscovery.isTestSide(ws, "pkg/a_test.dart"))
        assertFalse(DefaultDiscovery.isTestSide(ws, "pkg/helper.dart"))
    }

    @Test
    fun `a workspace that declares no tests has no test side`() {
        assertFalse(DefaultDiscovery.isTestSide(workspace().copy(tests = null), "test/a_test.dart"))
    }
}
