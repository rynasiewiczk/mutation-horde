package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.DiffBaseException
import pl.rynasiewicz.mutationtesting.controller.RunPreparation
import pl.rynasiewicz.mutationtesting.runconfig.RunSettings

class DiffBaseRunStateTest {
    @Test
    fun `the diff configuration is named after its target and base, a full one is not`() {
        assertEquals("Mutate lib/a.dart (since origin/main)", ExplorerLaunch.configName(RunSettings(workspace = "app", target = "lib/a.dart", since = "origin/main")))
        assertEquals("Mutate lib/a.dart", ExplorerLaunch.configName(RunSettings(workspace = "app", target = "lib/a.dart")))
        assertEquals("Mutate app (since main)", ExplorerLaunch.configName(RunSettings(workspace = "app", since = "main")))
    }

    @Test
    fun `the action is title case with an ellipsis character`() {
        assertEquals("Run on Changes Since…", ExplorerActions.RUN_SINCE)
        assertFalse(ExplorerLaunch.description(ExplorerActions.RUN_SINCE).isBlank())
    }

    @Test
    fun `a diff base failure reads as the message alone`() {
        val text = RunPreparation.diffBaseProblem(DiffBaseException("base ref 'x' does not exist here"), "x")
        assertEquals("base ref 'x' does not exist here", text)
        assertFalse("Exception" in text)
        assertEquals("The diff base 'x' cannot be used", RunPreparation.diffBaseProblem(DiffBaseException(""), "x"))
    }
}
