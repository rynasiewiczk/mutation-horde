package pl.rynasiewicz.mutationtesting.discovery

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigSchema
import pl.rynasiewicz.mutationtesting.config.NamingEntry
import pl.rynasiewicz.mutationtesting.config.NamingException
import pl.rynasiewicz.mutationtesting.config.NamingPresets
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Workspace
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

class DiscoveryTest {
    @TempDir
    lateinit var dir: Path

    private val root get() = dir.resolve("ws").also(Files::createDirectories)

    private fun write(vararg paths: String) = paths.forEach { rel ->
        root.resolve(rel).also { Files.createDirectories(it.parent); it.writeText(rel) }
    }

    private val mirrored = "{dir}/{name}_test.{ext}"

    private fun workspace(
        naming: List<NamingEntry>? = listOf(NamingEntry(test = mirrored)),
        preset: String? = null,
        sources: List<String> = listOf("lib/**/*.dart"),
        sourceExcludes: List<String>? = null,
        tests: List<String> = listOf("test/**/*_test.dart"),
        testExcludes: List<String>? = null,
        listTargets: List<String>? = null,
    ) = Workspace(
        name = "app",
        root = ".",
        sources = SourceFiles(sources, sourceExcludes),
        tests = TestFiles(tests, testExcludes, naming, preset),
        adapter = Adapter(run = listOf("adapter"), listTargets = listTargets),
    )

    private fun discover(workspace: Workspace = workspace()) = DefaultDiscovery.discover(workspace, root)

    private fun pairs(discovery: Discovery) = discovery.targets.associate { t -> t.path to t.tests.map { it.path } }

    @Test
    fun `targets are sources include minus exclude, and a file in both is excluded`() {
        write("lib/a.dart", "lib/b.dart")
        val discovery = discover(workspace(sourceExcludes = listOf("lib/b.dart")))
        assertEquals(listOf("lib/a.dart"), discovery.targets.map { it.path })
    }

    @Test
    fun `candidate tests are tests include minus exclude`() {
        write("lib/a.dart", "test/a_test.dart", "test/fixtures/a_test.dart")
        val discovery = discover(workspace(naming = listOf(NamingEntry(test = "{name}_test.{ext}")), testExcludes = listOf("test/fixtures/**")))
        assertEquals(mapOf("lib/a.dart" to listOf("test/a_test.dart")), pairs(discovery))
    }

    @Test
    fun `the spec example's generated-file excludes drop generated sources`() {
        write("lib/a.dart", "lib/a.g.dart", "lib/a.freezed.dart", "lib/generated/l10n.dart")
        val excludes = listOf("**/*.g.dart", "**/*.freezed.dart", "**/generated/**")
        assertEquals(listOf("lib/a.dart"), discover(workspace(sourceExcludes = excludes)).targets.map { it.path })
    }

    @Test
    fun `paths are workspace-relative with forward slashes on every OS`() {
        write("lib/a/b/c.dart")
        assertEquals(listOf("lib/a/b/c.dart"), discover().targets.map { it.path })
    }

    @Test
    fun `globs are case-sensitive`() {
        write("lib/Foo.dart")
        assertEquals(emptyList<String>(), discover(workspace(sources = listOf("lib/foo.dart"))).targets.map { it.path })
    }

    @Test
    fun `a symlinked directory pointing back into the workspace is walked once`() {
        write("lib/a.dart")
        val linked = try {
            Files.createSymbolicLink(root.resolve("lib/loop"), root.resolve("lib"))
            true
        } catch (e: Exception) {
            false
        }
        assumeTrue(linked, "symbolic links need extra privileges here")
        assertEquals(listOf("lib/a.dart"), discover().targets.map { it.path })
    }

    @Test
    fun `files outside the workspace root are never targets`() {
        write("lib/a.dart")
        dir.resolve("outside/b.dart").also { Files.createDirectories(it.parent); it.writeText("b") }
        assertEquals(listOf("lib/a.dart"), discover(workspace(sources = listOf("lib/**/*.dart", "../outside/*.dart"))).targets.map { it.path })
    }

    @Test
    fun `globs alone pair nothing`() {
        write("lib/a.dart", "test/a_test.dart")
        val discovery = discover(workspace(naming = null))
        assertEquals(mapOf("lib/a.dart" to emptyList<String>()), pairs(discovery))
        assertEquals(listOf("test/a_test.dart"), discovery.unmatchedTests)
    }

    @Test
    fun `a mirrored pattern pairs by dir, name and ext`() {
        write("lib/a/foo.dart", "test/a/foo_test.dart", "test/b/foo_test.dart")
        assertEquals(mapOf("lib/a/foo.dart" to listOf("test/a/foo_test.dart")), pairs(discover()))
    }

