package pl.rynasiewicz.mutationtesting.release

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/** Release spec 21: the Marketplace description in plugin.xml and the listing fields in docs/marketplace-listing.md. */
class ListingTest {
    private val repo = Path.of("..")
    private val pluginXml = Files.readString(Path.of("src/main/resources/META-INF/plugin.xml")).replace("\r\n", "\n")
    private val description = pluginXml.substringAfter("<description><![CDATA[").substringBefore("]]></description>")
    private val fields = Files.readString(repo.resolve("docs/marketplace-listing.md")).replace("\r\n", "\n")

    private fun text(html: String) = html.replace(Regex("<[^>]+>"), "").replace(Regex("\\s+"), " ").trim()

    private fun section(heading: String): String =
        description.substringAfter("<h3>$heading</h3>", "").substringBefore("<h3>")

    @Test
    fun `the description opens with the 46-character card summary`() {
        val first = text(description.substringAfter("<p>").substringBefore("</p>"))
        assertEquals(SUMMARY, first)
        assertEquals(46, first.length)
        assertTrue(description.trimStart().startsWith("<p>$SUMMARY</p>"), "the summary must come first")
    }

    @Test
    fun `the sections come in the spec's order`() {
        val headings = Regex("<h3>([^<]+)</h3>").findAll(description).map { it.groupValues[1] }.toList()
        assertEquals(listOf("Features", "Getting started", "Requirements", "Privacy"), headings)
        val pointer = section("Requirements").substringAfter("</ul>")
        assertTrue("adapter-authoring.md" in pointer, "a one-line adapter-protocol pointer follows Requirements")
    }

    @Test
    fun `features name what spec 21 lists`() {
        val features = text(section("Features"))
        listOf("wizard", "Run window", "live", "Stryker.NET", "Open Test", "editor", "Mutation Explorer", "previous run", "Stryker JSON", "Copy as Prompt")
            .forEach { assertTrue(it in features, "Features lacks $it: $features") }
    }

    @Test
    fun `getting started has three numbered steps`() {
        val steps = section("Getting started")
        assertTrue("<ol>" in steps)
        assertEquals(3, Regex("<li>").findAll(steps).count())
        assertTrue("Set Up Mutation Testing..." in steps && "Run 'Mutate" in steps, steps)
    }

    @Test
    fun `requirements name every tool version, IDE and OS`() {
        val requirements = text(section("Requirements"))
        listOf(
            "2025.3", "IntelliJ IDEA", "Android Studio", "WebStorm", "IntelliJ IDEA Ultimate", "Rider",
            "PIT 1.30.x", "Gradle", "Maven 3.9", "dart_mutant 0.5.1", "Flutter", "Stryker.NET 5.x", ".NET SDK 10",
            "StrykerJS 10.x", "Node 22", "vitest", "jest", "mocha", "Windows", "Linux", "macOS (Apple silicon)",
        ).forEach { assertTrue(it in requirements, "Requirements lacks $it: $requirements") }
    }

    @Test
    fun `privacy, and nothing the spec rules out`() {
        val privacy = text(section("Privacy"))
        assertTrue("No telemetry" in privacy && "network" in privacy && "download" in privacy, privacy)
        assertFalse("PhpStorm" in description, "PhpStorm stays compatible but is not named")
        assertFalse("bring your own" in description.lowercase())
    }

    @Test
    fun `every description link is tag-pinned to a file in the repository`() {
        val links = Regex("""href="([^"]+)"""").findAll(description).map { it.groupValues[1] }.toList()
        assertTrue(links.isNotEmpty())
        links.forEach { link ->
            val path = Regex("""^${Regex.escape(DocsLinks.REPOSITORY)}/blob/\{tag}/([^#]+)(#.*)?$""").matchEntire(link)?.groupValues?.get(1)
                ?: error("not a tag-pinned repository link: $link")
            assertTrue(repo.resolve(path).isRegularFile(), "$link: no $path")
        }
    }

    @Test
    fun `the Marketplace fields are listed with their tags and URLs`() {
        val tags = fields.substringAfter("## Tags").substringBefore("\n## ").lines().filter { it.startsWith("- ") }.map { it.removePrefix("- ").trim() }
        assertEquals(listOf("Testing", "Code Quality", "C#", "Maven", "Tools Integration", "Mobile", "JavaScript", "TypeScript"), tags)
        val repository = Regex.escape(DocsLinks.REPOSITORY)
        mapOf(
            "Source" to Regex("^$repository$"),
            "Issues" to Regex("^$repository/issues$"),
            "Documentation" to Regex("^$repository/blob/vX\\.Y\\.Z/README\\.md$"),
            "License" to Regex("^$repository/blob/vX\\.Y\\.Z/LICENSE$"),
            "Getting Started" to Regex("^$repository/blob/vX\\.Y\\.Z/README\\.md#getting-started$"),
        ).forEach { (field, format) ->
            val url = Regex("""(?m)^\| $field \| <?([^ >|]+)>? \|""").find(fields)?.groupValues?.get(1) ?: error("no $field row")
            assertTrue(format.matches(url), "$field: $url")
        }
        assertTrue(Files.readString(repo.resolve("README.md")).contains("\n## Getting started\n"), "README has no Getting started section")
    }

    private companion object {
        const val SUMMARY = "Mutation testing for Java, JS/TS, Dart and C#."
    }
}
