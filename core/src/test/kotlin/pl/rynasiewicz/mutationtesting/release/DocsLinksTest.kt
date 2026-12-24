package pl.rynasiewicz.mutationtesting.release

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunView
import pl.rynasiewicz.mutationtesting.wizard.CustomAdapterSkeleton
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile

/** Release spec 20, offline: every in-IDE docs link is a well-formed, tag-pinned link to a file that exists. */
class DocsLinksTest {
    private val repo = Path.of("..")
    private val format = Regex("""^https://github\.com/rynasiewiczk/mutation-horde/blob/\{tag}/([A-Za-z0-9._/-]+)$""")

    @Test
    fun `every template has the format, one tag placeholder and a target file that exists`() {
        assertTrue(DocsLinks.TEMPLATES.isNotEmpty())
        for (template in DocsLinks.TEMPLATES) {
            val path = format.matchEntire(template)?.groupValues?.get(1) ?: error("not a tag-pinned blob link: $template")
            assertEquals(1, template.windowed(DocsLinks.TAG.length).count { it == DocsLinks.TAG }, template)
            assertTrue(repo.resolve(path).isRegularFile(), "$template: no file $path in the repository")
        }
    }

    @Test
    fun `a template resolves to the tag and nothing is left of the placeholder`() {
        assertEquals("https://github.com/rynasiewiczk/mutation-horde/blob/v1.2.3/README.md", DocsLinks.resolve(DocsLinks.README, "v1.2.3"))
        assertThrows<IllegalArgumentException> { DocsLinks.resolve("https://example.invalid/") }
    }

    @Test
    fun `the build writes a tag or main, and a local build links to main`() {
        val bundled = javaClass.getResourceAsStream(DocsLinks.RESOURCE)
        assertTrue(bundled != null, "the build did not write ${DocsLinks.RESOURCE}")
        val tag = DocsLinks.load(bundled)
        assertTrue(tag == DocsLinks.UNRELEASED || ReleaseTag.parse(tag).version.toString() == tag.removePrefix("v"), tag)
        assertEquals("main", DocsLinks.load(null))
        assertEquals("main", DocsLinks.load("tag=\n".byteInputStream()))
        assertEquals("v1.0.0-beta.2", DocsLinks.load("tag=v1.0.0-beta.2\n".byteInputStream()))
        assertThrows<IllegalArgumentException> { DocsLinks.load("tag=1.0.0\n".byteInputStream()) }
    }

    @Test
    fun `the IDE's docs links are the templates resolved with this build's tag`() {
        assertEquals(DocsLinks.resolve(DocsLinks.README), FirstRunView.LEARN_MORE_URL)
        assertEquals(DocsLinks.resolve(DocsLinks.ADAPTER_AUTHORING), CustomAdapterSkeleton.AUTHORING_GUIDE)
    }

    @Test
    fun `no other plugin source links to this repository's files`() {
        val sources = listOf(repo.resolve("core/src/main/kotlin"), repo.resolve("ui/src/main/kotlin"))
        val offenders = sources.flatMap { root ->
            Files.walk(root).use { s -> s.filter { it.extension == "kt" && it.fileName.toString() != "DocsLinks.kt" }.toList() }
        }.filter { "github.com/rynasiewiczk/mutation-horde" in Files.readString(it) }
        assertEquals(emptyList<Path>(), offenders)
    }
}
