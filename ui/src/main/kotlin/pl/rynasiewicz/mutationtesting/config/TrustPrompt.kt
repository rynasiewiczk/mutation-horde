package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.project.Project
import pl.rynasiewicz.mutationtesting.config.ConfigFiles

/** Trust confirmation for the Explorer's first-run state. */
object ExplorerSetup {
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
}
