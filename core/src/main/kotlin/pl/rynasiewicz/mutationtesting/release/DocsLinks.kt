package pl.rynasiewicz.mutationtesting.release

import java.io.InputStream
import java.util.Properties

/**
 * The links from the IDE to this repository's docs, pinned to the release they ship in (release spec 20). Each is a
 * template holding [TAG]; the build writes the tag into the [RESOURCE] (`-PreleaseTag`, so a release links to
 * `blob/vX.Y.Z/...`), and a local build, which has no tag, links to `main`. Every template is checked offline
 * (DocsLinksTest): its format, the placeholder and that the file exists in the repository.
 */
object DocsLinks {
    const val TAG = "{tag}"
    const val REPOSITORY = "https://github.com/rynasiewiczk/mutation-horde"
    const val README = "$REPOSITORY/blob/$TAG/README.md"
    const val ADAPTER_AUTHORING = "$REPOSITORY/blob/$TAG/docs/adapter-authoring.md"
    val TEMPLATES = listOf(README, ADAPTER_AUTHORING)

    /** Written by the build (core/build.gradle.kts, `generateDocsTag`). */
    const val RESOURCE = "/pl/rynasiewicz/mutationtesting/release/docs-tag.properties"
    const val UNRELEASED = "main"

    /** The tag this build's links point at: the release tag, or `main` for a local build. */
    val tag: String by lazy { load(DocsLinks::class.java.getResourceAsStream(RESOURCE)) }

    fun resolve(template: String, tag: String = this.tag): String {
        require(TAG in template) { "not a docs link template: $template" }
        return template.replace(TAG, tag)
    }

    internal fun load(stream: InputStream?): String {
        val tag = stream?.use { Properties().apply { load(it) }.getProperty("tag") }?.trim()
        if (tag.isNullOrEmpty() || tag == UNRELEASED) return UNRELEASED
        ReleaseTag.parse(tag)
        return tag
    }
}
