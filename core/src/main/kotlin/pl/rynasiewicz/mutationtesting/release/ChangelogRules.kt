package pl.rynasiewicz.mutationtesting.release

/**
 * The rules a release section of `CHANGELOG.md` keeps (release spec 18): an "Adapter contract" section of four lines,
 * each "no change" or the change plus its migration, and a non-empty "Known issues" section. Plain Kotlin: the build
 * (buildSrc) checks the section it renders into `<change-notes>`, and a unit test checks every released section.
 */
object ChangelogRules {
    const val ADAPTER_CONTRACT = "Adapter contract"
    const val KNOWN_ISSUES = "Known issues"
    val CONTRACT_LINES = listOf("Protocol", "Config", "Report schema", "Mutant ids")
    private const val NO_CHANGE = "no change"
    private const val MIGRATION = "Migration:"
    private const val VERSION_HEADING = "## ["
    private const val SUBSECTION_HEADING = "### "

    /** What [section], one version's Markdown body without its `## [x]` header, lacks; empty when it meets the rules. */
    fun problems(section: String): List<String> = buildList {
        val contract = subsection(section, ADAPTER_CONTRACT)
        if (contract == null) {
            add("no \"$SUBSECTION_HEADING$ADAPTER_CONTRACT\" section")
        } else {
            for (name in CONTRACT_LINES) {
                val value = bullet(contract, "- $name:")
                when {
                    value == null -> add("$ADAPTER_CONTRACT: no \"- $name:\" line")
                    !value.trimEnd('.').equals(NO_CHANGE, ignoreCase = true) && value.substringAfter(MIGRATION, "").isBlank() ->
                        add("$ADAPTER_CONTRACT: \"- $name:\" is neither \"$NO_CHANGE\" nor a change with \"$MIGRATION ...\"")
                }
            }
        }
        if (subsection(section, KNOWN_ISSUES).orEmpty().all { it.isBlank() }) {
            add("no \"$SUBSECTION_HEADING$KNOWN_ISSUES\" section, or it is empty")
        }
    }

    /** The `<change-notes>` header: the version, a beta marked as a pre-release (it renders `[Unreleased]`). */
    fun header(tag: ReleaseTag): String = if (tag.channel == null) tag.version.toString() else "${tag.version} (pre-release)"

    /** The body of each `## [<version>]` section of a Keep a Changelog file, by version, link definitions left out. */
    fun sections(changelog: String): Map<String, String> {
        val result = linkedMapOf<String, MutableList<String>>()
        var current: MutableList<String>? = null
        for (line in lines(changelog)) {
            when {
                line.startsWith(VERSION_HEADING) -> current = mutableListOf<String>().also { result[line.removePrefix(VERSION_HEADING).substringBefore(']')] = it }
                line.startsWith("[") && "]: " in line -> Unit
                else -> current?.add(line)
            }
        }
        return result.mapValues { (_, body) -> body.joinToString("\n").trim() }
    }

    /** The lines under `### <name>` up to the next `##` or `###` heading, or null without that heading. */
    private fun subsection(section: String, name: String): List<String>? {
        val all = lines(section)
        val start = all.indexOfFirst { it.trim() == "$SUBSECTION_HEADING$name" }
        if (start < 0) return null
        val rest = all.drop(start + 1)
        return rest.takeWhile { !it.startsWith("## ") && !it.startsWith(SUBSECTION_HEADING) }
    }

    /** The text of the bullet starting with [prefix], its indented continuation lines joined, or null without one. */
    private fun bullet(lines: List<String>, prefix: String): String? {
        val start = lines.indexOfFirst { it.startsWith(prefix) }
        if (start < 0) return null
        val continuation = lines.drop(start + 1).takeWhile { it.isNotBlank() && it.first().isWhitespace() }
        return (listOf(lines[start].removePrefix(prefix)) + continuation).joinToString(" ") { it.trim() }.trim()
    }

    private fun lines(text: String): List<String> = text.replace("\r\n", "\n").split('\n')
}
