package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.discovery.Glob

/**
 * Keeps the machine-specific local config file, and the temp files [WizardFlow.atomicWrite] leaves
 * if the IDE dies mid-write, out of Git via the project root's `.gitignore`.
 */
object GitIgnoreEntry {
    /** Matches `.mutation-controller.tmp-<file name><random>.tmp`, the temp file name [WizardFlow.atomicWrite] uses. */
    const val TEMP_PATTERN = ".mutation-controller*.tmp"

    /** A root-level name [TEMP_PATTERN] stands for, to test existing patterns against. */
    private val TEMP_SAMPLE = WizardFlow.tempPrefix(java.nio.file.Path.of(ConfigFiles.LOCAL)) + "0" + WizardFlow.TEMP_SUFFIX

    /**
     * [gitignore] with each missing entry appended, in its line-ending style, or null when it already
     * ignores both: the last pattern matching the root-level name decides, `!` un-ignoring.
     */
    fun apply(gitignore: String?): String? {
        val text = gitignore.orEmpty()
        val missing = listOf(ConfigFiles.LOCAL to ConfigFiles.LOCAL, TEMP_PATTERN to TEMP_SAMPLE)
            .filter { (_, name) -> !ignored(text, name) }
            .map { it.first }
        if (missing.isEmpty()) return null
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        val separator = if (text.isEmpty() || text.endsWith("\n")) "" else eol
        return text + separator + missing.joinToString("") { it + eol }
    }

    private fun ignored(text: String, name: String): Boolean = text.lines().fold(false) { ignored, line ->
        val pattern = line.trim()
        val negated = pattern.startsWith("!")
        val glob = pattern.removePrefix("!").removePrefix("/")
        // A trailing slash matches directories only; both names are files.
        if (pattern.isEmpty() || pattern.startsWith("#") || glob.endsWith("/") || !Glob.matches(glob, name)) {
            ignored
        } else {
            !negated
        }
    }
}
