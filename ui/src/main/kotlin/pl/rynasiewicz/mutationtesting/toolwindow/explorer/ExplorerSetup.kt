package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.project.Project
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import java.nio.file.Files
import java.nio.file.Path

/** Whether the Explorer's empty state links the setup wizard. */
object ExplorerSetup {
    const val EMPTY_TEXT = "No mutation testing configuration"
    const val LINK_TEXT = "Set Up Mutation Testing..."
    const val TRUST_LINK_TEXT = "Trust Project"
    const val UNTRUSTED_TEXT = "Mutation runs and test discovery are off until you trust this project"

    /** A link the empty state offers; the panel maps each to its action. */
    enum class Link { WIZARD, TRUST }

    /** The tree's empty text and the links shown under it, in order. */
    data class EmptyState(val text: String, val links: List<Link>)

    /**
     * The empty state for [projectRoot]: the setup text with the wizard link when [offersSetup], plus
     * the trust explanation and link when the project is not [trusted]; null when neither applies.
     */
    fun emptyState(projectRoot: Path, loadErrors: List<String>, trusted: Boolean): EmptyState? {
        val setup = emptyText(projectRoot, loadErrors)
        val parts = listOfNotNull(setup, UNTRUSTED_TEXT.takeIf { !trusted })
        if (parts.isEmpty()) return null
        val links = listOfNotNull(Link.WIZARD.takeIf { setup != null }, Link.TRUST.takeIf { !trusted })
        return EmptyState(parts.joinToString(". "), links)
    }

    /** Marks [project] trusted through the platform API, or [setTrusted] in tests. */
    fun grantTrust(project: Project, setTrusted: (Project, Boolean) -> Unit = TrustedProjects::setProjectTrusted) =
        setTrusted(project, true)

    /** A listener that calls [onTrusted] when [project] (and no other) becomes trusted. */
    fun trustListener(project: Project, onTrusted: () -> Unit): TrustedProjectsListener {
        val watched = project
        return object : TrustedProjectsListener {
            override fun onProjectTrusted(project: Project) {
                if (project == watched) onTrusted()
            }
        }
    }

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
