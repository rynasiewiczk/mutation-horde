package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.MutationTerms

/**
 * The one confirmation in front of the setup wizard, shared by the toolbar's Re-run button and the
 * adapter update link: finishing the wizard rewrites the mutation configuration files.
 */
object ExplorerRerun {
    data class Prompt(val message: String, val title: String)

    fun prompt(forUpdate: Boolean): Prompt =
        if (forUpdate) {
            Prompt(
                "Update the adapters through the setup wizard? Finishing it rewrites the mutation configuration files.",
                MutationTerms.UPDATE_ADAPTERS,
            )
        } else {
            Prompt(
                "Re-run the mutation testing setup wizard? Finishing it rewrites the mutation configuration files.",
                MutationTerms.RERUN_WIZARD,
            )
        }

    /** Runs [openWizard] only when [confirm] accepts the prompt; returns whether it ran. */
    fun confirmAndRun(forUpdate: Boolean, confirm: (Prompt) -> Boolean, openWizard: () -> Unit): Boolean {
        if (!confirm(prompt(forUpdate))) return false
        openWizard()
        return true
    }
}
