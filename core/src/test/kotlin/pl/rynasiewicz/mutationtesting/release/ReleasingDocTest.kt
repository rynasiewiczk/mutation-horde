package pl.rynasiewicz.mutationtesting.release

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists

/**
 * RELEASING.md (release spec § Release process): the five steps, each checklist item, and every workflow, script or
 * repository file it names exists.
 */
class ReleasingDocTest {
    private val repo = Path.of("..")
    private val text by lazy { Files.readString(repo.resolve("RELEASING.md")).replace("\r\n", "\n") }

    @Test
    fun `it has the five release steps in order`() {
        val steps = Regex("""(?m)^### (\d)\. (.+)$""").findAll(text).map { it.groupValues[1].toInt() to it.groupValues[2] }.toList()
        assertEquals((1..5).toList(), steps.map { it.first }, steps.toString())
        listOf("Release PR", "Candidate", "Tag", "Checklist", "held update").zip(steps.map { it.second }).forEach { (word, title) ->
            assertTrue(word.lowercase() in title.lowercase(), "step \"$title\" should be about $word")
        }
    }

    @Test
    fun `it has every checklist item`() {
        val checklist = text.substringAfter("## Checklist").substringBefore("\n## ")
        listOf(
            "ide.plugins.snapshot.on.unload.fail=true",
            "smRunner",
            "PhpStorm",
            "token",
            "marketplace@jetbrains.com",
        ).forEach { assertTrue(it in checklist, "the checklist does not mention $it") }
    }

    @Test
    fun `every referenced workflow, script and repository file exists`() {
        val paths = (
            Regex("""`(\.github/[A-Za-z0-9_./-]+|[A-Za-z0-9_-]+(?:/[A-Za-z0-9_.-]+)+\.(?:md|ya?ml|py|sh|json|kts?|txt|properties)|[A-Z]+\.md)`""").findAll(text).map { it.groupValues[1] } +
                Regex("""]\((?!https?:|#)([^)#]+)""").findAll(text).map { it.groupValues[1] }
            ).toSet()
        assertTrue(paths.any { it.startsWith(".github/workflows/") }, "no workflow referenced: $paths")
        assertTrue(paths.any { it.startsWith(".github/scripts/") }, "no script referenced: $paths")
        assertEquals(emptyList<String>(), paths.filterNot { repo.resolve(it).exists() }, "RELEASING.md names files that do not exist")
    }

    @Test
    fun `it records the recovery of a publish whose GitHub release failed`() {
        assertTrue("plugin-zip-signed" in text && "gh release create" in text)
        assertTrue("plugin-zip-signed" in Files.readString(repo.resolve(".github/workflows/release.yml")), "release.yml does not keep the signed zip")
    }
}
