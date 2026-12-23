package pl.rynasiewicz.mutationtesting.release

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** Release Phase 6: what the README must tell a first-time user (spec 4, 21). */
class ReadmeTest {
    private val readme = Files.readString(Path.of("../README.md")).replace("\r\n", "\n")

    private fun section(heading: String): String {
        assertTrue("\n## $heading\n" in readme, "README has no \"## $heading\" section")
        return readme.substringAfter("\n## $heading\n").substringBefore("\n## ")
    }

    @Test
    fun `requirements name every tool version`() {
        val requirements = section("Requirements")
        listOf("2025.3", "PIT 1.30.x", "Maven >= 3.9", "dart_mutant 0.5.1", "Stryker.NET 5.x", ".NET SDK 10", "StrykerJS 10.x", "installed in the project", "Node >= 22", "vitest", "jest", "mocha")
            .forEach { assertTrue(it in requirements, "Requirements lacks $it") }
    }

    @Test
    fun `privacy and the way back from the beta channel`() {
        assertTrue("no telemetry" in section("Privacy"))
        val beta = section("Beta channel")
        assertTrue("Stable" in beta && "remove that repository" in beta, beta)
        assertTrue("https://plugins.jetbrains.com/plugins/beta/<plugin id>" in beta || Regex("""https://plugins\.jetbrains\.com/plugins/beta/\d+""").containsMatchIn(beta), "the beta repository is scoped to this plugin")
        assertTrue("/plugins/beta/list" !in beta, "the channel-wide list offers every plugin's betas")
    }

    @Test
    fun `the configuration reference is linked`() {
        assertTrue("(docs/config-reference.md)" in readme)
    }
}
