package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.project.Project
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.FileLocation
import pl.rynasiewicz.mutationtesting.config.LocatedError
import java.nio.file.Files
import java.nio.file.Path

/** Whether the Explorer's empty state links the setup wizard. */
object ExplorerSetup {
    const val EMPTY_TEXT = "No mutation testing configuration"
    const val LINK_TEXT = "Set Up Mutation Testing..."
    const val TRUST_LINK_TEXT = "Trust Project"
    /** Placeholder until the public repository exists. */
    const val LEARN_MORE_URL = "https://github.com/rynasiewicz/mutation-horde#readme"
    const val OPEN_CONFIG_TEXT = "Open Config"
    const val UNTRUSTED_TEXT = "Mutation runs and test discovery are off until you trust this project"

    /** A link the empty state offers; the panel maps each to its action. */
    enum class Link { OPEN_CONFIG, WIZARD, TRUST }

    /** The tree's empty text and the links shown under it, in order. */
    data class EmptyState(val text: String, val links: List<Link>)

    /**
     * The empty state for [projectRoot]: the setup text with the wizard link when [offersSetup], plus
     * the trust explanation and link when the project is not [trusted]; null when neither applies.
     */
    fun emptyState(projectRoot: Path, loadErrors: List<LocatedError>, trusted: Boolean): EmptyState? {
        val setup = emptyText(projectRoot, loadErrors)
        val parts = listOfNotNull(setup, UNTRUSTED_TEXT.takeIf { !trusted })
        if (parts.isEmpty()) return null
        val links = listOfNotNull(
            Link.OPEN_CONFIG.takeIf { loadErrors.isNotEmpty() },
            Link.WIZARD.takeIf { setup != null },
            Link.TRUST.takeIf { !trusted },
        )
        return EmptyState(parts.joinToString(". "), links)
    }

    const val COPY_PROMPT_UNTRUSTED = "Trust this project in the Mutation Explorer before copying a prompt: it reads the project's tests."
    const val TRUST_DIALOG_TITLE = "Trust Project to Run Mutation Commands?"
    const val TRUST_DIALOG_YES = "Trust Project"
    const val TRUST_DIALOG_NO = "Don't Trust"

    /** What the confirmation says: the file whose commands will run, and that they can run any code. */
    val trustDialogText: String =
        "Running mutation tests starts the commands named in ${ConfigFiles.COMMITTED}. Those commands can execute any code on this computer. Trust this project only if you trust its source."

    /**
     * Asks before trusting: the link never trusts silently. [ask] shows the confirmation (on the EDT) and returns whether the
     * user chose [TRUST_DIALOG_YES]; true trusts [project] through [setTrusted].
     */
    fun confirmAndGrantTrust(
        project: Project,
        ask: (String) -> Boolean = { text ->
            com.intellij.openapi.application.ApplicationManager.getApplication().assertIsDispatchThread()
            com.intellij.openapi.ui.Messages.showYesNoDialog(
                project, text, TRUST_DIALOG_TITLE, TRUST_DIALOG_YES, TRUST_DIALOG_NO, com.intellij.openapi.ui.Messages.getWarningIcon(),
            ) == com.intellij.openapi.ui.Messages.YES
        },
        setTrusted: (Project, Boolean) -> Unit = TrustedProjects::setProjectTrusted,
    ): Boolean {
        if (!ask(trustDialogText)) return false
        grantTrust(project, setTrusted)
        return true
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
    fun offersSetup(projectRoot: Path, loadErrors: List<LocatedError> = emptyList()): Boolean =
        loadErrors.isNotEmpty() || !Files.isRegularFile(projectRoot.resolve(ConfigFiles.COMMITTED))

    /**
     * The tree's empty text when [offersSetup]; null otherwise. Load errors are only counted here:
     * their JSON pointers belong in the config file and the settings page, not in an empty state.
     */
    fun emptyText(projectRoot: Path, loadErrors: List<LocatedError>): String? = when {
        loadErrors.isNotEmpty() -> errorSummary(loadErrors.size)
        offersSetup(projectRoot) -> EMPTY_TEXT
        else -> null
    }

    /** "Config file has 1 error" / "Config file has N errors". */
    fun errorSummary(count: Int): String = "Config file has $count error${if (count == 1) "" else "s"}"

    /**
     * Where "Open config" lands: the located error with the lowest line (the file's first problem,
     * whatever order the loader reported them in), else the top of the committed file.
     */
    fun configTarget(projectRoot: Path, loadErrors: List<LocatedError>): FileLocation =
        loadErrors.mapNotNull { it.location }.minWithOrNull(compareBy({ it.line }, { it.column }))
            ?: FileLocation(projectRoot.resolve(ConfigFiles.COMMITTED), 1, 1)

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
