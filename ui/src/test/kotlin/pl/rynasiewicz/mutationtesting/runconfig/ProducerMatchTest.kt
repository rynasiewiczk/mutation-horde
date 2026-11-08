package pl.rynasiewicz.mutationtesting.runconfig

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.NamingEntry
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.DiscoveredTarget
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

class ProducerMatchTest {
    @TempDir
    lateinit var root: Path

    private fun write(vararg paths: String) = paths.forEach { rel ->
        root.resolve(rel).also { Files.createDirectories(it.parent); it.writeText(rel) }
    }

    private fun workspace(name: String = "app", wsRoot: String = ".", capabilities: List<Capability> = listOf(Capability.FILE_TARGET)) = Workspace(
        name = name,
        root = wsRoot,
        sources = SourceFiles(listOf("lib/**/*.dart"), listOf("lib/**/*.g.dart")),
        tests = TestFiles(listOf("test/**/*_test.dart"), null, listOf(NamingEntry(test = "{dir}/{name}_test.{ext}")), null),
        adapter = Adapter(run = listOf("adapter"), capabilities = capabilities),
    )

    private fun config(vararg workspaces: Workspace) = MutationConfig(configVersion = 1, protocolVersion = 1, workspaces = workspaces.toList())

    private val match = ProducerMatch { ws, wsRoot -> DefaultDiscovery.discover(ws, wsRoot) }

    private fun produce(
        rel: String,
        config: MutationConfig? = config(workspace()),
        directory: Boolean = Files.isDirectory(root.resolve(rel)),
        trusted: Boolean = true,
        generated: Boolean = false,
        producer: ProducerMatch = match,
    ) = producer.match(config, trusted, root, root.resolve(rel), directory, generated)

    @Test
    fun `a file under a nested root belongs to the deepest workspace whose sources match it`() {
        write("Clients/App/Helper.cs", "Clients/App/lib/a.dart", "Clients/App/test/a_test.dart")
        val cs = Workspace(
            name = "cs",
            root = ".",
            sources = SourceFiles(listOf("**/*.cs"), emptyList()),
            tests = TestFiles(listOf("**/*Tests.cs"), null, emptyList(), null),
            adapter = Adapter(run = listOf("adapter"), capabilities = listOf(Capability.FILE_TARGET)),
        )
        val dart = workspace(name = "dart", wsRoot = "Clients/App")
        val test = listOf(pl.rynasiewicz.mutationtesting.discovery.RelatedTest("Clients/App/HelperTests.cs", listOf("listTargets")))
        val producer = ProducerMatch { ws, wsRoot ->
            if (ws.name == "cs") Discovery(listOf(DiscoveredTarget("Clients/App/Helper.cs", test)), emptyList()) else DefaultDiscovery.discover(ws, wsRoot)
        }
        val config = config(cs, dart)

        assertEquals(RunSettings(workspace = "cs", target = "Clients/App/Helper.cs"), produce("Clients/App/Helper.cs", config, producer = producer))
        assertEquals(RunSettings(workspace = "dart", target = "lib/a.dart"), produce("Clients/App/lib/a.dart", config, producer = producer))
    }

    @Test
    fun `a source file is its own target with fileTarget`() {
        write("lib/a.dart", "test/a_test.dart")
        assertEquals(RunSettings(workspace = "app", target = "lib/a.dart"), produce("lib/a.dart"))
    }

    @Test
    fun `without fileTarget a source file gets its enclosing target`() {
        write("lib/pkg/a.dart")
        val test = listOf(pl.rynasiewicz.mutationtesting.discovery.RelatedTest("test/pkg_test.dart", listOf("listTargets")))
        val packages = ProducerMatch { _, _ -> Discovery(listOf(DiscoveredTarget("lib/pkg", test), DiscoveredTarget("lib", test)), emptyList()) }
        val config = config(workspace(capabilities = emptyList()))
        assertEquals(RunSettings(workspace = "app", target = "lib/pkg"), produce("lib/pkg/a.dart", config, producer = packages))
        val none = ProducerMatch { _, _ -> Discovery(listOf(DiscoveredTarget("other", emptyList())), emptyList()) }
        assertNull(produce("lib/pkg/a.dart", config, producer = none))
    }