    @Test
    fun `an object entry pairs its source side with its test side`() {
        write("lib/a/foo.dart", "test/a/foo_widget_test.dart")
        val entry = NamingEntry(source = "{dir}/{name}.{ext}", test = "{dir}/{name}_widget_test.{ext}")
        assertEquals(mapOf("lib/a/foo.dart" to listOf("test/a/foo_widget_test.dart")), pairs(discover(workspace(naming = listOf(entry)))))
    }

    @Test
    fun `one source pairs with several tests and one test with several sources`() {
        write("lib/a/foo.dart", "lib/b/foo.dart", "test/foo_test.dart", "test/x/foo_test.dart")
        val discovery = discover(workspace(naming = listOf(NamingEntry(test = "{name}_test.{ext}"))))
        val both = listOf("test/foo_test.dart", "test/x/foo_test.dart")
        assertEquals(mapOf("lib/a/foo.dart" to both, "lib/b/foo.dart" to both), pairs(discovery))
    }

    @Test
    fun `an unpaired source is listed with zero tests and an unpaired test is reported`() {
        write("lib/a.dart", "lib/b.dart", "test/a_test.dart", "test/z_test.dart")
        val discovery = discover()
        assertEquals(mapOf("lib/a.dart" to listOf("test/a_test.dart"), "lib/b.dart" to emptyList()), pairs(discovery))
        assertEquals(listOf("lib/b.dart"), discovery.unmatchedTargets)
        assertEquals(listOf("test/z_test.dart"), discovery.unmatchedTests)
    }

    @Test
    fun `a file matching a naming pattern but not tests include is not related`() {
        write("lib/a.dart", "integration/a_test.dart")
        assertEquals(mapOf("lib/a.dart" to emptyList<String>()), pairs(discover(workspace(naming = listOf(NamingEntry(test = "{name}_test.{ext}"))))))
    }

    @Test
    fun `an unknown placeholder is an error naming it`() {
        write("lib/a.dart")
        val error = assertThrows<NamingException> { discover(workspace(naming = listOf(NamingEntry(test = "{stem}_test.{ext}")))) }
        assertTrue(error.message!!.contains("{stem}"), error.message)
    }

    @Test
    fun `every preset is a data file valid as a tests fragment`() {
        for (name in NamingPresets.NAMES) {
            val text = javaClass.getResource("/presets/naming/$name.json")!!.readText()
            val layer = ConfigJson.read("""{"workspaces": [{"name": "p", "tests": $text}]}""")
            assertEquals(emptyList<Any>(), ConfigSchema.validateLayer(layer), name)
            assertTrue(NamingPresets.load(name)!!.naming!!.isNotEmpty(), name)
        }
    }

    private fun csharp() = workspace(naming = null, preset = "csharp", sources = listOf("src/**/*.cs"), tests = listOf("tests/**/*.cs"))

    @Test
    fun `the csharp preset pairs Tests and Test suffixes in any directory`() {
        write("src/Core/Calc/Foo.cs", "tests/Core.Tests/FooTests.cs", "tests/Other/Deep/FooTest.cs")
        assertEquals(
            listOf("tests/Core.Tests/FooTests.cs", "tests/Other/Deep/FooTest.cs"),
            pairs(discover(csharp()))["src/Core/Calc/Foo.cs"],
        )
    }

    @Test
    fun `the csharp preset does not pair other suffixes`() {
        write("src/Core/Foo.cs", "tests/Core.Tests/FooShould.cs")
        val discovery = discover(csharp())
        assertEquals(emptyList<String>(), pairs(discovery)["src/Core/Foo.cs"])
        assertEquals(listOf("tests/Core.Tests/FooShould.cs"), discovery.unmatchedTests)
    }

    @Test
    fun `the csharp preset relates one test to same-named sources in different projects`() {
        write("src/A/Parser.cs", "src/B/Parser.cs", "tests/A.Tests/ParserTests.cs")
        val pairs = pairs(discover(csharp()))
        assertEquals(listOf("tests/A.Tests/ParserTests.cs"), pairs["src/A/Parser.cs"])
        assertEquals(listOf("tests/A.Tests/ParserTests.cs"), pairs["src/B/Parser.cs"])
    }

    @Test
    fun `tests preset selects a preset's patterns`() {
        write("lib/a/foo.dart", "test/a/foo_test.dart")
        assertEquals(mapOf("lib/a/foo.dart" to listOf("test/a/foo_test.dart")), pairs(discover(workspace(naming = null, preset = "dart"))))
    }

    @Test
    fun `an unknown preset is an error naming it`() {
        val error = assertThrows<NamingException> { discover(workspace(naming = null, preset = "cobol")) }
        assertTrue(error.message!!.contains("cobol"), error.message)
    }

