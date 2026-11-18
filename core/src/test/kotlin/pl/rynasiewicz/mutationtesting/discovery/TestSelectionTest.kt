package pl.rynasiewicz.mutationtesting.discovery

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.NamingEntry
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Workspace
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

class TestSelectionTest {
    @TempDir
    lateinit var root: Path

    private fun write(vararg paths: String) = paths.forEach { rel ->
        root.resolve(rel).also { Files.createDirectories(it.parent); it.writeText(rel) }
    }

    private fun workspace(always: List<String>? = listOf("test/architecture_test.dart"), listTargets: Boolean = false) = Workspace(
        name = "app",
        root = ".",
        sources = SourceFiles(listOf("lib/**/*.dart")),
        tests = TestFiles(
            listOf("test/**/*_test.dart"),
            exclude = listOf("test/skip/**"),
            naming = listOf(NamingEntry(test = "{dir}/{name}_test.{ext}")),
            always = always,
        ),
        adapter = Adapter(run = listOf("adapter"), listTargets = if (listTargets) listOf("list") else null),
    )

    private fun related(workspace: Workspace, links: List<LearnedLink> = emptyList(), listed: Discovery? = null) =
        RelatedTests(DefaultDiscovery, { _, _ -> links }) { listed!! }.of(workspace, root)

    @Test
    fun `every target gains the tests always matches with provenance always`() {
        write("lib/a.dart", "lib/b.dart", "test/a_test.dart", "test/architecture_test.dart")
        val discovery = related(workspace())
        for (target in discovery.targets) {
            assertEquals(listOf(Discovery.ALWAYS), target.tests.first { it.path == "test/architecture_test.dart" }.provenance)
        }
    }

    @Test
    fun `tests always minus tests exclude`() {
        write("lib/a.dart", "test/a_test.dart", "test/skip/x_test.dart")
        val discovery = related(workspace(always = listOf("test/**/x_test.dart")))
        assertFalse(discovery.targets.single().tests.any { it.path == "test/skip/x_test.dart" })
    }

    @Test
    fun `tests always merge into listTargets output too`() {
        write("lib/a.dart", "test/architecture_test.dart")
        val listed = Discovery.fromListTargets("""[{"target": "lib/a.dart", "tests": ["test/a_test.dart"]}]""")
        val tests = related(workspace(listTargets = true), listed = listed).targets.single().tests
        assertEquals(listOf("test/a_test.dart", "test/architecture_test.dart"), tests.map { it.path })
    }

    @Test
    fun `a target with related tests runs them restricted`() {
        write("lib/a.dart", "test/a_test.dart", "test/z_test.dart", "test/architecture_test.dart")
        val selection = related(workspace()).select("lib/a.dart")
        assertEquals(listOf("test/a_test.dart", "test/architecture_test.dart"), selection.tests)
        assertTrue(selection.restricted)
        assertEquals(selection.tests.toSet(), selection.provenance.keys)
        assertEquals(listOf(Discovery.ALWAYS), selection.provenance["test/architecture_test.dart"])
    }

    @Test
    fun `a target with no related tests selects none, never the full test set`() {
        write("lib/a.dart", "lib/lonely.dart", "test/a_test.dart", "test/architecture_test.dart", "test/skip/x_test.dart")
        assertEquals(emptyList<String>(), related(workspace()).select("lib/lonely.dart").tests)
    }

    @Test
    fun `the workspace root selects the tests of every target`() {
        write("lib/a.dart", "lib/lonely.dart", "test/a_test.dart", "test/architecture_test.dart")
        assertEquals(listOf("test/a_test.dart", "test/architecture_test.dart"), related(workspace()).select("").tests)
    }

    @Test
    fun `a target whose only links are stale selects none, a stale link beside a fresh one still adds its test`() {
        write("lib/a.dart", "lib/b.dart", "test/a_test.dart", "test/other_test.dart", "test/architecture_test.dart")
        val links = listOf(
            LearnedLink("lib/b.dart", "test/other_test.dart", LinkKind.COVERED, stale = true),
            LearnedLink("lib/a.dart", "test/other_test.dart", LinkKind.COVERED, stale = true),
        )
        val discovery = related(workspace(), links)
        assertEquals(emptyList<String>(), discovery.select("lib/b.dart").tests)
        val a = discovery.select("lib/a.dart")
        assertTrue(a.restricted)
        assertEquals(listOf("test/a_test.dart", "test/architecture_test.dart", "test/other_test.dart"), a.tests)
    }

    @Test
    fun `a folder target selects the tests of every target under it`() {
        write("lib/a/x.dart", "test/a/x_test.dart", "test/architecture_test.dart")
        val selection = related(workspace()).select("lib/a")
        assertEquals(listOf("test/a/x_test.dart", "test/architecture_test.dart"), selection.tests)
        assertTrue(selection.restricted)
    }
}
