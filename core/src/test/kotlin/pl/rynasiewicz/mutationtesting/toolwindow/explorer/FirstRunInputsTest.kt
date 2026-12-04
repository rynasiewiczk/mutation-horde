package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.LocatedError
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunState.Config
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunState.Targets

class FirstRunInputsTest {
    private fun err(message: String) = LocatedError("/a", message, null)

    @Test
    fun `config classes`() {
        assertEquals(Config.Ok, FirstRunInputs.config(emptyList(), null))
        assertEquals(Config.Absent, FirstRunInputs.config(listOf(err("${ConfigLoader.NO_CONFIG} /p")), null))
        assertEquals(Config.Newer, FirstRunInputs.config(listOf(err("x")), "f has configVersion 9, newer than the 1 this plugin writes; update the plugin."))
        assertEquals(Config.Errors(2), FirstRunInputs.config(listOf(err("x"), err("y")), "f is not valid JSON"))
        assertEquals(Config.Errors(1), FirstRunInputs.config(listOf(err("x")), null))
    }

    @Test
    fun `target classes`() {
        assertEquals(Targets.NotListed, FirstRunInputs.targets(emptyList(), false, "app", listed = false))
        assertEquals(Targets.ExecutableNotFound("mvnw"), FirstRunInputs.targets(listOf("listTargets: could not start mvnw -q: error=2"), false, "app", true))
        assertEquals(Targets.ListTargetsFailed, FirstRunInputs.targets(listOf("listTargets failed (exit 1)"), false, "app", true))
        assertEquals(Targets.Zero("app"), FirstRunInputs.targets(emptyList(), false, "app", true))
        assertEquals(Targets.Found, FirstRunInputs.targets(emptyList(), true, "app", true))
    }
}
