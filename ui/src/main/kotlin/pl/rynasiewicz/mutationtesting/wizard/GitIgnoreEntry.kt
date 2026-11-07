package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.discovery.Glob

/** Keeps the machine-specific local config file out of Git via the project root's `.gitignore`. */
object GitIgnoreEntry {
    /**
     * [gitignore] with the local file appended, in its line-ending style, or null when it already
     * ignores it: the last pattern matching the root-level file name decides, `!` un-ignoring.
     */
    fun apply(gitignore: String?): String? {
        val text = gitignore.orEmpty()
        if (ignored(text)) return null
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        val separator = if (text.isEmpty() || text.endsWith("\n")) "" else eol
        return text + separator + ConfigFiles.LOCAL + eol
    }

    private fun ignored(text: String): Boolean = text.lines().fold(false) { ignored, line ->
        val pattern = line.trim()
        val negated = pattern.startsWith("!")
        val glob = pattern.removePrefix("!").removePrefix("/")
        // A trailing slash matches directories only; the local file is a file.
        if (pattern.isEmpty() || pattern.startsWith("#") || glob.endsWith("/") || !Glob.matches(glob, ConfigFiles.LOCAL)) {
            ignored
        } else {
            !negated
        }
    }
}