    @Test
    fun `a test file targets its related sources, or nothing without one`() {
        write("lib/a.dart", "lib/b.dart", "test/a_test.dart", "test/orphan_test.dart")
        assertEquals(RunSettings(workspace = "app", target = "lib/a.dart"), produce("test/a_test.dart"))
        assertNull(produce("test/orphan_test.dart"))
    }

    @Test
    fun `a test related to several sources targets them all`() {
        write("lib/a.dart", "lib/b.dart", "test/all_test.dart")
        val both = ProducerMatch { _, _ ->
            val test = listOf(pl.rynasiewicz.mutationtesting.discovery.RelatedTest("test/all_test.dart", listOf("listTargets")))
            Discovery(listOf(DiscoveredTarget("lib/a.dart", test), DiscoveredTarget("lib/b.dart", test)), emptyList())
        }
        assertEquals("lib/a.dart,lib/b.dart", produce("test/all_test.dart", producer = both)!!.target)
    }

    @Test
    fun `a directory targets itself when targets lie under it, else nothing`() {
        write("lib/x/a.dart", "test/x/a_test.dart", "docs/readme.md")
        assertEquals(RunSettings(workspace = "app", target = "lib/x"), produce("lib/x"))
        assertNull(produce("docs"))
    }

    @Test
    fun `a source or directory without related tests produces nothing`() {
        write("lib/a.dart", "lib/y/b.dart", "test/a_test.dart")
        assertNull(produce("lib/y/b.dart"))
        assertNull(produce("lib/y"))
    }

    @Test
    fun `excluded, generated and out-of-workspace files produce nothing`() {
        write("lib/a.g.dart", "lib/a.dart", "tool/x.dart")
        assertNull(produce("lib/a.g.dart"))
        assertNull(produce("lib/a.dart", generated = true))
        assertNull(produce("tool/x.dart"))
        val elsewhere = config(workspace(wsRoot = "sub"))
        assertNull(produce("lib/a.dart", elsewhere))
    }

    @Test
    fun `an invalid config or an untrusted project produces nothing`() {
        write("lib/a.dart")
        assertNull(produce("lib/a.dart", config = null))
        assertNull(produce("lib/a.dart", trusted = false))
    }

    @Test
    fun `a file under two workspace roots goes to the deepest`() {
        write("pkg/lib/a.dart", "pkg/test/a_test.dart")
        val config = config(workspace("outer", "."), workspace("inner", "pkg"))
        val outerSources = workspace("outer", ".").copy(sources = SourceFiles(listOf("pkg/lib/**/*.dart"), null))
        assertEquals(RunSettings(workspace = "inner", target = "lib/a.dart"), produce("pkg/lib/a.dart", config(outerSources, workspace("inner", "pkg"))))
        assertEquals("inner", produce("pkg/lib/a.dart", config)!!.workspace)
    }

    @Test
    fun `globs match workspace-relative slash paths case-sensitively`() {
        write("Lib/A.dart")
        assertNull(produce("Lib/A.dart"))
    }

    @Test
    fun `the same workspace and target is recognised as the same configuration`() {
        val produced = RunSettings(workspace = "app", target = "lib/a.dart")
        assertTrue(ProducerMatch.sameAs(RunSettings(workspace = "app", target = "lib/a.dart", sample = 3), produced))
        assertTrue(!ProducerMatch.sameAs(RunSettings(workspace = "app", target = "lib/b.dart"), produced))
        assertTrue(!ProducerMatch.sameAs(RunSettings(workspace = "other", target = "lib/a.dart"), produced))
    }
}
