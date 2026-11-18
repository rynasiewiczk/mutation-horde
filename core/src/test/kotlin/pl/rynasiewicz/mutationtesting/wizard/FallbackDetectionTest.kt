package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Files
import java.nio.file.Path

class FallbackDetectionTest {
    @TempDir
    lateinit var project: Path

    private fun descriptor(id: String, markers: List<String>, fallback: List<String>, suppressedBy: List<String>): AdapterDescriptor {
        val tree = ConfigJson.read(
            """
            {
              "descriptorVersion": 1, "id": "$id", "displayName": "$id", "adapter": "${id.replace('-', '_')}",
              "markers": [${markers.joinToString { "\"$it\"" }}],
              "fallbackMarkers": [${fallback.joinToString { "\"$it\"" }}],
              "suppressedBy": [${suppressedBy.joinToString { "\"$it\"" }}],
              "rootStrategy": "commonAncestor",
              "extract": { "include": ["src/**"], "buildOutput": [] }, "prerequisites": [], "questions": [],
              "workspace": { "tests": { "preset": "dart" }, "adapter": { "run": ["x"], "mutatesInPlace": false, "capabilities": [] } }
            }
            """,
        ) as ObjectNode
        return (AdapterDescriptors.parse(tree) as DescriptorLoad.Ok).descriptor
    }

    private val dotnet = descriptor("dotnet", listOf("*.sln", "*.slnx"), listOf("*.csproj"), listOf("*.sln", "*.slnx"))
    private val node = descriptor("node", listOf("pnpm-workspace.yaml"), listOf("package.json"), listOf("pnpm-workspace.yaml"))

    private fun file(path: String) {
        val target = project.resolve(path)
        Files.createDirectories(target.parent)
        Files.writeString(target, "")
    }

    private fun roots(vararg descriptors: AdapterDescriptor) =
        WorkspaceDetection.detect(project, descriptors.toList(), null).proposals.map { it.descriptor.id to it.root }

    @Test
    fun `two project files with no solution form one workspace at their common ancestor`() {
        file("repo/src/Core/Core.csproj")
        file("repo/tests/Core.Tests/Core.Tests.csproj")
        assertEquals(listOf("dotnet" to "repo"), roots(dotnet))
    }

    @Test
    fun `a single project file with no solution is rooted at its own folder`() {
        file("lib/Lib.csproj")
        assertEquals(listOf("dotnet" to "lib"), roots(dotnet))
    }

    @Test
    fun `a solution above the projects suppresses the fallback and is proposed instead`() {
        file("App.sln")
        file("src/Core/Core.csproj")
        file("tests/Core.Tests/Core.Tests.csproj")
        assertEquals(listOf("dotnet" to "."), roots(dotnet))
    }

    @Test
    fun `a project file beside or under a solution is never proposed while a loose one is`() {
        file("sln/App.slnx")
        file("sln/App.csproj")
        file("sln/src/Core/Core.csproj")
        file("loose/Tool/Tool.csproj")
        assertEquals(listOf("dotnet" to "loose/Tool", "dotnet" to "sln"), roots(dotnet))
    }

    @Test
    fun `the same feature works for a non-dotnet descriptor`() {
        file("packages/a/package.json")
        file("packages/b/package.json")
        file("mono/pnpm-workspace.yaml")
        file("mono/apps/web/package.json")
        assertEquals(listOf("node" to "mono", "node" to "packages"), roots(node))
    }

    @Test
    fun `fallback roots of different descriptors are kept apart`() {
        file("x/A.csproj")
        file("y/package.json")
        assertEquals(setOf("dotnet" to "x", "node" to "y"), roots(dotnet, node).toSet())
    }

    @Test
    fun `only stryker-net among the bundled descriptors declares a fallback`() {
        assertEquals(listOf("stryker-net"), AdapterDescriptors.bundled().filter { it.fallbackMarkers.isNotEmpty() || it.suppressedBy.isNotEmpty() }.map { it.id })
    }

    @Test
    fun `fallbackMarkers without a rootStrategy is rejected`() {
        val tree = ConfigJson.read(
            """
            { "descriptorVersion": 1, "id": "d", "displayName": "d", "adapter": "d", "markers": ["*.sln"],
              "fallbackMarkers": ["*.csproj"],
              "extract": { "include": ["src/**"], "buildOutput": [] }, "prerequisites": [], "questions": [],
              "workspace": { "tests": { "preset": "dart" }, "adapter": { "run": ["x"], "mutatesInPlace": false, "capabilities": [] } } }
            """,
        ) as ObjectNode
        assertTrue(AdapterDescriptors.parse(tree) is DescriptorLoad.Invalid)
    }

    @Test
    fun `an unknown rootStrategy is rejected`() {
        val tree = ConfigJson.read(
            """
            { "descriptorVersion": 1, "id": "d", "displayName": "d", "adapter": "d", "markers": ["*.sln"],
              "fallbackMarkers": ["*.csproj"], "rootStrategy": "each",
              "extract": { "include": ["src/**"], "buildOutput": [] }, "prerequisites": [], "questions": [],
              "workspace": { "tests": { "preset": "dart" }, "adapter": { "run": ["x"], "mutatesInPlace": false, "capabilities": [] } } }
            """,
        ) as ObjectNode
        assertTrue(AdapterDescriptors.parse(tree) is DescriptorLoad.Invalid)
    }
}