    @Test
    fun `an explicit naming replaces the preset's patterns whole`() {
        write("lib/a/foo.dart", "test/a/foo_test.dart", "test/a/foo_spec.dart")
        val workspace = workspace(naming = listOf(NamingEntry(test = "{dir}/{name}_spec.{ext}")), preset = "dart", tests = listOf("test/**/*.dart"))
        assertEquals(mapOf("lib/a/foo.dart" to listOf("test/a/foo_spec.dart")), pairs(discover(workspace)))
    }

    @Test
    fun `each related test carries its naming provenance, and tests for a target lists each test once`() {
        write("lib/a/foo.dart", "test/a/foo_test.dart")
        val loose = "{name}_test.{ext}"
        val discovery = discover(workspace(naming = listOf(NamingEntry(test = mirrored), NamingEntry(test = loose))))
        val related = discovery.targets.single().tests.single()
        assertEquals(listOf("naming:$mirrored", "naming:$loose").sorted(), related.provenance)
        assertTrue(related.label.contains("naming:$mirrored"), related.label)
        assertEquals(listOf("test/a/foo_test.dart"), discovery.testsFor("lib/a/foo.dart"))
        assertEquals(listOf("test/a/foo_test.dart"), discovery.testsFor("lib"))
    }

    @Test
    fun `discovery output is sorted, so two discoveries over the same tree are equal`() {
        write("lib/z.dart", "lib/a.dart", "lib/m/b.dart", "test/z_test.dart", "test/a_test.dart")
        val first = discover(workspace(naming = listOf(NamingEntry(test = "{name}_test.{ext}"))))
        assertEquals(first.targets.map { it.path }.sorted(), first.targets.map { it.path })
        assertEquals(first, discover(workspace(naming = listOf(NamingEntry(test = "{name}_test.{ext}")))))
    }

    @Test
    fun `default discovery runs only when the adapter has no listTargets`() {
        var calls = 0
        val counting = TargetDiscovery { _, _ -> calls++; Discovery(emptyList(), emptyList()) }
        val listed = Discovery(listOf(DiscoveredTarget("lib/a.dart", emptyList())), emptyList())
        val related = RelatedTests(counting) { listed }
        assertEquals(listed, related.of(workspace(listTargets = listOf("list")), root))
        assertEquals(0, calls)
        related.of(workspace(), root)
        assertEquals(1, calls)
    }

    @Test
    fun `listTargets output reads into a discovery with its provenance`() {
        val discovery = Discovery.fromListTargets("""[{"target": "lib/b.dart", "tests": ["test/b_test.dart"]}, {"target": "lib/a.dart", "tests": []}]""")
        assertEquals(listOf("lib/a.dart", "lib/b.dart"), discovery.targets.map { it.path })
        assertEquals(listOf(Discovery.LIST_TARGETS), discovery.targets[1].tests.single().provenance)
    }

    @Test
    fun `listTargets output that fails the protocol schema is rejected, never read as targets`() {
        listOf(
            """{"path": "lib", "tests": {"nested": ["test/a_test.dart"]}}""",
            "not json",
            """[{"tests": ["test/a_test.dart"]}]""",
        ).forEach { json -> assertThrows<TargetsRejected>(json) { Discovery.fromListTargets(json) } }
    }

    @Test
    fun `a rejected listTargets falls back to the built-in rules and says why`() {
        write("lib/a.dart", "test/a_test.dart")
        val rejected = RelatedTests(DefaultDiscovery) { Discovery.fromListTargets("""{"path": "lib"}""") }
            .of(workspace(listTargets = listOf("list"), naming = listOf(NamingEntry(test = "{name}_test.{ext}"))), root)
        assertEquals(listOf("test/a_test.dart"), rejected.testsFor("lib/a.dart"))
        assertTrue(rejected.problems.single().startsWith("listTargets output was rejected"), rejected.problems.toString())
    }

    @Test
    fun `valid listTargets output has no problems`() {
        val listed = RelatedTests(DefaultDiscovery) { Discovery.fromListTargets("""[{"target": "lib/a.dart", "tests": []}]""") }.of(workspace(listTargets = listOf("list")), root)
        assertEquals(emptyList<String>(), listed.problems)
        assertEquals(listOf("lib/a.dart"), listed.targets.map { it.path })
    }

    @Test
    fun `directories no include can reach are not walked`() {
        write("lib/a.dart", "test/a_test.dart", "build/lib/b.dart", ".dart_tool/x/c.dart")
        assertEquals(listOf("lib/a.dart", "test/a_test.dart"), DefaultDiscovery.workspaceFiles(root, listOf("lib/**/*.dart", "test/**/*_test.dart")))
    }
}
