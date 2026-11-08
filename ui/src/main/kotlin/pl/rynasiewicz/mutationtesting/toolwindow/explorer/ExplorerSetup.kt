package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import java.nio.file.Files
import java.nio.file.Path

/** Whether the Explorer's empty state links the setup wizard. */
object ExplorerSetup {
    const val EMPTY_TEXT = "No mutation testing configuration"
    const val LINK_TEXT = "Set Up Mutation Testing..."

    /**
     * Without the committed file (a local file alone configures nothing), or when the configuration
     * fails to load with [loadErrors]: the wizard's regenerate path can repair it.
     */
    fun offersSetup(projectRoot: Path, loadErrors: List<String> = emptyList()): Boolean =
        loadErrors.isNotEmpty() || !Files.isRegularFile(projectRoot.resolve(ConfigFiles.COMMITTED))

    /** The tree's empty text when [offersSetup], naming the first load error; null otherwise. */
    fun emptyText(projectRoot: Path, loadErrors: List<String>): String? = when {
        loadErrors.isNotEmpty() -> "Mutation testing configuration failed to load: ${loadErrors.first()}"
        offersSetup(projectRoot) -> EMPTY_TEXT
        else -> null
    }

    /**
     * Splits [text] into lines of at most [maxChars], breaking after a space or path separator when
     * one falls in the line, else hard at [maxChars]: the tree's empty text never wraps by itself.
     */
    fun wrap(text: String, maxChars: Int): List<String> {
        require(maxChars > 0)
        val lines = mutableListOf<String>()
        var rest = text.trim()
        while (rest.length > maxChars) {
            val cut = rest.substring(0, maxChars).lastIndexOfAny(charArrayOf(' ', '\\', '/'))
                .let { if (it <= 0) maxChars else it + 1 }
            lines += rest.substring(0, cut).trimEnd()
            rest = rest.substring(cut).trimStart()
        }
        if (rest.isNotEmpty()) lines += rest
        return lines
    }
}
