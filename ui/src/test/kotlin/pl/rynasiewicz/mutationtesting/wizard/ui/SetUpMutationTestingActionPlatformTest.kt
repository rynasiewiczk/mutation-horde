package pl.rynasiewicz.mutationtesting.wizard.ui

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class SetUpMutationTestingActionPlatformTest : BasePlatformTestCase() {
    private val action get() = ActionManager.getInstance().getAction(SetUpMutationTestingAction.ID)

    fun `test the action sits in the Tools menu`() {
        val tools = ActionManager.getInstance().getAction("ToolsMenu") as DefaultActionGroup
        assertTrue(tools.getChildActionsOrStubs().any { ActionManager.getInstance().getId(it) == SetUpMutationTestingAction.ID })
        assertEquals("Set Up Mutation Testing...", action.templatePresentation.text)
    }

    fun `test the action is enabled in any project, configured or not`() {
        val event = TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project))
        action.update(event)
        assertTrue(event.presentation.isEnabledAndVisible)
    }

    fun `test the action is disabled without a project`() {
        val event = TestActionEvent.createTestEvent(action, SimpleDataContext.builder().add(CommonDataKeys.PROJECT, null).build())
        action.update(event)
        assertFalse(event.presentation.isEnabled)
    }
}
