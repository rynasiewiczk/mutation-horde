package pl.rynasiewicz.mutationtesting.wizard.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction

/** Tools > Set Up Mutation Testing...: opens the wizard in any open project, configured or not. */
class SetUpMutationTestingAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project?.basePath != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        WizardDialog.show(e.project ?: return)
    }

    companion object {
        const val ID = "pl.rynasiewicz.mutationtesting.SetUpMutationTesting"
    }
}
